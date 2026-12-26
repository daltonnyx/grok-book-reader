package com.grokbookreader.app.translation

data class PageSentenceSplit(
    val completeText: String,
    val deferredFragment: String,
)

data class FirstSentenceSplit(
    val firstSentence: String,
    val remainder: String,
)

object TrailingSentenceSplitter {
    private val sentenceEnders = setOf('.', '?', '!', '…')
    private val closers = setOf('"', '”', '\'', '’', ')', ']')
    private val abbreviations = setOf(
        "mr", "mrs", "ms", "dr", "st", "prof", "sr", "jr", "vs", "e.g", "i.e",
    )

    fun splitIncompleteTrailingSentence(text: String): PageSentenceSplit {
        val cleaned = TextChunker.normalize(text)
        if (cleaned.isBlank()) return PageSentenceSplit(cleaned, "")
        if (endsWithTerminalPunctuation(cleaned)) {
            return PageSentenceSplit(cleaned, "")
        }
        val boundaryEnd = lastRealSentenceBoundaryEnd(cleaned)
        if (boundaryEnd <= 0 || boundaryEnd >= cleaned.length) {
            return PageSentenceSplit(cleaned, "")
        }
        val complete = cleaned.substring(0, boundaryEnd).trim()
        val deferred = cleaned.substring(boundaryEnd).trim()
        if (complete.isBlank() || deferred.isBlank()) {
            return PageSentenceSplit(cleaned, "")
        }
        return PageSentenceSplit(complete, deferred)
    }

    fun joinCarryOver(fragment: String, nextPage: String): String {
        val left = TextChunker.normalize(fragment)
        val right = TextChunker.normalize(nextPage)
        if (left.isBlank()) return right
        if (right.isBlank()) return left
        val hyphenBreak = left.endsWith("-") && (left.length == 1 || !left[left.length - 2].isWhitespace())
        return if (hyphenBreak) {
            left.dropLast(1) + right.trimStart()
        } else {
            "$left $right"
        }
    }

    fun splitFirstCompleteSentence(text: String): FirstSentenceSplit {
        val cleaned = TextChunker.normalize(text).replace('\n', ' ').trim()
        if (cleaned.isBlank()) return FirstSentenceSplit("", "")
        val boundaryEnd = firstRealSentenceBoundaryEnd(cleaned)
        if (boundaryEnd <= 0 || boundaryEnd >= cleaned.length) {
            return FirstSentenceSplit(cleaned, "")
        }
        val first = cleaned.substring(0, boundaryEnd).trim()
        val remainder = cleaned.substring(boundaryEnd).trim()
        if (first.isBlank()) return FirstSentenceSplit(cleaned, "")
        return FirstSentenceSplit(first, remainder)
    }

    fun endsWithTerminalPunctuation(text: String): Boolean {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return false
        var index = trimmed.lastIndex
        while (index >= 0 && trimmed[index] in closers) index--
        return index >= 0 && trimmed[index] in sentenceEnders
    }

    private fun firstRealSentenceBoundaryEnd(text: String): Int {
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char in sentenceEnders && !isAbbreviationPeriod(text, index)) {
                var end = index + 1
                while (end < text.length && text[end] in closers) end++
                if (end >= text.length || text[end].isWhitespace()) {
                    return end
                }
            }
            index++
        }
        return -1
    }

    private fun lastRealSentenceBoundaryEnd(text: String): Int {
        var lastEnd = -1
        var index = 0
        while (index < text.length) {
            val char = text[index]
            if (char in sentenceEnders && !isAbbreviationPeriod(text, index)) {
                var end = index + 1
                while (end < text.length && text[end] in closers) end++
                if (end < text.length && text[end].isWhitespace()) {
                    lastEnd = end
                }
            }
            index++
        }
        return lastEnd
    }

    private fun isAbbreviationPeriod(text: String, periodIndex: Int): Boolean {
        if (periodIndex <= 0 || text[periodIndex] != '.') return false
        var start = periodIndex - 1
        while (start >= 0 && (text[start].isLetter() || text[start] == '.')) start--
        val token = text.substring(start + 1, periodIndex).lowercase()
        return token in abbreviations
    }
}
