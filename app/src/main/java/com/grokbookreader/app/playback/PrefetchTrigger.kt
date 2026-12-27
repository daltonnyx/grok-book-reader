package com.grokbookreader.app.playback

data class PrefetchDecision(
    val shouldStart: Boolean,
    val alreadyTriggered: Boolean,
)

object PrefetchTrigger {
    fun shouldStart(
        autoNext: Boolean,
        prefetchEnabled: Boolean,
        alreadyTriggered: Boolean,
        remainingMs: Long,
        leadSeconds: Int,
        playing: Boolean,
    ): Boolean {
        if (!autoNext || !prefetchEnabled || alreadyTriggered || !playing) return false
        val leadMs = leadSeconds.coerceAtLeast(0) * 1000L
        return remainingMs <= leadMs
    }

    fun evaluate(
        autoNext: Boolean,
        prefetchEnabled: Boolean,
        alreadyTriggered: Boolean,
        remainingMs: Long,
        leadSeconds: Int,
        playing: Boolean,
    ): PrefetchDecision {
        val start = shouldStart(
            autoNext = autoNext,
            prefetchEnabled = prefetchEnabled,
            alreadyTriggered = alreadyTriggered,
            remainingMs = remainingMs,
            leadSeconds = leadSeconds,
            playing = playing,
        )
        return PrefetchDecision(
            shouldStart = start,
            alreadyTriggered = alreadyTriggered || start,
        )
    }

    fun estimateDurationMs(text: String, speed: Float): Long {
        val chars = text.trim().length.coerceAtLeast(1)
        val charsPerSecond = 13.5f * speed.coerceIn(0.7f, 1.5f)
        return ((chars / charsPerSecond) * 1000f).toLong().coerceAtLeast(400L)
    }

    fun remainingMs(
        currentRemainingMs: Long,
        remainingChunkTexts: List<String>,
        knownDurationsMs: List<Long?>,
        speed: Float,
    ): Long {
        var total = currentRemainingMs.coerceAtLeast(0L)
        remainingChunkTexts.forEachIndexed { index, text ->
            total += knownDurationsMs.getOrNull(index) ?: estimateDurationMs(text, speed)
        }
        return total
    }
}

data class PrefetchedPage(
    val originalText: String,
    val translatedText: String,
    val chunks: List<String>,
    val audio: List<ByteArray>,
    val rawCapturedPage: String = "",
    val deferredFragment: String = "",
    val pendingUnspeakableBlock: String = "",
    val unspeakableSpanPages: Int = 0,
    val returnedToPreviousPage: Boolean = false,
    val hasCarriedOverSentence: Boolean = false,
    val carryOverSplitRatio: Float = 0f,
    val fromCache: Boolean = false,
)

enum class ForwardTurnTiming {
    NONE,
    IMMEDIATE,
    AFTER_FIRST_CHUNK,
}

sealed class ForwardFlipPlan {
    data object NONE : ForwardFlipPlan()
    data object IMMEDIATE : ForwardFlipPlan()
    data object ON_CHUNK_END : ForwardFlipPlan()
    data class AT_POSITION_MS(val targetMs: Long) : ForwardFlipPlan()
}

object CarryOverSplit {
    fun continuationPrefix(nextPageAfterOverlap: String): String =
        com.grokbookreader.app.translation.TrailingSentenceSplitter
            .splitFirstCompleteSentence(nextPageAfterOverlap)
            .firstSentence

    fun ratio(fragment: String, nextPageAfterOverlap: String): Float {
        val fragmentLen = fragment.trim().length
        if (fragmentLen == 0) return 0f
        val continuationLen = continuationPrefix(nextPageAfterOverlap).trim().length
        if (continuationLen == 0) return 1f
        return (fragmentLen.toFloat() / (fragmentLen + continuationLen).toFloat()).coerceIn(0f, 1f)
    }
}

object PrefetchReturn {
    fun shouldReturnToPreviousPage(
        returnEnabled: Boolean,
        nextPageIdentical: Boolean,
    ): Boolean = returnEnabled && !nextPageIdentical

    fun returnedToPreviousPage(
        returnEnabled: Boolean,
        nextPageIdentical: Boolean,
        returnGestureSucceeded: Boolean,
    ): Boolean = shouldReturnToPreviousPage(returnEnabled, nextPageIdentical) && returnGestureSucceeded

    fun forwardTurnTiming(
        returnedToPreviousPage: Boolean,
        hasCarriedOverSentence: Boolean,
        canceled: Boolean = false,
    ): ForwardTurnTiming {
        if (canceled || !returnedToPreviousPage) return ForwardTurnTiming.NONE
        return if (hasCarriedOverSentence) {
            ForwardTurnTiming.AFTER_FIRST_CHUNK
        } else {
            ForwardTurnTiming.IMMEDIATE
        }
    }

    fun forwardTurnTiming(page: PrefetchedPage, canceled: Boolean = false): ForwardTurnTiming =
        forwardTurnTiming(
            returnedToPreviousPage = page.returnedToPreviousPage,
            hasCarriedOverSentence = page.hasCarriedOverSentence,
            canceled = canceled,
        )

    fun shouldTurnForwardWhenPlaybackStarts(page: PrefetchedPage): Boolean =
        forwardTurnTiming(page) == ForwardTurnTiming.IMMEDIATE

    fun shouldTurnForwardWhenPlaybackStarts(returnedToPreviousPage: Boolean): Boolean =
        forwardTurnTiming(returnedToPreviousPage, hasCarriedOverSentence = false) == ForwardTurnTiming.IMMEDIATE

    fun computeForwardFlipPlan(
        returnedToPreviousPage: Boolean,
        hasCarriedOverSentence: Boolean,
        carryOverSplitRatio: Float,
        chunk0DurationMs: Long,
    ): ForwardFlipPlan {
        if (!returnedToPreviousPage) return ForwardFlipPlan.NONE
        if (!hasCarriedOverSentence || carryOverSplitRatio < 0.15f) return ForwardFlipPlan.IMMEDIATE
        if (carryOverSplitRatio > 0.85f || chunk0DurationMs <= 0L) return ForwardFlipPlan.ON_CHUNK_END
        return ForwardFlipPlan.AT_POSITION_MS((chunk0DurationMs * carryOverSplitRatio).toLong())
    }

    fun shouldTurnForwardAfterChunk(
        timing: ForwardTurnTiming,
        finishedChunkIndex: Int,
        alreadyFired: Boolean,
        canceled: Boolean,
    ): Boolean = !canceled &&
        !alreadyFired &&
        timing == ForwardTurnTiming.AFTER_FIRST_CHUNK &&
        finishedChunkIndex == 0
}
