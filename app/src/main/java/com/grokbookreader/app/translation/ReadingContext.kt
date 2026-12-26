package com.grokbookreader.app.translation

data class ReadingContext(
    val previousOriginalTail: String = "",
    val previousTranslatedTail: String = "",
    val endedMidSentence: Boolean = false,
    val unfinishedSnippet: String = "",
) {
    val isEmpty: Boolean
        get() = previousOriginalTail.isBlank() && previousTranslatedTail.isBlank()

    fun formatForPrompt(): String {
        if (isEmpty) return ""
        return buildString {
            append("Previous page original ending, for continuity only. Do not translate or repeat this excerpt:\n")
            append(previousOriginalTail.trim())
            if (previousTranslatedTail.isNotBlank()) {
                append("\n\nPrevious page translation ending, for tone and pronoun continuity only. Do not repeat this excerpt:\n")
                append(previousTranslatedTail.trim())
            }
            if (endedMidSentence) {
                append("\n\nThe previous page ended mid-sentence")
                if (unfinishedSnippet.isNotBlank()) {
                    append(": \"")
                    append(unfinishedSnippet.trim())
                    append("\"")
                }
                append(". Continue that unfinished sentence naturally so it sounds continuous when read aloud.")
            }
        }
    }

    fun advance(original: String, translated: String): ReadingContext {
        val originalTail = tail(original)
        val translatedTail = tail(translated)
        val mid = endsMidSentence(original)
        return ReadingContext(
            previousOriginalTail = originalTail,
            previousTranslatedTail = translatedTail,
            endedMidSentence = mid,
            unfinishedSnippet = if (mid) unfinishedSnippet(original) else "",
        )
    }

    companion object {
        const val TAIL_CHARS = 500
        private val terminalPunctuation = setOf('.', '?', '!', '…', '"', '”', '\'', '’', ')')

        fun tail(text: String, maxChars: Int = TAIL_CHARS): String {
            val cleaned = TextChunker.normalize(text)
            if (cleaned.length <= maxChars) return cleaned
            return cleaned.takeLast(maxChars).trimStart()
        }

        fun endsMidSentence(text: String): Boolean {
            val trimmed = TextChunker.normalize(text).trimEnd()
            if (trimmed.isEmpty()) return false
            return trimmed.last() !in terminalPunctuation
        }

        fun unfinishedSnippet(text: String): String {
            val cleaned = TextChunker.normalize(text).replace('\n', ' ').trim()
            if (cleaned.isEmpty()) return ""
            val lastBreak = cleaned.indexOfLast { it in terminalPunctuation }
            val snippet = if (lastBreak >= 0 && lastBreak < cleaned.lastIndex) {
                cleaned.substring(lastBreak + 1).trim()
            } else {
                cleaned
            }
            return snippet.takeLast(180)
        }
    }
}
