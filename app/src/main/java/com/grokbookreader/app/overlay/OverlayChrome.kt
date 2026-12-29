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

    const val BAR_SCREEN_MARGIN_DP = 4

    const val BAR_CONTROL_SIZE_DP = 28
    const val BAR_OUTER_PADDING_DP = 2
    const val BAR_INNER_PADDING_DP = 4
    const val BAR_MIN_TITLE_DP = 48

    /** Drag handle plus every action button, including the pinned Close button. */
    fun barControlCount(comicMode: Boolean): Int {
        // Common: drag handle, mode switch, region, books, transcript, minimize, close.
        val common = 7
        // Comic: pause/resume translation, translate, peek. Reading: play/pause, stop, auto-next.
        val modeSpecific = if (comicMode) 3 else 3
        return common + modeSpecific
    }

    /**
     * Explicit Android window width. All values are pixels.
     * Includes the drag handle, every button (Close included), spacing, outer and inner padding,
     * and the title. The result never exceeds the screen minus margins.
     */
    fun requiredBarWidthPx(
        controlWidthsPx: List<Int>,
        paddingPx: Int,
        spacingPx: Int,
        titleWidthPx: Int,
        screenWidthPx: Int,
        marginPx: Int,
    ): Int {
        val controls = controlWidthsPx.sumOf { it.coerceAtLeast(0) }
        val gaps = spacingPx.coerceAtLeast(0) * controlWidthsPx.size
        val required = controls + paddingPx.coerceAtLeast(0) + gaps + titleWidthPx.coerceAtLeast(0)
        return required.coerceIn(1, maxOverlayWidthPx(screenWidthPx, marginPx))
    }

    fun initialBarWidthPx(screenWidthPx: Int, density: Float, comicMode: Boolean): Int {
        fun dp(value: Int): Int = kotlin.math.round(value * density).toInt()
        return requiredBarWidthPx(
            controlWidthsPx = List(barControlCount(comicMode)) { dp(BAR_CONTROL_SIZE_DP) },
            paddingPx = 2 * dp(BAR_OUTER_PADDING_DP) + 2 * dp(BAR_INNER_PADDING_DP),
            spacingPx = 0,
            titleWidthPx = dp(BAR_MIN_TITLE_DP),
            screenWidthPx = screenWidthPx,
            marginPx = dp(BAR_SCREEN_MARGIN_DP),
        )
    }

    /** Only an extremely narrow screen needs the controls other than Close to scroll. */
    fun barNeedsHorizontalScroll(screenWidthDp: Int, comicMode: Boolean): Boolean {
        val minimum = barControlCount(comicMode) * BAR_CONTROL_SIZE_DP +
            2 * BAR_OUTER_PADDING_DP + 2 * BAR_INNER_PADDING_DP
        return maxOverlayWidthDp(screenWidthDp) < minimum
    }

    /** Maximum width of the whole floating window: screen width minus a small margin on each side. */
    fun maxOverlayWidthPx(screenWidthPx: Int, marginPx: Int): Int =
        (screenWidthPx - 2 * marginPx).coerceAtLeast(1)

    fun maxOverlayWidthDp(screenWidthDp: Int): Int =
        (screenWidthDp - 2 * BAR_SCREEN_MARGIN_DP).coerceAtLeast(1)

    enum class ReadingPlaybackAction { PAUSE, RESUME_PLAYBACK, READ_PAGE }

    /** Single play/pause button in Reading Mode. */
    fun readingPlaybackAction(
        phase: ReaderPhase,
        manualPaused: Boolean,
        autoPausedForContext: Boolean,
    ): ReadingPlaybackAction {
        if (!manualPaused && !autoPausedForContext &&
            (phase == ReaderPhase.PLAYING || isLoading(phase))
        ) {
            return ReadingPlaybackAction.PAUSE
        }
        if (phase == ReaderPhase.PAUSED) return ReadingPlaybackAction.RESUME_PLAYBACK
        return ReadingPlaybackAction.READ_PAGE
    }

    fun readingShowsPause(phase: ReaderPhase, manualPaused: Boolean, autoPausedForContext: Boolean): Boolean =
        phase == ReaderPhase.PLAYING && !manualPaused && !autoPausedForContext

    /** Remaining width for the book title after every button has been measured. */
    fun bookLabelWidthPx(availablePx: Int, buttonsWidthPx: Int, naturalLabelPx: Int): Int =
        minOf(naturalLabelPx.coerceAtLeast(0), (availablePx - buttonsWidthPx).coerceAtLeast(0))

    fun clampBarPosition(
        x: Int,
        viewWidth: Int,
        screenWidth: Int,
        marginPx: Int,
    ): Int {
        val maxX = screenWidth - viewWidth - marginPx
        if (maxX < marginPx) return ((screenWidth - viewWidth) / 2).coerceAtLeast(0)
        return x.coerceIn(marginPx, maxX)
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
