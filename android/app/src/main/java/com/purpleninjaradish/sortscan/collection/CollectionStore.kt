package com.purpleninjaradish.sortscan.collection

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

/** The scanned cards, kept in a JSON file in app storage. Identical copies are merged into one row. */
class CollectionStore(context: Context) {
    private val file = File(context.filesDir, "collection.json")
    private val writer = Executors.newSingleThreadExecutor()
    private val lock = Any()
    private val state = MutableStateFlow(read())

    val entries: StateFlow<List<CardEntry>> = state.asStateFlow()

    fun add(entry: CardEntry) = mutate { list ->
        val index = list.indexOfFirst { it.sameCopy(entry) }
        if (index >= 0) {
            val existing = list[index]
            list[index] = existing.copy(quantity = existing.quantity + entry.quantity, addedAt = entry.addedAt)
            val updated = list.removeAt(index)
            list.add(0, updated)
        } else {
            list.add(0, entry)
        }
    }

    fun update(entry: CardEntry) = mutate { list ->
        val index = list.indexOfFirst { it.key == entry.key }
        if (index < 0) return@mutate
        val mergeInto = list.indexOfFirst { it.key != entry.key && it.sameCopy(entry) }
        if (mergeInto >= 0) {
            list[mergeInto] = list[mergeInto].copy(quantity = list[mergeInto].quantity + entry.quantity)
            list.removeAt(index)
        } else {
            list[index] = entry
        }
    }

    fun remove(key: String) = mutate { list -> list.removeAll { it.key == key } }

    fun clear() = mutate { it.clear() }

    fun applyDetails(details: Map<String, ScryfallCard>) = mutate { list ->
        for (i in list.indices) {
            val card = details[list[i].scryfallId] ?: continue
            val entry = list[i]
            list[i] = entry.copy(
                name = card.name.ifEmpty { entry.name },
                setCode = card.setCode.ifEmpty { entry.setCode },
                setName = card.setName.ifEmpty { entry.setName },
                collectorNumber = card.collectorNumber.ifEmpty { entry.collectorNumber },
                rarity = card.rarity.ifEmpty { entry.rarity },
                tcgplayerId = card.tcgplayerId.ifEmpty { entry.tcgplayerId },
                priceUsd = card.priceFor(entry.finish).ifEmpty { entry.priceUsd },
            )
        }
    }

    private fun mutate(change: (MutableList<CardEntry>) -> Unit) {
        val snapshot: List<CardEntry>
        synchronized(lock) {
            val list = state.value.toMutableList()
            change(list)
            snapshot = list.toList()
            state.value = snapshot
        }
        writer.execute { write(snapshot) }
    }

    private fun read(): List<CardEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            List(array.length()) { CardEntry.fromJson(array.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun write(list: List<CardEntry>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson()) }
        val temp = File(file.parentFile, "collection.json.tmp")
        temp.writeText(array.toString())
        temp.renameTo(file)
    }

    companion object {
        fun newKey(): String = UUID.randomUUID().toString()
    }
}
