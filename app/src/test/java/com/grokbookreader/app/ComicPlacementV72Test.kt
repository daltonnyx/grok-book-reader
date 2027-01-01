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
    @Test fun clippedLeftEdgeFragmentExpandsIntoConfirmedWhiteSpeechBubble() {
        val pageW = 1848
        val pageH = 2448
        val art = ComicPageArt.ArtArea(ComicRect(140, 60, 1710, 2380), detected = true)
        val whiteOval = ComicRect(1050, 790, 1660, 1260)
        // Thin fragment along left edge of the big speech bubble
        val fragment = ComicRect(1065, 840, 1155, 1210)
        val text = "Hạ Vũ Ninh ơi Hạ Vũ Ninh, đồ ngốc. Trong lòng cậu rõ ràng không muốn huynh ấy đi tìm Tuyết Vân một mình. Sao cậu cứ phải cao thượng như vậy? Không thể ích kỷ hơn một chút sao?"

        val interior = ComicStampGeometry.detectBubbleInterior(
            seed = fragment,
            width = pageW,
            height = pageH,
            artBounds = art.bounds,
            neighbors = emptyList(),
            pixelAt = { x, y ->
                if (x in whiteOval.left..whiteOval.right && y in whiteOval.top..whiteOval.bottom) 0xFFFFFF else 0x202020
            },
        )
        assertNotNull(interior)
        assertTrue("Flood fill discovers full white oval width", interior!!.width >= 500)

        val placed = ComicStampGeometry.computeStampBox(
            ocrBounds = fragment,
            sourceText = "XIA YUNING OH XIA YUNING, YOU IDIOT.",
            translatedText = text,
            originalLineHeightPx = 30,
            angleDegrees = 0f,
            pageWidth = pageW,
            pageHeight = pageH,
            artArea = art,
            bubbleInterior = interior,
            density = 2f,
        )
        assertTrue("Stamp expands across the white speech bubble instead of staying a 90px sliver (width=" + placed.box.width + ")", placed.box.width >= 200)
        assertTrue("Font stays readable without overflowing", placed.fontSizePx >= 16f)
        assertTrue("Stamp stays inside white bubble bottom (never overflows onto THUMP panel)", placed.box.bottom <= whiteOval.bottom + 8)
        assertTrue("Stamp stays inside white bubble right", placed.box.right <= whiteOval.right + 8)
    }

    // 2. SFX "THUMP" must never break mid-word into "THU / MP".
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
        val placed = ComicStampGeometry.computeStampBox(
            ocrBounds = ocrUnion,
            sourceText = bubbles.single().sourceText,
            translatedText = "Hừm. Chỗ này chắc là đủ rồi.",
            originalLineHeightPx = bubbles.single().originalLineHeightPx,
            angleDegrees = 0f,
            pageWidth = 1848,
            pageHeight = 2448,
            artArea = art,
            // Even if a narrower interior were supplied, OCR union remains a hard floor.
            bubbleInterior = ComicRect(920, 1840, 1100, 2040),
            density = 2f,
        )
        assertTrue("Stamp left <= OCR union left", placed.box.left <= ocrUnion.left)
        assertTrue("Stamp right >= OCR union right (no ERE/LD/OD/GH left visible)", placed.box.right >= ocrUnion.right)
        assertTrue("Stamp top <= OCR union top", placed.box.top <= ocrUnion.top)
        assertTrue("Stamp bottom >= OCR union bottom", placed.box.bottom >= ocrUnion.bottom)
    }
}
