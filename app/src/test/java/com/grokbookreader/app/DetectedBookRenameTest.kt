package com.grokbookreader.app

import com.grokbookreader.app.memory.BookAppMappingStore
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookTitleNormalizer
import com.grokbookreader.app.memory.DetectedBookRename
import com.grokbookreader.app.memory.DetectedBookTitle
import com.grokbookreader.app.memory.DetectedBookTitles
import com.grokbookreader.app.memory.InMemoryBookAppMappingPersistence
import com.grokbookreader.app.memory.InMemoryBookMemoryPersistence
import com.grokbookreader.app.memory.TitleCandidate
import com.grokbookreader.app.overlay.BookChangeController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectedBookRenameTest {
    private val app = "app.reader"
    private var ids = 0
    private var now = 1L
    private val persistence = InMemoryBookAppMappingPersistence()
    private val store = BookAppMappingStore(persistence) { now++ }
    private val books = BookMemoryRepository(
        persistence = InMemoryBookMemoryPersistence(),
        idFactory = { "id" + (++ids) },
    )
    private val controller = BookChangeController(books, store)

    private fun suggest(title: String?) =
        DetectedBookRename.suggestion(books.current(), title?.let { DetectedBookTitle(app, it) }, app)

    private fun rename(title: String): Boolean {
        val suggestion = suggest(title) ?: return false
        return controller.renameActiveToDetected(suggestion, DetectedBookTitle(app, title), app)
    }

    @Test fun hiddenWhenNoTitle() {
        assertNull(suggest(null))
        assertNull(suggest(""))
        assertNull(suggest("   "))
    }

    @Test fun hiddenForGenericTitles() {
        listOf("Library", "My Books", "Chapter 12", "Page 3", "Settings", "Thư viện").forEach {
            assertNull(it, suggest(it))
        }
    }

    @Test fun hiddenWhenCurrentNameMatchesIgnoringCaseAndWhitespace() {
        books.rename(books.activeProfile()!!.id, "The  Left Hand of Darkness")
        assertNull(suggest("the left hand OF darkness"))
        assertNull(suggest("  The Left Hand of Darkness  "))
    }

    @Test fun shownForDifferentNameAndHiddenWhenNoActiveBook() {
        val first = books.activeProfile()!!
        val suggestion = suggest("  “Dune”  ")!!
        assertEquals(first.id, suggestion.bookId)
        assertEquals("“Dune”", suggestion.title)
        assertFalse(suggestion.duplicate)
        books.setActive(null)
        assertNull(suggest("Dune"))
    }

    @Test fun staleTitleFromAnotherAppIsNotShown() {
        val stale = DetectedBookTitle("app.other", "Dune")
        assertNull(DetectedBookRename.suggestion(books.current(), stale, app))
        assertNull(DetectedBookRename.suggestion(books.current(), stale, null))

        val tracker = DetectedBookTitles()
        assertEquals("Dune", tracker.observe(app, " Dune ")?.title)
        assertEquals("Dune", tracker.observe(app, null)?.title)
        assertNull(tracker.observe("app.other", null))
        assertEquals("Naruto", tracker.observe("app.other", "Naruto")?.title)
        assertEquals("Naruto", tracker.observe("app.other", "Library")?.title)
        assertEquals("Dune", tracker.observe(app, null)?.title)
        assertEquals("Emma", tracker.observe(app, "Emma")?.title)

        val shown = suggest("Dune")!!
        assertFalse(controller.renameActiveToDetected(shown, stale, "app.other"))
        assertEquals("Book 1", books.activeProfile()!!.title)
        assertTrue(store.all().isEmpty())
    }

    @Test fun originalTitlePickerKeepsUnnormalizedText() {
        val candidates = listOf(
            TitleCandidate("Library", 3),
            TitleCandidate("  “One Piece” - Chapter 12 ", 2),
            TitleCandidate("Other", 1),
        )
        assertEquals("“One Piece” - Chapter 12", BookTitleNormalizer.pickOriginalTitle(candidates))
    }

    @Test fun renameUpdatesActiveBookAndMappingAndUndoRemovesNewMapping() {
        val first = books.activeProfile()!!
        assertTrue(rename("  “Dune”  "))
        assertEquals(first.id, books.current().activeBookProfileId)
        assertEquals("“Dune”", books.snapshot.value.activeProfile()!!.title)
        assertEquals(first.id, store.find(app, "Dune")?.profileId)
        assertEquals(first.id, BookAppMappingStore(persistence).find(app, "Dune")?.profileId)
        val banner = controller.currentBanner()!!
        assertTrue(banner.isRename)
        assertNull(banner.note)
        assertNull(suggest("“Dune”"))

        assertTrue(controller.undoRename(banner))
        assertEquals(first.title, books.activeProfile()!!.title)
        assertNull(store.find(app, "Dune"))
        assertTrue(BookAppMappingStore(persistence).all().isEmpty())
        assertNull(controller.currentBanner())
        assertFalse(controller.undoRename(banner))
    }

    @Test fun renamedTitleAutoSwitchesNextTime() {
        val first = books.activeProfile()!!
        rename("Dune")
        val second = books.createAndActivate("Second")
        controller.onActiveBookChanged(app, "Emma", recordMapping = true)
        val next = BookChangeController(books, BookAppMappingStore(persistence))
        next.onReaderContext(app, "Emma", detectionEnabled = true, autoSwitchEnabled = true)
        assertEquals(first.id, next.onReaderContext(app, "Dune", detectionEnabled = true, autoSwitchEnabled = true))
        assertEquals(second.id, store.find(app, "Emma")?.profileId)
    }

    @Test fun duplicateNameIsAllowedWithNoteAndUndoRestoresPreviousMapping() {
        val other = books.createAndActivate("Dune")
        val current = books.createAndActivate("Current")
        store.put(app, "Dune", other.id)
        store.put(app, "Unrelated", other.id)
        val before = store.all()

        assertTrue(suggest("Dune")!!.duplicate)
        assertTrue(rename("Dune"))
        assertEquals("Dune", books.activeProfile()!!.title)
        assertEquals(current.id, store.find(app, "Dune")?.profileId)
        assertEquals("Dune", books.current().profiles.first { it.id == other.id }.title)
        assertEquals(3, books.current().profiles.size)
        val banner = controller.currentBanner()!!
        assertNotNull(banner.note)

        store.put(app, "Later", other.id)
        assertTrue(controller.undoRename(banner))
        assertEquals("Current", books.activeProfile()!!.title)
        assertEquals(before.first { it.normalizedTitle == "dune" }, store.find(app, "Dune"))
        assertEquals(other.id, store.find(app, "Unrelated")?.profileId)
        assertEquals(other.id, store.find(app, "Later")?.profileId)
    }

    @Test fun renameDismissesMatchingPromptAndUndoRestoresIt() {
        controller.onReaderContext(app, "Emma", detectionEnabled = true, autoSwitchEnabled = false)
        controller.onReaderContext(app, "Dune", detectionEnabled = true, autoSwitchEnabled = false)
        assertNotNull(controller.currentPrompt())
        assertTrue(rename("Dune"))
        assertNull(controller.currentPrompt())
        controller.undoRename(controller.currentBanner()!!)
        assertNotNull(controller.currentPrompt())
        assertEquals("Book 1", books.activeProfile()!!.title)
    }
}
