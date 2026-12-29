package com.grokbookreader.app.memory

import java.util.Locale

/** A detected reader title, tagged with the app it was read from. */
data class DetectedBookTitle(
    val packageName: String,
    val title: String,
)

data class BookRenameSuggestion(
    val bookId: String,
    val packageName: String,
    val title: String,
    val duplicate: Boolean,
)

/** Keeps the most recent meaningful title separately for each reader app. */
class DetectedBookTitles {
    private val latest = mutableMapOf<String, DetectedBookTitle>()

    @Synchronized
    fun observe(packageName: String?, title: String?): DetectedBookTitle? {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return null
        if (BookTitleNormalizer.isMeaningful(title)) {
            latest[pkg] = DetectedBookTitle(pkg, title!!.trim())
        }
        return latest[pkg]
    }
}

object DetectedBookRename {
    private val whitespace = Regex("[\\s\\u00A0]+")

    fun comparable(value: String): String =
        value.trim().replace(whitespace, " ").lowercase(Locale.ROOT)

    fun suggestion(
        snapshot: BookMemorySnapshot,
        detected: DetectedBookTitle?,
        currentPackage: String?,
    ): BookRenameSuggestion? {
        val active = snapshot.activeProfile() ?: return null
        if (detected == null || currentPackage.isNullOrBlank()) return null
        if (detected.packageName != currentPackage) return null
        val title = detected.title.trim()
        if (!BookTitleNormalizer.isMeaningful(title)) return null
        if (comparable(active.title) == comparable(title)) return null
        val duplicate = snapshot.profiles.any { it.id != active.id && comparable(it.title) == comparable(title) }
        return BookRenameSuggestion(active.id, detected.packageName, title, duplicate)
    }
}
