package com.grokbookreader.app.comic

object ComicPageContext {
    const val MAX_LINES = 16
    const val MAX_CHARS = 900

    fun format(source: String, translated: String): String {
        val sourceLines = cleanLines(source)
        val translatedLines = cleanLines(translated)
        if (sourceLines.isEmpty() && translatedLines.isEmpty()) return ""
        val body = buildString {
            if (sourceLines.isNotEmpty()) {
                append("Source:\n")
                append(sourceLines.joinToString("\n"))
            }
            if (translatedLines.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append("Translation:\n")
                append(translatedLines.joinToString("\n"))
            }
        }
        return bound(body)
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
