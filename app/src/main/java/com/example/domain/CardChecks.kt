package com.example.domain

import com.example.data.local.CardEntity
import com.example.data.local.CardMetadataStatus
import com.example.data.local.DeckWithEntries

internal object CardChecks {
    private val colors = setOf("W", "U", "B", "R", "G")
    private fun identity(card: CardEntity): Set<String>? {
        if (card.isCustom || card.metadataStatus != CardMetadataStatus.VERIFIED ||
            card.oracleId.isBlank()) return null
        if (card.colorIdentity.isBlank()) return emptySet()
        return card.colorIdentity.split(",").map { it.trim().uppercase() }.toSet()
            .takeIf { colors.containsAll(it) }
    }

    fun commanderIdentity(deck: DeckWithEntries): List<ValidationNote> {
        val commanders = deck.commanderEntries
        if (commanders.isEmpty()) return emptyList()
        val allowed = mutableSetOf<String>()
        for (entry in commanders) {
            val identity = identity(entry.card) ?: return listOf(
                ValidationNote("Color identity unavailable", "Verify the commander data first.", true)
            )
            allowed.addAll(identity)
        }
        val unknown = linkedSetOf<String>()
        val conflicts = linkedSetOf<String>()
        for ((_, card) in deck.mainboardEntries) {
            val identity = identity(card)
            if (identity == null) unknown.add(card.name)
            else if (!allowed.containsAll(identity)) {
                conflicts.add("${card.name} (${(identity - allowed).joinToString("/")})")
            }
        }
        return buildList {
            if (conflicts.isNotEmpty()) add(ValidationNote("Outside commander color identity", conflicts.joinToString(), true))
            if (unknown.isNotEmpty()) add(ValidationNote("Color identity unverified", unknown.joinToString(), true))
            if (conflicts.isEmpty() && unknown.isEmpty()) add(ValidationNote("Commander color identity",
                "Mainboard matches the stored commander colors (${allowed.joinToString("/").ifEmpty { "colorless" }}).", false))
        }
    }

    private val treasure = Regex("""\bcreate (?:a|an|x|that many|[a-z]+|\d+) (?:tapped )?treasure tokens?\b""")
    private val reminder = Regex("""\([^()]*\)""")
    private val landSearch = Regex("""search your library for [^.\n]*\bland cards?\b[^.\n]*onto the battlefield""")

    fun suggestsRamp(type: String, text: String): Boolean {
        val rules = text.lowercase().replace(reminder, "")
        val land = type.substringBefore(" — ").split(" ").any { it.equals("land", true) }
        return (!land && "add {" in rules) || landSearch.containsMatchIn(rules) ||
            treasure.containsMatchIn(rules)
    }
}
