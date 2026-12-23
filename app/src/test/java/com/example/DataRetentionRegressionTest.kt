package com.example

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CardMetadataStatus
import com.example.data.local.DeckEntity
import com.example.data.local.DeckEntryEntity
import com.example.data.local.DeckZones
import com.example.data.local.LatticeDatabase
import com.example.data.local.StarterCards
import com.example.data.remote.ScryfallCardDto
import com.example.data.repository.Appearance
import com.example.data.repository.PreferencesRepository
import com.example.ui.theme.ThemeBrightnessMode
import com.example.ui.theme.WubrgTheme
import com.example.domain.CardFaceInfo
import com.example.domain.CardJsonCodec
import com.example.domain.DeckAnalytics
import com.example.domain.DelverCsvImporter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DataRetentionRegressionTest {
    private lateinit var database: LatticeDatabase

    @Before
    fun openDatabase() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, LatticeDatabase::class.java).build()
    }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun reopeningPreferencesReadsTheSavedThemeAndBrightness() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = PreferencesRepository(context)
        val original = preferences.appearance.first()
        try {
            preferences.setWubrgTheme(WubrgTheme.BLUE)
            preferences.setThemeBrightnessMode(ThemeBrightnessMode.LIGHT)
            assertEquals(
                Appearance(WubrgTheme.BLUE, ThemeBrightnessMode.LIGHT),
                PreferencesRepository(context).appearance.first()
            )
        } finally {
            preferences.setWubrgTheme(original.theme)
            preferences.setThemeBrightnessMode(original.brightness)
        }
    }

    @Test
    fun offlineCatalogRefreshKeepsExistingCardIdentityAndBookmarks() = runTest {
        val dao = database.cardDao()
        val printing = ScryfallCardDto(
            id = "00000000-0000-4000-8000-000000000001",
            name = "Example Spell",
            rarity = "rare"
        ).toCardEntity()
        val saved = printing.copy(id = "offline-example", isBookmarked = true, imageUri = "existing-art")
        dao.insertIgnore(saved)
        dao.storeCatalogPrinting(printing.copy(oracleText = "Updated rules", rarity = "unknown"))

        val updated = checkNotNull(dao.getCardById(saved.id))
        assertEquals(1, dao.getCardCount())
        assertEquals("Updated rules", updated.oracleText)
        assertEquals("rare", updated.rarity)
        assertEquals("existing-art", updated.imageUri)
        assertTrue(updated.isBookmarked)
    }

    @Test
    fun gameChangerMetadataSurvivesOlderPacksAndUpdatesAcrossPrintings() = runTest {
        val dao = database.cardDao()
        val dto = ScryfallCardDto(
            id = "00000000-0000-4000-8000-000000000001",
            oracleId = "00000000-0000-4000-8000-000000000000",
            name = "Test Game Changer", isGameChanger = true, gameChangerCategory = "tutor"
        )
        val printing = dto.toCardEntity().copy(isBookmarked = true)
        dao.insertIgnore(printing)
        val older = dto.copy(isGameChanger = null, gameChangerCategory = null).toCardEntity()
        dao.storeCatalogPrinting(older)
        assertEquals(true, dao.getCardById(printing.id)?.isGameChanger)
        assertTrue(dao.getCardById(printing.id)?.isBookmarked == true)
        val variant = older.copy(id = "sf-variant", scryfallId = "variant")
        dao.upsertPreservingState(variant)
        assertEquals("tutor", dao.getCardById(variant.id)?.gameChangerCategory)
        assertEquals(2, dao.searchCards("", "All", "All", false, null, "", 10, gameChangerFilter = "tutor").first().size)
        dao.upsertPreservingState(dto.copy(isGameChanger = false, gameChangerCategory = null).toCardEntity())
        assertEquals(false, dao.getCardById(variant.id)?.isGameChanger)
        assertEquals(null, dao.getCardById(variant.id)?.gameChangerCategory)
        assertTrue(dao.searchCards("", "All", "All", false, null, "", 10, gameChangerFilter = "all").first().isEmpty())
    }

    @Test
    fun identicalGameChangerMetadataDoesNotWriteAndChangesAreNullSafe() = runTest {
        val dao = database.cardDao()
        val card = ScryfallCardDto(
            id = "00000000-0000-4000-8000-000000000001",
            oracleId = "00000000-0000-4000-8000-000000000000",
            name = "Fixture", isGameChanger = true, gameChangerCategory = "tutor"
        ).toCardEntity()
        val variant = card.copy(id = "variant", scryfallId = "variant", isGameChanger = null, gameChangerCategory = null)
        val custom = card.copy(id = "custom", scryfallId = "custom", metadataStatus = CardMetadataStatus.CUSTOM)
        listOf(card, variant, custom).forEach { dao.insertIgnore(it) }
        assertEquals(1, dao.updateGameChanger(card.oracleId, true, "tutor"))
        assertEquals(0, dao.updateGameChanger(card.oracleId, true, "tutor"))
        assertEquals(2, dao.updateGameChanger(card.oracleId, true, "combo"))
        assertEquals(2, dao.updateGameChanger(card.oracleId, false, null))
        assertEquals(0, dao.updateGameChanger(card.oracleId, false, null))
        assertEquals(false, dao.getCardById(variant.id)?.isGameChanger)
        assertEquals(null, dao.getCardById(variant.id)?.gameChangerCategory)
        assertEquals("tutor", dao.getCardById(custom.id)?.gameChangerCategory)
    }

    @Test
    fun refreshingDoubleFacedCardUpdatesBothFacesAndKeepsCachedArtwork() = runTest {
        val dao = database.cardDao()
        val printing = ScryfallCardDto(
            id = "00000000-0000-4000-8000-000000000001",
            name = "Front // Back"
        ).toCardEntity()
        val oldFaces = listOf(
            CardFaceInfo("Front", "{1}", "Creature", "Old front", "1", "1", imageUri = "front-art"),
            CardFaceInfo("Back", "", "Land", "Old back", imageUri = "back-art")
        )
        val saved = printing.copy(id = "saved", isBookmarked = true, imageUri = "front-art",
            cardFacesJson = CardJsonCodec.encodeFaces(oldFaces), rulingsJson = "stored-rulings")
        dao.insertIgnore(saved)
        val newFaces = listOf(
            CardFaceInfo("Front", "{2}", "Creature", "New front", "2", "3"),
            CardFaceInfo("Back", "", "Artifact", "New back")
        )
        val fresh = printing.copy(oracleText = "New front // New back",
            cardFacesJson = CardJsonCodec.encodeFaces(newFaces), cachedAt = saved.cachedAt + 1)
        dao.storeCatalogPrinting(fresh)
        val updated = checkNotNull(dao.getCardById(saved.id))
        assertEquals(1, dao.getCardCount())
        assertEquals(fresh.oracleText, updated.oracleText)
        assertEquals(newFaces.mapIndexed { i, face -> face.copy(imageUri = oldFaces[i].imageUri) },
            CardJsonCodec.decodeFaces(updated.cardFacesJson))
        assertEquals("front-art", updated.imageUri)
        assertEquals("stored-rulings", updated.rulingsJson)
        assertTrue(updated.isBookmarked)
        dao.storeCatalogPrinting(fresh.copy(cachedAt = fresh.cachedAt + 10))
        assertEquals(updated, dao.getCardById(saved.id))
        dao.storeCatalogPrinting(fresh.copy(cardFacesJson = ""))
        assertEquals(updated.cardFacesJson, dao.getCardById(saved.id)?.cardFacesJson)
    }

    @Test
    fun catalogFaceArtworkFollowsFaceIdentityWhenOrderChanges() {
        val old = listOf(CardFaceInfo("Front", imageUri = "front-art"), CardFaceInfo("Back", imageUri = "back-art"))
        val fresh = listOf(CardFaceInfo("Back", oracleText = "New back"), CardFaceInfo("Front", oracleText = "New front"))
        val merged = CardJsonCodec.decodeFaces(CardJsonCodec.mergeCatalogFaces(
            CardJsonCodec.encodeFaces(old), CardJsonCodec.encodeFaces(fresh)))
        assertEquals(listOf("Back", "Front"), merged.map { it.name })
        assertEquals(listOf("back-art", "front-art"), merged.map { it.imageUri })
        assertEquals(listOf("New back", "New front"), merged.map { it.oracleText })
    }

    @Test
    fun commanderAnalyticsCountsCommandZoneAndShowsUnknownWithoutCountingSideboard() = runTest {
        val dao = database.cardDao()
        val card = StarterCards.cards.first().copy(id = "gc", isGameChanger = true, gameChangerCategory = "fastmana")
        val unknown = card.copy(id = "unknown-gc", isGameChanger = null, gameChangerCategory = null)
        val side = card.copy(id = "side-gc")
        listOf(card, unknown, side).forEach { dao.insertIgnore(it) }
        val deckId = database.deckDao().insertDeckWithEntries(
            DeckEntity(name = "Commander test", format = "Commander"),
            listOf(
                DeckEntryEntity(deckId = 0, cardId = card.id, quantity = 1, zone = DeckZones.COMMANDER),
                DeckEntryEntity(deckId = 0, cardId = unknown.id, quantity = 2),
                DeckEntryEntity(deckId = 0, cardId = side.id, quantity = 1, zone = DeckZones.SIDEBOARD)
            )
        )
        val note = DeckAnalytics.analyze(checkNotNull(database.deckDao().getDeckWithEntriesOnce(deckId)))
            .validationNotes.single { it.title.startsWith("Game Changers:") }
        assertEquals("Game Changers: 1", note.title)
        assertTrue(note.detail.contains("Permanent fast mana: 1"))
        assertTrue(note.detail.contains("2 cards have unknown status"))
    }

    @Test
    fun startupSeedsOnlyCardsAndPreservesExistingDecks() = runTest {
        seedStarterCatalogIfEmpty(database.cardDao())
        assertEquals(StarterCards.cards.size, database.cardDao().getCardCount())
        assertEquals(0, database.deckDao().getDeckCount())

        val card = StarterCards.cards.first()
        database.cardDao().updateBookmark(card.id, true)
        val deck = database.deckDao().insertDeckWithEntries(
            DeckEntity(name = "My deck", format = "Casual"),
            listOf(DeckEntryEntity(deckId = 0, cardId = card.id, quantity = 3))
        )
        seedStarterCatalogIfEmpty(database.cardDao())
        assertEquals(1, database.deckDao().getDeckCount())
        assertEquals(3, database.deckDao().getDeckWithEntriesOnce(deck)?.entries?.single()?.entry?.quantity)
        assertTrue(database.cardDao().getCardById(card.id)?.isBookmarked == true)
    }

    @Test
    fun upgradedPlaceholderKeepsItsPrintingAndIsCheckedForLegality() = runTest {
        val cards = database.cardDao()
        val printing = ScryfallCardDto(
            id = "00000000-0000-4000-8000-000000000001",
            name = "Example Spell",
            set = "abc",
            collectorNumber = "1",
            typeLine = "Instant",
            legalities = mapOf("modern" to "legal")
        ).toCardEntity()
        val stub = printing.copy(
            id = "offline-example-spell",
            scryfallId = "",
            isBookmarked = true,
            legalFormats = "Unknown",
            metadataStatus = CardMetadataStatus.UNRESOLVED
        )
        cards.upsertPreservingState(stub)
        val deckId = database.deckDao().insertDeckWithEntries(
            DeckEntity(name = "Example", format = "Standard"),
            listOf(DeckEntryEntity(deckId = 0, cardId = stub.id))
        )

        assertEquals(stub.id, cards.upsertPreservingState(printing).id)
        val other = printing.copy(id = "sf-second-printing", scryfallId = "00000000-0000-4000-8000-000000000002", setCode = "DEF")
        assertEquals(other.id, cards.upsertPreservingState(other).id)
        assertEquals(2, cards.getCardCount())
        val deck = checkNotNull(database.deckDao().getDeckWithEntriesOnce(deckId))
        val retained = deck.entries.single().card
        assertEquals(printing.scryfallId, retained.scryfallId)
        assertTrue(retained.isBookmarked)
        val notes = DeckAnalytics.analyze(deck).validationNotes
        assertFalse(notes.any { it.title.startsWith("Unresolved Cards") })
        assertTrue(notes.any { it.title.startsWith("Not Listed Legal in Standard") })
    }

    @Test
    fun failingDeckInsertAndZoneMoveRollBack() = runTest {
        val decks = database.deckDao()
        val card = StarterCards.cards.first()
        database.cardDao().upsertPreservingState(card)
        val valid = DeckEntryEntity(deckId = 0, cardId = card.id, quantity = 2)
        val importFailed = try {
            decks.insertDeckWithEntries(
                DeckEntity(name = "Broken import", format = "Casual"),
                listOf(valid, valid.copy(cardId = "missing-card"))
            )
            false
        } catch (_: SQLiteConstraintException) {
            true
        }
        assertTrue(importFailed)
        assertEquals(0, decks.getDeckCount())

        val deckId = decks.insertDeckWithEntries(
            DeckEntity(name = "Existing deck", format = "Casual"),
            listOf(valid, valid.copy(zone = DeckZones.SIDEBOARD, quantity = Int.MAX_VALUE))
        )
        val moveFailed = try {
            decks.moveCardZone(deckId, card.id, DeckZones.MAINBOARD, DeckZones.SIDEBOARD)
            false
        } catch (_: ArithmeticException) {
            true
        }
        assertTrue(moveFailed)
        assertEquals(2, decks.getEntry(deckId, card.id, DeckZones.MAINBOARD)?.quantity)
        assertEquals(Int.MAX_VALUE, decks.getEntry(deckId, card.id, DeckZones.SIDEBOARD)?.quantity)
    }

    @Test
    fun collectionKeepsIndependentCountsAndOnlyReplacesACompleteSnapshot() = runTest {
        seedStarterCatalogIfEmpty(database.cardDao())
        val card = StarterCards.cards.first()
        val other = StarterCards.cards[1]
        val collections = database.vaultCollectionDao()
        assertTrue(collections.saveSnapshot("Reality Fracture", mapOf(card.id to 4, other.id to 2), false, true))
        assertTrue(collections.saveSnapshot("Binder", mapOf(card.id to 3), false, true))
        assertFalse(collections.saveSnapshot("reality fracture", mapOf(card.id to 7), false, true))
        assertFalse(collections.saveSnapshot("Reality Fracture", mapOf(card.id to 7), true, false))
        assertEquals(6, collections.observeCards().first().filter { it.entry.listName == "Reality Fracture" }.sumOf { it.entry.quantity })
        assertTrue(collections.saveSnapshot("Reality Fracture", mapOf(card.id to 5), true, true))
        val entries = collections.observeCards().first().associateBy { it.entry.listName }
        assertEquals(setOf("Binder", "Reality Fracture"), entries.keys)
        assertEquals(5, entries.getValue("Reality Fracture").entry.quantity)
        assertEquals(3, entries.getValue("Binder").entry.quantity)
        assertEquals(card.id, entries.getValue("Reality Fracture").card.id)
        assertEquals(2, collections.observeCards().first().size)
    }

    @Test
    fun csvRejectsMalformedQuantityAndCustomMatch() = runTest {
        val custom = StarterCards.cards.first().copy(id = "custom-test", isCustom = true, metadataStatus = CardMetadataStatus.CUSTOM)
        database.cardDao().upsertPreservingState(custom)
        val rows = DelverCsvImporter.parseCsv("Name,Quantity\n${custom.name},2\n${custom.name},abc")
        val report = DelverCsvImporter.matchAndImportRows(rows, database.cardDao(), null, canFetchOnline = false)
        assertEquals(0, report.totalVerifiedCopies)
        assertEquals(2, report.unresolvedRows.size)
        assertTrue(report.unresolvedRows.last().statusDetail.contains("Invalid quantity"))
        assertEquals(1, database.cardDao().getCardCount())
    }
}
