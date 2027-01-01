package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import com.grokbookreader.app.comic.ComicStampLayout
import com.grokbookreader.app.translation.LanguageMismatchCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPlacementV70Test {

    // 1. Star Martial God p10/10: tall narrow right-side bubble in a 3-panel row must stay inside its bubble & panel.
    @Test fun tallNarrowRightBubbleStaysInsideBubbleAndPanel() {
        val pageW = 1848
        val pageH = 2448
        val art = ComicPageArt.ArtArea(ComicRect(140, 60, 1710, 2380), detected = true)
        val panelLeft = 1365
        val panelRight = 1710
        val bubbleWhite = ComicRect(1465, 845, 1698, 1215)
        val ocrBox = ComicRect(1495, 875, 1675, 1175)
        val otherBubbleInMiddlePanel = ComicRect(640, 620, 1020, 860)
        val src = "THREE THOUSAND? HAHAHA! BROTHER LIANG, I'LL TAKE MY LEAVE NOW!"

        val interior = ComicStampGeometry.detectBubbleInterior(
            seed = ocrBox,
            width = pageW,
            height = pageH,
            artBounds = art.bounds,
            neighbors = listOf(otherBubbleInMiddlePanel),
            pixelAt = { x, y ->
                if (x in bubbleWhite.left..bubbleWhite.right && y in bubbleWhite.top..bubbleWhite.bottom) {
                    0xFFFFFF
                } else {
                    0x202020
                }
            },
        )
        assertNotNull(interior)
        assertTrue("Interior left stayed inside panel", interior!!.left >= panelLeft)
        assertTrue("Interior right stayed inside panel", interior.right <= panelRight)

        val placed = ComicStampGeometry.computeStampBox(
            ocrBounds = ocrBox,
            sourceText = src,
            translatedText = "Ba ngàn? Haha ha! Huynh đệ Lương, ta cáo từ trước đây!",
            originalLineHeightPx = 30,
            angleDegrees = 0f,
            pageWidth = pageW,
            pageHeight = pageH,
            artArea = art,
            bubbleInterior = interior,
            neighborBounds = listOf(otherBubbleInMiddlePanel),
            density = 2f,
        )
        assertTrue("Stamp must not cross left panel gutter", placed.box.left >= panelLeft)
        assertTrue("Stamp must stay inside right panel edge", placed.box.right <= panelRight)
        assertTrue("Stamp must stay narrow, not page-wide", placed.box.width < 320)
        assertTrue("Stamp must cover all OCR bounds", placed.box.left <= ocrBox.left && placed.box.right >= ocrBox.right)
        assertTrue("Stamp must cover OCR height", placed.box.top <= ocrBox.top && placed.box.bottom >= ocrBox.bottom)
        assertEquals("Never overlaps middle panel bubble", 0, placed.box.intersectionArea(otherBubbleInMiddlePanel))
        assertFalse("English tall bubble stays upright", ComicStampGeometry.allowRotation(src, placed.box, 0f))
    }

    // 2. Star Martial God p4/9: tall narrow top-left bubble with hyphenated lines + top-right tall bubble.
    @Test fun hyphenatedTallBubbleGroupsAsOneAndNeverCrossesPanelGutter() {
        val pageW = 1848
        val pageH = 2448
        val art = ComicPageArt.ArtArea(ComicRect(140, 60, 1710, 2380), detected = true)
        val leftLines = listOf(
            ComicOcrBlock("IN ALL", ComicRect(220, 260, 390, 294)),
            ComicOcrBlock("THESE YE-", ComicRect(195, 310, 425, 344)),
            ComicOcrBlock("ARS, THERE", ComicRect(185, 360, 440, 394)),
            ComicOcrBlock("HAS NEVER", ComicRect(190, 410, 435, 444)),
            ComicOcrBlock("BEEN A FA-", ComicRect(190, 460, 435, 494)),
            ComicOcrBlock("MILY THAT", ComicRect(195, 510, 430, 544)),
            ComicOcrBlock("HAS DAR-", ComicRect(195, 560, 430, 594)),
            // Slightly larger gap after hyphenated line break (38px on 34px line)
            ComicOcrBlock("ED TO SAY", ComicRect(190, 632, 435, 666)),
            ComicOcrBlock("SOMETHING", ComicRect(185, 682, 440, 716)),
            ComicOcrBlock("LIKE THAT!", ComicRect(190, 732, 435, 766)),
        )
        val rightLines = listOf(
            ComicOcrBlock("SINCE", ComicRect(1380, 540, 1560, 574)),
            ComicOcrBlock("THERE HASN'T", ComicRect(1330, 590, 1610, 624)),
            ComicOcrBlock("BEEN ONE BEF-", ComicRect(1320, 640, 1620, 674)),
            ComicOcrBlock("ORE, THEN OUR", ComicRect(1320, 690, 1620, 724)),
            ComicOcrBlock("AZURE FEATHER", ComicRect(1320, 740, 1620, 774)),
            ComicOcrBlock("CLAN WILL", ComicRect(1340, 790, 1600, 824)),
            ComicOcrBlock("BE THE FIRST.", ComicRect(1340, 840, 1600, 874)),
        )
        val bubbles = ComicBubbleGrouper.group(leftLines + rightLines, rightToLeft = false)
        assertEquals("Both tall bubbles must each group as a single bubble", 2, bubbles.size)
        val leftBubble = bubbles.minBy { it.boundsPx.left }
        val rightBubble = bubbles.maxBy { it.boundsPx.left }

        assertTrue("Hyphenated FAMILY joined", leftBubble.sourceText.contains("FAMILY"))
        assertTrue("Hyphenated DARED joined", leftBubble.sourceText.contains("DARED"))
        assertTrue("Hyphenated BEFORE joined", rightBubble.sourceText.contains("BEFORE"))
        assertTrue("All left OCR lines covered", leftBubble.boundsPx.bottom >= 766 && leftBubble.boundsPx.top <= 260)
        assertTrue("All right OCR lines covered", rightBubble.boundsPx.bottom >= 874 && rightBubble.boundsPx.top <= 540)

        val leftWhite = ComicRect(160, 210, 480, 820)
        val rightWhite = ComicRect(1290, 500, 1660, 920)
        val leftPlaced = ComicStampGeometry.computeStampBox(
            ocrBounds = leftBubble.boundsPx,
            sourceText = leftBubble.sourceText,
            translatedText = "Bao năm nay, chưa từng có tông tộc nào dám nói ra những lời như vậy!",
            originalLineHeightPx = leftBubble.originalLineHeightPx,
            angleDegrees = leftBubble.angleDegrees,
            pageWidth = pageW,
            pageHeight = pageH,
            artArea = art,
            bubbleInterior = leftWhite,
            neighborBounds = listOf(rightBubble.boundsPx),
            density = 2f,
        )
        val rightPlaced = ComicStampGeometry.computeStampBox(
            ocrBounds = rightBubble.boundsPx,
            sourceText = rightBubble.sourceText,
            translatedText = "Vì trước nay chưa từng có, nên tông tộc Thanh Vũ chúng ta sẽ là người đầu tiên.",
            originalLineHeightPx = rightBubble.originalLineHeightPx,
            angleDegrees = rightBubble.angleDegrees,
            pageWidth = pageW,
            pageHeight = pageH,
            artArea = art,
            bubbleInterior = rightWhite,
            neighborBounds = listOf(leftPlaced.box),
            density = 2f,
        )
        val panelGutterX = 924
        assertTrue("Top-left stamp stays left of panel gutter", leftPlaced.box.right < panelGutterX)
        assertTrue("Top-right stamp stays right of panel gutter", rightPlaced.box.left > panelGutterX)
        assertTrue("Top-left stamp covers bottom line ED TO SAY...LIKE THAT!", leftPlaced.box.bottom >= 766)
        assertTrue("Top-right stamp covers top line SINCE", rightPlaced.box.top <= 540)
        assertEquals("No overlap between top-left and top-right stamps", 0, leftPlaced.box.intersectionArea(rightPlaced.box))
    }

    // 3. Star Martial God p10/10 top-right "RIDICULOUS!" bubble with separated right-edge letters.
    @Test fun separatedEdgeLettersAreAbsorbedSoStampCoversWholeBubble() {
        val mainLines = listOf(
            ComicOcrBlock("RIDICULOUS! JUST", ComicRect(1360, 175, 1605, 205)),
            ComicOcrBlock("THAT TOP GRADE", ComicRect(1360, 215, 1605, 245)),
            ComicOcrBlock("AMETHYST JADE", ComicRect(1360, 255, 1605, 285)),
            ComicOcrBlock("ALONE IS WORTH", ComicRect(1360, 295, 1605, 325)),
            ComicOcrBlock("MORE THAN TWO", ComicRect(1360, 335, 1605, 365)),
        )
        val edgeSliver = listOf(
            ComicOcrBlock("E", ComicRect(1635, 195, 1660, 225)),
            ComicOcrBlock("U-", ComicRect(1635, 235, 1668, 265)),
            ComicOcrBlock("TH", ComicRect(1635, 275, 1672, 305)),
        )
        val bubbles = ComicBubbleGrouper.group(mainLines + edgeSliver, rightToLeft = false)
        assertEquals("Edge sliver must be absorbed into main bubble", 1, bubbles.size)
        assertTrue("Bubble right edge covers stray letters", bubbles[0].boundsPx.right >= 1672)
    }

    // 4. v64 watermark stretch + CASVAL-SUBS credit rejection.
    @Test fun watermarkDoesNotMergeWithSpeechAndCreditsAreFiltered() {
        val speech = ComicOcrBlock("WHAT ARE YOU DOING?", ComicRect(220, 400, 620, 440))
        val watermark = ComicOcrBlock("CASVAL-SUBS", ComicRect(120, 2390, 460, 2430))
        val grouped = ComicBubbleGrouper.group(listOf(speech, watermark), rightToLeft = false)
        assertEquals(2, grouped.size)

        val art = ComicPageArt.ArtArea(ComicRect(100, 80, 1740, 2320), detected = true)
        assertTrue(ComicPageArt.isStrongCredit("CASVAL-SUBS"))
        assertTrue(ComicPageArt.isNonTranslatable(watermark, art, 1848, 2448))
        assertFalse(ComicPageArt.isNonTranslatable(speech, art, 1848, 2448))
    }

    // 5. FX-near-speech never merges with speech bubble.
    @Test fun fxNearSpeechStaysSeparate() {
        val speech = ComicOcrBlock("WATCH OUT!", ComicRect(300, 500, 540, 540))
        val fxKana = ComicOcrBlock("ドンッ", ComicRect(550, 495, 700, 545))
        val grouped1 = ComicBubbleGrouper.group(listOf(speech, fxKana), rightToLeft = false)
        assertEquals(2, grouped1.size)

        val fxLabel = ComicOcrBlock("SFX: BOOM", ComicRect(550, 495, 760, 545))
        val grouped2 = ComicBubbleGrouper.group(listOf(speech, fxLabel), rightToLeft = false)
        assertEquals(2, grouped2.size)
    }

    // 6. Overlap resolution trims margins & shrinks font instead of nudging onto art.
    @Test fun overlapResolutionNeverNudgesStampsOntoArt() {
        val boxA = ComicRect(200, 200, 520, 380)
        val boxB = ComicRect(490, 200, 810, 380)
        val planA = ComicStampLayout.plan(boxA, "Câu thoại thứ nhất khá dài một chút", 30, 1848, 2448, 0, 0, 2f)
        val planB = ComicStampLayout.plan(boxB, "Câu thoại thứ hai cũng ở ngay bên cạnh", 30, 1848, 2448, 0, 0, 2f)
        val resolved = ComicStampGeometry.resolveOverlapsWithoutMoving(
            plans = listOf(planA, planB),
            texts = listOf("Câu thoại thứ nhất khá dài một chút", "Câu thoại thứ hai cũng ở ngay bên cạnh"),
            density = 2f,
            gapPx = 4,
        )
        assertEquals("No overlap after resolution", 0, resolved[0].box.intersectionArea(resolved[1].box))
        assertEquals("Left edge of A was NOT nudged left onto art", boxA.left, resolved[0].box.left)
        assertEquals("Right edge of B was NOT nudged right onto art", boxB.right, resolved[1].box.right)
    }

    // 7. Mixed-script CJK leak detector catches Chinese inside Vietnamese output.
    @Test fun scriptLeakDetectorCatchesCjkInVietnameseAndAllowsValidTargets() {
        val leaked = "Ừm, nếu huynh đệ Lương có thể拿出 ba vạn lượng bạc, thì ta có thể cân nhắc lại!"
        assertTrue(LanguageMismatchCheck.hasScriptLeak(leaked, "vi"))
        assertTrue(LanguageMismatchCheck.hasScriptLeak(leaked, "vi-VN"))
        assertTrue(LanguageMismatchCheck.hasScriptLeak("He can 拿出 thirty thousand taels", "en"))

        val cleanVi = "Ừm, nếu huynh đệ Lương có thể lấy ra ba vạn lượng bạc, thì ta có thể cân nhắc lại!"
        assertFalse(LanguageMismatchCheck.hasScriptLeak(cleanVi, "vi"))

        assertFalse(LanguageMismatchCheck.hasScriptLeak("三万両を取り出せるなら考えよう", "ja"))
        assertFalse(LanguageMismatchCheck.hasScriptLeak("如果能拿出三万两银子", "zh"))
    }
}
