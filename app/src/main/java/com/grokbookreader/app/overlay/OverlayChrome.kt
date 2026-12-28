package com.grokbookreader.app.overlay

import com.grokbookreader.app.playback.ReaderPhase

data class OverlayChromeState(
    val minimized: Boolean = false,
    val transcriptOpen: Boolean = false,
    val bookSwitcherOpen: Boolean = false,
) {
    fun minimize(): OverlayChromeState = copy(minimized = true, transcriptOpen = false, bookSwitcherOpen = false)

    fun expand(): OverlayChromeState = copy(minimized = false)

    fun toggleTranscript(): OverlayChromeState =
        if (minimized) this else copy(transcriptOpen = !transcriptOpen, bookSwitcherOpen = false)

    fun closeTranscript(): OverlayChromeState = copy(transcriptOpen = false)

    fun toggleBookSwitcher(): OverlayChromeState =
        if (minimized) this else copy(bookSwitcherOpen = !bookSwitcherOpen, transcriptOpen = false)

    fun closeBookSwitcher(): OverlayChromeState = copy(bookSwitcherOpen = false)

    fun dismiss(): OverlayChromeState = copy(minimized = false, transcriptOpen = false, bookSwitcherOpen = false)

    fun afterPlaybackStarted(): OverlayChromeState = this
}

data class OverlayShutdown(
    val stopPlayback: Boolean,
    val cancelCaptureAndPrefetch: Boolean,
    val clearCarryOver: Boolean,
    val closeTranscript: Boolean,
    val dismissRegionSelector: Boolean,
    val stopService: Boolean,
) {
    companion object {
        fun request(): OverlayShutdown = OverlayShutdown(
            stopPlayback = true,
            cancelCaptureAndPrefetch = true,
            clearCarryOver = true,
            closeTranscript = true,
            dismissRegionSelector = true,
            stopService = true,
        )
    }
}

object OverlayChrome {
    fun isLoading(phase: ReaderPhase): Boolean =
        phase == ReaderPhase.CAPTURING ||
            phase == ReaderPhase.TRANSLATING ||
            phase == ReaderPhase.SYNTHESIZING

    fun playButtonReadsPage(phase: ReaderPhase): Boolean =
        phase != ReaderPhase.PLAYING &&
            phase != ReaderPhase.PAUSED &&
            !isLoading(phase)

    fun showStatusBadge(phase: ReaderPhase): Boolean =
        isLoading(phase) ||
            phase == ReaderPhase.ERROR ||
            phase == ReaderPhase.WATCHING_FOR_NEXT_PAGE ||
            phase == ReaderPhase.PAUSED

    fun bookBarLabel(title: String?): String {
        val trimmed = title?.trim().orEmpty()
        return trimmed.ifBlank { "No book" }
    }

    fun bookLabelMaxWidthDp(screenWidthDp: Int, comicMode: Boolean): Int {
        val actionButtons = if (comicMode) 8 else 9
        val reservedDp = 28 + actionButtons * 28 + 20
        return (screenWidthDp - reservedDp).coerceIn(56, 104)
    }

    fun clampPosition(
        x: Int,
        y: Int,
        viewWidth: Int,
        viewHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): Pair<Int, Int> {
        val maxX = (screenWidth - viewWidth).coerceAtLeast(0)
        val maxY = (screenHeight - viewHeight).coerceAtLeast(0)
        return x.coerceIn(0, maxX) to y.coerceIn(0, maxY)
    }

    fun snapToNearestEdge(
        x: Int,
        viewWidth: Int,
        screenWidth: Int,
        edgeInsetPx: Int = 0,
    ): Int {
        val maxX = (screenWidth - viewWidth - edgeInsetPx).coerceAtLeast(edgeInsetPx)
        val center = x + viewWidth / 2
        return if (center < screenWidth / 2) edgeInsetPx else maxX
    }
}
