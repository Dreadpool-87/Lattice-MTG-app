package com.example

import com.example.data.local.*
import com.example.domain.CardIntelligence
import com.example.domain.CardIntelligence.Role
import org.junit.Assert.*
import org.junit.Test

class CardIntelligenceTest {
    private fun card(name: String, text: String = "", colors: String = "", type: String = "Creature", cmc: Double = 2.0) =
        CardEntity(name, name, "", cmc, type, text, "", colors, "rare", "TST", "Test", oracleId = name)
    private fun entry(card: CardEntity, zone: String = DeckZones.MAINBOARD, quantity: Int = 1) =
        DeckEntryWithCard(DeckEntryEntity(deckId = 1, cardId = card.id, quantity = quantity, zone = zone), card)
    private fun deck(vararg entries: DeckEntryWithCard) = DeckWithEntries(DeckEntity(name = "Test", format = "Commander"), entries.toList())

    @Test fun rolesReflectActions() {
        val tokenProducer = card("A", "Create two Treasure tokens.")
        assertTrue(Role.RAMP in CardIntelligence.fingerprint(tokenProducer))
        assertTrue(Role.TOKENS in CardIntelligence.fingerprint(tokenProducer))
        assertFalse(Role.RAMP in CardIntelligence.fingerprint(card("B", "Destroy target Treasure.")))
        assertTrue(Role.SACRIFICE in CardIntelligence.fingerprint(card("C", "Sacrifice a creature: Add {C}{C}.")))
        assertTrue(Role.DEATH in CardIntelligence.fingerprint(card("D", "Whenever a creature dies, draw a card.")))
        assertFalse(Role.SACRIFICE in CardIntelligence.fingerprint(card("E", "Each player sacrifices a creature.")))
        assertTrue(Role.WIPE in CardIntelligence.fingerprint(card("F", "Destroy all creatures.")))
        assertFalse("Ramp" in CardIntelligence.tags(card("F", "Destroy all artifacts.").copy(synergyTags = "Ramp")))
    }
    @Test fun adviceUsesColorsFormatRoleOwnershipAndIdentity() {
        val commander = entry(card("Leader", colors = "G"), DeckZones.COMMANDER)
        val old = card("Old", "Draw a card.", "G")
        val own = card("Owned", "Draw two cards.", "G")
        val other = card("Other", "Draw a card.", "")
        val bad = card("WrongColor", "Draw a card.", "U")
        val banned = card("Banned", "Draw a card.", "G").copy(legalFormats = "Vintage")
        val choices = listOf(other, bad, banned, own, own.copy(id = "different-printing"), old)
        val result = CardIntelligence.alternatives(deck(commander, entry(old)), old, choices, mapOf("Owned" to 3), false)
        assertEquals(listOf("Owned", "Other"), result.map { it.card.name })
        assertEquals(listOf("Owned"), CardIntelligence.alternatives(deck(commander, entry(old)), old, choices, mapOf("Owned" to 3), true).map { it.card.name })
        assertTrue(CardIntelligence.alternatives(deck(entry(old)), old, choices, emptyMap(), false).isEmpty())
    }
    @Test fun comboMissingPiecesAndDrawSampling() {
        val m = card("Basalt Monolith")
        val d = deck(entry(card("Forest", type = "Basic Land — Forest"), quantity = 40), entry(m), entry(card("Spell"), quantity = 59))
        val combo = CardIntelligence.comboMatches(d, setOf("Rings of Brighthearth")).single()
        assertEquals(listOf("Rings of Brighthearth"), combo.missing)
        assertEquals(combo.missing, combo.ownedMissing)
        val report = CardIntelligence.sampleDraws(d, 1000, 42)!!
        assertEquals(report, CardIntelligence.sampleDraws(d, 1000, 42))
        assertTrue(report.turn3Draw >= report.turn3Play)
        assertTrue(report.openingTwoToFour in 500..850)
        assertNull(CardIntelligence.sampleDraws(deck(entry(m))))
    }
}
