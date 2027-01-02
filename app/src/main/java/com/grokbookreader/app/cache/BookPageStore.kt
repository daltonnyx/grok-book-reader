package com.grokbookreader.app.cache

import com.grokbookreader.app.translation.TextChunker
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

data class SavedBookPage(
    val pageId: String,
    val pageNumber: Int,
    val contentHash: String,
    val sourceText: String,
    val translatedText: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val translationModel: String,
    val ttsVoice: String,
    val summarizeUnspeakableBlocks: Boolean,
    val carryOverSplitRatio: Float,
    val audioChunkFiles: List<String>,
    val totalAudioBytes: Long,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val glossaryRevision: Long = 0L,
    val audioCacheKey: String = "",
)

data class CachedPageMatch(
    val page: SavedBookPage,
    val audioReady: Boolean,
)

data class BookStorageSummary(
    val pageCount: Int,
    val totalBytes: Long,
) {
    fun label(): String = BookPageStore.formatSummary(pageCount, totalBytes)
}

class BookPageStore(
    private val rootDir: File,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    init {
        rootDir.mkdirs()
    }

    @Synchronized
    fun findCachedPage(
        bookId: String,
        normalizedText: String,
        targetLanguage: String,
        summarizeUnspeakableBlocks: Boolean,
        ttsVoice: String,
        glossaryRevision: Long = 0L,
        audioCacheKey: String? = null,
    ): CachedPageMatch? {
        val hash = contentHash(normalizedText)
        val page = readPages(bookId).firstOrNull { saved ->
            saved.contentHash == hash &&
                saved.targetLanguage == targetLanguage &&
                saved.summarizeUnspeakableBlocks == summarizeUnspeakableBlocks &&
                saved.glossaryRevision == glossaryRevision
        } ?: return null
        return CachedPageMatch(page = page, audioReady = audioReady(bookId, page, ttsVoice) && (audioCacheKey == null || page.audioCacheKey == audioCacheKey))
    }

    /** v79: delete every saved translation of these source texts in [targetLanguage]. */
    @Synchronized
    fun invalidatePages(bookId: String, sourceTexts: List<String>, targetLanguage: String): Int {
        val bucket = bucketId(bookId)
        val hashes = sourceTexts.filter { it.isNotBlank() }
            .map { contentHash(TextChunker.normalize(it)) }
            .toSet()
        if (hashes.isEmpty()) return 0
        val existing = readPages(bucket)
        val removed = existing.filter { it.contentHash in hashes && it.targetLanguage == targetLanguage }
        if (removed.isEmpty()) return 0
        val ids = removed.map { it.pageId }.toSet()
        val remaining = existing.filterNot { it.pageId in ids }
        val dir = bookDir(bucket)
        removed.flatMap { it.audioChunkFiles }.distinct().forEach { File(dir, it).delete() }
        if (remaining.isEmpty()) {
            dir.deleteRecursively()
        } else {
            writePages(bucket, remaining)
        }
        return removed.size
    }

    @Synchronized
    fun savePage(
        bookId: String,
        sourceText: String,
        translatedText: String,
        sourceLanguage: String,
        targetLanguage: String,
        translationModel: String,
        ttsVoice: String,
        summarizeUnspeakableBlocks: Boolean,
        carryOverSplitRatio: Float,
        audioChunks: List<ByteArray>,
        glossaryRevision: Long = 0L,
        audioCacheKey: String = "",
    ): SavedBookPage {
        val bucket = bucketId(bookId)
        val dir = bookDir(bucket).apply { mkdirs() }
        val normalized = TextChunker.normalize(sourceText)
        val hash = contentHash(normalized)
        val existing = readPages(bucket)
        val previous = existing.firstOrNull { saved ->
            saved.contentHash == hash &&
                saved.targetLanguage == targetLanguage &&
                saved.summarizeUnspeakableBlocks == summarizeUnspeakableBlocks
        }
        val pageId = previous?.pageId ?: idFactory()
        val pageNumber = previous?.pageNumber ?: ((existing.maxOfOrNull { it.pageNumber } ?: 0) + 1)
        val now = clock()
        val parts = audioCacheKey.split("|")
        val format = if (parts.size >= 4) "_" + parts[2] + "_" + parts[3] else ""
        val chunkNames = audioChunks.indices.map { index -> pageId + format + "_chunk_" + index + ".mp3" }
        val staged = chunkNames.mapIndexed { index, name ->
            val temp = File(dir, "$name.tmp")
            temp.writeBytes(audioChunks[index])
            temp to File(dir, name)
        }
        staged.forEach { (temp, dest) -> moveAtomic(temp, dest) }
        previous?.audioChunkFiles
            ?.filterNot { it in chunkNames }
            ?.forEach { File(dir, it).delete() }
        val saved = SavedBookPage(
            pageId = pageId,
            pageNumber = pageNumber,
            contentHash = hash,
            sourceText = normalized,
            translatedText = translatedText,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            translationModel = translationModel,
            ttsVoice = ttsVoice,
            summarizeUnspeakableBlocks = summarizeUnspeakableBlocks,
            carryOverSplitRatio = carryOverSplitRatio,
            audioChunkFiles = chunkNames,
            totalAudioBytes = audioChunks.sumOf { it.size.toLong() },
            createdAtMs = previous?.createdAtMs ?: now,
            updatedAtMs = now,
            glossaryRevision = glossaryRevision.coerceAtLeast(0L),
            audioCacheKey = audioCacheKey,
        )
        val next = existing.filterNot { it.pageId == pageId } + saved
        writePages(bucket, next.sortedBy { it.pageNumber })
        return saved
    }

    @Synchronized
    fun listPages(bookId: String): List<SavedBookPage> = readPages(bookId).sortedBy { it.pageNumber }

    @Synchronized
    fun getStorageSummary(bookId: String): BookStorageSummary {
        val dir = bookDir(bucketId(bookId))
        return BookStorageSummary(
            pageCount = readPages(bookId).size,
            totalBytes = directoryBytes(dir),
        )
    }

    @Synchronized
    fun getTotalStorageBytes(): Long = directoryBytes(rootDir)

    @Synchronized
    fun getTotalStorageSummary(): BookStorageSummary {
        val pages = rootDir.listFiles()
            ?.filter { it.isDirectory }
            ?.sumOf { readPages(it.name).size }
            ?: 0
        return BookStorageSummary(pageCount = pages, totalBytes = directoryBytes(rootDir))
    }

    @Synchronized
    fun deletePage(bookId: String, pageId: String) {
        val bucket = bucketId(bookId)
        val dir = bookDir(bucket)
        val remaining = readPages(bucket).filterNot { it.pageId == pageId }
        readPages(bucket).firstOrNull { it.pageId == pageId }?.audioChunkFiles?.forEach { name ->
            File(dir, name).delete()
        }
        val renumbered = remaining.sortedBy { it.pageNumber }.mapIndexed { index, page ->
            page.copy(pageNumber = index + 1)
        }
        if (renumbered.isEmpty()) {
            dir.deleteRecursively()
        } else {
            writePages(bucket, renumbered)
        }
    }

    @Synchronized
    fun clearBookAudio(bookId: String) {
        val bucket = bucketId(bookId)
        val dir = bookDir(bucket)
        val pages = readPages(bucket).map { page ->
            page.audioChunkFiles.forEach { File(dir, it).delete() }
            page.copy(audioChunkFiles = emptyList(), totalAudioBytes = 0L, updatedAtMs = clock())
        }
        if (pages.isNotEmpty()) writePages(bucket, pages)
    }

    @Synchronized
    fun clearBookPages(bookId: String) {
        bookDir(bucketId(bookId)).deleteRecursively()
    }

    @Synchronized
    fun clearAllStorage() {
        rootDir.deleteRecursively()
        rootDir.mkdirs()
    }

    @Synchronized
    fun clearAllAudio() {
        rootDir.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            clearBookAudio(dir.name)
        }
    }

    fun audioFiles(bookId: String, page: SavedBookPage): List<File> {
        val dir = bookDir(bucketId(bookId))
        return page.audioChunkFiles.map { File(dir, it) }
    }

    fun readAudioChunks(bookId: String, page: SavedBookPage): List<ByteArray>? {
        val files = audioFiles(bookId, page)
        if (files.isEmpty() || files.any { !it.isFile }) return null
        return files.map { it.readBytes() }
    }

    companion object {
        const val UNASSIGNED_BOOK_ID = "__unassigned__"
        const val ROOT_DIR_NAME = "book_cache"

        fun bucketId(bookId: String?): String =
            bookId?.takeIf { it.isNotBlank() } ?: UNASSIGNED_BOOK_ID

        fun contentHash(normalizedText: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(TextChunker.normalize(normalizedText).toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { byte -> "%02x".format(byte) }
        }

        fun formatSummary(pageCount: Int, totalBytes: Long): String {
            val pages = if (pageCount == 1) "1 page" else "$pageCount pages"
            return "$pages · ${formatBytes(totalBytes)}"
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format("%.1f KB", kb)
            return String.format("%.1f MB", kb / 1024.0)
        }
    }

    private fun audioReady(bookId: String, page: SavedBookPage, ttsVoice: String): Boolean {
        if (page.ttsVoice != ttsVoice || page.audioChunkFiles.isEmpty()) return false
        return audioFiles(bookId, page).all { it.isFile && it.length() > 0L }
    }

    private fun bookDir(bookId: String): File = File(rootDir, bucketId(bookId))

    private fun indexFile(bookId: String): File = File(bookDir(bookId), "pages.json")

    private fun readPages(bookId: String): List<SavedBookPage> {
        val file = indexFile(bookId)
        if (!file.isFile) return emptyList()
        val raw = runCatching { file.readText() }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyList()
        val array = runCatching { JSONObject(raw).optJSONArray("pages") }.getOrNull() ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(decode(item))
            }
        }
    }

    private fun writePages(bookId: String, pages: List<SavedBookPage>) {
        val dir = bookDir(bookId).apply { mkdirs() }
        val payload = JSONObject().put(
            "pages",
            JSONArray().also { array -> pages.forEach { array.put(encode(it)) } },
        )
        val target = indexFile(bookId)
        val temp = File(dir, "pages.json.tmp")
        temp.writeText(payload.toString())
        moveAtomic(temp, target)
    }

    private fun encode(page: SavedBookPage): JSONObject = JSONObject()
        .put("pageId", page.pageId)
        .put("pageNumber", page.pageNumber)
        .put("contentHash", page.contentHash)
        .put("sourceText", page.sourceText)
        .put("translatedText", page.translatedText)
        .put("sourceLanguage", page.sourceLanguage)
        .put("targetLanguage", page.targetLanguage)
        .put("translationModel", page.translationModel)
        .put("ttsVoice", page.ttsVoice)
        .put("summarizeUnspeakableBlocks", page.summarizeUnspeakableBlocks)
        .put("carryOverSplitRatio", page.carryOverSplitRatio.toDouble())
        .put("audioChunkFiles", JSONArray(page.audioChunkFiles))
        .put("totalAudioBytes", page.totalAudioBytes)
        .put("createdAtMs", page.createdAtMs)
        .put("updatedAtMs", page.updatedAtMs)
        .put("glossaryRevision", page.glossaryRevision.coerceAtLeast(0L))
        .put("audioCacheKey", page.audioCacheKey)

    private fun decode(item: JSONObject): SavedBookPage {
        val files = item.optJSONArray("audioChunkFiles") ?: JSONArray()
        return SavedBookPage(
            pageId = item.optString("pageId"),
            pageNumber = item.optInt("pageNumber"),
            contentHash = item.optString("contentHash"),
            sourceText = item.optString("sourceText"),
            translatedText = item.optString("translatedText"),
            sourceLanguage = item.optString("sourceLanguage"),
            targetLanguage = item.optString("targetLanguage"),
            translationModel = item.optString("translationModel"),
            ttsVoice = item.optString("ttsVoice"),
            summarizeUnspeakableBlocks = item.optBoolean("summarizeUnspeakableBlocks", true),
            carryOverSplitRatio = item.optDouble("carryOverSplitRatio", 0.0).toFloat(),
            audioChunkFiles = buildList {
                for (index in 0 until files.length()) add(files.optString(index))
            },
            totalAudioBytes = item.optLong("totalAudioBytes"),
            createdAtMs = item.optLong("createdAtMs"),
            updatedAtMs = item.optLong("updatedAtMs"),
            glossaryRevision = item.optLong("glossaryRevision", 0L).coerceAtLeast(0L),
            audioCacheKey = item.optString("audioCacheKey", ""),
        )
    }

    private fun moveAtomic(temp: File, target: File) {
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun directoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}

enum class BookPageCacheUse {
    FULL_HIT,
    TRANSLATION_ONLY,
    MISS,
}

object BookPageCachePolicy {
    fun classify(useCache: Boolean, match: CachedPageMatch?): BookPageCacheUse {
        if (!useCache || match == null) return BookPageCacheUse.MISS
        return if (match.audioReady) BookPageCacheUse.FULL_HIT else BookPageCacheUse.TRANSLATION_ONLY
    }

    fun shouldSave(saveEnabled: Boolean): Boolean = saveEnabled
}
