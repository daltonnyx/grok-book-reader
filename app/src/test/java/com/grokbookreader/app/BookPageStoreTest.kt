package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.cache.BookPageCachePolicy
import com.grokbookreader.app.cache.BookPageCacheUse
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.InMemoryBookMemoryPersistence
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BookPageStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun savesAndReadsTranslationAndAudioChunksPerBookAndPage() {
        val store = newStore()
        val saved = store.savePage(
            bookId = "harbor",
            sourceText = "The harbor lights came on.",
            translatedText = "Đèn cảng đã sáng.",
            sourceLanguage = "en",
            targetLanguage = "vi",
            translationModel = "grok-test",
            ttsVoice = "eve",
            summarizeUnspeakableBlocks = true,
            carryOverSplitRatio = 0.4f,
            audioChunks = listOf(byteArrayOf(1, 2, 3), byteArrayOf(4, 5)),
        )

        val listed = store.listPages("harbor")
        assertThat(listed).hasSize(1)
        assertThat(listed.single().pageNumber).isEqualTo(1)
        assertThat(listed.single().translatedText).isEqualTo("Đèn cảng đã sáng.")
        assertThat(listed.single().audioChunkFiles).containsExactly(
            "${saved.pageId}_chunk_0.mp3",
            "${saved.pageId}_chunk_1.mp3",
        ).inOrder()
        assertThat(store.readAudioChunks("harbor", listed.single())!!.map { it.toList() })
            .containsExactly(listOf<Byte>(1, 2, 3), listOf<Byte>(4, 5))
            .inOrder()
        assertThat(store.getStorageSummary("harbor").pageCount).isEqualTo(1)
        assertThat(store.getStorageSummary("harbor").totalBytes).isGreaterThan(0L)
    }

    @Test
    fun fullCacheHitRequiresSameBookTextLanguageSummaryAndVoice() {
        val store = newStore()
        store.savePage(
            bookId = "harbor",
            sourceText = "  The harbor lights came on. ",
            translatedText = "Đèn cảng đã sáng.",
            sourceLanguage = "en",
            targetLanguage = "vi",
            translationModel = "grok-test",
            ttsVoice = "eve",
            summarizeUnspeakableBlocks = true,
            carryOverSplitRatio = 0f,
            audioChunks = listOf(byteArrayOf(9, 9)),
        )

        val hit = store.findCachedPage(
            bookId = "harbor",
            normalizedText = "The harbor lights came on.",
            targetLanguage = "vi",
            summarizeUnspeakableBlocks = true,
            ttsVoice = "eve",
        )
        assertThat(hit).isNotNull()
        assertThat(hit!!.audioReady).isTrue()
        assertThat(BookPageCachePolicy.classify(true, hit)).isEqualTo(BookPageCacheUse.FULL_HIT)

        val otherBook = store.findCachedPage(
            bookId = "other",
            normalizedText = "The harbor lights came on.",
            targetLanguage = "vi",
            summarizeUnspeakableBlocks = true,
            ttsVoice = "eve",
        )
        assertThat(otherBook).isNull()
    }

    @Test
    fun translationOnlyHitWhenVoiceChangesOrAudioIsCleared() {
        val store = newStore()
        store.savePage(
            bookId = "harbor",
            sourceText = "The harbor lights came on.",
            translatedText = "Đèn cảng đã sáng.",
            sourceLanguage = "en",
            targetLanguage = "vi",
            translationModel = "grok-test",
            ttsVoice = "eve",
            summarizeUnspeakableBlocks = true,
            carryOverSplitRatio = 0f,
            audioChunks = listOf(byteArrayOf(7)),
        )

        val voiceChanged = store.findCachedPage(
            bookId = "harbor",
            normalizedText = "The harbor lights came on.",
            targetLanguage = "vi",
            summarizeUnspeakableBlocks = true,
            ttsVoice = "ara",
        )
        assertThat(voiceChanged!!.page.translatedText).isEqualTo("Đèn cảng đã sáng.")
        assertThat(voiceChanged.audioReady).isFalse()
        assertThat(BookPageCachePolicy.classify(true, voiceChanged)).isEqualTo(BookPageCacheUse.TRANSLATION_ONLY)

        store.clearBookAudio("harbor")
        val audioCleared = store.findCachedPage(
            bookId = "harbor",
            normalizedText = "The harbor lights came on.",
            targetLanguage = "vi",
            summarizeUnspeakableBlocks = true,
            ttsVoice = "eve",
        )
        assertThat(audioCleared!!.page.translatedText).isEqualTo("Đèn cảng đã sáng.")
        assertThat(audioCleared.audioReady).isFalse()
        assertThat(store.listPages("harbor")).hasSize(1)
        assertThat(BookPageCachePolicy.classify(true, audioCleared)).isEqualTo(BookPageCacheUse.TRANSLATION_ONLY)
    }

    @Test
    fun cacheMissWhenLanguageOrSummarizeSettingChanges() {
        val store = newStore()
        store.savePage(
            bookId = "harbor",
            sourceText = "The harbor lights came on.",
            translatedText = "Đèn cảng đã sáng.",
            sourceLanguage = "en",
            targetLanguage = "vi",
            translationModel = "grok-test",
            ttsVoice = "eve",
            summarizeUnspeakableBlocks = true,
            carryOverSplitRatio = 0f,
            audioChunks = listOf(byteArrayOf(1)),
        )

        assertThat(
            store.findCachedPage("harbor", "The harbor lights came on.", "fr", true, "eve"),
        ).isNull()
        assertThat(
            store.findCachedPage("harbor", "The harbor lights came on.", "vi", false, "eve"),
        ).isNull()
        assertThat(
            BookPageCachePolicy.classify(
                true,
                store.findCachedPage("harbor", "The harbor lights came on.", "fr", true, "eve"),
            ),
        ).isEqualTo(BookPageCacheUse.MISS)
    }

    @Test
    fun storageAccountingDeleteClearAndCascadingBookDelete() {
        val store = newStore()
        store.savePage("harbor", "Page one.", "Trang một.", "en", "vi", "grok", "eve", true, 0f, listOf(byteArrayOf(1, 2)))
        store.savePage("harbor", "Page two.", "Trang hai.", "en", "vi", "grok", "eve", true, 0f, listOf(byteArrayOf(3, 4, 5)))
        store.savePage(BookPageStore.UNASSIGNED_BOOK_ID, "Loose page.", "Trang lẻ.", "en", "vi", "grok", "eve", true, 0f, listOf(byteArrayOf(6)))

        val before = store.getStorageSummary("harbor")
        assertThat(before.pageCount).isEqualTo(2)
        assertThat(store.getTotalStorageSummary().pageCount).isEqualTo(3)
        assertThat(store.getTotalStorageBytes()).isGreaterThan(before.totalBytes)

        val firstId = store.listPages("harbor").first().pageId
        store.deletePage("harbor", firstId)
        assertThat(store.listPages("harbor").map { it.pageNumber }).containsExactly(1)
        assertThat(store.listPages("harbor").single().sourceText).isEqualTo("Page two.")

        store.clearBookAudio("harbor")
        assertThat(store.listPages("harbor").single().translatedText).isEqualTo("Trang hai.")
        assertThat(store.listPages("harbor").single().audioChunkFiles).isEmpty()

        val repository = BookMemoryRepository(
            persistence = InMemoryBookMemoryPersistence(),
            idFactory = { "harbor" },
            onProfileDeleted = { store.clearBookPages(it) },
        )
        repository.delete("harbor")
        assertThat(store.listPages("harbor")).isEmpty()
        assertThat(store.getStorageSummary("harbor").totalBytes).isEqualTo(0L)
        assertThat(store.listPages(BookPageStore.UNASSIGNED_BOOK_ID)).hasSize(1)

        store.clearBookPages(BookPageStore.UNASSIGNED_BOOK_ID)
        store.clearAllStorage()
        assertThat(store.getTotalStorageSummary().pageCount).isEqualTo(0)
        assertThat(store.getTotalStorageBytes()).isEqualTo(0L)
    }

    @Test
    fun cacheMissesAfterGlossaryRevisionChangesAndHitsWhenUnchanged() {
        val store = newStore()
        store.savePage(
            bookId = "harbor",
            sourceText = "She moved gracefully.",
            translatedText = "Cô ấy di chuyển duyên dáng.",
            sourceLanguage = "en",
            targetLanguage = "vi",
            translationModel = "grok-test",
            ttsVoice = "eve",
            summarizeUnspeakableBlocks = true,
            carryOverSplitRatio = 0f,
            audioChunks = listOf(byteArrayOf(1)),
            glossaryRevision = 2L,
        )

        val sameRevision = store.findCachedPage(
            bookId = "harbor",
            normalizedText = "She moved gracefully.",
            targetLanguage = "vi",
            summarizeUnspeakableBlocks = true,
            ttsVoice = "eve",
            glossaryRevision = 2L,
        )
        assertThat(sameRevision).isNotNull()
        assertThat(sameRevision!!.page.glossaryRevision).isEqualTo(2L)
        assertThat(sameRevision.page.translatedText).isEqualTo("Cô ấy di chuyển duyên dáng.")

        val editedRevision = store.findCachedPage(
            bookId = "harbor",
            normalizedText = "She moved gracefully.",
            targetLanguage = "vi",
            summarizeUnspeakableBlocks = true,
            ttsVoice = "eve",
            glossaryRevision = 3L,
        )
        assertThat(editedRevision).isNull()
        assertThat(store.listPages("harbor").single().glossaryRevision).isEqualTo(2L)
    }

    @Test
    fun cacheTogglesControlReuseAndSaving() {
        assertThat(AppSettings().saveBookPageCache).isTrue()
        assertThat(AppSettings().useBookPageCache).isTrue()
        val store = newStore()
        store.savePage("harbor", "Page one.", "Trang một.", "en", "vi", "grok", "eve", true, 0f, listOf(byteArrayOf(1)))
        val match = store.findCachedPage("harbor", "Page one.", "vi", true, "eve")
        assertThat(BookPageCachePolicy.classify(useCache = false, match = match)).isEqualTo(BookPageCacheUse.MISS)
        assertThat(BookPageCachePolicy.classify(useCache = true, match = match)).isEqualTo(BookPageCacheUse.FULL_HIT)
        assertThat(BookPageCachePolicy.shouldSave(true)).isTrue()
        assertThat(BookPageCachePolicy.shouldSave(false)).isFalse()
    }

    private fun newStore(): BookPageStore {
        var nextId = 0
        return BookPageStore(
            rootDir = temp.newFolder("book_cache"),
            clock = { 1_000L },
            idFactory = { "page-${++nextId}" },
        )
    }
}
