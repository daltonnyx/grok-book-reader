package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleRegion
import com.grokbookreader.app.comic.ComicRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicBubbleRegionV75Test {
    private val w = 800
    private val h = 1000
    private val art = ComicRect(20, 20, 780, 980)

    /** White page with a white oval bubble outlined in black, dark text lines inside. */
    private fun page(
        bubble: ComicRect,
        textLines: List<ComicRect> = emptyList(),
        background: Int = 0xFF30343A.toInt(),
        outlineGap: Boolean = false,
    ): (Int, Int) -> Int {
        val cx = bubble.centerX
        val cy = bubble.centerY
        val rx = bubble.width / 2.0
        val ry = bubble.height / 2.0
        return { x, y ->
            val nx = (x - cx) / rx
            val ny = (y - cy) / ry
            val d = nx * nx + ny * ny
            when {
                d > 1.08 -> background
                d > 0.92 && !(outlineGap && x > cx) -> 0xFF050505.toInt()
                textLines.any { it.containsPoint(x, y) && ((x / 3) % 2 == 0) } -> 0xFF101010.toInt()
                else -> 0xFFFFFFFF.toInt()
            }
        }
    }

    @Test fun inscribedRectangleStaysInsideOvalAndCoversTextWidth() {
        val bubble = ComicRect(200, 200, 640, 700)
        val union = ComicRect(300, 300, 540, 600)
        val lines = listOf(
            ComicRect(310, 300, 530, 340),
            ComicRect(300, 380, 540, 420),
            ComicRect(320, 460, 520, 500),
            ComicRect(330, 540, 510, 600),
        )
        val result = ComicBubbleRegion.detect(union, lines, w, h, art, page(bubble, lines))
        assertEquals(ComicBubbleRegion.Status.OK, result.status)
        val rect = result.inscribed!!
        assertTrue("inscribed inside bubble", rect.left >= bubble.left && rect.right <= bubble.right)
        assertTrue("inscribed inside bubble vertically", rect.top >= bubble.top && rect.bottom <= bubble.bottom)
        assertTrue("inscribed covers OCR union horizontally", rect.left <= union.left + 12 && rect.right >= union.right - 12)
        // Every corner of the inscribed rectangle must be inside the ellipse (with outline tolerance).
        val cx = bubble.centerX
        val cy = bubble.centerY
        for ((x, y) in listOf(rect.left to rect.top, rect.right to rect.top, rect.left to rect.bottom, rect.right to rect.bottom)) {
            val nx = (x - cx) / (bubble.width / 2.0)
            val ny = (y - cy) / (bubble.height / 2.0)
            assertTrue("corner $x,$y inside bubble", nx * nx + ny * ny <= 1.0)
        }
    }

    @Test fun largestInscribedRectOnMask() {
        // 6x4 mask with a 4x3 filled block.
        val cols = 6
        val rows = 4
        val mask = BooleanArray(cols * rows)
        for (r in 1..3) for (c in 1..4) mask[r * cols + c] = true
        val rect = ComicBubbleRegion.largestInscribedRect(mask, cols, rows)
        assertNotNull(rect)
        assertEquals(listOf(1, 1, 4, 3), rect!!.toList())
    }

    @Test fun thinLeftEdgeFragmentExpandsIntoItsBubble() {
        val bubble = ComicRect(300, 150, 760, 760)
        // Thin fragment along the left inside edge of the bubble.
        val fragment = ComicRect(330, 260, 370, 660)
        val result = ComicBubbleRegion.detect(fragment, listOf(fragment), w, h, art, page(bubble))
        assertEquals(ComicBubbleRegion.Status.OK, result.status)
        assertTrue("region spans the bubble", result.region!!.width > 300)
        assertTrue("inscribed much wider than fragment", result.inscribed!!.width > fragment.width * 4)
    }

    @Test fun leakThroughBrokenOutlineIsRejected() {
        val bubble = ComicRect(200, 200, 600, 640)
        val union = ComicRect(280, 300, 520, 540)
        // White background: a gap in the outline lets the fill escape across the page to the frame.
        val result = ComicBubbleRegion.detect(union, emptyList(), w, h, art, page(bubble, background = 0xFFFFFFFF.toInt(), outlineGap = true))
        assertFalse(result.ok)
        assertTrue(
            "leak rejected, got " + result.status,
            result.status == ComicBubbleRegion.Status.LEAK_FRAME || result.status == ComicBubbleRegion.Status.LEAK_AREA,
        )
    }

    @Test fun darkBackgroundTextWithoutBubbleIsNotABubble() {
        val union = ComicRect(300, 300, 520, 420)
        val result = ComicBubbleRegion.detect(union, emptyList(), w, h, art) { _, _ -> 0xFF30343A.toInt() }
        assertFalse(result.ok)
        assertEquals(ComicBubbleRegion.Status.NO_SEED, result.status)
    }

    @Test fun thinStampGuardRejectsNarrowAndOneCharacterLines() {
        val union = ComicRect(300, 300, 700, 600) // 400 wide
        assertTrue(ComicBubbleRegion.thinStampRejected(ComicRect(300, 300, 380, 760), union, "Bây giờ hành động", 28f))
        // One-character lines: 30px wide box at 28px font.
        assertTrue(ComicBubbleRegion.thinStampRejected(ComicRect(0, 0, 30, 600), ComicRect(0, 0, 30, 600), "Bây giờ hành động", 28f))
        assertFalse(ComicBubbleRegion.thinStampRejected(ComicRect(280, 280, 720, 640), union, "Bây giờ hành động", 28f))
        // Short SFX never reaches this guard: bubbleFirstStamp keeps single short tokens on the legacy path.
        assertFalse(ComicBubbleRegion.thinStampRejected(ComicRect(0, 0, 200, 80), ComicRect(0, 0, 180, 70), "Không sao đâu", 24f))
    }
}
