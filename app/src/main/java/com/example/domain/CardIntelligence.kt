package com.example.domain

import com.example.data.local.CardEntity
import com.example.data.local.CardMetadataStatus
import com.example.data.local.DeckWithEntries
import kotlin.random.Random

/** Conservative, explainable Oracle text heuristics. Results are suggestions, not rules proofs. */
internal object CardIntelligence {
    enum class Role(val label: String) {
        RAMP("Ramp"), DRAW("Card Draw"), REMOVAL("Removal"), WIPE("Board Wipe"),
        COUNTER("Countermagic"), TOKENS("Tokens"), SACRIFICE("Sacrifice Outlet"),
        DEATH("Death Payoff"), RECURSION("Recursion"), TUTOR("Tutor"),
        PROTECTION("Protection"), COST("Cost Reduction")
    }

    private val reminder = Regex("""\([^()]*\)""")
    private val draw = Regex("""\b(?:you (?:may )?)?draw (?:a|an|\d+|x|one|two|three|four|that many) cards?\b""")
    private val token = Regex("""\bcreate (?:a|an|\d+|x|one|two|three|four|that many|twice that many)\b[^.\n]*\btokens?\b""")
    private val removal = Regex("""\b(?:destroy|exile) (?:up to [^.\n]+? )?target (?:[^.\n]*?)(?:creature|permanent|artifact|enchantment|planeswalker|battle|land)\b""")
    private val wipe = Regex("""\b(?:destroy|exile) all (?:[^.\n]*?)(?:creatures|permanents|artifacts|enchantments|planeswalkers)\b""")
    private val sacrifice = Regex("""\bsacrifice (?:another|a|an|one|two|three|\d+) (?:[^:\n.]*?)(?:creatures?|artifacts?|permanents?|tokens?|lands?)\b""")
    private val payoff = Regex("""\bwhenever [^.\n]*\b(?:dies|die|sacrifice)\b""")
    private val recursion = Regex("""\b(?:return|put) [^.\n]*\b(?:your graveyard|a graveyard|their graveyard)\b[^.\n]*\b(?:battlefield|hand)\b""")

    fun fingerprint(card: CardEntity): Map<Role, String> =
        fingerprint(card.typeLine, card.oracleText, card.keywords.split(',').map(String::trim))

    fun fingerprint(type: String, oracle: String, keywords: List<String>): Map<Role, String> {
        val lines = oracle.lineSequence().map { it.trim() }.filter(String::isNotBlank).toList()
        val found = linkedMapOf<Role, String>()
        fun match(role: Role, predicate: (String) -> Boolean) {
            lines.firstOrNull { predicate(it.lowercase().replace(reminder, "")) }?.let { found[role] = it }
        }
        match(Role.RAMP) { CardChecks.suggestsRamp(type, it) }
        match(Role.DRAW) { draw.containsMatchIn(it) && "opponent draws" !in it && "each player draws" !in it }
        match(Role.REMOVAL) { removal.containsMatchIn(it) || "damage to any target" in it }
        match(Role.WIPE) { wipe.containsMatchIn(it) }
        match(Role.COUNTER) { "counter target" in it && ("spell" in it || "ability" in it) }
        match(Role.TOKENS) { token.containsMatchIn(it) }
        match(Role.SACRIFICE) { ':' in it && sacrifice.containsMatchIn(it.substringBefore(':')) }
        match(Role.DEATH) { payoff.containsMatchIn(it) }
        match(Role.RECURSION) { recursion.containsMatchIn(it) }
        match(Role.TUTOR) { "search your library" in it && "land card" !in it }
        match(Role.PROTECTION) { "gains hexproof" in it || "gains indestructible" in it ||
            "protection from" in it || "hexproof" in it || "indestructible" in it }
        match(Role.COST) { "spells you cast cost" in it && "less" in it }
        if (keywords.any { it.equals("Hexproof", true) || it.equals("Indestructible", true) }) {
            found.putIfAbsent(Role.PROTECTION, keywords.joinToString(", "))
        }
        return found
    }

    fun tags(card: CardEntity): List<String> {
        val derived = fingerprint(card).keys.map { it.label }
        val managed = Role.entries.map { it.label }.toSet()
        val existing = card.synergyTags.split(',').map(String::trim).filter(String::isNotBlank)
        // User-entered/custom and legacy curated tags remain available.
        return if (card.isCustom || card.oracleId.isBlank()) (existing + derived).distinct()
        else (existing.filterNot { it in managed } + derived).distinct()
    }

    fun tags(type: String, oracle: String, keywords: List<String>): List<String> {
        val typeLower = type.lowercase()
        val text = oracle.lowercase()
        return buildList {
            addAll(fingerprint(type, oracle, keywords).keys.map { it.label })
            if ("artifact" in typeLower || "artifact" in text) add("Artifact")
            if ("land" in typeLower) add("Land")
            if ("graveyard" in text || keywords.any { it.equals("Delve", true) }) add("Graveyard")
            if ("instant" in typeLower || "sorcery" in typeLower) add("Spellslinger")
        }.distinct()
    }

