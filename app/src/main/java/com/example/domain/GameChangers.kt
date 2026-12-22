package com.example.domain

import com.example.data.local.CardEntity
import com.example.data.local.DeckEntryWithCard

object GameChangers {
    val categories = linkedMapOf(
        "disruption" to "Disruption",
        "tutor" to "Tutors",
        "advantage" to "Resource advantage",
        "fastmana" to "Permanent fast mana",
        "combo" to "Combo pieces"
    )

    fun categoryLabel(category: String?): String =
        category?.let(categories::get) ?: category?.takeIf { it.isNotBlank() } ?: "Uncategorized"

    fun matches(card: CardEntity, filter: String): Boolean =
        filter.isEmpty() || (card.isGameChanger == true && (filter == "all" || card.gameChangerCategory == filter))

    fun commanderNote(playable: List<DeckEntryWithCard>): ValidationNote {
        val confirmed = playable.filter { it.card.isGameChanger == true }
        val count = confirmed.sumOf { it.entry.quantity }
        val unknown = playable.filter { it.card.isGameChanger == null }.sumOf { it.entry.quantity }
        val breakdown = confirmed.groupBy { categoryLabel(it.card.gameChangerCategory) }
            .map { (category, entries) -> "$category: ${entries.sumOf { it.entry.quantity }}" }
            .joinToString(" · ")
        return ValidationNote(
            title = "Game Changers: $count",
            detail = buildString {
                if (breakdown.isNotEmpty()) append("$breakdown. ")
                if (unknown > 0) append("$unknown cards have unknown status. ")
                append("Based on cached data; count alone does not determine your Commander bracket or legality.")
            },
            isWarning = false
        )
    }
}
