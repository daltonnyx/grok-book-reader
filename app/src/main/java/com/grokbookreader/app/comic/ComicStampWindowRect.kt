package com.grokbookreader.app.comic

/**
 * v88: placement of a window that must cover a stamp rectangle.
 *
 * Per-stamp windows in this app are transparent touch targets; stamps are drawn on one
 * full-screen overlay. This computes a window rect that still covers [stamp] if the system
 * keeps windows out of the navigation-bar inset: when the stamp reaches into that inset,
 * the window is shifted up and the content is offset so the stamp stays fully covered.
 */
object ComicStampWindowRect {
    data class Placement(
        val window: ComicRect,
        val contentOffsetX: Int,
        val contentOffsetY: Int,
        val shifted: Boolean,
    )

    fun place(
        stamp: ComicRect,
        displayWidth: Int,
        displayHeight: Int,
        navBarInset: Int,
    ): Placement {
        val usableBottom = (displayHeight - navBarInset.coerceAtLeast(0)).coerceAtLeast(1)
        var top = stamp.top
        var left = stamp.left
        var shifted = false
        if (stamp.bottom > usableBottom) {
            val overflow = stamp.bottom - usableBottom
            top = stamp.top - overflow
            shifted = overflow > 0
        }
        if (stamp.right > displayWidth) {
            left = stamp.left - (stamp.right - displayWidth)
            shifted = true
        }
        val window = ComicRect(
            left = left,
            top = top,
            right = left + stamp.width,
            bottom = top + stamp.height,
        )
        return Placement(
            window = window,
            contentOffsetX = stamp.left - left,
            contentOffsetY = stamp.top - top,
            shifted = shifted,
        )
    }

    fun covers(placement: Placement, stamp: ComicRect): Boolean {
        val drawn = ComicRect(
            left = placement.window.left + placement.contentOffsetX,
            top = placement.window.top + placement.contentOffsetY,
            right = placement.window.left + placement.contentOffsetX + stamp.width,
            bottom = placement.window.top + placement.contentOffsetY + stamp.height,
        )
        return drawn.left <= stamp.left && drawn.top <= stamp.top &&
            drawn.right >= stamp.right && drawn.bottom >= stamp.bottom
    }
}
