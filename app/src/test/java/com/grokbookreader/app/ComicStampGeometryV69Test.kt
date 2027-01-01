package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicOcrTiles
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import com.grokbookreader.app.comic.ComicStampLayout
import com.grokbookreader.app.comic.ComicTextOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicStampGeometryV69Test {
    @Test fun rightTileOffsetIsAddedBack() {
        val tiles = ComicOcrTiles.leftRightTiles(1600, 2400)
        val right = tiles[1]
        assertTrue(right.left > 0)
        val mapped = ComicOcrTiles.mapBoxToCrop(ComicRect(40, 10, 140, 50), right)
        assertEquals(right.left + (40 / right.scale).toInt(), mapped.left)
        assertEquals(right.left + (140 / right.scale).toInt(), mapped.right)
    }

    @Test fun downscaleMappingRestoresFullResolutionBox() {
        val scale = 2000f / 2448f
        val small = ComicRect(800, 400, 1200, 520)
        val factor = 1f / scale
        val restored = ComicRect(
            left = (small.left * factor).toInt(),
            top = (small.top * factor).toInt(),
            right = (small.right * factor).toInt(),
            bottom = (small.bottom * factor).toInt(),
        )
        assertTrue(kotlin.math.abs(restored.left - 979) <= 2)
        assertTrue(kotlin.math.abs(restored.right - 1469) <= 2)
        assertTrue(restored.width > small.width)
    }

    @Test fun narrowLatinBoxStaysBoundedInsteadOfPageWide() {
        val sliver = ComicRect(1240, 540, 1290, 760)
        val art = ComicPageArt.ArtArea(ComicRect(80, 40, 1768, 2360), detected = true)
        val placed = ComicStampGeometry.computeStampBox(
            ocrBounds = sliver,
            sourceText = "I ALSO DON'T KNOW WHY SHE WOULD COME ALONG AS WELL.",
            translatedText = "Ta cũng không biết sao cô ấy lại đi cùng nữa.",
            originalLineHeightPx = 32,
            angleDegrees = 0f,
            pageWidth = 1848,
            pageHeight = 2448,
            artArea = art,
            bubbleInterior = null,
            neighborBounds = emptyList(),
            density = 2f,
        )
        assertTrue(placed.box.width <= (sliver.width * ComicStampGeometry.MAX_GROW_FACTOR).toInt() + 2)
        assertTrue(placed.box.left <= sliver.left)
        assertTrue(placed.box.right >= sliver.right)
        assertTrue(placed.box.top <= sliver.top)
        assertTrue(placed.box.bottom >= sliver.bottom)
    }

    @Test fun normalLatinBubbleCoversOcrWithoutOverGrowing() {
        val box = ComicRect(200, 100, 700, 280)
        val art = ComicPageArt.ArtArea(ComicRect(80, 40, 1768, 2360), detected = true)
        val placed = ComicStampGeometry.computeStampBox(
            ocrBounds = box,
            sourceText = "WHY DID YOU COME BACK?!",
            translatedText = "Sao ngươi lại quay về?!",
            originalLineHeightPx = 48,
            angleDegrees = 0f,
            pageWidth = 1848,
            pageHeight = 2448,
            artArea = art,
            bubbleInterior = null,
            neighborBounds = emptyList(),
            density = 2f,
        )
        assertTrue(placed.box.left <= box.left)
        assertTrue(placed.box.right >= box.right)
        assertTrue(placed.box.width <= box.width + 40)
    }

    @Test fun latinSourceStaysHorizontalEvenIfBoxIsTallAndNarrow() {
        val sliver = ComicRect(1240, 540, 1290, 760)
        val text = "I ALSO DON'T KNOW WHY SHE WOULD COME ALONG AS WELL."
        assertTrue(ComicTextOrientation.isRotatedLatinBanner(text, sliver, 0f))
        val frame = ComicStampLayout.orientedFrame(sliver, 0f, 40, text)
        assertTrue(frame.upright)
        assertEquals(0f, frame.renderAngle)
        assertFalse(ComicStampGeometry.allowRotation(text, sliver, 90f))
    }

    @Test fun verticalCjkMayStayVertical() {
        val column = ComicRect(100, 100, 140, 400)
        val text = "縦書きの文章です"
        assertTrue(ComicStampGeometry.allowRotation(text, column, 0f))
    }

    @Test fun translatorNotesAreDetected() {
        assertTrue(ComicStampGeometry.isTranslatorNote("*Tl Note: Literally, now I've got a headache!"))
        assertTrue(ComicStampGeometry.isTranslatorNote("*TL Note: Literally, since when is it your turn"))
        assertFalse(ComicStampGeometry.isTranslatorNote("I ALSO DON'T KNOW"))
    }

    @Test fun voiceNotesAreDetected() {
        assertTrue(ComicStampGeometry.isVoiceNote("", "giọng trầm"))
        assertFalse(ComicStampGeometry.isVoiceNote("I ALSO DON'T KNOW", "Ta cũng không biết"))
    }
}
