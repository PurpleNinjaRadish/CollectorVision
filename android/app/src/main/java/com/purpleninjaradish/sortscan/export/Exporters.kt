package com.purpleninjaradish.sortscan.export

import com.purpleninjaradish.sortscan.collection.CardEntry
import com.purpleninjaradish.sortscan.collection.Condition
import com.purpleninjaradish.sortscan.collection.Finish
import com.purpleninjaradish.sortscan.collection.Languages

enum class ExportFormat(val fileStem: String, val mimeType: String, val extension: String) {
    MOXFIELD("moxfield", "text/csv", "csv"),
    MANABOX("manabox", "text/csv", "csv"),
    ARCHIDEKT("archidekt", "text/csv", "csv"),
    DECKBOX("deckbox", "text/csv", "csv"),
    SCRYFALL_CSV("scryfall-ids", "text/csv", "csv"),
    TEXT_LIST("card-list", "text/plain", "txt"),
}

class Destination(
    val title: String,
    val format: ExportFormat,
    val siteUrl: String?,
    val howTo: String,
)

object Destinations {
    val all = listOf(
        Destination(
            "Moxfield",
            ExportFormat.MOXFIELD,
            "https://moxfield.com/collection",
            "Moxfield has no public API for apps, so this makes its own CSV format. On Moxfield, open Collection, choose Import, and pick this file.",
        ),
        Destination(
            "ManaBox",
            ExportFormat.MANABOX,
            null,
            "Share the file to ManaBox, or save it and use Import, then CSV, in ManaBox's Collection tab. Rows carry Scryfall IDs, so printings match exactly.",
        ),
        Destination(
            "Archidekt",
            ExportFormat.ARCHIDEKT,
            "https://archidekt.com/collection",
            "On Archidekt, open your collection, choose Import, and upload this CSV. It includes Scryfall IDs for exact printings.",
        ),
        Destination(
            "Deckbox",
            ExportFormat.DECKBOX,
            "https://deckbox.org",
            "On Deckbox, open your Inventory and use Import with this CSV. Deckbox matches editions by set name.",
        ),
        Destination(
            "MythicHub / Mythic Tools",
            ExportFormat.MANABOX,
            "https://mythichub.com",
            "MythicHub imports ManaBox files. Use Import Collection and pick ManaBox as the source.",
        ),
        Destination(
            "EchoMTG",
            ExportFormat.SCRYFALL_CSV,
            "https://www.echomtg.com",
            "EchoMTG's CSV import matches on Scryfall ID. Use Import in your collection and upload this file.",
        ),
        Destination(
            "Cardsphere, CardNexus and others",
            ExportFormat.SCRYFALL_CSV,
            null,
            "A plain CSV with Scryfall ID, set code and collector number, which most collection sites can read.",
        ),
        Destination(
            "Text list (paste)",
            ExportFormat.TEXT_LIST,
            null,
            "Lines like 1 Lightning Bolt (2X2) 117 *F*. Paste into Moxfield's or Archidekt's add-cards box, or MythicHub's text import.",
        ),
    )
}

