package com.purpleninjaradish.sortscan.collection

import org.json.JSONObject

enum class Finish(val label: String) {
    NONFOIL("Normal"),
    FOIL("Foil"),
    ETCHED("Etched"),
}

enum class Condition(val short: String, val label: String) {
    MINT("M", "Mint"),
    NEAR_MINT("NM", "Near Mint"),
    LIGHTLY_PLAYED("LP", "Lightly Played"),
    MODERATELY_PLAYED("MP", "Moderately Played"),
    HEAVILY_PLAYED("HP", "Heavily Played"),
    DAMAGED("DMG", "Damaged"),
}

object Languages {
    val codes = listOf("en", "es", "fr", "de", "it", "pt", "ja", "ko", "ru", "zhs", "zht")
    val names = mapOf(
        "en" to "English",
        "es" to "Spanish",
        "fr" to "French",
        "de" to "German",
        "it" to "Italian",
        "pt" to "Portuguese",
        "ja" to "Japanese",
        "ko" to "Korean",
        "ru" to "Russian",
        "zhs" to "Chinese Simplified",
        "zht" to "Chinese Traditional",
    )

    fun name(code: String) = names[code] ?: "English"
}

data class CardEntry(
    val key: String,
    val scryfallId: String,
    val name: String,
    val setCode: String,
    val setName: String,
    val collectorNumber: String,
    val rarity: String,
    val finish: Finish,
    val condition: Condition,
    val language: String,
    val quantity: Int,
    val tcgplayerId: String,
    val priceUsd: String,
    val addedAt: Long,
    val matchScore: Float,
) {
    fun sameCopy(other: CardEntry) =
        scryfallId == other.scryfallId && finish == other.finish && condition == other.condition && language == other.language

    fun toJson(): JSONObject = JSONObject()
        .put("key", key)
        .put("scryfallId", scryfallId)
        .put("name", name)
        .put("setCode", setCode)
        .put("setName", setName)
        .put("collectorNumber", collectorNumber)
        .put("rarity", rarity)
        .put("finish", finish.name)
        .put("condition", condition.name)
        .put("language", language)
        .put("quantity", quantity)
        .put("tcgplayerId", tcgplayerId)
        .put("priceUsd", priceUsd)
        .put("addedAt", addedAt)
        .put("matchScore", matchScore.toDouble())

    companion object {
        fun fromJson(json: JSONObject) = CardEntry(
            key = json.getString("key"),
            scryfallId = json.getString("scryfallId"),
            name = json.optString("name"),
            setCode = json.optString("setCode"),
            setName = json.optString("setName"),
            collectorNumber = json.optString("collectorNumber"),
            rarity = json.optString("rarity"),
            finish = runCatching { Finish.valueOf(json.optString("finish")) }.getOrDefault(Finish.NONFOIL),
            condition = runCatching { Condition.valueOf(json.optString("condition")) }.getOrDefault(Condition.NEAR_MINT),
            language = json.optString("language", "en"),
            quantity = json.optInt("quantity", 1),
            tcgplayerId = json.optString("tcgplayerId"),
            priceUsd = json.optString("priceUsd"),
            addedAt = json.optLong("addedAt"),
            matchScore = json.optDouble("matchScore", 0.0).toFloat(),
        )
    }
}
