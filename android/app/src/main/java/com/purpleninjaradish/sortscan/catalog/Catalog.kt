package com.purpleninjaradish.sortscan.catalog

class CatalogCard(
    val scryfallId: String,
    val name: String,
    val setCode: String,
    val setName: String,
    val collectorNumber: String,
    val rarity: String,
    val finishes: List<String>,
    val oracleId: String,
)

class CatalogMatch(
    val index: Int,
    val score: Float,
    val card: CatalogCard,
    val upsideDown: Boolean,
)

/** In-memory catalog of L2-normalised 128-d embeddings with brute-force cosine search. */
class Catalog(
    val version: Int,
    val sourceUpdatedAt: String,
    val cards: Array<CatalogCard>,
    private val embeddings: FloatArray,
) {
    val rows: Int get() = cards.size

    fun search(query: FloatArray, topK: Int, upsideDown: Boolean): List<CatalogMatch> {
        val bestIndex = IntArray(topK) { -1 }
        val bestScore = FloatArray(topK) { -Float.MAX_VALUE }
        val seenIds = HashSet<String>()
        var offset = 0
        for (row in 0 until rows) {
            var dot = 0f
            for (d in 0 until DIMENSIONS) dot += query[d] * embeddings[offset + d]
            offset += DIMENSIONS
            if (dot <= bestScore[topK - 1]) continue
            var slot = topK - 1
            while (slot > 0 && bestScore[slot - 1] < dot) {
                bestScore[slot] = bestScore[slot - 1]
                bestIndex[slot] = bestIndex[slot - 1]
                slot--
            }
            bestScore[slot] = dot
            bestIndex[slot] = row
        }
        val matches = ArrayList<CatalogMatch>(topK)
        for (i in 0 until topK) {
            val index = bestIndex[i]
            if (index < 0) continue
            val card = cards[index]
            if (!seenIds.add(card.scryfallId)) continue
            matches.add(CatalogMatch(index, bestScore[i], card, upsideDown))
        }
        return matches
    }

    companion object {
        const val DIMENSIONS = 128
    }
}
