package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicBoundaryDetector
import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import org.junit.Test

class ComicBoundaryDetectorTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    /** Tiny synthetic screenshot: a flat background plus filled rectangles. */
    private class Canvas(val width: Int, val height: Int, background: Int) {
        val pixels = IntArray(width * height) { background }
        fun fill(left: Int, top: Int, right: Int, bottom: Int, color: Int) {
            for (y in top until bottom) for (x in left until right) pixels[y * width + x] = color
        }
        fun pixelAt(x: Int, y: Int): Int = pixels[y * width + x]
        fun checker(): (ComicRect, ComicRect) -> Boolean =
            { a, b -> ComicBoundaryDetector.hasBoundaryBetween(a, b, width, height, ::pixelAt) }
    }

    private fun block(text: String, left: Int, top: Int, right: Int, bottom: Int) =
        ComicOcrBlock(text, ComicRect(left, top, right, bottom))

    @Test
    fun sideBySideBubblesSeparatedByVerticalPanelBorderDoNotMerge() {
        val canvas = Canvas(400, 300, white)
        canvas.fill(198, 0, 202, 300, black) // vertical panel border
        val left = block("Are you", 120, 100, 190, 124)
        val right = block("sure?", 210, 100, 280, 124)
        // Geometry alone would merge these (gap 20 <= 1.15 * 24).
        assertThat(ComicBubbleGrouper.group(listOf(left, right), rightToLeft = false)).hasSize(1)
        assertThat(canvas.checker()(left.bounds, right.bounds)).isTrue()
        val bubbles = ComicBubbleGrouper.group(listOf(left, right), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(2)
        assertThat(bubbles.map { it.sourceText }).containsExactly("Are you", "sure?")
    }

    @Test
    fun sideBySideBubblesSeparatedByBubbleOutlinesDoNotMerge() {
        val canvas = Canvas(400, 300, white)
        canvas.fill(192, 70, 195, 160, black) // right outline of left bubble
        canvas.fill(205, 70, 208, 160, black) // left outline of right bubble
        val left = block("Hey", 120, 100, 188, 124)
        val right = block("Wait", 212, 100, 280, 124)
        val bubbles = ComicBubbleGrouper.group(listOf(left, right), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(2)
    }

    @Test
    fun stackedBubblesSeparatedByHorizontalPanelBorderDoNotMerge() {
        val canvas = Canvas(400, 300, white)
        canvas.fill(0, 128, 400, 132, black) // horizontal panel border
        val top = block("Top panel line", 100, 100, 240, 124)
        val bottom = block("Bottom panel line", 100, 136, 240, 160)
        assertThat(ComicBubbleGrouper.group(listOf(top, bottom), rightToLeft = false)).hasSize(1)
        assertThat(canvas.checker()(top.bounds, bottom.bounds)).isTrue()
        val bubbles = ComicBubbleGrouper.group(listOf(top, bottom), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(2)
    }

    @Test
    fun stackedNarrationBoxesSeparatedByBoxEdgesDoNotMerge() {
        val canvas = Canvas(400, 300, white)
        canvas.fill(80, 126, 260, 128, black)
        canvas.fill(80, 133, 260, 135, black)
        val top = block("LATER THAT DAY", 100, 100, 240, 124)
        val bottom = block("AT THE STATION", 100, 137, 240, 161)
        val bubbles = ComicBubbleGrouper.group(listOf(top, bottom), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(2)
    }

    @Test
    fun linesStackedInsideSameWhiteBubbleStillMerge() {
        val canvas = Canvas(400, 300, white)
        val top = block("Hello", 100, 100, 200, 124)
        val bottom = block("there", 105, 130, 195, 154)
        assertThat(canvas.checker()(top.bounds, bottom.bounds)).isFalse()
        val bubbles = ComicBubbleGrouper.group(listOf(top, bottom), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(1)
        assertThat(bubbles[0].sourceText).isEqualTo("Hello there")
    }

    @Test
    fun linesStackedInsideSolidBlackBubbleWithWhiteTextStillMerge() {
        val canvas = Canvas(400, 300, black)
        // White glyphs inside each line box; the gap between the lines stays uniformly dark.
        canvas.fill(110, 106, 190, 118, white)
        canvas.fill(112, 136, 188, 148, white)
        val top = block("WHO", 100, 100, 200, 124)
        val bottom = block("ARE YOU", 105, 130, 195, 154)
        assertThat(canvas.checker()(top.bounds, bottom.bounds)).isFalse()
        val bubbles = ComicBubbleGrouper.group(listOf(top, bottom), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(1)
    }

    @Test
    fun darkBubblesSeparatedByWhiteOutlineDoNotMerge() {
        val canvas = Canvas(400, 300, black)
        canvas.fill(198, 60, 202, 170, white) // white outline between two dark bubbles
        val left = block("NO", 120, 100, 190, 124)
        val right = block("YES", 210, 100, 280, 124)
        assertThat(canvas.checker()(left.bounds, right.bounds)).isTrue()
        val bubbles = ComicBubbleGrouper.group(listOf(left, right), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(2)
    }

    @Test
    fun transitiveMergeCannotBridgeAcrossABorder() {
        val canvas = Canvas(400, 400, white)
        canvas.fill(0, 150, 400, 154, black)
        // A and B stack inside the top panel; C is in the bottom panel under B.
        val a = block("First", 100, 90, 220, 114)
        val b = block("second", 100, 120, 220, 144)
        val c = block("Third panel", 100, 160, 220, 184)
        val bubbles = ComicBubbleGrouper.group(listOf(a, b, c), rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(2)
        assertThat(bubbles[0].sourceText).isEqualTo("First second")
        assertThat(bubbles[1].sourceText).isEqualTo("Third panel")
    }

    @Test
    fun sideBySideBubblesWithWideWhiteGapDoNotMergeWithoutBitmapCheck() {
        val left = block("Hello", 40, 100, 140, 122) // glyph height 22, 1.15x = 25
        val right = block("World", 175, 100, 275, 122) // gap 35
        val bubbles = ComicBubbleGrouper.group(listOf(left, right), rightToLeft = false)
        assertThat(bubbles).hasSize(2)
    }

    @Test
    fun sideBySideFragmentsOfOneLineWithSmallGapStillMerge() {
        val left = block("Good", 40, 100, 100, 124)
        val right = block("morning", 112, 100, 200, 124) // gap 12 <= 1.15 * 24
        val bubbles = ComicBubbleGrouper.group(listOf(left, right), rightToLeft = false)
        assertThat(bubbles).hasSize(1)
    }
}
