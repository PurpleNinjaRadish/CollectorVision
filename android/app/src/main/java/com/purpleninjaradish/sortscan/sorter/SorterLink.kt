package com.purpleninjaradish.sortscan.sorter

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class FoundSorter(val name: String, val address: String)

sealed interface LinkState {
    data object Idle : LinkState
    data object Scanning : LinkState
    data class Connecting(val name: String) : LinkState
    data class Ready(val name: String, val version: String) : LinkState
    data class Failed(val message: String) : LinkState
}

class SorterException(message: String, val reply: JSONObject? = null) : Exception(message)

/**
 * Bluetooth link to a MAULT-protocol sorter (ESP32 firmware or the SortScan Pi bridge): Nordic UART
 * Service, one JSON object per line, replies matched by "seq", one command at a time.
 */
@SuppressLint("MissingPermission")
class SorterLink(private val context: Context) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val stateFlow = MutableStateFlow<LinkState>(LinkState.Idle)
    val state: StateFlow<LinkState> = stateFlow.asStateFlow()
    private val foundFlow = MutableStateFlow<List<FoundSorter>>(emptyList())
    val found: StateFlow<List<FoundSorter>> = foundFlow.asStateFlow()

    var onEvent: ((JSONObject) -> Unit)? = null

    private var gatt: BluetoothGatt? = null
    private var rx: BluetoothGattCharacteristic? = null
    private var writeSize = 20
    private var connectedName = ""
    private val incoming = StringBuilder()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JSONObject>>()
    private val nextSeq = AtomicInteger(1)
    private val commandLock = Mutex()
    private var writeDone: CompletableDeferred<Boolean>? = null
    private var setupDone: CompletableDeferred<Boolean>? = null

    val isAvailable: Boolean get() = manager.adapter?.isEnabled == true

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = result.scanRecord?.deviceName ?: device.name ?: "Sorter ${device.address.takeLast(5)}"
            val current = foundFlow.value
            if (current.none { it.address == device.address }) foundFlow.value = current + FoundSorter(name, device.address)
        }

        override fun onScanFailed(errorCode: Int) {
            stateFlow.value = LinkState.Failed("Bluetooth scan failed (code $errorCode).")
        }
    }

    fun startScan() {
        val scanner = manager.adapter?.bluetoothLeScanner
        if (scanner == null || !isAvailable) {
            stateFlow.value = LinkState.Failed("Turn on Bluetooth to find the sorter.")
            return
        }
        foundFlow.value = emptyList()
        stateFlow.value = LinkState.Scanning
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        scanner.startScan(listOf(filter), settings, scanCallback)
    }

    fun stopScan() {
        runCatching { manager.adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        if (stateFlow.value == LinkState.Scanning) stateFlow.value = LinkState.Idle
    }

    suspend fun connect(sorter: FoundSorter) {
        stopScan()
        disconnect()
        connectedName = sorter.name
        stateFlow.value = LinkState.Connecting(sorter.name)
        val device: BluetoothDevice = manager.adapter.getRemoteDevice(sorter.address)
        val ready = CompletableDeferred<Boolean>()
        setupDone = ready
        gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        try {
            withTimeout(15_000) { ready.await() }
            val status = request(JSONObject().put("getStatus", true), 5_000)
            stateFlow.value = LinkState.Ready(sorter.name, status.optString("version"))
        } catch (error: Throwable) {
            disconnect()
            stateFlow.value = LinkState.Failed("Couldn't connect to ${sorter.name}: ${error.message ?: "timed out"}")
            throw error
        }
    }

    fun disconnect() {
        gatt?.let {
            runCatching { it.disconnect() }
            runCatching { it.close() }
        }
        gatt = null
        rx = null
        failPending("Sorter disconnected")
        if (stateFlow.value !is LinkState.Failed) stateFlow.value = LinkState.Idle
    }

    /** Sends one command and waits for its reply. Error replies throw [SorterException]. */
    suspend fun request(body: JSONObject, timeoutMs: Long): JSONObject = commandLock.withLock {
        sendAndWait(body, timeoutMs)
    }

    /** Emergency stop: sent without waiting for the command in progress. */
    suspend fun emergencyStop() {
        val seq = nextSeq.getAndIncrement()
        writeLine(JSONObject().put("stop", true).put("seq", seq).toString())
    }

    private suspend fun sendAndWait(body: JSONObject, timeoutMs: Long): JSONObject {
        val seq = nextSeq.getAndIncrement()
        body.put("seq", seq)
        val reply = CompletableDeferred<JSONObject>()
        pending[seq] = reply
        try {
            writeLine(body.toString())
            val response = withTimeout(timeoutMs) { reply.await() }
            if (response.has("error")) throw SorterException(response.optString("error"), response)
            return response
        } finally {
            pending.remove(seq)
        }
    }

    private suspend fun writeLine(line: String) {
        val characteristic = rx ?: throw SorterException("Sorter is not connected")
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + writeSize, bytes.size)
            val chunk = bytes.copyOfRange(offset, end)
            val done = CompletableDeferred<Boolean>()
            writeDone = done
            val started = if (Build.VERSION.SDK_INT >= 33) {
                gatt?.writeCharacteristic(characteristic, chunk, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothGatt.GATT_SUCCESS
            } else {
                legacyWrite(characteristic, chunk)
            }
            if (!started) throw SorterException("Bluetooth write failed")
            if (!withTimeout(5_000) { done.await() }) throw SorterException("Bluetooth write was rejected")
            offset = end
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyWrite(characteristic: BluetoothGattCharacteristic, chunk: ByteArray): Boolean {
        characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        characteristic.value = chunk
        return gatt?.writeCharacteristic(characteristic) == true
    }

    @Suppress("DEPRECATION")
    private fun legacyEnableNotifications(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor) {
        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        gatt.writeDescriptor(descriptor)
    }

    @Suppress("DEPRECATION")
    private fun legacyValue(characteristic: BluetoothGattCharacteristic): ByteArray? = characteristic.value

    private fun onBytes(value: ByteArray) {
        val lines = ArrayList<String>()
        synchronized(incoming) {
            incoming.append(String(value, Charsets.UTF_8))
            while (true) {
                val index = incoming.indexOfFirst { it == '\n' || it == '\r' }
                if (index < 0) break
                val line = incoming.substring(0, index).trim()
                incoming.delete(0, index + 1)
                if (line.isNotEmpty()) lines.add(line)
            }
        }
        lines.forEach(::onLine)
    }

    private fun onLine(line: String) {
        val json = runCatching { JSONObject(line) }.getOrNull() ?: return
        if (json.has("event") || (json.optString("error") == "jam")) {
            onEvent?.invoke(json)
            return
        }
        if (json.has("seq")) {
            pending[json.optInt("seq")]?.complete(json)
        } else if (json.has("error") && pending.size == 1) {
            pending.values.firstOrNull()?.complete(json)
        }
    }

    private fun failPending(message: String) {
        pending.values.forEach { it.completeExceptionally(SorterException(message)) }
        pending.clear()
        writeDone?.complete(false)
        setupDone?.completeExceptionally(SorterException(message))
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                gatt.requestMtu(185)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                rx = null
                failPending("Sorter disconnected")
                if (stateFlow.value is LinkState.Ready) stateFlow.value = LinkState.Failed("Lost the Bluetooth connection to $connectedName.")
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            writeSize = if (status == BluetoothGatt.GATT_SUCCESS) (mtu - 3).coerceIn(20, 182) else 20
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val service = gatt.getService(SERVICE_UUID)
            val tx = service?.getCharacteristic(TX_UUID)
            val write = service?.getCharacteristic(RX_UUID)
            if (tx == null || write == null) {
                setupDone?.completeExceptionally(SorterException("This device isn't a MAULT-protocol sorter"))
                return
            }
            rx = write
            gatt.setCharacteristicNotification(tx, true)
            val descriptor = tx.getDescriptor(CCCD_UUID)
            if (descriptor == null) {
                setupDone?.complete(true)
                return
            }
            if (Build.VERSION.SDK_INT >= 33) {
                gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                legacyEnableNotifications(gatt, descriptor)
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) setupDone?.complete(true)
            else setupDone?.completeExceptionally(SorterException("Couldn't subscribe to sorter replies"))
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            writeDone?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == TX_UUID) onBytes(value)
        }

        @Deprecated("Used below Android 13")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            val value = legacyValue(characteristic) ?: return
            if (characteristic.uuid == TX_UUID) onBytes(value)
        }
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val RX_UUID: UUID = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e")
        val TX_UUID: UUID = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
