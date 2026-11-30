package com.purpleninjaradish.sortscan.collection

import com.purpleninjaradish.sortscan.catalog.CatalogStore
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class ScryfallCard(
    val scryfallId: String,
    val name: String,
    val setCode: String,
    val setName: String,
    val collectorNumber: String,
    val rarity: String,
    val tcgplayerId: String,
    private val prices: JSONObject?,
) {
    fun priceFor(finish: Finish): String {
        val key = when (finish) {
            Finish.NONFOIL -> "usd"
            Finish.FOIL -> "usd_foil"
            Finish.ETCHED -> "usd_etched"
        }
        if (prices == null || prices.isNull(key)) return ""
        return prices.optString(key)
    }
}

/** Fills in set name, collector number, TCGplayer ID and price through Scryfall's /cards/collection. */
object ScryfallClient {
    private const val COLLECTION_URL = "https://api.scryfall.com/cards/collection"
    private const val BATCH = 75

    fun fetch(ids: Collection<String>): Map<String, ScryfallCard> {
        val result = HashMap<String, ScryfallCard>()
        ids.distinct().chunked(BATCH).forEachIndexed { index, chunk ->
            if (index > 0) Thread.sleep(120)
            val identifiers = JSONArray()
            chunk.forEach { identifiers.put(JSONObject().put("id", it)) }
            val body = JSONObject().put("identifiers", identifiers).toString()
            val response = post(body)
            val data = response.optJSONArray("data") ?: JSONArray()
            for (i in 0 until data.length()) {
                val card = data.getJSONObject(i)
                val id = card.optString("id")
                result[id] = ScryfallCard(
                    scryfallId = id,
                    name = card.optString("name"),
                    setCode = card.optString("set"),
                    setName = card.optString("set_name"),
                    collectorNumber = card.optString("collector_number"),
                    rarity = card.optString("rarity"),
                    tcgplayerId = if (card.has("tcgplayer_id")) card.optLong("tcgplayer_id").toString() else "",
                    prices = card.optJSONObject("prices"),
                )
            }
        }
        return result
    }

    private fun post(body: String): JSONObject {
        val connection = URL(COLLECTION_URL).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", CatalogStore.USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("Scryfall answered HTTP $code")
            return JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }
}
