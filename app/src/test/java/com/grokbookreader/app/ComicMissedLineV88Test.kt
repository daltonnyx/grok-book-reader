package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicMissedLine
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampWindowRect
import com.grokbookreader.app.comic.ComicVisionExtra
import com.grokbookreader.app.comic.ComicWhiteRegions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicMissedLineV88Test {
    private val white = 0xFFFFFFFF.toInt()
    private val dark = 0xFF101010.toInt()
    private val art = 0xFF2E6B45.toInt()

    private class Canvas(val w: Int, val h: Int, bg: Int) {
        val px = IntArray(w * h) { bg }
        fun fill(l: Int, t: Int, r: Int, b: Int, color: Int) {
            for (y in t until b) for (x in l until r) {
                if (x in 0 until w && y in 0 until h) px[y * w + x] = color
            }
        }
        fun rect(l: Int, t: Int, r: Int, b: Int, fill: Int, border: Int) {
            fill(l, t, r, b, border)
            fill(l + 3, t + 3, r - 3, b - 3, fill)
        }
    }

    private fun regions(c: Canvas, boxes: List<ComicRect>) =
        ComicWhiteRegions.fromPixels(c.w, c.h, boxes) { x, y -> c.px[y * c.w + x] }

    @Test fun missedEmphasisLineInSameBubbleIsAttached() {
        val bubbleBox = ComicRect(80, 40, 360, 200)
        val missed = ComicRect(110, 214, 330, 270)
        val c = Canvas(460, 340, art)
        c.rect(40, 16, 410, 300, white, dark)
        val bubble = ComicBubble(
            id = 1,
            sourceText = "NOT LIKE THAT. THOSE PEOPLE ALL LOOK LIKE THEY COME FROM",
            boundsPx = bubbleBox,
            originalLineHeightPx = 40,
            lineBoxesPx = listOf(bubbleBox),
        )
        val extra = ComicVisionExtra(ComicRect(0, 0, 10, 10), "SOME NOBLE FAMILY!", "gia đình quý tộc!")
        val regs = regions(c, listOf(bubbleBox, missed))
        val attached = ComicMissedLine.attachments(listOf(extra to missed), listOf(bubble), regs)
        assertEquals(1, attached.size)
        assertEquals(1, attached.single().bubbleId)
        assertEquals(
            "Không giống vậy. Những người đó trông đều như đến từ gia đình quý tộc!",
            ComicMissedLine.appendTranslation("Không giống vậy. Những người đó trông đều như đến từ", "gia đình quý tộc!"),
        )
    }

    @Test fun extraInAnotherBubbleIsNotAttached() {
        val upper = ComicRect(80, 40, 360, 180)
        val lower = ComicRect(90, 260, 340, 320)
        val c = Canvas(460, 400, art)
        c.rect(40, 16, 410, 210, white, dark)
        c.rect(40, 240, 410, 360, white, dark)
        val bubble = ComicBubble(1, "UPPER", upper, originalLineHeightPx = 40, lineBoxesPx = listOf(upper))
        val extra = ComicVisionExtra(ComicRect(0, 0, 10, 10), "LOWER", "dưới")
        val regs = regions(c, listOf(upper, lower))
        val attached = ComicMissedLine.attachments(listOf(extra to lower), listOf(bubble), regs)
        assertTrue(attached.isEmpty())
    }

    @Test fun windowNearBottomWithNavBarStillCoversStamp() {
        val stamp = ComicRect(1100, 2140, 1560, 2330)
        val displayHeight = 2400
        val nav = 120
        val placed = ComicStampWindowRect.place(stamp, 1848, displayHeight, nav)
        assertTrue(placed.shifted)
        assertTrue(placed.window.bottom <= displayHeight - nav)
        assertEquals(stamp.height, placed.window.height)
        assertTrue(ComicStampWindowRect.covers(placed, stamp))
        assertEquals(stamp.top - placed.window.top, placed.contentOffsetY)
    }

    @Test fun windowAwayFromNavBarIsUnchanged() {
        val stamp = ComicRect(100, 200, 400, 360)
        val placed = ComicStampWindowRect.place(stamp, 1848, 2400, 120)
        assertFalse(placed.shifted)
        assertEquals(stamp, placed.window)
        assertEquals(0, placed.contentOffsetY)
        assertTrue(ComicStampWindowRect.covers(placed, stamp))
    }
}
