package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.overlay.OverlayChrome
import com.grokbookreader.app.overlay.OverlayChrome.ReadingPlaybackAction
import com.grokbookreader.app.overlay.ReaderResumePolicy
import com.grokbookreader.app.playback.ReaderPhase
import org.junit.Test

class OverlayBarV46Test {
    private fun action(phase: ReaderPhase, manual: Boolean = false, auto: Boolean = false) =
        OverlayChrome.readingPlaybackAction(phase, manual, auto)

    @Test
    fun playingPausesAndShowsPauseIcon() {
        assertThat(action(ReaderPhase.PLAYING)).isEqualTo(ReadingPlaybackAction.PAUSE)
        assertThat(OverlayChrome.readingShowsPause(ReaderPhase.PLAYING, false, false)).isTrue()
    }

    @Test
    fun manualAndContextPausesShowPlayAndResume() {
        for (phase in ReaderPhase.values()) {
            assertThat(OverlayChrome.readingShowsPause(phase, true, false)).isFalse()
            assertThat(OverlayChrome.readingShowsPause(phase, false, true)).isFalse()
            assertThat(action(phase, manual = true)).isNotEqualTo(ReadingPlaybackAction.PAUSE)
            assertThat(action(phase, auto = true)).isNotEqualTo(ReadingPlaybackAction.PAUSE)
        }
        assertThat(action(ReaderPhase.PAUSED, manual = true)).isEqualTo(ReadingPlaybackAction.RESUME_PLAYBACK)
        assertThat(action(ReaderPhase.PAUSED, auto = true)).isEqualTo(ReadingPlaybackAction.RESUME_PLAYBACK)
        assertThat(action(ReaderPhase.PAUSED)).isEqualTo(ReadingPlaybackAction.RESUME_PLAYBACK)
        assertThat(action(ReaderPhase.IDLE, auto = true)).isEqualTo(ReadingPlaybackAction.READ_PAGE)
        assertThat(action(ReaderPhase.PLAYING, auto = true)).isEqualTo(ReadingPlaybackAction.READ_PAGE)
    }

    @Test
    fun stoppedIdleErrorAndWaitingReadCurrentPage() {
        for (phase in listOf(
            ReaderPhase.IDLE,
            ReaderPhase.ERROR,
            ReaderPhase.WATCHING_FOR_NEXT_PAGE,
        )) {
            assertThat(action(phase)).isEqualTo(ReadingPlaybackAction.READ_PAGE)
            assertThat(OverlayChrome.readingShowsPause(phase, false, false)).isFalse()
        }
    }

    @Test
    fun loadingCanBePausedUnlessAlreadyPaused() {
        for (phase in listOf(ReaderPhase.CAPTURING, ReaderPhase.TRANSLATING, ReaderPhase.SYNTHESIZING)) {
            assertThat(action(phase)).isEqualTo(ReadingPlaybackAction.PAUSE)
            assertThat(action(phase, manual = true)).isEqualTo(ReadingPlaybackAction.READ_PAGE)
        }
        val effective = ReaderResumePolicy.effectivelyPaused(userPaused = false, autoPausedForContext = true)
        assertThat(OverlayChrome.readingShowsPause(ReaderPhase.PLAYING, effective, false)).isFalse()
    }

    @Test
    fun bookTitleUsesFullWidthWhenItFitsAndEllipsizesWhenItDoesNot() {
        assertThat(OverlayChrome.maxOverlayWidthDp(360)).isEqualTo(352)
        assertThat(OverlayChrome.maxOverlayWidthPx(1080, 12)).isEqualTo(1056)
        assertThat(OverlayChrome.bookLabelWidthPx(availablePx = 1000, buttonsWidthPx = 800, naturalLabelPx = 150))
            .isEqualTo(150)
        assertThat(OverlayChrome.bookLabelWidthPx(availablePx = 1000, buttonsWidthPx = 800, naturalLabelPx = 400))
            .isEqualTo(200)
        assertThat(OverlayChrome.bookLabelWidthPx(availablePx = 700, buttonsWidthPx = 800, naturalLabelPx = 100))
            .isEqualTo(0)
    }

    @Test
    fun expandedBarMovesInsideScreenAfterGrowing() {
        assertThat(OverlayChrome.clampBarPosition(x = 600, viewWidth = 900, screenWidth = 1080, marginPx = 12))
            .isEqualTo(168)
        assertThat(OverlayChrome.clampBarPosition(x = 0, viewWidth = 900, screenWidth = 1080, marginPx = 12))
            .isEqualTo(12)
        assertThat(OverlayChrome.clampBarPosition(x = 100, viewWidth = 900, screenWidth = 1080, marginPx = 12))
            .isEqualTo(100)
        assertThat(OverlayChrome.clampBarPosition(x = 40, viewWidth = 1070, screenWidth = 1080, marginPx = 12))
            .isEqualTo(5)
    }
}
