package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleRegion
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicBubbleRegionV76Test {
    private val w = 900
    private val h = 700
    private val art = ComicRect(10, 10, 890, 690)

    private fun contains(outer: ComicRect, inner: ComicRect, slack: Int = 2): Boolean =
        outer.left <= inner.left + slack && outer.top <= inner.top + slack &&
            outer.right >= inner.right - slack && outer.bottom >= inner.bottom - slack

    /**
     * White bubble whose text sits on the right, with a wide empty white strip on the left.
     * The bubble is clipped by the panel's right edge.
     */
    private fun clippedBubblePage(
        bubble: ComicRect,
        panelRight: Int,
        lines: List<ComicRect>,
        thick: Boolean,
    ): (Int, Int) -> Int {
        val cx = bubble.centerX
        val cy = bubble.centerY
        val rx = bubble.width / 2.0
        val ry = bubble.height / 2.0
        return { x, y ->
            if (x >= panelRight) {
                0xFF20242A.toInt()
            } else {
                val nx = (x - cx) / rx
                val ny = (y - cy) / ry
                val d = nx * nx + ny * ny
                when {
                    d > 1.06 -> 0xFF30343A.toInt()
                    d > 0.90 -> 0xFF050505.toInt()
                    lines.any { line ->
                        line.containsPoint(x, y) && if (thick) (x % 7) < 5 else (x / 4) % 2 == 0
                    } -> 0xFF080808.toInt()
                    else -> 0xFFFFFFFF.toInt()
                }
            }
        }
    }

    @Test fun layoutRectCoversUnionWhenWhiteStripIsOnTheLeft() {
        val bubble = ComicRect(300, 120, 860, 500)
        val panelRight = 820
        // Text occupies the right side of the bubble. Left side is empty white.
        val lines = listOf(
            ComicRect(520, 180, 780, 230),
            ComicRect(500, 250, 790, 300),
            ComicRect(510, 320, 785, 370),
            ComicRect(530, 390, 770, 440),
        )
        val union = lines.reduce { a, b -> a.union(b) }
        val result = ComicBubbleRegion.detect(union, lines, w, h, art, clippedBubblePage(bubble, panelRight, lines, thick = false))
        assertTrue("bubble accepted, got " + result.status, result.ok)
        val layout = result.layout!!
        assertTrue("layout contains OCR union: $layout vs $union", contains(layout, union))
        assertTrue("layout is not the left strip", layout.right >= union.right - 4)
        assertTrue("layout centre stays near union", kotlin.math.abs(layout.centerX - union.centerX) < union.width * 0.45f)
    }

    @Test fun thickGlyphRowsDoNotSplitTheBubbleAwayFromTheText() {
        val bubble = ComicRect(300, 120, 840, 500)
        val lines = listOf(
            ComicRect(500, 170, 760, 250),
            ComicRect(490, 270, 770, 350),
            ComicRect(505, 370, 755, 450),
        )
        val union = lines.reduce { a, b -> a.union(b) }
        val result = ComicBubbleRegion.detect(union, lines, w, h, art, clippedBubblePage(bubble, 830, lines, thick = true))
        assertTrue("thick glyphs still accepted, got " + result.status, result.ok)
        val layout = result.layout!!
        assertTrue("layout contains union across thick glyphs: $layout vs $union", contains(layout, union))
        assertTrue("layout wider than a side strip", layout.width >= union.width - 2)
    }

    @Test fun bubbleClippedByPanelEdgeStillLaysOutOverTheUnion() {
        val bubble = ComicRect(320, 120, 980, 500)
        val panelRight = 780
        val lines = listOf(
            ComicRect(500, 180, 760, 230),
            ComicRect(490, 255, 765, 310),
            ComicRect(510, 335, 750, 390),
        )
        val union = lines.reduce { a, b -> a.union(b) }
        val result = ComicBubbleRegion.detect(union, lines, w, h, art, clippedBubblePage(bubble, panelRight, lines, thick = false))
        assertTrue("clipped bubble accepted, got " + result.status, result.ok)
        val layout = result.layout!!
        assertTrue("layout contains union in clipped bubble: $layout vs $union", contains(layout, union, 4))
        assertTrue("layout stays left of panel edge", layout.right <= panelRight + 4)
    }

    @Test fun thinGuardUsesLayoutRectNotAWideCover() {
        val union = ComicRect(500, 180, 790, 440)
        val strip = ComicRect(360, 190, 430, 430)
        assertTrue(ComicBubbleRegion.thinStampRejected(strip, union, "Ngươi đã ngửi thấy mùi của Yuning", 24f))
        val layout = ComicRect(470, 160, 800, 460)
        assertFalse(ComicBubbleRegion.thinStampRejected(layout, union, "Ngươi đã ngửi thấy mùi của Yuning", 24f))
    }

    @Test fun sfxCoverIsCappedNearTheSourceBox() {
        val core = ComicRect(56, 674, 209, 799)
        val huge = ComicRect(64, 575, 349, 814)
        val capped = ComicStampGeometry.capSfxCover(huge, core, padHPx = 8, padVPx = 6)
        assertTrue("still covers source", contains(capped, core, 0))
        assertTrue("width capped, got " + capped.width, capped.width <= (core.width * 1.3f).toInt() + 20)
        assertTrue("height capped, got " + capped.height, capped.height <= (core.height * 1.3f).toInt() + 16)
        assertTrue(ComicStampGeometry.isSfxSource("Shaa"))
        assertFalse(ComicStampGeometry.isSfxSource("HAVE PICKED UP"))
    }
}
