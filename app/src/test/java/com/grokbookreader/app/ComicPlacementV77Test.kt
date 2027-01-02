package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import com.grokbookreader.app.comic.ComicStampLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPlacementV77Test {
    @Test fun flameDragonRightEdgeLettersMergeIntoMainGroup() {
        val lines = listOf(
            ComicOcrBlock("FLAME, DRAGON,", ComicRect(120, 100, 420, 140)),
            ComicOcrBlock("AND STAR MARTIAL", ComicRect(110, 150, 430, 190)),
            ComicOcrBlock("ARTS; THERE ARE", ComicRect(115, 200, 425, 240)),
            ComicOcrBlock("THREE WHOLE", ComicRect(150, 250, 400, 290)),
            ComicOcrBlock("STACKS HERE!", ComicRect(145, 300, 410, 340)),
            ComicOcrBlock("L", ComicRect(448, 104, 466, 138)),
            ComicOcrBlock(",", ComicRect(450, 154, 464, 188)),
            ComicOcrBlock("S", ComicRect(449, 204, 467, 238)),
            ComicOcrBlock("S", ComicRect(450, 254, 466, 288)),
            ComicOcrBlock("!", ComicRect(451, 304, 465, 338)),
        )
        // Dark bubble outline between the main text and the clipped letters.
        val boundary: (ComicRect, ComicRect) -> Boolean = { a, b ->
            val gap = if (a.right < b.left) b.left - a.right else if (b.right < a.left) a.left - b.right else 0
            gap in 1..40 && (a.right <= 440 || b.right <= 440) && (a.left >= 440 || b.left >= 440)
        }
        val groups = ComicBubbleGrouper.group(lines, rightToLeft = false, hasBoundaryBetween = boundary)
        assertEquals("fragment merged into the FLAME bubble", 1, groups.size)
        val union = groups.single().boundsPx
        assertTrue(union.left <= 120 && union.right >= 460)
        assertTrue(groups.single().sourceText.contains("FLAME"))
    }

    @Test fun stampBoxIsOcrUnionPlusSmallPadding() {
        val union = ComicRect(200, 200, 520, 420)
        val placed = ComicStampGeometry.placeOnOcrBox(
            ocrBounds = union,
            sourceText = "FLAME, DRAGON, AND STAR MARTIAL ARTS; THERE ARE THREE WHOLE STACKS HERE!",
            translatedText = "Lửa, Rồng và Võ thuật Tinh Tú; có ba chồng đầy ở đây!",
            originalLineHeightPx = 40,
            angleDegrees = 0f,
            pageWidth = 1000,
            pageHeight = 1400,
            density = 2f,
        )
        assertTrue(placed.box.left <= union.left && placed.box.top <= union.top)
        assertTrue(placed.box.right >= union.right && placed.box.bottom >= union.bottom)
        assertTrue("no bubble growth", placed.box.width <= union.width + 40)
        assertTrue("no bubble growth", placed.box.height <= union.height + 32)
        assertTrue(placed.box.width <= (union.width * 1.25f).toInt() + 40)
    }

    @Test fun shrinkFitsLongTranslationAndDoesNotOverflowEstimate() {
        val box = ComicRect(100, 100, 460, 280)
        val text = "Nhưng đáng tiếc, đây rõ ràng không phải di sản của Emperor Tianling, và các kỹ thuật tu luyện Kỹ Thuật Thần Võ Ngôi Sao cũng không sánh được với Kỹ Thuật Thần Võ Ngôi Sao."
        val floor = ComicStampLayout.READABLE_MIN_FONT_SP * 2f
        val fitted = ComicStampLayout.largestFittingFont(text, box, floor, 52f)
        val size = fitted ?: floor
        assertTrue(size >= floor - 0.1f)
        assertTrue(
            "fitted or floor with mid-word must fit conservatively",
            ComicStampLayout.fits(text, box, size) || ComicStampLayout.fitsAllowingMidWord(text, box, floor) || size <= floor + 0.1f,
        )
        assertFalse(ComicStampLayout.fits(text, ComicRect(0, 0, 40, 400), 28f))
    }

    @Test fun survivingOneColumnLatinFragmentIsDetected() {
        assertTrue(
            ComicStampGeometry.isOneColumnLatinFragment(
                "L , S S !",
                ComicRect(448, 100, 468, 340),
                listOf(
                    ComicRect(448, 104, 466, 138),
                    ComicRect(450, 154, 464, 188),
                    ComicRect(449, 204, 467, 238),
                ),
            ),
        )
        assertFalse(
            ComicStampGeometry.isOneColumnLatinFragment(
                "FLAME, DRAGON, AND STAR MARTIAL ARTS",
                ComicRect(110, 100, 430, 340),
                listOf(ComicRect(120, 100, 420, 140)),
            ),
        )
    }
}
