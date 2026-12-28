package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.capture.CaptureDisplayAction
import com.grokbookreader.app.capture.CaptureFrameDecision
import com.grokbookreader.app.capture.ScreenCaptureSession
import org.junit.Test

class ScreenCaptureSessionTest {
    @Test
    fun sameDimensionsReuseTheExistingDisplay() {
        assertThat(
            ScreenCaptureSession.displayAction(
                displayCreated = false,
                currentWidth = 0,
                currentHeight = 0,
                currentDensity = 0,
                nextWidth = 1080,
                nextHeight = 1920,
                nextDensity = 420,
            ),
        ).isEqualTo(CaptureDisplayAction.CREATE)

        assertThat(
            ScreenCaptureSession.displayAction(
                displayCreated = true,
                currentWidth = 1080,
                currentHeight = 1920,
                currentDensity = 420,
                nextWidth = 1080,
                nextHeight = 1920,
                nextDensity = 420,
            ),
        ).isEqualTo(CaptureDisplayAction.REUSE)
    }

    @Test
    fun rotatedDimensionsResizeWithoutCreatingAnotherProjection() {
        assertThat(
            ScreenCaptureSession.displayAction(
                displayCreated = true,
                currentWidth = 1080,
                currentHeight = 1920,
                currentDensity = 420,
                nextWidth = 1920,
                nextHeight = 1080,
                nextDensity = 420,
            ),
        ).isEqualTo(CaptureDisplayAction.RESIZE)
    }

    @Test
    fun staticScreenFallsBackToTheCachedFrame() {
        assertThat(
            ScreenCaptureSession.frameDecision(
                startSequence = 4,
                currentSequence = 5,
                waitedMs = 40,
                freshWaitMs = 500,
                hasCachedFrame = true,
                cachedMatchesDisplay = true,
            ),
        ).isEqualTo(CaptureFrameDecision.FRESH)

        assertThat(
            ScreenCaptureSession.frameDecision(
                startSequence = 4,
                currentSequence = 4,
                waitedMs = 120,
                freshWaitMs = 500,
                hasCachedFrame = true,
                cachedMatchesDisplay = true,
            ),
        ).isEqualTo(CaptureFrameDecision.WAIT)

        assertThat(
            ScreenCaptureSession.frameDecision(
                startSequence = 4,
                currentSequence = 4,
                waitedMs = 500,
                freshWaitMs = 500,
                hasCachedFrame = true,
                cachedMatchesDisplay = true,
            ),
        ).isEqualTo(CaptureFrameDecision.CACHED)

        assertThat(
            ScreenCaptureSession.frameDecision(
                startSequence = 4,
                currentSequence = 4,
                waitedMs = 500,
                freshWaitMs = 500,
                hasCachedFrame = true,
                cachedMatchesDisplay = false,
            ),
        ).isEqualTo(CaptureFrameDecision.MISSING)

        assertThat(
            ScreenCaptureSession.frameDecision(
                startSequence = 0,
                currentSequence = 0,
                waitedMs = 500,
                freshWaitMs = 500,
                hasCachedFrame = false,
                cachedMatchesDisplay = false,
            ),
        ).isEqualTo(CaptureFrameDecision.WAIT)
    }
}
