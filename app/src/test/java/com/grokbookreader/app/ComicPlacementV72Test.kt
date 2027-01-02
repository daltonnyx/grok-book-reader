package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicOcrMerger
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import com.grokbookreader.app.comic.ComicStampLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPlacementV72Test {

    // 1. Star Martial God p3/9: big white speech bubble starting from a thin left-edge fragment expands into its white interior.
    @Test fun sfxThumpShrinksFontInsteadOfBreakingMidWord() {
        val box = ComicRect(920, 1400, 1080, 1520) // 160px wide
        val font = ComicStampLayout.largestFittingFont(
            text = "THUMP",
            box = box,
            minPx = 12f,
            maxPx = 90f,
        )
        assertNotNull(font)
        // Verify all 5 chars of "THUMP" fit on a single line at the chosen font size.
        val inset = (font!! * 0.28f).toInt().coerceAtLeast(2)
        val availWidth = (box.width - inset * 2).coerceAtLeast(1)
        val charsPerLine = (availWidth / (font * 0.56f)).toInt()
        assertTrue("Entire word THUMP fits on one line (charsPerLine=$charsPerLine)", charsPerLine >= "THUMP".length)
    }

    // 3. "HMM. HERE SHOULD BE GOOD ENOUGH." split across left/right OCR tile seam merges and covers full OCR union.
    @Test fun tileSplitBubbleMergesAndStampNeverShrinksBelowOcrUnion() {
        val leftTileHalf = listOf(
            ComicOcrBlock("HMM. H", ComicRect(920, 1850, 1060, 1886)),
            ComicOcrBlock("SHOU", ComicRect(925, 1898, 1060, 1934)),
            ComicOcrBlock("GO", ComicRect(935, 1946, 1060, 1982)),
            ComicOcrBlock("ENOU", ComicRect(935, 1994, 1060, 2030)),
        )
        val rightTileHalf = listOf(
            ComicOcrBlock("HERE", ComicRect(1030, 1850, 1210, 1886)),
            ComicOcrBlock("SHOULD", ComicRect(1030, 1898, 1215, 1934)),
            ComicOcrBlock("GOOD", ComicRect(1030, 1946, 1210, 1982)),
            ComicOcrBlock("ENOUGH.", ComicRect(1030, 1994, 1220, 2030)),
        )
        val mergedBlocks = ComicOcrMerger.merge(leftTileHalf, rightTileHalf)
        val bubbles = ComicBubbleGrouper.group(mergedBlocks, rightToLeft = false)
        assertEquals("Both tile halves merge into one bubble", 1, bubbles.size)
        val ocrUnion = bubbles.single().boundsPx
        assertTrue("OCR union covers right edge of ENOUGH.", ocrUnion.right >= 1220)
        assertTrue("OCR union covers left edge of HMM.", ocrUnion.left <= 920)

        val art = ComicPageArt.ArtArea(ComicRect(140, 60, 1710, 2380), detected = true)
        val placed = ComicStampGeometry.placeOnOcrBox(
            ocrBounds = ocrUnion,
            sourceText = bubbles.single().sourceText,
            translatedText = "Hừm. Chỗ này chắc là đủ rồi.",
            originalLineHeightPx = bubbles.single().originalLineHeightPx,
            angleDegrees = 0f,
            pageWidth = 1848,
            pageHeight = 2448,
            density = 2f,
        )
        assertTrue("Stamp left <= OCR union left", placed.box.left <= ocrUnion.left)
        assertTrue("Stamp right >= OCR union right (no ERE/LD/OD/GH left visible)", placed.box.right >= ocrUnion.right)
        assertTrue("Stamp top <= OCR union top", placed.box.top <= ocrUnion.top)
        assertTrue("Stamp bottom >= OCR union bottom", placed.box.bottom >= ocrUnion.bottom)
    }
}
