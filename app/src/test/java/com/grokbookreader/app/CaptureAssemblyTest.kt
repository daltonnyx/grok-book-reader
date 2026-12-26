package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.capture.AccessibilityTextExtractor
import com.grokbookreader.app.capture.OcrLine
import com.grokbookreader.app.capture.OcrParagraphAssembler
import com.grokbookreader.app.capture.TextNode
import org.junit.Test

class CaptureAssemblyTest {
    @Test
    fun accessibilityExtractorDropsSystemUiAndKeepsBody() {
        val nodes = listOf(
            TextNode("9:41", 0, 0, 80, 40, packageName = "com.android.systemui"),
            TextNode("Menu", 10, 80, 70, 110, packageName = "com.reader", clickable = true),
            TextNode(
                "It is a truth universally acknowledged, that a single man in possession of a good fortune.",
                20, 200, 1000, 280,
                packageName = "com.reader",
            ),
            TextNode(
                "must be in want of a wife.",
                20, 290, 700, 350,
                packageName = "com.reader",
            ),
            TextNode("Grok Reader", 20, 400, 200, 440, packageName = "com.grokbookreader.app"),
        )
        val text = AccessibilityTextExtractor.extract(
            nodes = nodes,
            screenWidth = 1080,
            screenHeight = 1920,
            ownPackage = "com.grokbookreader.app",
            statusBarPx = 60,
            navBarPx = 80,
        )
        assertThat(text).contains("truth universally acknowledged")
        assertThat(text).contains("want of a wife")
        assertThat(text).doesNotContain("9:41")
        assertThat(text).doesNotContain("Grok Reader")
    }

    @Test
    fun ocrAssemblerBuildsReadingOrderParagraphs() {
        val lines = listOf(
            OcrLine("Status", 10, 10, 80, 30),
            OcrLine("Chapter One", 40, 120, 300, 160),
            OcrLine("It was the best of times,", 40, 200, 700, 240),
            OcrLine("it was the worst of times.", 40, 246, 720, 286),
            OcrLine("It was the age of wisdom.", 40, 360, 680, 400),
            OcrLine("Nav", 10, 1880, 80, 1910),
        )
        val text = OcrParagraphAssembler.assemble(
            lines = lines,
            imageWidth = 1080,
            imageHeight = 1920,
            cropTopPx = 60,
            cropBottomPx = 80,
        )
        assertThat(text).contains("Chapter One")
        assertThat(text).contains("best of times")
        assertThat(text).contains("age of wisdom")
        assertThat(text).doesNotContain("Status")
        assertThat(text).doesNotContain("Nav")
        assertThat(text.indexOf("best of times")).isLessThan(text.indexOf("age of wisdom"))
    }
}
