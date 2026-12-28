package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStamp
import com.grokbookreader.app.comic.ComicStampCache
import com.grokbookreader.app.comic.ComicStampCacheKey
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ComicPersistenceTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun store(): File = File(tempFolder.root, "comic_store")

    private val stampsA = listOf(
        ComicStamp(
            id = 1,
            sourceText = "こんにちは",
            translatedText = "Xin chào",
            boundsPx = ComicRect(10, 20, 110, 220),
            backgroundColor = 0xFFFFFFFF.toInt(),
            textColor = 0xFF000000.toInt(),
            originalLineHeightPx = 24,
            angleDegrees = 0f,
        ),
        ComicStamp(
            id = 2,
            sourceText = "さようなら",
            translatedText = "Tạm biệt\nnhé",
            boundsPx = ComicRect(-5, 300, 90, 360),
            backgroundColor = 0xFF101010.toInt(),
            textColor = 0xFFF5F5F5.toInt(),
            originalLineHeightPx = 18,
            angleDegrees = -12.5f,
        ),
    )

    private fun key(
        bookId: String = "book-a",
        fingerprint: String = "fp-1",
        language: String = "vi",
        revision: Long = 3L,
    ) = ComicStampCacheKey(bookId, fingerprint, language, revision)

    @Test
    fun stampsSurviveRestartWithAllFields() {
        val dir = store()
        ComicStampCache(storageDir = dir).put(key(), stampsA)

        val restarted = ComicStampCache(storageDir = dir)
        val restored = restarted.get(key())
        assertThat(restored).isEqualTo(stampsA)
        assertThat(restored!![1].boundsPx).isEqualTo(ComicRect(-5, 300, 90, 360))
        assertThat(restored[1].backgroundColor).isEqualTo(0xFF101010.toInt())
        assertThat(restored[1].textColor).isEqualTo(0xFFF5F5F5.toInt())
        assertThat(restored[1].originalLineHeightPx).isEqualTo(18)
        assertThat(restored[1].angleDegrees).isEqualTo(-12.5f)
    }

    @Test
    fun changedGlossaryRevisionOrLanguageMissesOldEntry() {
        val dir = store()
        ComicStampCache(storageDir = dir).put(key(), stampsA)
        val restarted = ComicStampCache(storageDir = dir)
        assertThat(restarted.get(key(revision = 4L))).isNull()
        assertThat(restarted.get(key(language = "en"))).isNull()
        assertThat(restarted.get(key(fingerprint = "fp-2"))).isNull()
        assertThat(restarted.get(key(bookId = "book-b"))).isNull()
        assertThat(restarted.get(key())).isEqualTo(stampsA)
    }

    @Test
    fun diskKeepsUpToLimitPerBookInLruOrder() {
        val dir = store()
        val cache = ComicStampCache(maxEntries = 2, storageDir = dir, diskMaxEntriesPerBook = 3)
        for (i in 1..4) cache.put(key(fingerprint = "fp-$i"), stampsA)
        val restarted = ComicStampCache(storageDir = dir)
        assertThat(restarted.get(key(fingerprint = "fp-1"))).isNull()
        for (i in 2..4) assertThat(restarted.get(key(fingerprint = "fp-$i"))).isEqualTo(stampsA)
    }

    @Test
    fun memoryEvictionFallsBackToDisk() {
        val dir = store()
        val cache = ComicStampCache(maxEntries = 1, storageDir = dir)
        cache.put(key(fingerprint = "fp-1"), stampsA)
        cache.put(key(fingerprint = "fp-2"), stampsA)
        assertThat(cache.size()).isEqualTo(1)
        assertThat(cache.get(key(fingerprint = "fp-1"))).isEqualTo(stampsA)
    }

    @Test
    fun lastContextPersistsAcrossRestartAndIsIsolatedPerBook() {
        val dir = store()
        val cache = ComicStampCache(storageDir = dir)
        cache.setLastContext("book-a", "Source:\nA says hi\n\nTranslation:\nA chào")
        cache.setLastContext("book-b", "Source:\nB says bye")
        cache.setLastContext("none", "no profile context")

        val restarted = ComicStampCache(storageDir = dir)
        assertThat(restarted.getLastContext("book-a")).isEqualTo("Source:\nA says hi\n\nTranslation:\nA chào")
        assertThat(restarted.getLastContext("book-b")).isEqualTo("Source:\nB says bye")
        assertThat(restarted.getLastContext("none")).isEqualTo("no profile context")
        assertThat(restarted.getLastContext("book-c")).isEmpty()
    }

    @Test
    fun clearBookRemovesStampsAndContextOnlyForThatBook() {
        val dir = store()
        val cache = ComicStampCache(storageDir = dir)
        cache.put(key(bookId = "book-a"), stampsA)
        cache.put(key(bookId = "book-b"), stampsA)
        cache.setLastContext("book-a", "context A")
        cache.setLastContext("book-b", "context B")

        cache.clearBook("book-a")

        assertThat(cache.get(key(bookId = "book-a"))).isNull()
        assertThat(cache.getLastContext("book-a")).isEmpty()
        val restarted = ComicStampCache(storageDir = dir)
        assertThat(restarted.get(key(bookId = "book-a"))).isNull()
        assertThat(restarted.getLastContext("book-a")).isEmpty()
        assertThat(restarted.get(key(bookId = "book-b"))).isEqualTo(stampsA)
        assertThat(restarted.getLastContext("book-b")).isEqualTo("context B")
        assertThat(File(dir, "book-a").exists()).isFalse()
    }

    @Test
    fun storeContainsOnlyJsonFilesAndNoImages() {
        val dir = store()
        val cache = ComicStampCache(storageDir = dir)
        cache.put(key(bookId = "book-a"), stampsA)
        cache.put(key(bookId = "../weird/id"), stampsA)
        cache.setLastContext("book-a", "context A")
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        assertThat(files).isNotEmpty()
        files.forEach { file ->
            assertThat(file.name).endsWith(".json")
            assertThat(file.canonicalPath).startsWith(dir.canonicalPath)
        }
        val names = files.map { it.name }.toSet()
        assertThat(names).containsExactly("stamps.json", "context.json")
        // Path traversal ids stay inside the store.
        assertThat(ComicStampCache(storageDir = dir).get(key(bookId = "../weird/id"))).isEqualTo(stampsA)
    }

    @Test
    fun defaultConstructorStaysInMemoryOnly() {
        val cache = ComicStampCache(maxEntries = 16)
        cache.put(key(), stampsA)
        cache.setLastContext("book-a", "ctx")
        assertThat(cache.get(key())).isEqualTo(stampsA)
        assertThat(ComicStampCache().get(key())).isNull()
        assertThat(store().exists()).isFalse()
    }

    @Test
    fun corruptJsonIsIgnoredGracefully() {
        val dir = store()
        ComicStampCache(storageDir = dir).put(key(), stampsA)
        File(dir, "book-a/stamps.json").writeText("{not json")
        File(dir, "book-a").mkdirs()
        File(dir, "book-a/context.json").writeText("garbage")
        val restarted = ComicStampCache(storageDir = dir)
        assertThat(restarted.get(key())).isNull()
        assertThat(restarted.getLastContext("book-a")).isEmpty()
        restarted.put(key(), stampsA)
        assertThat(ComicStampCache(storageDir = dir).get(key())).isEqualTo(stampsA)
    }
}
