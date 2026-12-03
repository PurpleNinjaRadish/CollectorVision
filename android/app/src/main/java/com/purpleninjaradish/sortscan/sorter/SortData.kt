package com.purpleninjaradish.sortscan.sorter

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import com.purpleninjaradish.sortscan.catalog.CatalogStore
import org.json.JSONObject
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/** Rules-level facts about a card: the same for every printing. */
class CardTraits(
    val colors: String,
    val manaValue: Double,
    val typeLine: String,
    val canonicalRarity: String,
    val manaCost: String,
)

/**
 * Colors, mana value and type line for every card, from Scryfall's "Oracle Cards" bulk file, kept
 * on the phone so color, mana value and type sorts work offline.
 */
class SortData(context: Context) {
    private val directory = File(context.filesDir, "sortdata")
    private val tableFile = File(directory, "oracle.tsv")
    private val infoFile = File(directory, "info.json")

    @Volatile private var byOracleId: Map<String, CardTraits> = emptyMap()
    @Volatile private var byName: Map<String, CardTraits> = emptyMap()

    val isInstalled: Boolean get() = tableFile.exists() && infoFile.exists()
    val isLoaded: Boolean get() = byOracleId.isNotEmpty()

    @Volatile var hasManaCosts: Boolean = false
        private set

    fun updatedAt(): String = runCatching { JSONObject(infoFile.readText()).optString("updated_at") }.getOrDefault("")

    fun lookup(oracleId: String, name: String): CardTraits? {
        if (oracleId.isNotEmpty()) byOracleId[oracleId]?.let { return it }
        val key = name.lowercase()
        return byName[key] ?: byName[key.substringBefore(" // ")]
    }

    fun install(onProgress: (String) -> Unit) {
        directory.mkdirs()
        onProgress("Finding Scryfall's card data")
        val list = JSONObject(httpGet(BULK_LIST_URL).use { it.bufferedReader().readText() })
        val items = list.getJSONArray("data")
        var downloadUri = ""
        var updatedAt = ""
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            if (item.optString("type") == "oracle_cards") {
                downloadUri = item.getString("download_uri")
                updatedAt = item.optString("updated_at")
            }
        }
        if (downloadUri.isEmpty()) throw IllegalStateException("Scryfall's Oracle Cards file wasn't listed.")

        onProgress("Downloading card data (this takes a minute)")
        val temp = File(directory, "oracle.tsv.new")
        var count = 0
        httpGet(downloadUri).use { stream ->
            JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                temp.bufferedWriter(Charsets.UTF_8).use { writer ->
                    reader.beginArray()
                    while (reader.hasNext()) {
                        val row = readCard(reader)
                        if (row != null) {
                            writer.write(row)
                            writer.write("\n")
                            count++
                            if (count % 2000 == 0) onProgress("Reading card data: $count cards")
                        }
                    }
                    reader.endArray()
                }
            }
        }
        if (count < 1000) throw IllegalStateException("Card data looked incomplete ($count cards).")
        temp.renameTo(tableFile)
        infoFile.writeText(JSONObject().put("updated_at", updatedAt).put("cards", count).put("format", FORMAT).toString())
        load()
    }

    fun load() {
        if (!isInstalled) return
        val oracle = HashMap<String, CardTraits>(40_000)
        val names = HashMap<String, CardTraits>(60_000)
        tableFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                val f = line.split('\t')
                if (f.size < 6) return@forEach
                val traits = CardTraits(
                    colors = f[3],
                    manaValue = f[2].toDoubleOrNull() ?: 0.0,
                    typeLine = f[4],
                    canonicalRarity = f[5],
                    manaCost = f.getOrElse(6) { "" },
                )
                oracle[f[0]] = traits
                val name = f[1].lowercase()
                names.putIfAbsent(name, traits)
                names.putIfAbsent(name.substringBefore(" // "), traits)
            }
        }
        byOracleId = oracle
        byName = names
        hasManaCosts = runCatching { JSONObject(infoFile.readText()).optInt("format", 1) >= FORMAT }.getOrDefault(false)
    }

    private fun readCard(reader: JsonReader): String? {
        var oracleId = ""
        var name = ""
        var manaValue = 0.0
        var typeLine = ""
        var colors: List<String>? = null
        var faceColors: List<String>? = null
        var faceTypeLine = ""
        var rarity = ""
        var manaCost = ""
        var faceManaCost = ""
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "oracle_id" -> oracleId = nextString(reader)
                "name" -> name = nextString(reader)
                "cmc" -> manaValue = if (reader.peek() == JsonToken.NUMBER) reader.nextDouble() else { reader.skipValue(); 0.0 }
                "type_line" -> typeLine = nextString(reader)
                "colors" -> colors = stringArray(reader)
                "rarity" -> rarity = nextString(reader)
                "mana_cost" -> manaCost = nextString(reader)
                "card_faces" -> {
                    reader.beginArray()
                    var first = true
                    while (reader.hasNext()) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "colors" -> {
                                    val value = stringArray(reader)
                                    if (first) faceColors = value
                                }
                                "type_line" -> {
                                    val value = nextString(reader)
                                    if (first) faceTypeLine = value
                                }
                                "mana_cost" -> {
                                    val value = nextString(reader)
                                    if (first) faceManaCost = value
                                }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                        first = false
                    }
                    reader.endArray()
                }
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (oracleId.isEmpty() || name.isEmpty()) return null
        val colorText = (colors ?: faceColors ?: emptyList()).joinToString("")
        val type = typeLine.ifEmpty { faceTypeLine }
        val cost = manaCost.ifEmpty { faceManaCost }
        return listOf(oracleId, name, manaValue.toString(), colorText, type, rarity, cost)
            .joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
    }

    private fun nextString(reader: JsonReader): String {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return ""
        }
        return reader.nextString()
    }

    private fun stringArray(reader: JsonReader): List<String> {
        if (reader.peek() != JsonToken.BEGIN_ARRAY) {
            reader.skipValue()
            return emptyList()
        }
        val values = ArrayList<String>()
        reader.beginArray()
        while (reader.hasNext()) values.add(nextString(reader))
        reader.endArray()
        return values
    }

    private fun httpGet(url: String): java.io.InputStream {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 120_000
        connection.setRequestProperty("User-Agent", CatalogStore.USER_AGENT)
        connection.setRequestProperty("Accept", "application/json")
        val code = connection.responseCode
        if (code !in 200..299) {
            connection.disconnect()
            throw IllegalStateException("Scryfall answered HTTP $code")
        }
        return connection.inputStream
    }

    companion object {
        const val BULK_LIST_URL = "https://api.scryfall.com/bulk-data"
        const val FORMAT = 2
    }
}
