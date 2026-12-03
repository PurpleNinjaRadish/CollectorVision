package com.purpleninjaradish.sortscan.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.purpleninjaradish.sortscan.MainViewModel
import com.purpleninjaradish.sortscan.ScanStatus
import com.purpleninjaradish.sortscan.sorter.LinkState
import com.purpleninjaradish.sortscan.sorter.SortPreset
import com.purpleninjaradish.sortscan.sorter.SortRules

private val bluetoothPermissions: Array<String> =
    if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SortScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val link by viewModel.sorterState.collectAsStateWithLifecycle()
    val found by viewModel.sortersFound.collectAsStateWithLifecycle()
    val config by viewModel.sortConfig.collectAsStateWithLifecycle()
    val run by viewModel.sortRun.collectAsStateWithLifecycle()
    val dataReady by viewModel.sortDataLoaded.collectAsStateWithLifecycle()
    val dataText by viewModel.sortDataText.collectAsStateWithLifecycle()
    val dataHasCosts by viewModel.sortDataHasManaCosts.collectAsStateWithLifecycle()
    val scan by viewModel.scan.collectAsStateWithLifecycle()

    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    var hasBluetooth by remember { mutableStateOf(bluetoothPermissions.all(::granted)) }
    var hasCamera by remember { mutableStateOf(granted(Manifest.permission.CAMERA)) }
    val bluetoothLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        hasBluetooth = result.values.all { it }
        if (hasBluetooth) viewModel.scanForSorters()
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCamera = it }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Sort", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sorter", style = MaterialTheme.typography.titleMedium)
                when (val state = link) {
                    is LinkState.Ready -> {
                        Text("Connected to ${state.name} (controller ${state.version.ifEmpty { "unknown version" }}).")
                        OutlinedButton(onClick = viewModel::disconnectSorter, enabled = !run.running) { Text("Disconnect") }
                    }
                    is LinkState.Connecting -> Text("Connecting to ${state.name}...")
                    is LinkState.Scanning -> {
                        Text(if (found.isEmpty()) "Looking for sorters. Make sure the Pi is powered on." else "Tap your sorter:")
                        found.forEach { sorter ->
                            FilledTonalButton(onClick = { viewModel.connectSorter(sorter) }, modifier = Modifier.fillMaxWidth()) {
                                Text(sorter.name)
                            }
                        }
                        TextButton(onClick = viewModel::stopSorterScan) { Text("Stop looking") }
                    }
                    is LinkState.Failed -> {
                        Text(state.message, color = MaterialTheme.colorScheme.error)
                        Button(onClick = {
                            if (hasBluetooth) viewModel.scanForSorters() else bluetoothLauncher.launch(bluetoothPermissions)
                        }) { Text("Find sorter") }
                    }
                    LinkState.Idle -> {
                        Text("Not connected.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(onClick = {
                            if (hasBluetooth) viewModel.scanForSorters() else bluetoothLauncher.launch(bluetoothPermissions)
                        }) { Text("Find sorter") }
                    }
                }
            }
        }

        Text("Sort by", style = MaterialTheme.typography.titleMedium)
        ChoiceRow("Preset", SortPreset.entries.map { it to it.label }, config.preset) { preset ->
            viewModel.updateSortConfig { it.copy(preset = preset) }
        }
        ChoiceRow("Modules on your sorter", (1..5).map { it to "$it" }, config.modules) { modules ->
            viewModel.updateSortConfig { it.copy(modules = modules) }
        }

        if (config.preset.needsCardData) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Card data for ${config.preset.label.lowercase()} sorting", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (dataReady) dataText else "Colors, mana values and card types come from Scryfall's card data: about 30 MB, downloaded once, then works offline. $dataText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (dataReady && config.preset.needsManaCosts && !dataHasCosts) {
                        Text(
                            "This preset needs mana costs, which your copy of the card data doesn't have yet. Tap Update card data.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    OutlinedButton(onClick = viewModel::downloadSortData, enabled = !run.running) {
                        Text(if (dataReady) "Update card data" else "Download card data")
                    }
                }
            }
        }
        if (config.preset.needsPrices) {
            Text(
                "Price sorting looks up each card's current Scryfall price (TCGplayer market) for your batch finish, so the phone needs internet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Where cards go", style = MaterialTheme.typography.titleMedium)
                val bins = config.modules * 2
                config.preset.groups.forEachIndexed { index, group ->
                    val place = if (index < bins) SortRules.sideBin(index).place else "End of the sorter (not enough bins)"
                    val count = run.binCounts[if (index < bins) index else -1]
                    BinLine(place, group, if (index < bins) count else null)
                }
                BinLine(
                    SortRules.catchAll(config.modules).place,
                    "Everything else: ${config.preset.catchAllNote}, and cards SortScan isn't sure about",
                    run.binCounts[-1],
                )
            }
        }

        Text("Camera", style = MaterialTheme.typography.titleMedium)
        if (hasCamera) {
            Box(Modifier.fillMaxWidth().height(240.dp)) {
                CameraFeed(torchOn = false, onFrame = viewModel::processFrame)
            }
            val best = scan.matches.firstOrNull()
            Text(
                when {
                    scan.status == ScanStatus.NO_CARD -> "No card in view"
                    best == null -> "Starting camera..."
                    else -> "${best.card.name} · ${(best.score * 100).toInt()}% match"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Button(onClick = { cameraLauncher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    run.status,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Text(
                    "Sorted: ${run.sorted}   Sent to review: ${run.review}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                run.lastCard?.let {
                    Text("Last: $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::startSort, enabled = !run.running && link is LinkState.Ready && hasCamera) { Text("Start") }
                    OutlinedButton(onClick = viewModel::stopSort, enabled = run.running && !run.stopping) { Text("Pause after this card") }
                    Button(
                        onClick = viewModel::emergencyStop,
                        enabled = link is LinkState.Ready,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) { Text("Stop now") }
                }
                Text(
                    "Recognized cards are added to your Cards list as they're sorted, using the batch finish, condition and language from Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun BinLine(place: String, contents: String, count: Int?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) {
            Text(contents, style = MaterialTheme.typography.bodyMedium)
            Text(place, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (count != null && count > 0) Text("$count", style = MaterialTheme.typography.titleMedium)
    }
}
