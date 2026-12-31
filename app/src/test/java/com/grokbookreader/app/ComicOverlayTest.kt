package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicBoundaryDetector
import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicBubbleColorSampler
import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStamp
import com.grokbookreader.app.comic.ComicStampCache
import com.grokbookreader.app.comic.ComicStampCacheKey
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.ComicOcrScript
import com.grokbookreader.app.data.ReaderMode
import org.junit.Test

class ComicOverlayTest {
    @Test
    fun comicSettingsDefaultToAudioWithVisionContextOn() {
        val settings = AppSettings()
        assertThat(settings.readerMode).isEqualTo(ReaderMode.AUDIO)
        assertThat(settings.comicUseVisionContext).isTrue()
        assertThat(settings.comicAutoTranslateOnPageTurn).isTrue()
        assertThat(settings.copy(sourceLanguage = "ja").resolvedComicOcrScript()).isEqualTo(ComicOcrScript.JAPANESE)
        assertThat(settings.copy(sourceLanguage = "zh").resolvedComicOcrScript()).isEqualTo(ComicOcrScript.CHINESE)
        assertThat(settings.copy(sourceLanguage = "ko").resolvedComicOcrScript()).isEqualTo(ComicOcrScript.KOREAN)
        assertThat(settings.copy(sourceLanguage = "en").resolvedComicOcrScript()).isEqualTo(ComicOcrScript.LATIN)
        assertThat(settings.copy(sourceLanguage = "ja").comicReadsRightToLeft()).isTrue()
        assertThat(settings.copy(sourceLanguage = "en").comicReadsRightToLeft()).isFalse()
    }

    @Test
    fun grouperMergesLinesInTheSameBubbleAndDropsNoise() {
        val bubbles = ComicBubbleGrouper.group(
            blocks = listOf(
                block("Hello", 40, 40, 140, 62),
                block("there", 42, 66, 130, 88),
                block("* * *", 200, 40, 260, 58),
                block("x", 10, 10, 14, 14),
                block("Far away", 40, 400, 160, 424),
            ),
            rightToLeft = false,
        )
        assertThat(bubbles).hasSize(2)
        assertThat(bubbles[0].sourceText).contains("Hello")
        assertThat(bubbles[0].sourceText).contains("there")
        assertThat(bubbles[0].boundsPx.top).isEqualTo(40)
        assertThat(bubbles[0].boundsPx.bottom).isEqualTo(88)
        assertThat(bubbles[1].sourceText).isEqualTo("Far away")
    }

    @Test
    fun rotatedMarginBannerNeverMergesWithUprightSpeechBubbles() {
        val banner = ComicOcrBlock(
            text = "NEW SERIALIZATION OF A YOUTH ROMATIC LOVE COMEDY BEGINS!!",
            bounds = ComicRect(1000, 40, 1040, 1270),
            angleDegrees = 90f,
        )
        val upright = listOf(
            block("Hello there", 40, 80, 220, 120),
            block("What now?", 260, 200, 430, 244),
            block("Wait!", 80, 360, 180, 400),
            block("No way", 300, 520, 420, 562),
            block("Later", 60, 700, 170, 742),
            block("Fine.", 280, 860, 370, 900),
        )
        val bubbles = ComicBubbleGrouper.group(upright + banner, rightToLeft = false)
        assertThat(bubbles).hasSize(7)
        val bannerBubble = bubbles.single { it.sourceText.contains("SERIALIZATION") }
        assertThat(bannerBubble.angleDegrees).isWithin(1f).of(90f)
        assertThat(bannerBubble.originalLineHeightPx).isEqualTo(40)
        assertThat(bubbles.filter { it !== bannerBubble }.all { it.angleDegrees == 0f }).isTrue()
        upright.forEach { line ->
            assertThat(bubbles.any { it.sourceText == line.text }).isTrue()
        }
    }

    @Test
    fun tiltedCaptionDoesNotMergeWithAdjacentUprightBubble() {
        val bubbles = ComicBubbleGrouper.group(
            blocks = listOf(
                ComicOcrBlock("Phone screen caption", ComicRect(80, 80, 280, 130), angleDegrees = 20f),
                ComicOcrBlock("Upright reply", ComicRect(90, 150, 250, 190), angleDegrees = 0f),
            ),
            rightToLeft = false,
        )
        assertThat(bubbles).hasSize(2)
        assertThat(bubbles.map { it.sourceText }).containsExactly("Phone screen caption", "Upright reply")
    }

    @Test
    fun grouperOrdersMangaRightToLeftAndComicsLeftToRight() {
        val blocks = listOf(
            block("Left", 20, 30, 90, 70),
            block("Right", 220, 34, 300, 74),
            block("Below", 40, 200, 120, 240),
        )
        val ltr = ComicBubbleGrouper.group(blocks, rightToLeft = false)
        val rtl = ComicBubbleGrouper.group(blocks, rightToLeft = true)
        assertThat(ltr.map { it.sourceText }).containsExactly("Left", "Right", "Below").inOrder()
        assertThat(rtl.map { it.sourceText }).containsExactly("Right", "Left", "Below").inOrder()
        assertThat(ltr.map { it.id }).containsExactly(1, 2, 3).inOrder()
    }

