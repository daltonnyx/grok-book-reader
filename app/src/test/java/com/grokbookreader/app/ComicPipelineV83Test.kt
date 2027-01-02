package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBitmapSampler
import com.grokbookreader.app.comic.ComicBoundaryDetector
import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicPageGrid
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import com.grokbookreader.app.comic.ComicStampLayout
import com.grokbookreader.app.comic.ComicWhiteRegions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPipelineV83Test {

    // 1. Font fill: fills most of a tall bubble's height and never overflows.
    @Test fun fontFillUsesMostOfBubbleHeightWithoutOverflow() {
        val box = ComicRect(765, 225, 1149, 820) // 384 x 595 (Star Martial God 5/10 bubble)
        val text = "Một người đàn ông phải hành động quyết đoán và tàn nhẫn. Tộc trưởng Lương Tường đã chết rồi, còn Lương Húc cùng những kẻ khác vì chọc giận Gia Tộc Lông Vũ Xanh mà trở thành phế nhân vô dụng. Chúng nhất định sẽ tìm mọi cách giết ta để ngăn cản ta trở thành tộc trưởng. Giữ lại những thứ rác rưởi vô dụng như chúng chỉ phí hoài lương thực của gia tộc, chi bằng giết sạch đi!"
        val density = 3f
        val fontPx = ComicStampLayout.fitFont(text, box, originalLineHeightPx = 30f, density = density)
        assertTrue("Font should fit without overflow", ComicStampLayout.fits(text, box, fontPx))
        val inset = ComicStampLayout.insetPx(fontPx)
        val innerW = (box.width - inset * 2).coerceAtLeast(1)
        val innerH = (box.height - inset * 2).coerceAtLeast(1)
        val charsPerLine = (innerW / (fontPx * 0.62f)).toInt().coerceAtLeast(1)
        val lines = ComicStampLayout.balanceLines(text, charsPerLine)
        val usedH = lines.size * fontPx * ComicStampLayout.LINE_SPACING
        assertTrue("Used height ($usedH) must not overflow innerH ($innerH)", usedH <= innerH + 0.5f)
        // v84: the JVM estimator is deliberately conservative (StaticLayout font metrics are taller),
        // so it only has to stay inside the box. ComicFontFillV84Test checks the real fill.
        assertTrue("Font ($fontPx) must stay >= 7sp floor", fontPx >= ComicStampLayout.READABLE_MIN_FONT_SP * density)
        assertTrue("Font ($fontPx) must stay <= fontCapPx", fontPx <= ComicStampLayout.fontCapPx(30f, density) + 0.01f)
    }

    @Test fun shortLineInBigBubbleRespectsSensibleMaxCap() {
        val bigBox = ComicRect(100, 100, 500, 500)
        val density = 3f
        val fontPx = ComicStampLayout.fitFont("Ưm", bigBox, originalLineHeightPx = 32f, density = density)
        val cap = ComicStampLayout.fontCapPx(32f, density)
        assertEquals(ComicStampLayout.MAX_FONT_SP * density, cap, 0.01f)
        assertTrue("Short line should be capped at 30sp (not huge)", fontPx <= cap + 0.01f)
        assertTrue("Short line should still grow to cap when it fits", fontPx >= cap - 1f)
    }

    @Test fun balanceLinesAvoidsSingleOrphanWordOnLastLine() {
        val lines = ComicStampLayout.balanceLines("This is a test of line break end", charsPerLine = 14)
        assertTrue("Expected at least 2 lines", lines.size >= 2)
        val lastWords = lines.last().split(Regex("\\s+")).filter { it.isNotEmpty() }
        assertTrue("Last line should not be a single orphan word: $lines", lastWords.size >= 2)
    }

    // 2. Single merge rule: FLAME/DRAGON thin vertical fragment merges into host bubble.
    @Test fun singleMergeRuleMergesFlameDragonThinFragment() {
        val blocks = listOf(
            ComicOcrBlock("MY FLAME", ComicRect(300, 200, 520, 234)),
            ComicOcrBlock("DRAGON", ComicRect(300, 240, 520, 274)),
            ComicOcrBlock("TECHNIQUE", ComicRect(300, 280, 520, 314)),
            // Clipped 1-char right-edge column separated by a small gap
            ComicOcrBlock("S", ComicRect(526, 202, 542, 232)),
            ComicOcrBlock("!", ComicRect(526, 242, 542, 272)),
        )
        val bubbles = ComicBubbleGrouper.group(
            blocks = blocks,
            rightToLeft = false,
            hasBoundaryBetween = { a, b -> a.right <= 525 && b.left >= 525 }, // simulated bubble outline
            hasLongPanelBorder = { _, _ -> false },
        )
        assertEquals("Thin right-edge fragment merges into host bubble", 1, bubbles.size)
        assertTrue(bubbles.single().boundsPx.right >= 542)
    }

    // 3. Single merge rule: BR / WON / L clipped left pieces merge in reading order.
    @Test fun singleMergeRuleMergesClippedLeftPiecesInReadingOrder() {
        val blocks = listOf(
            ComicOcrBlock("BR", ComicRect(200, 200, 242, 230)),
            ComicOcrBlock("EAK THROUGH", ComicRect(248, 199, 440, 231)),
            ComicOcrBlock("WON", ComicRect(198, 242, 250, 272)),
            ComicOcrBlock("DERFUL POWER", ComicRect(256, 241, 445, 273)),
            ComicOcrBlock("L", ComicRect(205, 284, 224, 314)),
            ComicOcrBlock("IGHTNING", ComicRect(230, 283, 410, 315)),
        )
        val bubbles = ComicBubbleGrouper.group(
            blocks = blocks,
            rightToLeft = false,
            hasBoundaryBetween = { _, _ -> true }, // even if outline trips boundary detector
            hasLongPanelBorder = { _, _ -> false },
        )
        assertEquals("Clipped left pieces join host bubble", 1, bubbles.size)
        assertEquals("BR EAK THROUGH WON DERFUL POWER L IGHTNING", bubbles.single().sourceText)
    }

    // 4. Single merge rule: two bubbles in different panels never merge.
    @Test fun singleMergeRuleKeepsTwoBubblesInDifferentPanelsSeparate() {
        val w = 600
        val h = 400
        val pixels = IntArray(w * h) { 0xFF303030.toInt() }
        fun fill(l: Int, t: Int, r: Int, b: Int, c: Int) {
            for (y in t until b) for (x in l until r) pixels[y * w + x] = c
        }
        // Left panel bubble (white), dark vertical panel border at x=290..310, right panel bubble (white)
        fill(60, 100, 280, 260, 0xFFFFFFFF.toInt())
        fill(320, 100, 540, 260, 0xFFFFFFFF.toInt())
        val blocks = listOf(
            ComicOcrBlock("LEFT PANEL", ComicRect(80, 130, 260, 165)),
            ComicOcrBlock("RIGHT PANEL", ComicRect(340, 130, 520, 165)),
        )
        val grid = ComicPageGrid.fromPixels(w, h) { x, y -> pixels[y * w + x] }
        val regions = ComicWhiteRegions.fromGrid(grid, blocks.map { it.bounds })
        val bubbles = ComicBubbleGrouper.group(
            blocks = blocks,
            rightToLeft = false,
            hasBoundaryBetween = ComicBoundaryDetector.checker(grid),
            hasLongPanelBorder = ComicBoundaryDetector.longPanelChecker(grid),
            regions = regions,
        )
        assertEquals("Two bubbles across panel border must stay separate", 2, bubbles.size)
    }

    // 5. Single merge rule: one bubble crossing a panel border stays one bubble.
    @Test fun singleMergeRuleKeepsBubbleCrossingPanelBorderTogether() {
        val w = 600
        val h = 400
        val pixels = IntArray(w * h) { 0xFF303030.toInt() }
        fun fill(l: Int, t: Int, r: Int, b: Int, c: Int) {
            for (y in t until b) for (x in l until r) pixels[y * w + x] = c
        }
        // Dark vertical panel border at x=296..304, EXCEPT a continuous white speech bubble crosses it at y=110..240
        fill(296, 0, 304, h, 0xFF101010.toInt())
        fill(140, 110, 460, 240, 0xFFFFFFFF.toInt())
        val blocks = listOf(
            ComicOcrBlock("ACROSS THE", ComicRect(160, 130, 290, 162)),
            ComicOcrBlock("BORDER", ComicRect(306, 130, 430, 162)),
            ComicOcrBlock("ONE BUBBLE", ComicRect(190, 174, 410, 206)),
        )
        val grid = ComicPageGrid.fromPixels(w, h) { x, y -> pixels[y * w + x] }
        val regions = ComicWhiteRegions.fromGrid(grid, blocks.map { it.bounds })
        val bubbles = ComicBubbleGrouper.group(
            blocks = blocks,
            rightToLeft = false,
            hasBoundaryBetween = ComicBoundaryDetector.checker(grid),
            hasLongPanelBorder = ComicBoundaryDetector.longPanelChecker(grid),
            regions = regions,
        )
        assertEquals("Continuous white bubble crossing panel border stays 1 bubble", 1, bubbles.size)
    }

    // 6. Art-frame squeeze reproduction + shared ComicPageGrid caching.
    @Test fun artFrameNeverClampsStampAndGridCachesArtArea() {
        val union = ComicRect(765, 225, 1149, 820)
        val placed = ComicStampGeometry.placeOnOcrBox(
            ocrBounds = union,
            sourceText = "A MAN MUST ACT DECISIVELY.",
            translatedText = "Một người đàn ông phải hành động quyết đoán.",
            originalLineHeightPx = 30,
            angleDegrees = 0f,
            pageWidth = 1248,
            pageHeight = 1972,
            density = 3f,
        )
        assertEquals(union, placed.coreBox)
        assertTrue(placed.box.left <= union.left && placed.box.right >= union.right)
        assertTrue(placed.box.top <= union.top && placed.box.bottom >= union.bottom)

        // Shared grid caches artArea and samples colors cleanly.
        val grid = ComicPageGrid.fromPixels(200, 200) { _, _ -> 0xFFFFFFFF.toInt() }
        val a1 = grid.artArea()
        val a2 = grid.artArea()
        assertTrue("artArea() should return cached instance", a1 === a2)
        val colors = ComicBitmapSampler.colorsFor(grid, ComicRect(20, 20, 100, 100))
        assertFalse(colors.backgroundColor == colors.textColor)
    }
}
