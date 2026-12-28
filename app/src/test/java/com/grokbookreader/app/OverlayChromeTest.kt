package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.overlay.OverlayChrome
import com.grokbookreader.app.overlay.OverlayChromeState
import com.grokbookreader.app.overlay.OverlayShutdown
import com.grokbookreader.app.playback.ReaderPhase
import com.grokbookreader.app.playback.ReaderUiState
import org.junit.Test

class OverlayChromeTest {
    @Test
    fun transcriptDefaultsToHiddenAndDoesNotAutoOpenOnPlayback() {
        val ui = ReaderUiState()
        val chrome = OverlayChromeState()

        assertThat(ui.showCard).isFalse()
        assertThat(chrome.transcriptOpen).isFalse()
        assertThat(chrome.afterPlaybackStarted().transcriptOpen).isFalse()
        assertThat(chrome.toggleTranscript().transcriptOpen).isTrue()
        assertThat(chrome.toggleTranscript().closeTranscript().transcriptOpen).isFalse()
    }

    @Test
    fun barDefaultsExpandedAndCanMinimizeThenExpand() {
        val chrome = OverlayChromeState()
        assertThat(chrome.minimized).isFalse()

        val minimized = chrome.toggleTranscript().minimize()
        assertThat(minimized.minimized).isTrue()
        assertThat(minimized.transcriptOpen).isFalse()
        assertThat(minimized.toggleTranscript().transcriptOpen).isFalse()

        val expanded = minimized.expand()
        assertThat(expanded.minimized).isFalse()
        assertThat(expanded.transcriptOpen).isFalse()
    }

    @Test
    fun closeDismissesTranscriptWithoutMinimizingAndStopsTheSession() {
        val open = OverlayChromeState(transcriptOpen = true)
        val closed = open.dismiss()
        assertThat(closed.transcriptOpen).isFalse()
        assertThat(closed.minimized).isFalse()

        val minimized = open.minimize()
        assertThat(minimized.minimized).isTrue()
        assertThat(minimized.transcriptOpen).isFalse()

        val shutdown = OverlayShutdown.request()
        assertThat(shutdown.stopPlayback).isTrue()
        assertThat(shutdown.cancelCaptureAndPrefetch).isTrue()
        assertThat(shutdown.clearCarryOver).isTrue()
        assertThat(shutdown.closeTranscript).isTrue()
        assertThat(shutdown.dismissRegionSelector).isTrue()
        assertThat(shutdown.stopService).isTrue()
    }

    @Test
    fun bookSwitcherOpensOnTapAndClosesTranscript() {
        val chrome = OverlayChromeState()
        assertThat(chrome.bookSwitcherOpen).isFalse()

        val opened = chrome.toggleBookSwitcher()
        assertThat(opened.bookSwitcherOpen).isTrue()
        assertThat(opened.transcriptOpen).isFalse()

        val transcript = opened.toggleTranscript()
        assertThat(transcript.transcriptOpen).isTrue()
        assertThat(transcript.bookSwitcherOpen).isFalse()

        val closed = transcript.toggleBookSwitcher().closeBookSwitcher()
        assertThat(closed.bookSwitcherOpen).isFalse()
        assertThat(chrome.toggleBookSwitcher().minimize().bookSwitcherOpen).isFalse()
        assertThat(chrome.toggleBookSwitcher().dismiss().bookSwitcherOpen).isFalse()
    }

    @Test
    fun playButtonReadsOnlyWhenIdleAndLoadingShowsBadge() {
        assertThat(OverlayChrome.playButtonReadsPage(ReaderPhase.IDLE)).isTrue()
        assertThat(OverlayChrome.playButtonReadsPage(ReaderPhase.ERROR)).isTrue()
        assertThat(OverlayChrome.playButtonReadsPage(ReaderPhase.PLAYING)).isFalse()
        assertThat(OverlayChrome.playButtonReadsPage(ReaderPhase.PAUSED)).isFalse()
        assertThat(OverlayChrome.isLoading(ReaderPhase.TRANSLATING)).isTrue()
        assertThat(OverlayChrome.showStatusBadge(ReaderPhase.IDLE)).isFalse()
        assertThat(OverlayChrome.showStatusBadge(ReaderPhase.PLAYING)).isFalse()
        assertThat(OverlayChrome.showStatusBadge(ReaderPhase.ERROR)).isTrue()
        assertThat(OverlayChrome.showStatusBadge(ReaderPhase.PAUSED)).isTrue()
    }

    @Test
    fun bookBarLabelShowsActiveTitleOrNoBook() {
        assertThat(OverlayChrome.bookBarLabel(null)).isEqualTo("No book")
        assertThat(OverlayChrome.bookBarLabel("   ")).isEqualTo("No book")
        assertThat(OverlayChrome.bookBarLabel("Dune")).isEqualTo("Dune")
    }

    @Test
    fun bookLabelWidthLeavesRoomForBarButtons() {
        val audio = OverlayChrome.bookLabelMaxWidthDp(screenWidthDp = 360, comicMode = false)
        val comic = OverlayChrome.bookLabelMaxWidthDp(screenWidthDp = 412, comicMode = true)
        assertThat(audio).isAtLeast(56)
        assertThat(audio).isAtMost(110)
        assertThat(comic).isAtMost(110)
        val audioReserved = 28 + 9 * 28 + 20
        assertThat(audioReserved + audio).isAtMost(360)
        val comicReserved = 28 + 8 * 28 + 20
        assertThat(comicReserved + comic).isAtMost(412)
    }

    @Test
    fun minimizedPillSnapsToNearestScreenEdge() {
        assertThat(OverlayChrome.snapToNearestEdge(x = 40, viewWidth = 38, screenWidth = 1080, edgeInsetPx = 4))
            .isEqualTo(4)
        assertThat(OverlayChrome.snapToNearestEdge(x = 900, viewWidth = 38, screenWidth = 1080, edgeInsetPx = 4))
            .isEqualTo(1080 - 38 - 4)

        val clamped = OverlayChrome.clampPosition(
            x = 2000,
            y = -20,
            viewWidth = 240,
            viewHeight = 42,
            screenWidth = 1080,
            screenHeight = 1920,
        )
        assertThat(clamped).isEqualTo(840 to 0)
    }
}
