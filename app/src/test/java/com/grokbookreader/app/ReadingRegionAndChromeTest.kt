package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.capture.AccessibilityTextExtractor
import com.grokbookreader.app.capture.BookChromeFilter
import com.grokbookreader.app.capture.PixelRect
import com.grokbookreader.app.capture.ReadingRegion
import com.grokbookreader.app.capture.TextNode
import com.grokbookreader.app.overlay.RegionControlBarPlacement
import com.grokbookreader.app.overlay.RegionControlDock
import org.junit.Test

class ReadingRegionAndChromeTest {
    @Test
    fun normalizedRegionCropsToPixelRectangle() {
        val region = ReadingRegion(left = 0.10f, top = 0.20f, right = 0.90f, bottom = 0.80f)
        val rect = region.toPixelRect(screenWidth = 1000, screenHeight = 2000)
        assertThat(rect).isEqualTo(PixelRect(left = 100, top = 400, right = 900, bottom = 1600))
    }

    @Test
    fun regionControlBarStaysClearOfDragHandles() {
        val screen = 2000f
        val bar = 48f
        val inset = 24f
        val gap = 8f
        val clearance = 28f
        fun dock(top: Float, bottom: Float) = RegionControlBarPlacement.dock(
            regionTopPx = top,
            regionBottomPx = bottom,
            screenHeightPx = screen,
            barHeightPx = bar,
            topInsetPx = inset,
            bottomInsetPx = inset,
            gapPx = gap,
            clearancePx = clearance,
        )

        assertThat(dock(200f, 1800f)).isEqualTo(RegionControlDock.TOP)
        assertThat(dock(20f, 1500f)).isEqualTo(RegionControlDock.BOTTOM)
        assertThat(dock(20f, 1980f)).isEqualTo(RegionControlDock.CENTER)
        assertThat(dock(400f, 900f)).isEqualTo(RegionControlDock.TOP)
    }

    @Test
    fun regionSanitizeEnforcesMinimumSizeAndOrder() {
        val inverted = ReadingRegion(left = 0.80f, top = 0.70f, right = 0.20f, bottom = 0.10f).sanitized()
        assertThat(inverted.left).isLessThan(inverted.right)
        assertThat(inverted.top).isLessThan(inverted.bottom)
        assertThat(inverted.width).isAtLeast(ReadingRegion.MIN_SIZE)
        assertThat(inverted.height).isAtLeast(ReadingRegion.MIN_SIZE)

        val tiny = ReadingRegion(left = 0.50f, top = 0.50f, right = 0.52f, bottom = 0.53f).sanitized()
        assertThat(tiny.width).isAtLeast(ReadingRegion.MIN_SIZE)
        assertThat(tiny.height).isAtLeast(ReadingRegion.MIN_SIZE)
        assertThat(tiny.left).isAtLeast(0f)
        assertThat(tiny.right).isAtMost(1f)
        assertThat(tiny.top).isAtLeast(0f)
        assertThat(tiny.bottom).isAtMost(1f)
    }

    @Test
    fun accessibilityKeepsNodesInsideRegionByCenterOrMajorityOverlap() {
        val region = PixelRect(left = 100, top = 200, right = 900, bottom = 1600)
        val inside = TextNode("Inside paragraph of the book.", 200, 400, 800, 480, packageName = "com.reader")
        val outside = TextNode("Footer control", 200, 1800, 800, 1880, packageName = "com.reader")
        val majority = TextNode("Mostly inside the reading box.", 200, 1450, 800, 1750, packageName = "com.reader")
        val minority = TextNode("Mostly outside the reading box.", 50, 1550, 180, 1900, packageName = "com.reader")

        assertThat(ReadingRegion.nodeInside(inside, region)).isTrue()
        assertThat(ReadingRegion.nodeInside(outside, region)).isFalse()
        assertThat(ReadingRegion.nodeInside(majority, region)).isTrue()
        assertThat(ReadingRegion.nodeInside(minority, region)).isFalse()

        val text = AccessibilityTextExtractor.extract(
            nodes = listOf(inside, outside, majority, minority),
            screenWidth = 1080,
            screenHeight = 1920,
            ownPackage = "com.grokbookreader.app",
            statusBarPx = 60,
            navBarPx = 80,
            region = region,
        )
        assertThat(text).contains("Inside paragraph of the book.")
        assertThat(text).contains("Mostly inside the reading box.")
        assertThat(text).doesNotContain("Footer control")
        assertThat(text).doesNotContain("Mostly outside the reading box.")
    }

    @Test
    fun chromeFilterDropsPagingStatusAndNavLines() {
        val chrome = listOf(
            "42",
            "12 / 340",
            "Page 12 of 340",
            "p. 12",
            "42%",
            "Loc 1234 of 5678",
            "3 mins left in chapter",
            "1 hr 12 mins left",
            "12:56",
            "100%",
            "5G",
            "LTE",
            "Wi-Fi",
            "Next",
            "Menu",
        )
        chrome.forEach { line ->
            assertThat(BookChromeFilter.isChromeLine(line)).isTrue()
        }
    }

    @Test
    fun chromeFilterKeepsRealBookSentences() {
        val body = listOf(
            "It is a truth universally acknowledged, that a single man in possession of a good fortune.",
            "Chapter One",
            "Sales rose 42% after the harvest, and the village celebrated.",
            "She arrived at 12:56 and found the house empty.",
            "Page after page, he copied the old letters by hand.",
        )
        body.forEach { line ->
            assertThat(BookChromeFilter.isChromeLine(line)).isFalse()
        }

        val extracted = BookChromeFilter.filterExtractedText(
            """
            12:56
            Page 12 of 340
            It was the best of times, it was the worst of times.
            42%
            Next
            """.trimIndent(),
        )
        assertThat(extracted).contains("best of times")
        assertThat(extracted).doesNotContain("12:56")
        assertThat(extracted).doesNotContain("Page 12 of 340")
        assertThat(extracted).doesNotContain("42%")
        assertThat(extracted).doesNotContain("Next")
    }
}
