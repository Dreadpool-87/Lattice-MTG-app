package com.example

import com.example.data.local.*
import com.example.domain.CardChecks
import org.junit.Assert.*
import org.junit.Test

class CardChecksTest {
    private fun entry(name: String, colors: String, zone: String = DeckZones.MAINBOARD) =
        DeckEntryWithCard(DeckEntryEntity(deckId = 1, cardId = name, zone = zone),
            CardEntity(name, name, "", 0.0, "Creature", "", "", colors, "rare", "TST", "Test", oracleId = name))
    private fun check(vararg entries: DeckEntryWithCard) =
        CardChecks.commanderIdentity(DeckWithEntries(DeckEntity(name = "Test", format = "Commander"), entries.toList()))

    @Test fun combinedIdentityAndZones() {
        val notes = check(entry("A", "B", DeckZones.COMMANDER), entry("B", "G", DeckZones.COMMANDER),
            entry("Allowed", "B,G"), entry("Conflict", "G,U"), entry("Ignored", "R", DeckZones.MAYBEBOARD))
        assertEquals("Conflict (U)", notes.single().detail)
    }
    @Test fun colorlessAndUnknown() {
        val commander = entry("C", "", DeckZones.COMMANDER)
        assertFalse(check(commander, entry("Rock", "")).single().isWarning)
        assertTrue(check(commander, entry("Red", "R")).single().isWarning)
        assertTrue(check(commander.copy(card = commander.card.copy(oracleId = ""))).single().isWarning)
        assertTrue(check(entry("Red", "R")).isEmpty())
    }
    @Test fun rampSignals() {
        assertFalse(CardChecks.suggestsRamp("Instant", "Destroy target Treasure."))
        assertFalse(CardChecks.suggestsRamp("Land", "{T}: Add {G}."))
        assertFalse(CardChecks.suggestsRamp("Sorcery", "Search your library for a basic land card and put it into your hand."))
        assertTrue(CardChecks.suggestsRamp("Instant", "Create two Treasure tokens."))
        assertTrue(CardChecks.suggestsRamp("Artifact", "{T}: Add {C}{C}."))
        assertTrue(CardChecks.suggestsRamp("Sorcery", "Search your library for a basic land card, put it onto the battlefield tapped."))
    }
}