    @Test
    fun comicPromptIncludesBookMemoryGlossaryAndParsesJson() {
        val bubbles = listOf(
            ComicBubble(1, "こんにちは", ComicRect(10, 10, 80, 40)),
            ComicBubble(2, "またね", ComicRect(100, 10, 160, 40)),
        )
        val system = ComicTranslationPrompt.systemPrompt(
            targetLanguage = "vi",
            bookMemory = "Translation rule: keep honorifics.\nGlossary:\n- 先生 => thầy",
        )
        val user = ComicTranslationPrompt.userPrompt(
            bubbles = bubbles,
            sourceLanguage = "ja",
            targetLanguage = "vi",
            previousContext = "前のページ",
            mandatoryGlossary = "Mandatory glossary for this page (must use these exact translations):\n- 先生 => thầy",
            hasVisionImage = true,
        )
        assertThat(system).contains("Translation rule: keep honorifics.")
        assertThat(system).contains("speech bubble")
        assertThat(user).contains("Mandatory glossary for this page")
        assertThat(user).contains("\"id\":\"b1\"")
        assertThat(user).contains("こんにちは")
        assertThat(user).contains("前のページ")
        assertThat(user).contains("screenshot")
        assertThat(system).contains("who is speaking to whom")
        assertThat(system).contains("same-age peer")
        assertThat(system).contains("Never assume a character is older")
        assertThat(user).contains("who is speaking to whom")
        assertThat(user).contains("relative age, peer status, and pronoun pairs")

        val plain = ComicTranslationPrompt.parseTranslations(
            """{"bubbles":[{"id":1,"translation":"Xin chào"},{"id":2,"translation":"Hẹn gặp lại"}]}""",
        )
        assertThat(plain[1]).isEqualTo("Xin chào")
        assertThat(plain[2]).isEqualTo("Hẹn gặp lại")

        val fenced = ComicTranslationPrompt.parseTranslations(
            """
            Here you go:
            ```json
            {"bubbles":[{"id":2,"translation":"Hẹn gặp lại"}]}
            ```
            """.trimIndent(),
        )
        assertThat(fenced[2]).isEqualTo("Hẹn gặp lại")
        assertThat(fenced.containsKey(1)).isFalse()
    }

    @Test
    fun bubbleColorsPickContrastingInk() {
        val light = ComicBubbleColorSampler.chooseColors(intArrayOf(0xFFF8F4EA.toInt(), 0xFFF7F1E4.toInt(), 0xFF101010.toInt()))
        assertThat(ComicBubbleColorSampler.luminance(light.backgroundColor)).isAtLeast(150)
        assertThat(light.textColor).isEqualTo(ComicBubbleColorSampler.DARK_INK)

        val dark = ComicBubbleColorSampler.chooseColors(intArrayOf(0xFF202020.toInt(), 0xFF181818.toInt(), 0xFFEEEEEE.toInt()))
        assertThat(ComicBubbleColorSampler.luminance(dark.backgroundColor)).isLessThan(150)
        assertThat(dark.textColor).isEqualTo(ComicBubbleColorSampler.LIGHT_INK)
    }

    @Test
    fun stampCacheMissesWhenGlossaryRevisionChanges() {
        val cache = ComicStampCache(maxEntries = 2)
        val bubbles = listOf(ComicBubble(1, "Hi", ComicRect(0, 0, 20, 20)))
        val fingerprint = ComicStampCache.fingerprint(bubbles)
        val key = ComicStampCacheKey("book-1", fingerprint, "vi", 3L)
        val stamps = listOf(
            ComicStamp(1, "Hi", "Chào", ComicRect(0, 0, 20, 20), 0xFFFFFFFF.toInt(), 0xFF111111.toInt()),
        )
        cache.put(key, stamps)
        assertThat(cache.get(key)).isEqualTo(stamps)
        assertThat(cache.get(key.copy(userGlossaryRevision = 4L))).isNull()
        assertThat(cache.get(key.copy(targetLanguage = "en"))).isNull()
        assertThat(ComicTranslationPrompt.isVisionFailure(400, "invalid image", "")).isTrue()
        assertThat(ComicTranslationPrompt.isVisionFailure(401, "unauthorized", "")).isFalse()
    }

    @Test
    fun sideBySideBubblesWithWideGapDoNotMerge() {
        // Glyph height 22 -> 1.15x = 25px; a 35px white gap must keep the bubbles apart.
        val bubbles = ComicBubbleGrouper.group(
            blocks = listOf(
                block("Hello", 40, 100, 140, 122),
                block("World", 175, 100, 275, 122),
            ),
            rightToLeft = false,
        )
        assertThat(bubbles).hasSize(2)
    }

    @Test
    fun boundaryCheckKeepsBubblesAcrossPanelBorderSeparate() {
        val width = 400
        val height = 300
        val pixels = IntArray(width * height) { 0xFFFFFFFF.toInt() }
        for (y in 0 until height) for (x in 198 until 202) pixels[y * width + x] = 0xFF000000.toInt()
        val checker: (ComicRect, ComicRect) -> Boolean = { a, b ->
            ComicBoundaryDetector.hasBoundaryBetween(a, b, width, height) { x, y -> pixels[y * width + x] }
        }
        val blocks = listOf(
            block("Are you", 120, 100, 190, 124),
            block("sure?", 210, 100, 280, 124),
        )
        assertThat(ComicBubbleGrouper.group(blocks, rightToLeft = false)).hasSize(1)
        val separated = ComicBubbleGrouper.group(blocks, rightToLeft = false, hasBoundaryBetween = checker)
        assertThat(separated).hasSize(2)
    }

    private fun block(text: String, left: Int, top: Int, right: Int, bottom: Int) =
        ComicOcrBlock(text, ComicRect(left, top, right, bottom))
}
