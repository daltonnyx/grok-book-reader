package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStamp
import com.grokbookreader.app.comic.ComicStampCache
import com.grokbookreader.app.comic.ComicStampCacheKey
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.GlossaryTermMatcher
import com.grokbookreader.app.memory.PageTermMatches
import com.grokbookreader.app.playback.RetranslateRequest
import com.grokbookreader.app.playback.TranslatePressGesture
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GlossaryMatchingV79Test {
    @get:Rule
    val temp = TemporaryFolder()

    private fun match(page: String, term: String) = GlossaryTermMatcher.appearsIn(page, term)

    @Test
    fun matchesAcrossLineBreaksAndHyphens() {
        assertThat(match("He entered the Martial\n  Sect today.", "Martial Sect")).isTrue()
        assertThat(match("THE ULTIMATE TECH-\nNIQUE!", "technique")).isTrue()
        assertThat(match("THE ULTIMATE TECH-\r\nNIQUE!", "ultimate technique")).isTrue()
        assertThat(match("Take a Spirit-Stone.", "Spirit Stone")).isTrue()
        assertThat(match("Take a Spirit Stone.", "Spirit-Stone")).isTrue()
        assertThat(match("Take a Spirit-\nStone.", "Spirit Stone")).isTrue()
    }

    @Test
    fun normalizesUnicodeCaseAndApostrophes() {
        assertThat(match("ＴＨＥ ＭＡＲＴＩＡＬ ＳＥＣＴ", "martial sect")).isTrue()
        assertThat(match("Then O’Brien arrived", "O'Brien")).isTrue()
        assertThat(match("Il entra dans la Secte\nCéleste.", "Secte Céleste")).isTrue()
    }

    @Test
    fun matchesPluralsAndPossessivesWithStrictLeftBoundary() {
        assertThat(match("Two martial dragons approached.", "dragon")).isTrue()
        assertThat(match("The foxes ran.", "fox")).isTrue()
        assertThat(match("The churches stood there.", "church")).isTrue()
        assertThat(match("Arthur's sword shone.", "Arthur")).isTrue()
        assertThat(match("Arthur’s sword shone.", "Arthur")).isTrue()
        assertThat(match("The warriors' camp.", "warrior")).isTrue()
        assertThat(match("It was a superart.", "art")).isFalse()
        assertThat(match("He walked into the dragonfly garden.", "dragon")).isFalse()
    }

    @Test
    fun toleratesOcrErrorsOnlyForLongEnoughNonGenericTerms() {
        assertThat(match("HE USED THE MARTIAI GOD STYLE", "MARTIAL")).isTrue()
        assertThat(match("THE DRAG0N CAME", "DRAGON")).isTrue()
        assertThat(match("THE DRAG", "DRAGON")).isFalse()
        assertThat(match("THE DRAGOBN", "DRAGON")).isTrue()
        assertThat(match("THE DRAGON", "DRAGONN")).isTrue()
        assertThat(match("IN THE MODERN", "MODERN")).isTrue()
        assertThat(match("THE COMER", "CORNER")).isTrue()
        assertThat(match("THE LAMP", "LIMB")).isFalse()
        assertThat(match("I saw a cot.", "cat")).isFalse()
        assertThat(match("Hello Masterx", "Master")).isFalse()
        assertThat(match("Hello Mastery", "Master")).isFalse()
        assertThat(match("Go to stage 2", "stage 1")).isFalse()
    }

    @Test
    fun matchesNonSpacedScriptsAsSubstringsIgnoringWhitespace() {
        assertThat(match("他进入了青云\n宗的大门", "青云宗")).isTrue()
        assertThat(match("青云宗", "青 云")).isTrue()
        assertThat(match("彼は東京に行った", "東京")).isTrue()
        assertThat(match("เขาไปที่กรุงเทพมหานคร", "กรุงเทพ")).isTrue()
        assertThat(match("他进入了青云山", "青云宗")).isFalse()
    }

    @Test
    fun doesNotMatchDifferentWords() {
        assertThat(match("The dragonfly landed on the sword.", "Dragon King")).isFalse()
        assertThat(match("A peaceful morning in the village.", "Celestial Palace")).isFalse()
        assertThat(match("The artist painted a portrait.", "art")).isFalse()
        assertThat(match("MYSTERY", "MARTIAL")).isFalse()
        assertThat(match("anything", "")).isFalse()
        assertThat(match("Spirit Stone", "Spirit Sword")).isFalse()
    }

    @Test
    fun preparesPageOnceAndDebugListsInjectedEntries() {
        val page = "Martial\nSect"
        assertThat(GlossaryTermMatcher.prepare(page)).isSameInstanceAs(GlossaryTermMatcher.prepare(page))
        val matches = PageTermMatches(
            glossary = listOf(GlossaryEntry("Martial Sect", "Võ tông")),
            characters = listOf(CharacterNote("Arthur", "Arthur", aliases = emptyList(), addressStyle = "")),
        )
        assertThat(BookMemoryPrompt.debugMandatoryGlossary(matches))
            .containsExactly("Martial Sect → Võ tông", "Arthur → Arthur").inOrder()
    }

    @Test
    fun comicInvalidationRemovesOnlySelectedPageFromMemoryAndDisk() {
        val dir = File(temp.root, "comic")
        val stamp = ComicStamp(
            id = 1,
            sourceText = "Hello",
            translatedText = "Xin chào",
            boundsPx = ComicRect(10, 20, 110, 220),
            backgroundColor = 0xFFFFFFFF.toInt(),
            textColor = 0xFF000000.toInt(),
            originalLineHeightPx = 24,
            angleDegrees = 0f,
        )
        val first = ComicStampCacheKey("book", "page-1", "vi", 0L)
        val second = ComicStampCacheKey("book", "page-2", "vi", 0L)
        val otherLanguage = ComicStampCacheKey("book", "page-1", "fr", 0L)
        val cache = ComicStampCache(storageDir = dir)
        listOf(first, second, otherLanguage).forEach { cache.put(it, listOf(stamp)) }

        assertThat(cache.invalidate(first)).isTrue()
        assertThat(cache.get(first)).isNull()
        assertThat(cache.get(second)).isEqualTo(listOf(stamp))
        assertThat(cache.get(otherLanguage)).isEqualTo(listOf(stamp))
        assertThat(cache.invalidate(first)).isFalse()

        val restarted = ComicStampCache(storageDir = dir)
        assertThat(restarted.get(first)).isNull()
        assertThat(restarted.get(second)).isEqualTo(listOf(stamp))
        assertThat(restarted.invalidate(second)).isTrue()
        assertThat(ComicStampCache(storageDir = dir).get(second)).isNull()

        val memory = ComicStampCache()
        memory.put(first, listOf(stamp))
        assertThat(memory.invalidate(first)).isTrue()
        assertThat(memory.get(first)).isNull()
    }

    @Test
    fun bookInvalidationRemovesOnlySelectedPageAndItsAudio() {
        val root = temp.newFolder("books")
        val store = BookPageStore(root)
        fun save(book: String, text: String, language: String) = store.savePage(
            bookId = book,
            sourceText = text,
            translatedText = "translated",
            sourceLanguage = "en",
            targetLanguage = language,
            translationModel = "grok-test",
            ttsVoice = "eve",
            summarizeUnspeakableBlocks = true,
            carryOverSplitRatio = 0f,
            audioChunks = listOf(byteArrayOf(1, 2)),
        )
        val first = save("book", "First page.", "vi")
        val audio = store.audioFiles("book", first)
        save("book", "First page.", "fr")
        save("book", "Second page.", "vi")
        save("other", "First page.", "vi")

        assertThat(store.invalidatePages("book", listOf("  First   page. "), "vi")).isEqualTo(1)
        assertThat(store.findCachedPage("book", "First page.", "vi", true, "eve")).isNull()
        assertThat(audio.none { it.exists() }).isTrue()
        assertThat(store.findCachedPage("book", "First page.", "fr", true, "eve")).isNotNull()
        assertThat(store.findCachedPage("book", "Second page.", "vi", true, "eve")).isNotNull()
        assertThat(store.findCachedPage("other", "First page.", "vi", true, "eve")).isNotNull()
        assertThat(BookPageStore(root).findCachedPage("book", "First page.", "vi", true, "eve")).isNull()
        assertThat(store.invalidatePages("book", listOf("First page."), "vi")).isEqualTo(0)
        assertThat(store.invalidatePages("other", listOf("First page."), "vi")).isEqualTo(1)
        assertThat(store.listPages("other")).isEmpty()
    }

    @Test
    fun longPressDoesNotAlsoClickAndOneTimeRetranslationRequest() = runBlocking {
        val gesture = TranslatePressGesture()
        val events = mutableListOf<String>()

        gesture.onDown()
        gesture.onClick { events += "click" }
        assertThat(events).containsExactly("click")

        gesture.onDown()
        gesture.onClick { events += "click" }
        assertThat(events).containsExactly("click", "click")

        events.clear()
        gesture.onDown()
        gesture.onLongPress { events += "retranslate" }
        gesture.onLongPress { events += "retranslate" }
        gesture.onClick { events += "click" }
        assertThat(events).containsExactly("retranslate")

        // The button itself may swallow the release; the next tap must still work.
        events.clear()
        gesture.onDown()
        gesture.onLongPress { events += "retranslate" }
        gesture.onDown()
        gesture.onClick { events += "click" }
        assertThat(events).containsExactly("retranslate", "click").inOrder()

        val request = RetranslateRequest()
        withContext(request) {
            assertThat(RetranslateRequest.consume()).isTrue()
            assertThat(RetranslateRequest.consume()).isFalse()
        }
        assertThat(RetranslateRequest.consume()).isFalse()
    }
}
