package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicArtFrameV82Test {
    private val union = ComicRect(765, 225, 1149, 820)
    private val wrongFrame = ComicPageArt.ArtArea(ComicRect(65, 158, 791, 1813), true)
    private val translation = "Một người đàn ông phải hành động quyết liệt và tàn nhẫn. Tộc trưởng Lương đã chết, và Lương Húc cùng những người khác còn lại trở thành những kẻ vô dụng."

    private fun assertCovers(inner: ComicRect, outer: ComicRect) {
        assertTrue(
            "stamp " + outer + " must cover " + inner,
            outer.left <= inner.left && outer.top <= inner.top &&
                outer.right >= inner.right && outer.bottom >= inner.bottom,
        )
    }

    @Test fun unionMostlyOutsideArtFrameStillGetsFullWidthStamp() {
        val placed = ComicStampGeometry.placeOnOcrBox(
            ocrBounds = union,
            sourceText = "A MAN MUST ACT DECISIVELY AND RUTHLESSLY.",
            translatedText = translation,
            originalLineHeightPx = 30,
            angleDegrees = 0f,
            pageWidth = 1248,
            pageHeight = 1972,
            artArea = wrongFrame,
        )
        println("v82 placeOnOcrBox: " + placed)
        val legacy = ComicStampGeometry.computeStampBox(
            ocrBounds = union,
            sourceText = "A MAN MUST ACT DECISIVELY AND RUTHLESSLY.",
            translatedText = translation,
            originalLineHeightPx = 30,
            angleDegrees = 0f,
            pageWidth = 1248,
            pageHeight = 1972,
            artArea = wrongFrame,
        )
        println("v82 computeStampBox: " + legacy)
        assertEquals(union, placed.coreBox)
        assertCovers(union, placed.box)
        assertEquals(union, legacy.coreBox)
        assertCovers(union, legacy.box)

        val completelyOutside = ComicRect(1000, 1100, 1160, 1200)
        val other = ComicStampGeometry.placeOnOcrBox(
            completelyOutside, "ANOTHER SPEECH BUBBLE", "Một bong bóng thoại khác",
            30, 0f, 1248, 1972, artArea = wrongFrame,
        )
        assertCovers(completelyOutside, other.box)

        val sfx = ComicStampGeometry.placeOnOcrBox(
            ComicRect(850, 1100, 1000, 1160), "BOOM!", "BÙM!",
            50, 0f, 1248, 1972,
            artArea = ComicPageArt.ArtArea(ComicRect(65, 158, 875, 1813), true),
        )
        assertCovers(ComicRect(850, 1100, 1000, 1160), sfx.box)
    }

    @Test fun stampsAreStillClampedToScreenBounds() {
        val placed = ComicStampGeometry.placeOnOcrBox(
            ComicRect(1100, 1850, 1280, 2000), "HELLO THERE", "Xin chào",
            30, 0f, 1248, 1972, artArea = wrongFrame,
        )
        assertEquals(ComicRect(1100, 1850, 1248, 1972), placed.coreBox)
        assertTrue(placed.box.right <= 1248 && placed.box.bottom <= 1972)
        assertCovers(placed.coreBox, placed.box)
    }

    @Test fun rejectsFrameThatExcludesTooMuchText() {
        val blocks = listOf(
            ComicOcrBlock("A MAN MUST ACT DECISIVELY", ComicRect(790, 230, 1140, 270)),
            ComicOcrBlock("A FEW WORDS ON THE LEFT", ComicRect(100, 300, 400, 340)),
        )
        val result = ComicPageArt.validate(wrongFrame, blocks, 1248, 1972)
        assertFalse(result.detected)
        assertEquals(wrongFrame.bounds, result.bounds)
        assertTrue(result.rejection != null)
        assertEquals(blocks, ComicPageArt.filter(blocks, result, 1248, 1972))
    }

    @Test fun rejectsSmallFrameWithAnyTextOutside() {
        val small = ComicPageArt.ArtArea(ComicRect(100, 100, 600, 1000), true)
        val blocks = listOf(
            ComicOcrBlock("A LONG LINE INSIDE", ComicRect(120, 300, 580, 400)),
            ComicOcrBlock("HI", ComicRect(700, 300, 720, 320)),
        )
        assertFalse(ComicPageArt.validate(small, blocks, 1248, 1972).detected)

        val short = ComicPageArt.ArtArea(ComicRect(60, 100, 1180, 1000), true)
        val below = listOf(
            ComicOcrBlock("A LONG LINE INSIDE", ComicRect(120, 300, 580, 400)),
            ComicOcrBlock("HI", ComicRect(700, 1200, 720, 1220)),
        )
        assertFalse(ComicPageArt.validate(short, below, 1248, 1972).detected)

        val insideOnly = listOf(blocks.first())
        assertEquals(small, ComicPageArt.validate(small, insideOnly, 1248, 1972))
    }

    @Test fun validFrameStillFiltersCreditsAndIgnoresThemInSanityCheck() {
        val valid = ComicPageArt.ArtArea(ComicRect(65, 158, 1183, 1813), true)
        val dialogue = ComicOcrBlock("A MAN MUST ACT DECISIVELY", ComicRect(790, 230, 1140, 270))
        val credit = ComicOcrBlock("Hosted at example.com", ComicRect(80, 1830, 1100, 1920))
        val page = ComicOcrBlock("5/10", ComicRect(580, 1830, 640, 1860))
        val blocks = listOf(dialogue, credit, page)
        val checked = ComicPageArt.validate(valid, blocks, 1248, 1972)
        assertEquals(valid, checked)
        assertTrue(checked.detected)
        val filtered = ComicPageArt.filter(blocks, checked, 1248, 1972)
        assertEquals(listOf(dialogue), filtered)
        assertEquals(listOf(dialogue.text), ComicBubbleGrouper.group(filtered, false).map { it.sourceText })
    }
}
