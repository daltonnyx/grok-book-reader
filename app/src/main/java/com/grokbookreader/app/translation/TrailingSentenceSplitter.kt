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
    private val paragraphBreak = Regex("\\r?\\n\\s*\\r?\\n")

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
        val cleaned = TextChunker.normalize(text)
        if (cleaned.isBlank()) return FirstSentenceSplit("", "")
        val boundaryEnd = firstRealSentenceBoundaryEnd(cleaned)
        if (boundaryEnd <= 0 || boundaryEnd >= cleaned.length) {
            return FirstSentenceSplit(flattenParagraph(cleaned), "")
        }
        val first = flattenParagraph(cleaned.substring(0, boundaryEnd))
        val remainder = cleaned.substring(boundaryEnd).trim()
        if (first.isBlank()) return FirstSentenceSplit(flattenParagraph(cleaned), "")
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
        val punctuationEnd = firstPunctuationBoundaryEnd(text)
        val paragraphEnd = firstParagraphBoundaryEnd(text)
        return earliestBoundary(punctuationEnd, paragraphEnd)
    }

    private fun lastRealSentenceBoundaryEnd(text: String): Int {
        return maxOf(lastPunctuationBoundaryEnd(text), lastParagraphBoundaryEnd(text))
    }

    private fun firstPunctuationBoundaryEnd(text: String): Int {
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

    private fun lastPunctuationBoundaryEnd(text: String): Int {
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

    private fun firstParagraphBoundaryEnd(text: String): Int {
        val match = paragraphBreak.find(text) ?: return -1
        val end = match.range.last + 1
        val before = text.substring(0, match.range.first).trim()
        val after = text.substring(end).trim()
        return if (before.isNotEmpty() && after.isNotEmpty()) end else -1
    }

    private fun lastParagraphBoundaryEnd(text: String): Int {
        var lastEnd = -1
        paragraphBreak.findAll(text).forEach { match ->
            val end = match.range.last + 1
            val before = text.substring(0, match.range.first).trim()
            val after = text.substring(end).trim()
            if (before.isNotEmpty() && after.isNotEmpty()) {
                lastEnd = end
            }
        }
        return lastEnd
    }

    private fun earliestBoundary(first: Int, second: Int): Int = when {
        first < 0 -> second
        second < 0 -> first
        else -> minOf(first, second)
    }

    private fun flattenParagraph(text: String): String =
        text.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()

    private fun isAbbreviationPeriod(text: String, periodIndex: Int): Boolean {
        if (periodIndex <= 0 || text[periodIndex] != '.') return false
        var start = periodIndex - 1
        while (start >= 0 && (text[start].isLetter() || text[start] == '.')) start--
        val token = text.substring(start + 1, periodIndex).lowercase()
        return token in abbreviations
    }
}
