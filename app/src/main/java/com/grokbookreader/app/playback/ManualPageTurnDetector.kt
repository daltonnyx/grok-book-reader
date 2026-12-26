package com.grokbookreader.app.playback

import com.grokbookreader.app.translation.TextChunker

object ManualPageTurnDetector {
    const val EVENT_DEBOUNCE_MS = 500L
    const val POLL_INTERVAL_MS = 1000L
    const val IDLE_TIMEOUT_MS = 10 * 60 * 1000L
    const val DIFFERENT_WORD_RATIO = 0.20
    private const val TINY_CHAR_DIFF_RATIO = 0.05

    fun storedDetectManualPageTurn(value: Boolean?): Boolean = value ?: true

    fun shouldDeferTrailingSentence(autoNext: Boolean, detectManualPageTurn: Boolean): Boolean =
        autoNext || detectManualPageTurn

    fun shouldWatch(autoNext: Boolean, detectManualPageTurn: Boolean): Boolean =
        !autoNext && detectManualPageTurn

    fun foregroundMatches(recordedPackage: String?, currentPackage: String?, ownPackage: String): Boolean {
        if (recordedPackage.isNullOrBlank()) return true
        if (currentPackage.isNullOrBlank()) return false
        if (currentPackage == ownPackage) return false
        return currentPackage == recordedPackage
    }

    fun isMeaningfullyDifferentPage(previousRawText: String, candidateRawText: String): Boolean {
        val candidate = normalize(candidateRawText)
        if (candidate.isBlank()) return false
        val previous = normalize(previousRawText)
        if (previous.isBlank()) return true
        if (previous == candidate) return false

        val charRatio = characterDifferenceRatio(previous, candidate)
        if (charRatio < TINY_CHAR_DIFF_RATIO) return false

        val previousWords = words(previous)
        val candidateWords = words(candidate)
        if (previousWords.isEmpty() || candidateWords.isEmpty()) {
            return charRatio >= DIFFERENT_WORD_RATIO
        }
        return wordDifferenceRatio(previousWords, candidateWords) >= DIFFERENT_WORD_RATIO
    }

    private fun normalize(text: String): String =
        TextChunker.normalize(text).lowercase().replace(Regex("\\s+"), " ").trim()

    private fun words(text: String): List<String> =
        text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }

    private fun wordDifferenceRatio(previous: List<String>, candidate: List<String>): Double {
        val previousCounts = previous.groupingBy { it }.eachCount().toMutableMap()
        var overlap = 0
        candidate.forEach { word ->
            val remaining = previousCounts[word] ?: 0
            if (remaining > 0) {
                overlap++
                previousCounts[word] = remaining - 1
            }
        }
        val denom = maxOf(previous.size, candidate.size).coerceAtLeast(1)
        return 1.0 - overlap.toDouble() / denom.toDouble()
    }

    private fun characterDifferenceRatio(previous: String, candidate: String): Double {
        val distance = levenshtein(previous, candidate)
        val denom = maxOf(previous.length, candidate.length).coerceAtLeast(1)
        return distance.toDouble() / denom.toDouble()
    }

    private fun levenshtein(left: String, right: String): Int {
        if (left == right) return 0
        if (left.isEmpty()) return right.length
        if (right.isEmpty()) return left.length
        val previous = IntArray(right.length + 1) { it }
        val current = IntArray(right.length + 1)
        for (i in 1..left.length) {
            current[0] = i
            for (j in 1..right.length) {
                val cost = if (left[i - 1] == right[j - 1]) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + cost,
                )
            }
            for (j in previous.indices) previous[j] = current[j]
        }
        return previous[right.length]
    }
}
