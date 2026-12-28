package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.comic.ComicVisionExtra
import com.grokbookreader.app.comic.ComicVisionExtraMapper
import org.junit.Test

class ComicVisionExtraTest {
    @Test
    fun parseResultReadsBubblesAndVisionExtras() {
        val parsed = ComicTranslationPrompt.parseResult(
            """
            {"bubbles":[{"id":1,"translation":"Xin chào"}],
             "extra":[{"box":[100,200,300,260],"source":"SO I WAS WRONG!","translation":"Vậy là tôi đã sai!"}]}
            """.trimIndent(),
        )
        assertThat(parsed.translations[1]).isEqualTo("Xin chào")
        assertThat(parsed.extraBubbles).hasSize(1)
        assertThat(parsed.extraBubbles[0].source).isEqualTo("SO I WAS WRONG!")
        assertThat(parsed.extraBubbles[0].boxNorm).isEqualTo(ComicRect(100, 200, 300, 260))
        assertThat(ComicTranslationPrompt.parseTranslations(
            """{"bubbles":[{"id":2,"translation":"Hẹn gặp lại"}]}""",
        )[2]).isEqualTo("Hẹn gặp lại")
    }

    @Test
    fun normalizedBoxesMapToCropPixelsAndRejectInvalidOrOverlappingExtras() {
        val mapped = ComicVisionExtraMapper.toCropPixels(
            ComicRect(0, 0, 1000, 1000),
            cropWidth = 800,
            cropHeight = 1200,
        )
        assertThat(mapped).isEqualTo(ComicRect(0, 0, 800, 1200))

        val mid = ComicVisionExtraMapper.toCropPixels(
            ComicRect(250, 500, 750, 600),
            cropWidth = 800,
            cropHeight = 1000,
        )
        assertThat(mid).isEqualTo(ComicRect(200, 500, 600, 600))

        val existing = listOf(ComicRect(40, 40, 200, 120))
        val accepted = ComicVisionExtraMapper.acceptedExtras(
            extras = listOf(
                extra(ComicRect(50, 50, 180, 110), "overlap", "trùng"),
                extra(ComicRect(400, 400, 405, 410), "tiny", "nhỏ"),
                extra(ComicRect(700, 100, 200, 180), "inverted", "ngược"),
                extra(ComicRect(0, 0, 1000, 500), "huge", "to"),
                extra(ComicRect(600, 700, 820, 780), "ONCE YOU ARE HIT", "Khi bạn bị đánh"),
            ),
            cropLeft = 20,
            cropTop = 10,
            cropWidth = 800,
            cropHeight = 1000,
            existingBubbles = existing,
        )
        assertThat(accepted).hasSize(1)
        assertThat(accepted[0].first.source).isEqualTo("ONCE YOU ARE HIT")
        assertThat(accepted[0].second.left).isEqualTo(20 + 480)
        assertThat(accepted[0].second.top).isEqualTo(10 + 700)
        assertThat(accepted[0].second.right).isEqualTo(20 + 656)
        assertThat(accepted[0].second.bottom).isEqualTo(10 + 780)
    }

    @Test
    fun visionPromptAsksForExtraMissedText() {
        val system = ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = true)
        val user = ComicTranslationPrompt.userPrompt(
            bubbles = emptyList(),
            sourceLanguage = "en",
            targetLanguage = "vi",
            previousContext = null,
            hasVisionImage = true,
        )
        assertThat(system).contains("\"extra\"")
        assertThat(system).contains("0..1000")
        assertThat(system).contains("watermarks")
        assertThat(user).contains("OCR missed")
        val textOnly = ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = false)
        assertThat(textOnly).doesNotContain("\"extra\"")
    }

    private fun extra(box: ComicRect, source: String, translation: String) =
        ComicVisionExtra(box, source, translation)
}
