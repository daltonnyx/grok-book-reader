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
    fun sideBySideBubblesSeparatedByCurvedBubbleOutlineDoNotMerge() {
        val canvas = Canvas(400, 300, white)
        // Curved speech-bubble wall shifting by 1-2px across the vertical overlap of the two lines.
        for (y in 90 until 140) {
            val offset = ((y - 112) * (y - 112)) / 80
            val x = 198 + offset.coerceAtMost(3)
            canvas.fill(x, y, x + 2, y + 1, black)
        }
        val left = block("Hold", 120, 100, 190, 124)
        val right = block("on!", 210, 100, 280, 124)
        assertThat(canvas.checker()(left.bounds, right.bounds)).isTrue()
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

    @Test
    fun fourLineWhiteBubbleWithBlackTextAndEdgeProtrusionsMergesIntoOne() {
        val canvas = Canvas(400, 400, white)
        val lines = listOf(
            block("BUT REALLY", 100, 80, 240, 104),
            block("HIKARI IS", 104, 112, 236, 136),
            block("MUCH MORE", 100, 144, 240, 168),
            block("MY TYPE!", 108, 176, 232, 200),
        )
        // Draw solid black text ink inside every line box, plus descender/ascender ink protruding
        // 1-2px into the gap edges (and a couple of stray 3px descender strokes).
        for (line in lines) {
            val b = line.bounds
            canvas.fill(b.left + 4, b.top + 3, b.right - 4, b.bottom - 3, black)
            // Descenders protruding 2px past bottom edge across the whole width
            canvas.fill(b.left + 10, b.bottom, b.right - 10, b.bottom + 2, black)
            // Ascenders protruding 2px above top edge across the whole width
            canvas.fill(b.left + 10, b.top - 2, b.right - 10, b.top, black)
            // Isolated 3px descender stroke (e.g. a 'g' or 'y')
            canvas.fill(b.left + 30, b.bottom, b.left + 36, b.bottom + 3, black)
        }
        val bubbles = ComicBubbleGrouper.group(lines, rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(1)
        assertThat(bubbles[0].sourceText).isEqualTo("BUT REALLY HIKARI IS MUCH MORE MY TYPE!")
    }

    @Test
    fun fourLineBlackBubbleWithWhiteTextMergesIntoOne() {
        val canvas = Canvas(400, 400, black)
        val lines = listOf(
            block("I WILL", 100, 80, 220, 104),
            block("NEVER", 104, 112, 216, 136),
            block("FORGIVE", 98, 144, 222, 168),
            block("YOU!", 112, 176, 208, 200),
        )
        for (line in lines) {
            val b = line.bounds
            canvas.fill(b.left + 4, b.top + 3, b.right - 4, b.bottom - 3, white)
            canvas.fill(b.left + 12, b.bottom, b.right - 12, b.bottom + 2, white)
            canvas.fill(b.left + 12, b.top - 2, b.right - 12, b.top, white)
        }
        val bubbles = ComicBubbleGrouper.group(lines, rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(1)
        assertThat(bubbles[0].sourceText).isEqualTo("I WILL NEVER FORGIVE YOU!")
    }

    @Test
    fun twoStackedThreeLineBubblesSeparatedByFourPxBlackBorderGroupIntoExactTwo() {
        val canvas = Canvas(400, 450, white)
        val bubble1Lines = listOf(
            block("FIRST BUBBLE", 100, 60, 240, 84),
            block("SECOND LINE", 102, 92, 238, 116),
            block("THIRD LINE", 104, 124, 236, 148),
        )
        // 4px black horizontal border between bubble 1 (bottom=148) and bubble 2 (top=162)
        canvas.fill(60, 153, 300, 157, black)
        val bubble2Lines = listOf(
            block("NEXT BUBBLE", 100, 162, 240, 186),
            block("MIDDLE LINE", 102, 194, 238, 218),
            block("FINAL LINE", 104, 226, 236, 250),
        )
        val allLines = bubble1Lines + bubble2Lines
        for (line in allLines) {
            val b = line.bounds
            canvas.fill(b.left + 4, b.top + 3, b.right - 4, b.bottom - 3, black)
        }
        val bubbles = ComicBubbleGrouper.group(allLines, rightToLeft = false, hasBoundaryBetween = canvas.checker())
        assertThat(bubbles).hasSize(2)
        assertThat(bubbles[0].sourceText).isEqualTo("FIRST BUBBLE SECOND LINE THIRD LINE")
        assertThat(bubbles[1].sourceText).isEqualTo("NEXT BUBBLE MIDDLE LINE FINAL LINE")
    }
}
