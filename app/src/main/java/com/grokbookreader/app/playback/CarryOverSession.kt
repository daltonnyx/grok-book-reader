package com.grokbookreader.app.playback

import com.grokbookreader.app.capture.PageOverlapDeduper
import com.grokbookreader.app.translation.TextChunker
import com.grokbookreader.app.translation.TrailingSentenceSplitter

data class CarryOverSession(
    val lastRawCapturedPage: String = "",
    val pendingCarryOverFragment: String = "",
) {
    fun clear(): CarryOverSession = CarryOverSession()

    fun clearCarryOver(): CarryOverSession = copy(pendingCarryOverFragment = "")

    fun prepareManualRead(raw: String, deferTrailingSentence: Boolean): PreparedPage {
        val cleaned = TextChunker.normalize(raw)
        if (!deferTrailingSentence) {
            return PreparedPage(
                speakText = cleaned,
                session = CarryOverSession(lastRawCapturedPage = cleaned, pendingCarryOverFragment = ""),
                endOfBook = false,
                flushCarryOver = false,
            )
        }
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(cleaned)
        return PreparedPage(
            speakText = split.completeText,
            session = CarryOverSession(
                lastRawCapturedPage = cleaned,
                pendingCarryOverFragment = split.deferredFragment,
            ),
            endOfBook = false,
            flushCarryOver = false,
        )
    }

    fun continuationSource(raw: String): String {
        val cleaned = TextChunker.normalize(raw)
        if (lastRawCapturedPage.isBlank()) return cleaned
        return PageOverlapDeduper.analyze(lastRawCapturedPage, cleaned).text
    }

    fun prepareContinuation(raw: String): PreparedPage {
        val cleaned = TextChunker.normalize(raw)
        val identical = lastRawCapturedPage.isNotBlank() &&
            PageOverlapDeduper.analyze(lastRawCapturedPage, cleaned).identical
        if (identical) {
            return if (pendingCarryOverFragment.isNotBlank()) {
                PreparedPage(
                    speakText = pendingCarryOverFragment,
                    session = this,
                    endOfBook = true,
                    flushCarryOver = true,
                )
            } else {
                PreparedPage(
                    speakText = "",
                    session = this,
                    endOfBook = true,
                    flushCarryOver = false,
                )
            }
        }

        val stripped = if (lastRawCapturedPage.isBlank()) {
            cleaned
        } else {
            PageOverlapDeduper.analyze(lastRawCapturedPage, cleaned).text
        }
        val combined = TrailingSentenceSplitter.joinCarryOver(pendingCarryOverFragment, stripped)
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(combined)
        return PreparedPage(
            speakText = split.completeText,
            session = CarryOverSession(
                lastRawCapturedPage = cleaned,
                pendingCarryOverFragment = split.deferredFragment,
            ),
            endOfBook = false,
            flushCarryOver = false,
        )
    }
}

data class PreparedPage(
    val speakText: String,
    val session: CarryOverSession,
    val endOfBook: Boolean,
    val flushCarryOver: Boolean,
)
