package com.grokbookreader.app.comic

object ComicPageContext {
    const val MAX_LINES = 16
    const val MAX_CHARS = 900

    /**
     * v71: previous-page comic context carries source-language dialogue ONLY so a wrong translation
     * on page N can never poison character names on page N+1.
     */
    fun format(source: String, translated: String = ""): String {
        val sourceLines = cleanLines(source)
        if (sourceLines.isEmpty()) return ""
        return bound("Source:\n" + sourceLines.joinToString("\n"))
    }

    /** Strips any legacy "Translation:" section persisted by pre-v71 versions in context.json. */
    fun stripTranslationSection(context: String): String {
        if (context.isBlank()) return ""
        val idx = context.indexOf("\nTranslation:\n")
        val trimmed = when {
            idx >= 0 -> context.substring(0, idx).trim()
            context.startsWith("Translation:\n") -> ""
            else -> context.trim()
        }
        return bound(trimmed)
    }

    fun cleanLines(text: String, maxLines: Int = MAX_LINES): List<String> {
        val lines = text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        if (lines.size <= maxLines) return lines
        return lines.takeLast(maxLines)
    }

    fun bound(text: String, maxChars: Int = MAX_CHARS): String {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return trimmed
        val tail = trimmed.takeLast(maxChars)
        val breakAt = tail.indexOf('\n')
        return if (breakAt in 0 until tail.lastIndex) {
            tail.substring(breakAt + 1).trim()
        } else {
            tail.trim()
        }
    }
}
