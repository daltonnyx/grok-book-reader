package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampLayout
import com.grokbookreader.app.comic.ComicVisionExtra
import com.grokbookreader.app.comic.ComicVisionExtraMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPageArtV64Test {
    // Layout of the reported page (1248x1972): outer frame x 67..1179, y 160..1828.
    private val w = 1248
    private val h = 1972

    private fun lum(x: Int, y: Int): Int {
        val onVertical = (x in 67..69 || x in 1177..1179) && y in 160..1828
        val onHorizontal = (y in 160..162 || y in 1826..1828) && x in 67..1179
        val gutter = y in 629..631 && x in 67..1179
        // Watermark: light grey strokes above the frame.
        val watermark = y in 130..156 && x in 160..1100 && (x / 7) % 3 == 0
        return when {
            onVertical || onHorizontal || gutter -> 20
            watermark -> 210
            else -> 250
        }
    }

    private val art = ComicPageArt.detect(w, h, ::lum)

    private fun block(text: String, l: Int, t: Int, r: Int, b: Int) = ComicOcrBlock(text, ComicRect(l, t, r, b))

    private val watermark = block("最快更新、正版授权、极速无广告，追漫画就上 manhuatai.com", 160, 128, 1100, 158)
    private val leftTop = block("APOLOGIES, VICE-PRINCIPAL HE...", 520, 250, 720, 420)
    private val rightTop1 = block("...THE ONES I'VE", 800, 190, 1010, 225)
    private val rightTop2 = block("OFFENDED THIS", 800, 232, 1010, 267)
    private val rightTop3 = block("TIME ARE IN THE", 800, 274, 1010, 309)

    @Test fun detectsPageArtFrame() {
        assertTrue(art.detected)
        assertTrue(art.bounds.top in 155..166)
        assertTrue(art.bounds.left in 64..70)
        assertTrue(art.bounds.bottom in 1824..1832)
    }

    @Test fun watermarkAboveTopRightBubbleIsExcludedAndBubbleStaysNarrow() {
        val blocks = listOf(watermark, leftTop, rightTop1, rightTop2, rightTop3)
        val kept = ComicPageArt.filter(blocks, art)
        assertFalse(kept.contains(watermark))
        assertEquals(4, kept.size)
        val bubbles = ComicBubbleGrouper.group(kept, rightToLeft = false)
        assertEquals(2, bubbles.size)
        val right = bubbles.first { it.sourceText.contains("OFFENDED") }
        assertTrue(right.boundsPx.top >= art.bounds.top)
        assertTrue(right.boundsPx.left >= 780)
        assertTrue(right.boundsPx.width < 300)
        assertFalse(right.sourceText.contains("manhuatai"))
    }

    @Test fun watermarkWouldHaveStretchedTheBubbleWithoutFiltering() {
        // Documents the v63 failure: the wide watermark line stacked onto the top-right bubble.
        val joined = ComicBubbleGrouper.sameBubble(watermark, rightTop1)
        val bubbles = ComicBubbleGrouper.group(listOf(watermark, rightTop1, rightTop2, rightTop3), rightToLeft = false)
        val widest = bubbles.maxOf { it.boundsPx.width }
        assertTrue(!joined || widest < 400)
    }

    @Test fun bottomCreditsAndPageNumberAreExcluded() {
        val credits = listOf(
            block("CASVAL-SUBS", 60, 1836, 260, 1866),
            block("This image is hosted at mangafox.com, we take no credit for the creation or editing of this image.", 120, 1840, 1120, 1870),
            block("All credit goes to the appropriate parties involved in the creation or editing of this image.", 160, 1878, 1080, 1904),
            block("7/10", 580, 1900, 660, 1960),
            block("If you want to download the higher quality image, please visit the scanlator web site.", 150, 1910, 1100, 1936),
        )
        credits.forEach { assertTrue(it.text, ComicPageArt.isNonTranslatable(it, art)) }
        assertTrue(ComicPageArt.isMarginText("7/10"))
        assertFalse(ComicPageArt.isMarginText("I HAVE 7 APPLES"))
        assertFalse(ComicPageArt.isMarginText("HOW ABOUT THIS"))
    }

    @Test fun noMergingAcrossPanels() {
        // Two stacked lines close together but in different panels, separated by the gutter at y 629.
        val upper = block("SEE YOU", 200, 560, 400, 600)
        val lower = block("TOMORROW", 200, 650, 400, 690)
        val boundary: (ComicRect, ComicRect) -> Boolean = { a, b ->
            val top = minOf(a.bottom, b.bottom)
            val bottom = maxOf(a.top, b.top)
            top <= 629 && bottom >= 631
        }
        val bubbles = ComicBubbleGrouper.group(listOf(upper, lower), rightToLeft = false, hasBoundaryBetween = boundary)
        assertEquals(2, bubbles.size)
    }

    @Test fun areaRatioGuardRejectsWideStrayLine() {
        val wide = block("SOME WIDE LINE OF TEXT HERE", 100, 150, 1100, 180)
        val narrow = block("HELLO", 800, 190, 1000, 225)
        assertFalse(ComicBubbleGrouper.sameBubble(wide, narrow))
        val line1 = block("HELLO THERE", 800, 190, 1000, 225)
        val line2 = block("MY FRIEND", 810, 232, 990, 267)
        assertTrue(ComicBubbleGrouper.sameBubble(line1, line2))
    }

    @Test fun oversizedVisionBoxIsRejectedAndStampDoesNotGrowPastCover() {
        val huge = ComicVisionExtra(ComicRect(0, 0, 1000, 500), "watermark", "x")
        val accepted = ComicVisionExtraMapper.acceptedExtras(listOf(huge), 0, 0, w, h, emptyList())
        assertTrue(accepted.isEmpty())
        val bounds = ComicRect(800, 190, 1010, 420)
        val plan = ComicStampLayout.plan(
            bounds = bounds,
            translatedText = "Những người con đắc tội lần này đều ở Bắc Vệ Chúa phủ. Ngài có thể giúp con nói chuyện với họ không? ".repeat(3),
            originalLineHeightPx = 30,
            screenWidth = w,
            screenHeight = h,
            padHPx = 8,
            padVPx = 6,
            density = 1f,
        )
        assertEquals(plan.coverBox, plan.box)
    }

    @Test fun outsideArtUsesCentre() {
        assertTrue(ComicPageArt.isOutsideArt(watermark.bounds, art))
        assertFalse(ComicPageArt.isOutsideArt(rightTop1.bounds, art))
    }
}