    data class Suggestion(val card: CardEntity, val matchingRoles: List<Role>, val ownedCopies: Int, val evidence: String)
    fun alternatives(
        deck: DeckWithEntries, target: CardEntity, catalog: List<CardEntity>,
        owned: Map<String, Int>, ownedOnly: Boolean, role: Role? = null, maxMana: Double? = null
    ): List<Suggestion> {
        val format = deck.deck.format.trim()
        val commander = format.equals("Commander", true)
        val allowed = if (commander) {
            val leaders = deck.commanderEntries.map { it.card }
            if (leaders.isEmpty() || leaders.any { it.oracleId.isBlank() || it.metadataStatus != CardMetadataStatus.VERIFIED || it.isCustom }) return emptyList()
            leaders.flatMap { it.colorIdentity.split(',') }.map(String::trim).filter(String::isNotEmpty).toSet()
        } else emptySet()
        val inDeck = (deck.mainboardEntries + deck.commanderEntries + deck.sideboardEntries).map { identity(it.card) }.toSet()
        val wanted = role?.let(::setOf) ?: fingerprint(target).keys
        if (wanted.isEmpty()) return emptyList()
        val candidates = catalog.asSequence().filter { card ->
            card.metadataStatus == CardMetadataStatus.VERIFIED && !card.isCustom &&
            card.oracleId.isNotBlank() && card.oracleId != target.oracleId && identity(card) !in inDeck &&
            (maxMana == null || card.cmc <= maxMana) &&
            (format.equals("Casual", true) || card.legalFormats.split(',').any { it.trim().equals(format, true) }) &&
            (!commander || card.colorIdentity.split(',').map(String::trim).filter(String::isNotBlank).all { it in allowed }) &&
            (!ownedOnly || (owned[identity(card)] ?: 0) > 0) && !PlaytestMana.isLand(card)
        }.mapNotNull { card ->
            val evidence = fingerprint(card)
            val overlap = wanted.filter { it in evidence }
            if (overlap.isEmpty()) null else Suggestion(card, overlap, owned[identity(card)] ?: 0, evidence.getValue(overlap.first()))
        }.sortedWith(compareByDescending<Suggestion> { it.matchingRoles.size }
            .thenByDescending { it.ownedCopies > 0 }
            .thenBy { kotlin.math.abs(it.card.cmc - target.cmc) }
            .thenBy { it.card.name }
            .thenBy { it.card.id })
        return candidates.distinctBy { identity(it.card) }.take(12).toList()
    }

    fun identity(card: CardEntity): String = card.oracleId.ifBlank { card.name.lowercase() }

    data class Combo(val name: String, val cards: List<String>, val requirement: String)
    data class ComboMatch(val combo: Combo, val present: List<String>, val missing: List<String>, val ownedMissing: List<String>)
    private val combos = listOf(
        Combo("Repeatable colorless mana", listOf("Basalt Monolith", "Rings of Brighthearth"),
            "Requires two extra mana to start. Copy the untap ability and tap between resolutions."),
        Combo("Repeated untap", listOf("Isochron Scepter", "Dramatic Reversal"),
            "Imprint the spell; nonland mana sources must produce more than two mana per cycle."),
        Combo("Life-loss loop", listOf("Exquisite Blood", "Sanguine Bond"),
            "Requires an initial life gain or opponent life loss and an opponent who can lose life."),
        Combo("Repeated sacrifice", listOf("Gravecrawler", "Phyrexian Altar"),
            "Requires another Zombie under your control; the Altar must produce black mana.")
    )

    fun comboMatches(deck: DeckWithEntries, ownedNames: Set<String>): List<ComboMatch> {
        val names = (deck.mainboardEntries + deck.commanderEntries)
            .filter { it.card.metadataStatus == CardMetadataStatus.VERIFIED && !it.card.isCustom }
            .map { it.card.name }.toSet()
        return combos.mapNotNull { combo ->
            val present = combo.cards.filter { it in names }
            val missing = combo.cards - present.toSet()
            if (present.isEmpty()) null else ComboMatch(combo, present, missing, missing.filter { it in ownedNames })
        }.sortedBy { it.missing.size }
    }

    data class TrialReport(val trials: Int, val openingTwoToFour: Int, val turn3Play: Int, val turn3Draw: Int, val openingRamp: Int)
    /** Random samples of opening cards only; no spells, mulligans or gameplay simulated. */
    fun sampleDraws(deck: DeckWithEntries, trials: Int = 1000, seed: Int = 42): TrialReport? {
        require(trials in 1..10000)
        val total = deck.mainboardEntries.sumOf { it.entry.quantity.toLong() }
        if (total !in 10L..1000L || deck.mainboardEntries.any { it.entry.quantity <= 0 ||
                it.card.metadataStatus == CardMetadataStatus.UNRESOLVED }) return null
        val cards = deck.mainboardEntries.flatMap { entry ->
            val land = PlaytestMana.isLand(entry.card)
            val ramp = !land && Role.RAMP in fingerprint(entry.card)
            List(entry.entry.quantity) { (if (land) 1 else 0) + (if (ramp) 2 else 0) }
        }.toIntArray()
        val rng = Random(seed)
        var opening = 0; var play = 0; var draw = 0; var ramp = 0
        repeat(trials) {
            val copy = cards.copyOf()
            for (i in 0 until 10) {
                val j = rng.nextInt(i, copy.size)
                val swap = copy[i]; copy[i] = copy[j]; copy[j] = swap
            }
            if ((0 until 7).count { copy[it] == 1 } in 2..4) opening++
            if ((0 until 9).count { copy[it] == 1 } >= 3) play++
            if ((0 until 10).count { copy[it] == 1 } >= 3) draw++
            if ((0 until 7).any { copy[it] == 2 }) ramp++
        }
        return TrialReport(trials, opening, play, draw, ramp)
    }
}
