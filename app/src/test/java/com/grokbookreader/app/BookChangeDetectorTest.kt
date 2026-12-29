package com.grokbookreader.app

import com.grokbookreader.app.memory.BookAppMapping
import com.grokbookreader.app.memory.BookChangeDecision
import com.grokbookreader.app.memory.BookChangeDetector
import com.grokbookreader.app.memory.BookChangePrompt
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.BookTitleNormalizer
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.TitleCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookChangeDetectorTest {

    private fun book(id: String, title: String, names: List<String> = emptyList(), terms: List<String> = emptyList()) =
        BookProfile(
            id = id,
            title = title,
            charactersAndAddress = names.map { CharacterNote(name = it, targetName = it, addressStyle = "") },
            glossary = terms.map { GlossaryEntry(sourceTerm = it, targetTerm = it) },
        )

    private val dune = book("dune", "Dune", names = listOf("Paul", "Jessica", "Stilgar"), terms = listOf("Arrakis", "spice", "fremen"))
    private val naruto = book("naruto", "Naruto", names = listOf("Naruto", "Sasuke", "Sakura"), terms = listOf("Konoha", "chakra", "hokage"))

    private fun prompt(d: BookChangeDecision): BookChangePrompt {
        assertTrue("expected prompt but was " + d, d is BookChangeDecision.Prompt)
        return (d as BookChangeDecision.Prompt).prompt
    }

    // ------------------------------------------------------------ titles

    @Test
    fun normalizesTitlesForComparison() {
        assertEquals("dune", BookTitleNormalizer.normalize("  Dune  "))
        assertEquals("dune", BookTitleNormalizer.normalize("Ｄｕｎｅ"))
        assertEquals("one piece", BookTitleNormalizer.normalize("One Piece - Chapter 12"))
        assertEquals("one piece", BookTitleNormalizer.normalize("One Piece Ch. 3"))
        assertEquals("鬼滅の刃", BookTitleNormalizer.normalize("鬼滅の刃 第12話"))
        assertEquals("naruto", BookTitleNormalizer.normalize("Naruto."))
        assertEquals(BookTitleNormalizer.normalize("Berserk"), BookTitleNormalizer.normalize("berserk"))
    }

    @Test
    fun filtersGenericChapterAndPageLabels() {
        listOf(
            "Library", "Settings", "Home", "Bookshelf", "ライブラリ", "設定", "本棚",
            "Chapter 12", "Ch. 12", "Ch 7", "第12話", "第３章", "Episode 4", "Vol. 2",
            "12/340", "45%", "Page 12", "Page 3 of 20", "12 of 340", "10:32", "", "   ", "123",
        ).forEach { assertFalse(it, BookTitleNormalizer.isMeaningful(it)) }
        listOf("Dune", "One Piece", "鬼滅の刃", "Chapterhouse Dune", "The Library of Babel").forEach {
            assertTrue(it, BookTitleNormalizer.isMeaningful(it))
        }
        // A label that is only a chapter stays generic even after normalization.
        assertEquals("chapter 12", BookTitleNormalizer.normalize("Chapter 12"))
    }

    @Test
    fun picksToolbarTitleOverWindowAndEventText() {
        val picked = BookTitleNormalizer.pickTitle(
            listOf(
                TitleCandidate("Library", 3),
                TitleCandidate("12/340", 2),
                TitleCandidate("Berserk", 2),
                TitleCandidate("Chapter 5", 1),
            ),
        )
        assertEquals("Berserk", picked)
        assertEquals(
            "Naruto",
            BookTitleNormalizer.pickTitle(listOf(TitleCandidate("Naruto", 3), TitleCandidate("Berserk", 2))),
        )
        assertNull(BookTitleNormalizer.pickTitle(listOf(TitleCandidate("Settings", 3), TitleCandidate("3/9", 1))))
    }

    // ------------------------------------------------------------ app / title signals

    @Test
    fun firstObservationLinksWithoutPrompting() {
        val d = BookChangeDetector()
        val decision = d.onReaderContext(dune, "app.reader", "Dune", emptyList(), listOf(dune, naruto), true, true)
        assertTrue(decision is BookChangeDecision.Link)
        assertEquals(
            BookChangeDecision.None,
            d.onReaderContext(dune, "app.reader", "Dune", emptyList(), listOf(dune, naruto), true, true),
        )
    }

    @Test
    fun titleChangePromptsAndSuggestsBookWithMatchingName() {
        val d = BookChangeDetector()
        d.onReaderContext(dune, "app.reader", "Dune", emptyList(), listOf(dune, naruto), true, true)
        val p = prompt(d.onReaderContext(dune, "app.reader", "Naruto - Chapter 2", emptyList(), listOf(dune, naruto), true, true))
        assertEquals(BookChangePrompt.Reason.TITLE, p.reason)
        assertEquals("Naruto", p.detectedTitle)
        assertEquals(listOf("naruto"), p.candidateIds)
    }

    @Test
    fun appChangePrompts() {
        val d = BookChangeDetector()
        d.onReaderContext(dune, "app.reader", null, emptyList(), listOf(dune, naruto), true, true)
        val p = prompt(d.onReaderContext(dune, "app.other", null, emptyList(), listOf(dune, naruto), true, true))
        assertEquals(BookChangePrompt.Reason.APP, p.reason)
    }

    @Test
    fun genericTitleIsNotATitleChange() {
        val d = BookChangeDetector()
        d.onReaderContext(dune, "app.reader", "Dune", emptyList(), listOf(dune, naruto), true, true)
        assertEquals(
            BookChangeDecision.None,
            d.onReaderContext(dune, "app.reader", "Library", emptyList(), listOf(dune, naruto), true, true),
        )
        assertEquals(
            BookChangeDecision.None,
            d.onReaderContext(dune, "app.reader", "Chapter 4", emptyList(), listOf(dune, naruto), true, true),
        )
    }

    @Test
    fun detectionDisabledNeverPrompts() {
        val d = BookChangeDetector()
        d.onReaderContext(dune, "app.reader", "Dune", emptyList(), listOf(dune, naruto), false, true)
        assertEquals(
            BookChangeDecision.None,
            d.onReaderContext(dune, "app.reader", "Naruto", emptyList(), listOf(dune, naruto), false, true),
        )
    }

    @Test
    fun repeatPromptForSameSignalIsSuppressed() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        d.onReaderContext(dune, "app.reader", "Dune", emptyList(), books, true, true)
        prompt(d.onReaderContext(dune, "app.reader", "Berserk", emptyList(), books, true, true))
        assertEquals(BookChangeDecision.None, d.onReaderContext(dune, "app.reader", "Berserk", emptyList(), books, true, true))
    }

    @Test
    fun keepCurrentSuppressesSameAppAndTitlePairForSession() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        d.onReaderContext(dune, "app.reader", "Dune", emptyList(), books, true, true)
        val p = prompt(d.onReaderContext(dune, "app.reader", "Berserk", emptyList(), books, true, true))
        d.onKeepCurrent(p)
        assertEquals(BookChangeDecision.None, d.onReaderContext(dune, "app.reader", "Berserk", emptyList(), books, true, true))
        // A different title is still allowed to prompt.
        prompt(d.onReaderContext(dune, "app.reader", "Vagabond", emptyList(), books, true, true))
    }

    // ------------------------------------------------------------ remembered mappings

    @Test
    fun rememberedMappingAutoSwitches() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        val mappings = listOf(BookAppMapping("app.reader", "naruto", "naruto", "Naruto"))
        d.onReaderContext(dune, "app.reader", "Dune", mappings, books, true, true)
        val decision = d.onReaderContext(dune, "app.reader", "Naruto", mappings, books, true, true)
        assertTrue(decision.toString(), decision is BookChangeDecision.AutoSwitch)
        assertEquals("naruto", (decision as BookChangeDecision.AutoSwitch).bookId)
    }

    @Test
    fun rememberedMappingAsksWhenAutoSwitchIsOff() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        val mappings = listOf(BookAppMapping("app.reader", "naruto", "naruto", "Naruto"))
        d.onReaderContext(dune, "app.reader", "Dune", mappings, books, true, false)
        val p = prompt(d.onReaderContext(dune, "app.reader", "Naruto", mappings, books, true, false))
        assertEquals(listOf("naruto"), p.candidateIds)
    }

    @Test
    fun rememberedMappingForDeletedBookIsIgnored() {
        val d = BookChangeDetector()
        val books = listOf(dune)
        val mappings = listOf(BookAppMapping("app.reader", "naruto", "gone", "Naruto"))
        d.onReaderContext(dune, "app.reader", "Dune", mappings, books, true, true)
        val p = prompt(d.onReaderContext(dune, "app.reader", "Naruto", mappings, books, true, true))
        assertTrue(p.candidateIds.isEmpty())
    }

    @Test
    fun undoSuppressesAutoSwitchForThatPair() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        val mappings = listOf(BookAppMapping("app.reader", "naruto", "naruto", "Naruto"))
        d.onReaderContext(dune, "app.reader", "Dune", mappings, books, true, true)
        d.onUndoAutoSwitch("app.reader", "naruto")
        d.rememberLink("dune", "app.reader", "Dune")
        assertEquals(BookChangeDecision.None, d.onReaderContext(dune, "app.reader", "Naruto", mappings, books, true, true))
    }

    // ------------------------------------------------------------ content mismatch

    private fun page(d: BookChangeDetector, active: BookProfile, books: List<BookProfile>, text: String, enabled: Boolean = true) =
        d.onTranslatedPage(active, books, text, "", "app.reader", null, enabled)

    @Test
    fun contentMismatchNeedsThreeConsecutivePagesAndSuggestsBetterBook() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        val text = "Naruto and Sasuke trained in Konoha using chakra."
        assertEquals(BookChangeDecision.None, page(d, dune, books, text))
        assertEquals(BookChangeDecision.None, page(d, dune, books, text))
        val p = prompt(page(d, dune, books, text))
        assertEquals(BookChangePrompt.Reason.CONTENT, p.reason)
        assertEquals(listOf("naruto"), p.candidateIds)
    }

    @Test
    fun contentMismatchPromptsWhenNoBookMatches() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        val text = "The lighthouse keeper counted the gulls."
        page(d, dune, books, text)
        page(d, dune, books, text)
        val p = prompt(page(d, dune, books, text))
        assertTrue(p.candidateIds.isEmpty())
        assertTrue(p.showChoose)
    }

    @Test
    fun matchingPageResetsTheStreak() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        val other = "Naruto ran."
        page(d, dune, books, other)
        page(d, dune, books, other)
        assertEquals(BookChangeDecision.None, page(d, dune, books, "Paul walked across Arrakis."))
        assertEquals(BookChangeDecision.None, page(d, dune, books, other))
        assertEquals(BookChangeDecision.None, page(d, dune, books, other))
        prompt(page(d, dune, books, other))
    }

    @Test
    fun translationTextCountsAsOverlap() {
        val d = BookChangeDetector()
        val books = listOf(dune)
        repeat(5) {
            assertEquals(BookChangeDecision.None, d.onTranslatedPage(dune, books, "unknown words", "Stilgar arrived", null, null, true))
        }
    }

    @Test
    fun smallMemoryIsNotJudged() {
        val d = BookChangeDetector()
        val small = book("small", "Small", names = listOf("Ann", "Bob"), terms = listOf("cat"))
        repeat(6) { assertEquals(BookChangeDecision.None, page(d, small, listOf(small, naruto), "Naruto ran.")) }
    }

    @Test
    fun keepCurrentBacksOffContentPromptsToTwiceThePages() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        val text = "Naruto ran."
        page(d, dune, books, text)
        page(d, dune, books, text)
        val p = prompt(page(d, dune, books, text))
        d.onKeepCurrent(p)
        assertEquals(6, d.contentPagesRequired())
        // Same pair is suppressed for the session anyway; use no title/app key difference by checking requirement growth only.
        repeat(5) { assertEquals(BookChangeDecision.None, page(d, dune, books, text)) }
    }

    @Test
    fun contentMismatchDisabledDoesNothing() {
        val d = BookChangeDetector()
        val books = listOf(dune, naruto)
        repeat(5) { assertEquals(BookChangeDecision.None, page(d, dune, books, "Naruto ran.", enabled = false)) }
    }
}
