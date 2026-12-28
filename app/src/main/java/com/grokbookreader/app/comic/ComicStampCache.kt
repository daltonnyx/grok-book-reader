package com.grokbookreader.app.comic

import java.security.MessageDigest

data class ComicStampCacheKey(
    val bookId: String,
    val ocrFingerprint: String,
    val targetLanguage: String,
    val userGlossaryRevision: Long,
)

class ComicStampCache(
    private val maxEntries: Int = 16,
) {
    private val entries = object : LinkedHashMap<ComicStampCacheKey, List<ComicStamp>>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ComicStampCacheKey, List<ComicStamp>>?): Boolean {
            return size > maxEntries
        }
    }

    @Synchronized
    fun get(key: ComicStampCacheKey): List<ComicStamp>? = entries[key]

    @Synchronized
    fun put(key: ComicStampCacheKey, stamps: List<ComicStamp>) {
        entries[key] = stamps
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        fun fingerprint(bubbles: List<ComicBubble>): String {
            val raw = bubbles.joinToString("\n") { bubble ->
                "${bubble.id}|${bubble.boundsPx.left},${bubble.boundsPx.top},${bubble.boundsPx.right},${bubble.boundsPx.bottom}|${bubble.sourceText}"
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}
