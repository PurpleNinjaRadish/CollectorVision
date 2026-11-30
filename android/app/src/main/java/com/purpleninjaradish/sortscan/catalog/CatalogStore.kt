package com.purpleninjaradish.sortscan.catalog

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

class CatalogFeedEntry(
    val version: Int,
    val rows: Int,
    val sourceUpdatedAt: String,
    val embeddingsUrl: String,
    val embeddingsSha256: String,
    val embeddingsSize: Long,
    val recordsUrl: String,
    val recordsSha256: String,
    val recordsSize: Long,
)

/**
 * Downloads CollectorVision's Catalog v2 for MTG (Scryfall source, milo1 embeddings) once and keeps a
 * compact local copy, so scanning works offline afterwards.
 */
class CatalogStore(context: Context) {
    private val directory = File(context.filesDir, "catalog")
    private val infoFile = File(directory, "info.json")
    private val embeddingsFile = File(directory, "embeddings.f16")
    private val cardsFile = File(directory, "cards.tsv")

    fun installedVersion(): Int? {
        if (!infoFile.exists() || !embeddingsFile.exists() || !cardsFile.exists()) return null
        return runCatching { JSONObject(infoFile.readText()).getInt("version") }.getOrNull()
    }

    fun fetchFeedEntry(): CatalogFeedEntry {
        val feed = JSONObject(httpGetText(FEED_URL))
        val family = feed.getJSONObject("families").getJSONObject(FAMILY)
        val model = family.optJSONObject("embedding")?.optString("model").orEmpty()
        if (!model.contains(EXPECTED_MODEL_SHA256)) {
            throw IllegalStateException("The online catalog uses a newer recognition model. Update SortScan to keep scanning.")
        }
        val catalogs = family.getJSONObject("catalogs")
        var entry: JSONObject? = null
        for (key in catalogs.keys()) {
            val candidate = catalogs.getJSONObject(key)
            val descriptor = candidate.optJSONObject("descriptor") ?: continue
            if (descriptor.optString("game") == "magic-the-gathering" &&
                descriptor.optString("source") == "scryfall" &&
                descriptor.optBoolean("recommended", false)
            ) {
                entry = candidate
                break
            }
        }
        val selected = entry ?: catalogs.getJSONObject("scryfall/mtg")
        val base = selected.getJSONObject("base")
        val assets = base.getJSONObject("assets")
        val embeddings = assets.getJSONObject("embeddings")
        val records = assets.getJSONObject("records")
        return CatalogFeedEntry(
            version = base.getInt("version"),
            rows = base.getInt("rows"),
            sourceUpdatedAt = base.optString("source_updated_at"),
            embeddingsUrl = embeddings.getString("url"),
            embeddingsSha256 = embeddings.getString("sha256"),
            embeddingsSize = embeddings.getLong("size"),
            recordsUrl = records.getString("url"),
            recordsSha256 = records.getString("sha256"),
            recordsSize = records.getLong("size"),
        )
    }

