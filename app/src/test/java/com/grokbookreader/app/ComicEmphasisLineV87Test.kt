package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicBubbleMatch
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicWhiteRegions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicEmphasisLineV87Test {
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

    private fun regions(c: Canvas, blocks: List<ComicOcrBlock>) =
        ComicWhiteRegions.fromPixels(c.w, c.h, blocks.map { it.bounds }) { x, y -> c.px[y * c.w + x] }

    /** Bottom-right bubble geometry: 4 normal lines, then a larger emphasis line with a slightly larger gap. */
    private fun emphasisBubble(): List<ComicOcrBlock> {
        val h = 40
        val gap = 10
        var top = 40
        val lines = mutableListOf<ComicOcrBlock>()
        val texts = listOf("NOT LIKE THAT.", "THOSE PEOPLE", "ALL LOOK LIKE", "THEY COME FROM")
        for (t in texts) {
            lines += ComicOcrBlock(t, ComicRect(80, top, 360, top + h))
            top += h + gap
        }
        val emphH = (h * 1.45f).toInt()
        val prevBottom = lines.last().bounds.bottom
        val emphTop = prevBottom + 16
        lines += ComicOcrBlock("SOME NOBLE FAMILY!", ComicRect(110, emphTop, 330, emphTop + emphH))
        return lines
    }

    @Test fun emphasisLastLineInSameWhiteBubbleJoins() {
        val blocks = emphasisBubble()
        val c = Canvas(460, 420, art)
        c.rect(40, 16, 410, blocks.last().bounds.bottom + 28, white, dark)
        val groups = ComicBubbleGrouper.group(blocks, false, regions = regions(c, blocks))
        assertEquals(groups.joinToString(" | ") { it.sourceText }, 1, groups.size)
        assertTrue(groups.single().sourceText.contains("SOME NOBLE FAMILY!"))
        assertEquals(5, groups.single().lineBoxesPx.size)
        assertTrue(groups.single().boundsPx.bottom >= blocks.last().bounds.bottom)
    }

    @Test fun emphasisLineStillJoinsWithoutRegionInfo() {
        val blocks = emphasisBubble()
        val groups = ComicBubbleGrouper.group(blocks, false)
        assertEquals(groups.joinToString(" | ") { it.sourceText }, 1, groups.size)
        assertTrue(groups.single().sourceText.contains("SOME NOBLE FAMILY!"))
    }

    @Test fun separateBubblesStaySeparate() {
        val upper = emphasisBubble()
        val lowerTop = upper.last().bounds.bottom + 70
        val lower = listOf(
            ComicOcrBlock("ANOTHER BUBBLE", ComicRect(90, lowerTop, 340, lowerTop + 40)),
            ComicOcrBlock("STAYS APART", ComicRect(100, lowerTop + 50, 330, lowerTop + 90)),
        )
        val blocks = upper + lower
        val c = Canvas(460, lowerTop + 160, art)
        c.rect(40, 16, 410, upper.last().bounds.bottom + 24, white, dark)
        c.rect(40, lowerTop - 20, 410, lowerTop + 120, white, dark)
        val groups = ComicBubbleGrouper.group(blocks, false, regions = regions(c, blocks))
        assertEquals(groups.joinToString(" | ") { it.sourceText }, 2, groups.size)
        assertTrue(groups.any { it.sourceText.contains("SOME NOBLE FAMILY!") && !it.sourceText.contains("ANOTHER") })
        assertTrue(groups.any { it.sourceText.contains("ANOTHER BUBBLE") && !it.sourceText.contains("SOME NOBLE") })
    }

    @Test fun loneEmphasisShoutIsNotSoundEffect() {
        val box = ComicRect(110, 260, 330, 318)
        assertFalse(ComicBubbleMatch.isFx("SOME NOBLE FAMILY!", box))
    }
}
