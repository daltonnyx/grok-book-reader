package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampLayout
import com.grokbookreader.app.comic.ComicStampPlan
import org.junit.Test

class ComicStampOverlapTest {
    private fun makePlan(left: Int, top: Int, right: Int, bottom: Int, fontPx: Float = 20f): ComicStampPlan {
        val rect = ComicRect(left, top, right, bottom)
        return ComicStampPlan(box = rect, fontSizePx = fontPx, coverBox = rect)
    }

    @Test
    fun sideBySideOverlappingStampsNudgeApartHorizontallyWithGap() {
        val left = makePlan(100, 200, 260, 320)
        val right = makePlan(240, 200, 400, 320)
        val resolved = ComicStampLayout.resolveOverlaps(
            plans = listOf(left, right),
            screenWidth = 1080,
            screenHeight = 1920,
            gapPx = 6,
        )
        assertThat(resolved).hasSize(2)
        val a = resolved[0].box
        val b = resolved[1].box
        assertThat(a.intersectionArea(b)).isEqualTo(0)
        assertThat(b.left - a.right).isAtLeast(6)
        assertThat(a.width).isEqualTo(left.box.width)
        assertThat(b.width).isEqualTo(right.box.width)
        assertThat(a.top).isEqualTo(200)
        assertThat(b.top).isEqualTo(200)
    }

    @Test
    fun verticallyOverlappingStampsNudgeApartVertically() {
        val top = makePlan(200, 100, 400, 220)
        val bottom = makePlan(200, 204, 400, 324)
        val resolved = ComicStampLayout.resolveOverlaps(
            plans = listOf(top, bottom),
            screenWidth = 1080,
            screenHeight = 1920,
            gapPx = 4,
        )
        val a = resolved[0].box
        val b = resolved[1].box
        assertThat(a.intersectionArea(b)).isEqualTo(0)
        assertThat(b.top - a.bottom).isAtLeast(4)
        assertThat(a.height).isEqualTo(top.box.height)
        assertThat(b.height).isEqualTo(bottom.box.height)
    }

    @Test
    fun threeAdjacentOverlappingStampsSettleWithZeroPairwiseOverlap() {
        val plans = listOf(
            makePlan(100, 300, 250, 420),
            makePlan(235, 300, 385, 420),
            makePlan(370, 300, 520, 420),
        )
        val resolved = ComicStampLayout.resolveOverlaps(
            plans = plans,
            screenWidth = 1080,
            screenHeight = 1920,
            gapPx = 4,
        )
        assertThat(resolved).hasSize(3)
        for (i in resolved.indices) {
            for (j in i + 1 until resolved.size) {
                assertThat(resolved[i].box.intersectionArea(resolved[j].box)).isEqualTo(0)
            }
        }
        assertThat(resolved[1].box.left - resolved[0].box.right).isAtLeast(4)
        assertThat(resolved[2].box.left - resolved[1].box.right).isAtLeast(4)
    }

    @Test
    fun overlappingStampsPinnedAgainstScreenEdgeSeparateWithinBounds() {
        val pinnedLeft = makePlan(0, 100, 160, 220)
        val neighbor = makePlan(140, 100, 300, 220)
        val resolved = ComicStampLayout.resolveOverlaps(
            plans = listOf(pinnedLeft, neighbor),
            screenWidth = 1080,
            screenHeight = 1920,
            gapPx = 4,
        )
        val a = resolved[0].box
        val b = resolved[1].box
        assertThat(a.left).isAtLeast(0)
        assertThat(b.right).isAtMost(1080)
        assertThat(a.intersectionArea(b)).isEqualTo(0)
        assertThat(b.left - a.right).isAtLeast(4)
    }

    @Test
    fun heavilyOverlappingPinnedStampsTrimAndRefitFontWhenNeeded() {
        // Two wide stamps tightly packed in a narrow 260px screen so nudging alone cannot clear the overlap.
        val left = makePlan(0, 100, 180, 260, fontPx = 22f)
        val right = makePlan(80, 100, 260, 260, fontPx = 22f)
        val resolved = ComicStampLayout.resolveOverlaps(
            plans = listOf(left, right),
            screenWidth = 260,
            screenHeight = 400,
            gapPx = 4,
            texts = listOf("Longer Vietnamese translation here", "Another translation card"),
            density = 1f,
        )
        val a = resolved[0]
        val b = resolved[1]
        assertThat(a.box.left).isAtLeast(0)
        assertThat(b.box.right).isAtMost(260)
        assertThat(a.box.intersectionArea(b.box)).isEqualTo(0)
        assertThat(b.box.left - a.box.right).isAtLeast(4)
        assertThat(a.fontSizePx).isLessThan(22f)
        assertThat(a.fontSizePx).isAtLeast(ComicStampLayout.ABSOLUTE_MIN_FONT_SP)
    }

    @Test
    fun nonOverlappingStampsAreReturnedUnchanged() {
        val plans = listOf(
            makePlan(20, 40, 180, 140, fontPx = 18f),
            makePlan(240, 40, 400, 140, fontPx = 19f),
            makePlan(20, 200, 180, 300, fontPx = 17f),
        )
        val resolved = ComicStampLayout.resolveOverlaps(
            plans = plans,
            screenWidth = 1080,
            screenHeight = 1920,
            gapPx = 4,
        )
        assertThat(resolved).isEqualTo(plans)
    }

    @Test
    fun fitsAccountsForWhitespaceWordWrapping() {
        // Box interior: inset = floor(20 * 0.35) = 7 -> width = 128 - 14 = 114, height = 56 - 14 = 42.
        // charWidth = 20 * 0.56 = 11.2 -> charsPerLine = 10.
        // Two lines fit (2 * 20 * 1.05 = 42 <= 42.5), three lines do not (63 > 42.5).
        // "To be extraordinary" has 19 chars (ceil(19/10) = 2 by naive count),
        // but word-wrapping puts "To be" on line 1 and "extraordinary" (13 chars) across lines 2-3 -> 3 lines.
        val box = ComicRect(0, 0, 128, 56)
        assertThat(ComicStampLayout.fits("To be extraordinary", box, 20f)).isFalse()
        assertThat(ComicStampLayout.fits("Hi there world", box, 20f)).isTrue()
    }
}