    fun install(entry: CatalogFeedEntry, onProgress: (String, Float) -> Unit) {
        directory.mkdirs()
        val total = (entry.embeddingsSize + entry.recordsSize).toFloat()
        val embeddingsGz = File(directory, "embeddings.download")
        val recordsGz = File(directory, "records.download")
        download(entry.embeddingsUrl, embeddingsGz, entry.embeddingsSha256) { done ->
            onProgress("Downloading card fingerprints", done / total)
        }
        download(entry.recordsUrl, recordsGz, entry.recordsSha256) { done ->
            onProgress("Downloading card details", (entry.embeddingsSize + done) / total)
        }

        onProgress("Unpacking", 1f)
        val newEmbeddings = File(directory, "embeddings.f16.new")
        GZIPInputStream(BufferedInputStream(FileInputStream(embeddingsGz))).use { input ->
            newEmbeddings.outputStream().buffered().use { output -> input.copyTo(output) }
        }
        val expectedBytes = entry.rows.toLong() * Catalog.DIMENSIONS * 2
        if (newEmbeddings.length() != expectedBytes) {
            throw IllegalStateException("Catalog fingerprints have the wrong size (${newEmbeddings.length()} bytes, expected $expectedBytes).")
        }

        val newCards = File(directory, "cards.tsv.new")
        var rows = 0
        BufferedReader(InputStreamReader(GZIPInputStream(BufferedInputStream(FileInputStream(recordsGz))), Charsets.UTF_8)).use { reader ->
            newCards.bufferedWriter(Charsets.UTF_8).use { writer ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) continue
                    val record = JSONObject(line)
                    writer.write(toTsv(record))
                    writer.write("\n")
                    rows++
                }
            }
        }
        if (rows != entry.rows) {
            throw IllegalStateException("Catalog details have $rows rows, expected ${entry.rows}.")
        }

        newEmbeddings.renameTo(embeddingsFile)
        newCards.renameTo(cardsFile)
        embeddingsGz.delete()
        recordsGz.delete()
        infoFile.writeText(
            JSONObject()
                .put("version", entry.version)
                .put("rows", entry.rows)
                .put("source_updated_at", entry.sourceUpdatedAt)
                .toString()
        )
    }

    fun load(): Catalog {
        val info = JSONObject(infoFile.readText())
        val rows = info.getInt("rows")
        val bytes = ByteArray(rows * Catalog.DIMENSIONS * 2)
        DataInputStream(BufferedInputStream(FileInputStream(embeddingsFile))).use { it.readFully(bytes) }
        val embeddings = FloatArray(rows * Catalog.DIMENSIONS)
        for (i in embeddings.indices) {
            val bits = (bytes[i * 2].toInt() and 0xFF) or ((bytes[i * 2 + 1].toInt() and 0xFF) shl 8)
            embeddings[i] = halfToFloat(bits)
        }
        val cards = ArrayList<CatalogCard>(rows)
        cardsFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                if (line.isNotEmpty()) {
                    val f = line.split('\t')
                    cards.add(
                        CatalogCard(
                            scryfallId = f[0],
                            name = f.getOrElse(1) { "" },
                            setCode = f.getOrElse(2) { "" },
                            setName = f.getOrElse(3) { "" },
                            collectorNumber = f.getOrElse(4) { "" },
                            rarity = f.getOrElse(5) { "" },
                            finishes = f.getOrElse(6) { "" }.split(',').filter { it.isNotEmpty() },
                            oracleId = f.getOrElse(7) { "" },
                        )
                    )
                }
            }
        }
        if (cards.size != rows) throw IllegalStateException("Local catalog is damaged. Download it again.")
        return Catalog(info.getInt("version"), info.optString("source_updated_at"), cards.toTypedArray(), embeddings)
    }

    private fun toTsv(record: JSONObject): String {
        val metadata = record.optJSONObject("metadata")
        val finishes = record.optJSONArray("finishes")
        val finishList = if (finishes == null) "" else (0 until finishes.length()).joinToString(",") { finishes.optString(it) }
        val fields = listOf(
            record.getString("id"),
            text(record, "name").ifEmpty { text(metadata, "name") },
            text(metadata, "set").ifEmpty { text(metadata, "set_code") },
            text(metadata, "set_name"),
            text(metadata, "collector_number").ifEmpty { text(metadata, "number") },
            text(metadata, "rarity"),
            finishList,
            text(record.optJSONObject("identifiers"), "scryfall_oracle"),
        )
        return fields.joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
    }

    private fun text(obj: JSONObject?, key: String): String {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return ""
        return obj.opt(key)?.toString().orEmpty()
    }

    private fun download(url: String, target: File, sha256: String, onBytes: (Long) -> Unit) {
        val connection = open(url)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var lastReport = 0L
            connection.inputStream.use { input ->
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        done += read
                        if (done - lastReport > 256 * 1024) {
                            lastReport = done
                            onBytes(done)
                        }
                    }
                }
            }
            onBytes(done)
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(sha256, ignoreCase = true)) {
                target.delete()
                throw IllegalStateException("Download check failed. Try again on a steadier connection.")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun httpGetText(url: String): String {
        val connection = open(url)
        try {
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("User-Agent", USER_AGENT)
        val code = connection.responseCode
        if (code !in 200..299) {
            connection.disconnect()
            throw IllegalStateException("Server answered HTTP $code for $url")
        }
        return connection
    }

    companion object {
        const val FEED_URL = "https://hanclinto.github.io/CollectorVisionCatalog/catalog-v2/catalog-feed-v2.json"
        const val FAMILY = "milo1"
        const val EXPECTED_MODEL_SHA256 = "bd13d8d60383c69da04dce261f32e93fdaeaa8fd618fbc991e7385f71b3d45df"
        const val USER_AGENT = "SortScan/0.1 (Android; github.com/PurpleNinjaRadish/CollectorVision)"

        fun halfToFloat(bits: Int): Float {
            val sign = (bits ushr 15) and 0x1
            val exponent = (bits ushr 10) and 0x1F
            val mantissa = bits and 0x3FF
            val magnitude = when (exponent) {
                0 -> mantissa * 5.9604645e-8f
                31 -> if (mantissa == 0) Float.POSITIVE_INFINITY else Float.NaN
                else -> java.lang.Float.intBitsToFloat(((exponent + 112) shl 23) or (mantissa shl 13))
            }
            return if (sign == 1) -magnitude else magnitude
        }
    }
}
