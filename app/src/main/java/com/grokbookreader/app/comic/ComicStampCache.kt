package com.grokbookreader.app.comic

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

data class ComicStampCacheKey(
    val bookId: String,
    val ocrFingerprint: String,
    val targetLanguage: String,
    val userGlossaryRevision: Long,
)

/**
 * Comic stamp cache. In-memory only by default (unit tests, legacy behaviour).
 * When [storageDir] is provided, each book's translated stamps and rolling comic
 * context are also persisted as lightweight JSON under
 * `storageDir/<safeBookId>/stamps.json` and `context.json`.
 * No screenshots or bitmaps are ever written.
 */
class ComicStampCache(
    private val maxEntries: Int = 16,
    private val storageDir: File? = null,
    private val diskMaxEntriesPerBook: Int = DEFAULT_DISK_MAX_ENTRIES_PER_BOOK,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val entries = object : LinkedHashMap<ComicStampCacheKey, List<ComicStamp>>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ComicStampCacheKey, List<ComicStamp>>?): Boolean {
            return size > maxEntries
        }
    }

    /** Per-book disk entries in LRU order (eldest first). Only used when [storageDir] != null. */
    private val diskBooks = HashMap<String, LinkedHashMap<DiskKey, List<ComicStamp>>>()
    private val diskContexts = HashMap<String, String>()
    /** v54: per book, speakers/listeners per recent page (oldest first). */
    private val diskRecentCast = HashMap<String, List<List<String>>>()

    private data class DiskKey(
        val ocrFingerprint: String,
        val targetLanguage: String,
        val userGlossaryRevision: Long,
    )

    @Synchronized
    fun get(key: ComicStampCacheKey): List<ComicStamp>? {
        entries[key]?.let { return it }
        if (storageDir == null) return null
        val book = loadBook(key.bookId)
        val diskKey = DiskKey(key.ocrFingerprint, key.targetLanguage, key.userGlossaryRevision)
        val stamps = book[diskKey] ?: return null
        entries[key] = stamps
        return stamps
    }

    @Synchronized
    fun put(key: ComicStampCacheKey, stamps: List<ComicStamp>) {
        entries[key] = stamps
        if (storageDir == null) return
        val book = loadBook(key.bookId)
        val diskKey = DiskKey(key.ocrFingerprint, key.targetLanguage, key.userGlossaryRevision)
        book.remove(diskKey)
        book[diskKey] = stamps.toList()
        while (book.size > diskMaxEntriesPerBook) {
            val eldest = book.keys.firstOrNull() ?: break
            book.remove(eldest)
        }
        writeStamps(key.bookId, book)
    }

    /** v79: remove only this page's cached stamps, from memory and disk. */
    @Synchronized
    fun invalidate(key: ComicStampCacheKey): Boolean {
        var removed = entries.remove(key) != null
        if (storageDir != null) {
            val book = loadBook(key.bookId)
            val diskKey = DiskKey(key.ocrFingerprint, key.targetLanguage, key.userGlossaryRevision)
            if (book.remove(diskKey) != null) {
                removed = true
                writeStamps(key.bookId, book)
            }
        }
        return removed
    }

    @Synchronized
    fun size(): Int = entries.size

    /** Rolling previous-page comic context saved for [bookId], or "" if none. */
    @Synchronized
    fun getLastContext(bookId: String): String {
        if (storageDir == null) return diskContexts[bookId].orEmpty()
        diskContexts[bookId]?.let { return it }
        val file = File(bookDir(bookId), CONTEXT_FILE)
        val context = try {
            if (file.isFile) ComicPageContext.stripTranslationSection(JSONObject(file.readText(Charsets.UTF_8)).optString("context", "")) else ""
        } catch (_: Exception) {
            ""
        }
        diskContexts[bookId] = context
        return context
    }

    @Synchronized
    fun setLastContext(bookId: String, context: String) {
        diskContexts[bookId] = ComicPageContext.stripTranslationSection(context)
        writeContextFile(bookId)
    }

    /** Speakers/listeners per recent comic page for [bookId], oldest first. */
    @Synchronized
    fun getRecentCast(bookId: String): List<List<String>> {
        diskRecentCast[bookId]?.let { return it }
        var pages: List<List<String>> = emptyList()
        if (storageDir != null) {
            val file = File(bookDir(bookId), CONTEXT_FILE)
            pages = try {
                if (!file.isFile) emptyList() else {
                    val array = JSONObject(file.readText(Charsets.UTF_8)).optJSONArray("recentCast") ?: JSONArray()
                    buildList {
                        for (i in 0 until array.length()) {
                            val page = array.optJSONArray(i) ?: continue
                            add(buildList { for (j in 0 until page.length()) page.optString(j).trim().takeIf { it.isNotEmpty() }?.let { add(it) } })
                        }
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }
        diskRecentCast[bookId] = pages
        return pages
    }

    /** Records the speakers/listeners of the page just translated, keeping the last [ComicSpeakers.RECENT_CAST_PAGES] pages. */
    @Synchronized
    fun addRecentCastPage(bookId: String, names: List<String>) {
        getRecentCast(bookId)
        val clean = names.map { it.trim() }.filter { ComicSpeakers.isCharacter(it) }.distinct()
        val pages = (getRecentCast(bookId) + listOf(clean)).takeLast(ComicSpeakers.RECENT_CAST_PAGES)
        diskRecentCast[bookId] = pages
        writeContextFile(bookId)
    }

    private fun writeContextFile(bookId: String) {
        if (storageDir == null) return
        val context = diskContexts[bookId] ?: getLastContext(bookId)
        val cast = getRecentCast(bookId)
        try {
            val bookDir = bookDir(bookId)
            if (context.isBlank() && cast.all { it.isEmpty() }) {
                File(bookDir, CONTEXT_FILE).delete()
                return
            }
            bookDir.mkdirs()
            val json = JSONObject()
                .put("context", context)
                .put("updatedAt", clock())
            if (cast.isNotEmpty()) {
                json.put("recentCast", JSONArray().also { out -> cast.forEach { page -> out.put(JSONArray(page)) } })
            }
            writeAtomic(File(bookDir, CONTEXT_FILE), json.toString())
        } catch (_: Exception) {
            // Persistence is best-effort; the in-memory value is still updated.
        }
    }

    /** Removes cached stamps (memory + disk) and the saved context for [bookId]. Other books untouched. */
    @Synchronized
    fun clearBook(bookId: String) {
        entries.keys.filter { it.bookId == bookId }.toList().forEach { entries.remove(it) }
        diskBooks.remove(bookId)
        diskContexts.remove(bookId)
        diskRecentCast.remove(bookId)
        if (storageDir == null) return
        bookDir(bookId).deleteRecursively()
    }

    private fun loadBook(bookId: String): LinkedHashMap<DiskKey, List<ComicStamp>> {
        diskBooks[bookId]?.let { return it }
        val book = LinkedHashMap<DiskKey, List<ComicStamp>>()
        val file = File(bookDir(bookId), STAMPS_FILE)
        try {
            if (file.isFile) {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                val array = root.optJSONArray("entries") ?: JSONArray()
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val key = DiskKey(
                        ocrFingerprint = item.optString("ocrFingerprint"),
                        targetLanguage = item.optString("targetLanguage"),
                        userGlossaryRevision = item.optLong("userGlossaryRevision", 0L),
                    )
                    val stampsJson = item.optJSONArray("stamps") ?: JSONArray()
                    val stamps = buildList {
                        for (j in 0 until stampsJson.length()) {
                            stampsJson.optJSONObject(j)?.let { add(stampFromJson(it)) }
                        }
                    }
                    book.remove(key)
                    book[key] = stamps
                }
            }
        } catch (_: Exception) {
            book.clear()
        }
        while (book.size > diskMaxEntriesPerBook) {
            val eldest = book.keys.firstOrNull() ?: break
            book.remove(eldest)
        }
        diskBooks[bookId] = book
        return book
    }

    private fun writeStamps(bookId: String, book: LinkedHashMap<DiskKey, List<ComicStamp>>) {
        try {
            val dir = bookDir(bookId)
            dir.mkdirs()
            val array = JSONArray()
            book.forEach { (key, stamps) ->
                array.put(
                    JSONObject()
                        .put("ocrFingerprint", key.ocrFingerprint)
                        .put("targetLanguage", key.targetLanguage)
                        .put("userGlossaryRevision", key.userGlossaryRevision)
                        .put("stamps", JSONArray().also { out -> stamps.forEach { out.put(stampToJson(it)) } }),
                )
            }
            writeAtomic(File(dir, STAMPS_FILE), JSONObject().put("entries", array).toString())
        } catch (_: Exception) {
            // Best-effort persistence.
        }
    }

    private fun stampToJson(stamp: ComicStamp): JSONObject = JSONObject()
        .put("id", stamp.id)
        .put("sourceText", stamp.sourceText)
        .put("translatedText", stamp.translatedText)
        .put("left", stamp.boundsPx.left)
        .put("top", stamp.boundsPx.top)
        .put("right", stamp.boundsPx.right)
        .put("bottom", stamp.boundsPx.bottom)
        .put("backgroundColor", stamp.backgroundColor)
        .put("textColor", stamp.textColor)
        .put("originalLineHeightPx", stamp.originalLineHeightPx)
        .put("angleDegrees", stamp.angleDegrees.toDouble())
        .also { json ->
            if (stamp.speaker.isNotBlank()) json.put("speaker", stamp.speaker)
            if (stamp.listener.isNotBlank()) json.put("listener", stamp.listener)
            stamp.speakerConfidence?.let { json.put("speakerConfidence", it) }
        }

    private fun stampFromJson(item: JSONObject): ComicStamp = ComicStamp(
        id = item.optInt("id"),
        sourceText = item.optString("sourceText"),
        translatedText = item.optString("translatedText"),
        boundsPx = ComicRect(
            left = item.optInt("left"),
            top = item.optInt("top"),
            right = item.optInt("right"),
            bottom = item.optInt("bottom"),
        ),
        backgroundColor = item.optInt("backgroundColor"),
        textColor = item.optInt("textColor"),
        originalLineHeightPx = item.optInt("originalLineHeightPx", 0),
        angleDegrees = item.optDouble("angleDegrees", 0.0).toFloat(),
        speaker = item.optString("speaker").trim(),
        listener = item.optString("listener").trim(),
        speakerConfidence = if (item.has("speakerConfidence")) item.optDouble("speakerConfidence") else null,
    )

    private fun bookDir(bookId: String): File = File(storageDir, safeBookId(bookId))

    private fun writeAtomic(target: File, text: String) {
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(text, Charsets.UTF_8)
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

    companion object {
        const val DEFAULT_DISK_MAX_ENTRIES_PER_BOOK = 64
        const val ROOT_DIR_NAME = "comic_store"
        private const val STAMPS_FILE = "stamps.json"
        private const val CONTEXT_FILE = "context.json"

        fun safeBookId(bookId: String): String {
            val clean = bookId.trim().ifBlank { "none" }
            val sanitized = clean.replace(Regex("[^A-Za-z0-9._-]"), "_")
            if (sanitized == clean && sanitized != "." && sanitized != "..") return sanitized
            val digest = MessageDigest.getInstance("SHA-256").digest(clean.toByteArray(Charsets.UTF_8))
            return sanitized.take(40).replace(".", "_") + "-" + digest.take(6).joinToString("") { "%02x".format(it) }
        }

        fun fingerprint(bubbles: List<ComicBubble>, autoFixPronouns: Boolean = false, autoFixNames: Boolean = true): String {
            // v75: invalidate older stamps and keep each pronoun-setting state separate.
            val raw = "v84\n" + (if (autoFixPronouns) "pronouns=on\n" else "pronouns=off\n") + (if (autoFixNames) "names=on\n" else "names=off\n") + bubbles.joinToString("\n") { bubble ->
                "${bubble.id}|${bubble.boundsPx.left},${bubble.boundsPx.top},${bubble.boundsPx.right},${bubble.boundsPx.bottom}|${bubble.sourceText}"
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}
