package com.purpleninjaradish.sortscan.sorter

enum class SortPreset(
    val label: String,
    val groups: List<String>,
    val needsCardData: Boolean,
    val needsPrices: Boolean,
    val catchAllNote: String,
    val needsManaCosts: Boolean = false,
) {
    COLOR(
        "Color",
        listOf("White", "Blue", "Black", "Red", "Green", "Multicolor"),
        needsCardData = true,
        needsPrices = false,
        catchAllNote = "colorless cards and lands",
    ),
    MANA_VALUE(
        "Mana value",
        listOf(
            "Mana value 0, and X spells",
            "Mana value 1",
            "Mana value 2",
            "Mana value 3",
            "Mana value 4",
            "Mana value 5 or more",
            "2+ pips of one color (like {G}{G})",
        ),
        needsCardData = true,
        needsPrices = false,
        catchAllNote = "lands",
        needsManaCosts = true,
    ),
    MULTICOLOR(
        "Multicolor",
        listOf(
            "Black-Green and White-Black",
            "Blue-Red and Red-White",
            "White-Blue and Green-Blue",
            "Blue-Black and Black-Red",
            "Red-Green and Green-White",
            "Three or more colors",
        ),
        needsCardData = true,
        needsPrices = false,
        catchAllNote = "mono-colored and colorless cards",
    ),
    RARITY(
        "Rarity",
        listOf("Mythic", "Rare", "Uncommon", "Common"),
        needsCardData = false,
        needsPrices = false,
        catchAllNote = "special and bonus rarities",
    ),
    PRICE(
        "Price",
        listOf("$20 and up", "$5 to $20", "$1 to $5", "25¢ to $1", "Under 25¢"),
        needsCardData = false,
        needsPrices = true,
        catchAllNote = "cards with no price",
    ),
    TYPE(
        "Card type",
        listOf("Creatures", "Instants and sorceries", "Artifacts", "Enchantments", "Planeswalkers and battles", "Lands"),
        needsCardData = true,
        needsPrices = false,
        catchAllNote = "other types",
    ),
}

class SortFacts(
    val traits: CardTraits?,
    val rarity: String,
    val priceUsd: Double?,
)

class BinTarget(
    val index: Int,
    val module: Int,
    val direction: String,
    val place: String,
)

object SortRules {
    private const val COLOR_ORDER = "WUBRG"

    /** Index into the preset's groups, or null for the catch-all bin. */
    fun group(preset: SortPreset, facts: SortFacts): Int? = when (preset) {
        SortPreset.COLOR -> {
            val colors = facts.traits?.colors.orEmpty().filter { it in COLOR_ORDER }
            when {
                facts.traits == null -> null
                colors.length == 1 -> COLOR_ORDER.indexOf(colors[0])
                colors.length > 1 -> 5
                else -> null
            }
        }
        SortPreset.MANA_VALUE -> {
            val traits = facts.traits
            if (traits == null || isLand(traits.typeLine)) null
            else {
                val cost = traits.manaCost.substringBefore(" // ")
                when {
                    cost.contains("{X}") || traits.manaValue < 1 -> 0
                    hasTwoPipsOfOneColor(cost) -> 6
                    traits.manaValue < 2 -> 1
                    traits.manaValue < 3 -> 2
                    traits.manaValue < 4 -> 3
                    traits.manaValue < 5 -> 4
                    else -> 5
                }
            }
        }
        SortPreset.MULTICOLOR -> {
            val colors = facts.traits?.colors.orEmpty().filter { it in COLOR_ORDER }.toSet()
            when {
                facts.traits == null || colors.size < 2 -> null
                colors.size >= 3 -> 5
                else -> COLOR_PAIR_GROUPS.indexOfFirst { group -> group.any { it == colors } }.takeIf { it >= 0 }
            }
        }
        SortPreset.RARITY -> when (facts.rarity.lowercase()) {
            "mythic" -> 0
            "rare" -> 1
            "uncommon" -> 2
            "common" -> 3
            else -> null
        }
        SortPreset.PRICE -> {
            val price = facts.priceUsd
            when {
                price == null -> null
                price >= 20.0 -> 0
                price >= 5.0 -> 1
                price >= 1.0 -> 2
                price >= 0.25 -> 3
                else -> 4
            }
        }
        SortPreset.TYPE -> {
            val type = facts.traits?.typeLine?.substringBefore(" // ").orEmpty()
            when {
                facts.traits == null -> null
                type.contains("Creature") -> 0
                type.contains("Land") -> 5
                type.contains("Planeswalker") || type.contains("Battle") -> 4
                type.contains("Instant") || type.contains("Sorcery") -> 1
                type.contains("Artifact") -> 2
                type.contains("Enchantment") -> 3
                else -> null
            }
        }
    }

    private val COLOR_PAIR_GROUPS = listOf(
        listOf(setOf('B', 'G'), setOf('W', 'B')),
        listOf(setOf('U', 'R'), setOf('R', 'W')),
        listOf(setOf('W', 'U'), setOf('G', 'U')),
        listOf(setOf('U', 'B'), setOf('B', 'R')),
        listOf(setOf('R', 'G'), setOf('G', 'W')),
    )

    private val PIP = Regex("\\{([WUBRG])(/P)?\\}")

    /** True when a cost has two or more plain (or Phyrexian) symbols of the same color. Hybrid symbols don't count. */
    fun hasTwoPipsOfOneColor(cost: String): Boolean {
        val counts = HashMap<String, Int>()
        PIP.findAll(cost).forEach { counts[it.groupValues[1]] = (counts[it.groupValues[1]] ?: 0) + 1 }
        return counts.values.any { it >= 2 }
    }

    private fun isLand(typeLine: String) = typeLine.substringBefore(" // ").contains("Land")

    /** Side bins in order: module 1 left, module 1 right, module 2 left, ... Pusher commands are mirrored. */
    fun sideBin(index: Int): BinTarget {
        val module = index / 2 + 1
        val physicalLeft = index % 2 == 0
        return BinTarget(
            index = index,
            module = module,
            direction = if (physicalLeft) "right" else "left",
            place = "Module $module, ${if (physicalLeft) "left" else "right"} side",
        )
    }

    fun catchAll(modules: Int) = BinTarget(-1, modules, "bottom", "End of the sorter (drops out the bottom)")

    fun binFor(group: Int?, modules: Int): BinTarget =
        if (group == null || group >= modules * 2) catchAll(modules) else sideBin(group)
}