object Exporters {
    fun build(format: ExportFormat, entries: List<CardEntry>): String = when (format) {
        ExportFormat.MOXFIELD -> csv(
            listOf("Count", "Tradelist Count", "Name", "Edition", "Condition", "Language", "Foil", "Tags", "Last Modified", "Collector Number", "Alter", "Proxy", "Purchase Price"),
            entries.map {
                listOf(
                    it.quantity.toString(), "0", it.name, it.setCode.lowercase(), it.condition.label,
                    Languages.name(it.language), moxfieldFinish(it.finish), "", "", it.collectorNumber, "False", "False", "",
                )
            },
        )
        ExportFormat.MANABOX -> csv(
            listOf("Name", "Set code", "Set name", "Collector number", "Foil", "Rarity", "Quantity", "ManaBox ID", "Scryfall ID", "Purchase price", "Misprint", "Altered", "Condition", "Language", "Purchase price currency"),
            entries.map {
                listOf(
                    it.name, it.setCode.uppercase(), it.setName, it.collectorNumber, manaboxFinish(it.finish), it.rarity,
                    it.quantity.toString(), "", it.scryfallId, "", "false", "false", manaboxCondition(it.condition), it.language, "USD",
                )
            },
        )
        ExportFormat.ARCHIDEKT -> csv(
            listOf("Quantity", "Name", "Finish", "Condition", "Language", "Edition Code", "Collector Number", "Scryfall ID"),
            entries.map {
                listOf(
                    it.quantity.toString(), it.name, it.finish.label, archidektCondition(it.condition),
                    it.language.uppercase(), it.setCode.lowercase(), it.collectorNumber, it.scryfallId,
                )
            },
        )
        ExportFormat.DECKBOX -> csv(
            listOf("Count", "Tradelist Count", "Name", "Edition", "Card Number", "Condition", "Language", "Foil", "Signed", "Artist Proof", "Altered Art", "Misprint", "Promo", "Textless", "My Price"),
            entries.map {
                listOf(
                    it.quantity.toString(), "0", it.name, it.setName, it.collectorNumber, deckboxCondition(it.condition),
                    Languages.name(it.language), if (it.finish == Finish.NONFOIL) "" else "foil", "", "", "", "", "", "", "",
                )
            },
        )
        ExportFormat.SCRYFALL_CSV -> csv(
            listOf("Quantity", "Name", "Set Code", "Set Name", "Collector Number", "Finish", "Condition", "Language", "Scryfall ID", "TCGplayer ID", "Price USD"),
            entries.map {
                listOf(
                    it.quantity.toString(), it.name, it.setCode.uppercase(), it.setName, it.collectorNumber, it.finish.label,
                    it.condition.short, it.language, it.scryfallId, it.tcgplayerId, it.priceUsd,
                )
            },
        )
        ExportFormat.TEXT_LIST -> entries.joinToString("\n") {
            buildString {
                append(it.quantity).append(' ').append(it.name)
                if (it.setCode.isNotEmpty()) append(" (").append(it.setCode.uppercase()).append(')')
                if (it.collectorNumber.isNotEmpty()) append(' ').append(it.collectorNumber)
                when (it.finish) {
                    Finish.FOIL -> append(" *F*")
                    Finish.ETCHED -> append(" *E*")
                    Finish.NONFOIL -> Unit
                }
            }
        } + "\n"
    }

    private fun moxfieldFinish(finish: Finish) = when (finish) {
        Finish.NONFOIL -> ""
        Finish.FOIL -> "foil"
        Finish.ETCHED -> "etched"
    }

    private fun manaboxFinish(finish: Finish) = when (finish) {
        Finish.NONFOIL -> "normal"
        Finish.FOIL -> "foil"
        Finish.ETCHED -> "etched"
    }

    private fun manaboxCondition(condition: Condition) = when (condition) {
        Condition.MINT -> "mint"
        Condition.NEAR_MINT -> "near_mint"
        Condition.LIGHTLY_PLAYED -> "light_played"
        Condition.MODERATELY_PLAYED -> "played"
        Condition.HEAVILY_PLAYED -> "poor"
        Condition.DAMAGED -> "poor"
    }

    private fun archidektCondition(condition: Condition) = when (condition) {
        Condition.MINT -> "M"
        Condition.NEAR_MINT -> "NM"
        Condition.LIGHTLY_PLAYED -> "LP"
        Condition.MODERATELY_PLAYED -> "MP"
        Condition.HEAVILY_PLAYED -> "HP"
        Condition.DAMAGED -> "D"
    }

    private fun deckboxCondition(condition: Condition) = when (condition) {
        Condition.MINT -> "Mint"
        Condition.NEAR_MINT -> "Near Mint"
        Condition.LIGHTLY_PLAYED -> "Good (Lightly Played)"
        Condition.MODERATELY_PLAYED -> "Played"
        Condition.HEAVILY_PLAYED -> "Heavily Played"
        Condition.DAMAGED -> "Poor"
    }

    private fun csv(header: List<String>, rows: List<List<String>>): String = buildString {
        append(header.joinToString(",") { escape(it) }).append("\r\n")
        rows.forEach { row -> append(row.joinToString(",") { escape(it) }).append("\r\n") }
    }

    private fun escape(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + value.replace("\"", "\"\"") + "\"" else value
}
