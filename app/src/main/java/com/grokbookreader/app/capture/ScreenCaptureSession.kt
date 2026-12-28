package com.grokbookreader.app.capture

enum class CaptureDisplayAction {
    CREATE,
    REUSE,
    RESIZE,
}

enum class CaptureFrameDecision {
    FRESH,
    WAIT,
    CACHED,
    MISSING,
}

object ScreenCaptureSession {
    const val DEFAULT_FRESH_FRAME_WAIT_MS = 500L
    const val FIRST_FRAME_WAIT_MS = 1_500L

    fun displayAction(
        displayCreated: Boolean,
        currentWidth: Int,
        currentHeight: Int,
        currentDensity: Int,
        nextWidth: Int,
        nextHeight: Int,
        nextDensity: Int,
    ): CaptureDisplayAction {
        if (!displayCreated) return CaptureDisplayAction.CREATE
        val sameSize = currentWidth == nextWidth &&
            currentHeight == nextHeight &&
            currentDensity == nextDensity
        return if (sameSize) CaptureDisplayAction.REUSE else CaptureDisplayAction.RESIZE
    }

    fun frameDecision(
        startSequence: Long,
        currentSequence: Long,
        waitedMs: Long,
        freshWaitMs: Long,
        hasCachedFrame: Boolean,
        cachedMatchesDisplay: Boolean,
    ): CaptureFrameDecision {
        if (currentSequence > startSequence) return CaptureFrameDecision.FRESH
        if (waitedMs < freshWaitMs) return CaptureFrameDecision.WAIT
        if (hasCachedFrame && cachedMatchesDisplay) return CaptureFrameDecision.CACHED
        if (!hasCachedFrame && waitedMs < FIRST_FRAME_WAIT_MS) return CaptureFrameDecision.WAIT
        return CaptureFrameDecision.MISSING
    }
}
