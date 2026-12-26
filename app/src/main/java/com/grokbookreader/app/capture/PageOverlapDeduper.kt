package com.grokbookreader.app.capture

import com.grokbookreader.app.translation.TextChunker

data class PageOverlapResult(
    val identical: Boolean,
    val text: String,
    val strippedOverlap: Boolean,
)

object PageOverlapDeduper {
    fun analyze(previousPage: String, nextPage: String): PageOverlapResult {
        val previous = TextChunker.normalize(previousPage)
        val next = TextChunker.normalize(nextPage)
        if (next.isBlank()) {
            return PageOverlapResult(identical = previous.isNotBlank(), text = "", strippedOverlap = false)
        }
        if (previous.isBlank()) {
            return PageOverlapResult(identical = false, text = next, strippedOverlap = false)
        }
        if (TextChunker.fingerprint(previous) == TextChunker.fingerprint(next)) {
            return PageOverlapResult(identical = true, text = next, strippedOverlap = false)
        }

        val strippedLines = stripOverlappingPrefixLines(previous, next)
        val stripped = strippedLines ?: stripOverlappingPrefixChars(previous, next) ?: next
        val leftover = TextChunker.normalize(stripped)
        if (leftover.isBlank() || TextChunker.fingerprint(leftover) == TextChunker.fingerprint(previous)) {
            return PageOverlapResult(identical = true, text = next, strippedOverlap = leftover != next)
        }
        return PageOverlapResult(
            identical = false,
            text = leftover,
            strippedOverlap = leftover != next,
        )
    }

    private fun stripOverlappingPrefixLines(previous: String, next: String): String? {
        val previousLines = lines(previous)
        val nextLines = lines(next)
        if (previousLines.isEmpty() || nextLines.isEmpty()) return null
        val max = minOf(previousLines.size, nextLines.size)
        var overlap = 0
        for (count in max downTo 1) {
            val suffix = previousLines.takeLast(count).map(::lineKey)
            val prefix = nextLines.take(count).map(::lineKey)
            if (suffix == prefix && suffix.any { it.length >= 12 }) {
                overlap = count
                break
            }
        }
        if (overlap == 0) return null
        return nextLines.drop(overlap).joinToString("\n")
    }

    private fun stripOverlappingPrefixChars(previous: String, next: String): String? {
        val prev = previous.replace('\n', ' ').trim()
        val nxt = next.replace('\n', ' ').trim()
        val max = minOf(prev.length, nxt.length, 280)
        for (count in max downTo 40) {
            val suffix = prev.takeLast(count)
            if (nxt.startsWith(suffix)) {
                return nxt.drop(count).trim()
            }
        }
        return null
    }

    private fun lines(text: String): List<String> =
        text.split('\n').map { it.trim() }.filter { it.isNotBlank() }

    private fun lineKey(line: String): String = TextChunker.fingerprint(line)
}
