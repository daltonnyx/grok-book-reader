package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.translation.TranslationPrompt
import org.junit.Test

class TranslationPromptTest {
    @Test
    fun vietnamesePromptAsksForSpokenLiteraryProse() {
        val system = TranslationPrompt.systemPrompt("vi")
        assertThat(system).contains("Vietnamese")
        assertThat(system).contains("spoken")
        assertThat(system.lowercase()).contains("markdown")
    }

    @Test
    fun userPromptIncludesPreviousContextWithoutAskingToTranslateIt() {
        val prompt = TranslationPrompt.userPrompt(
            pageText = "The next morning she opened the letter.",
            sourceLanguage = "en",
            targetLanguage = "vi",
            previousContext = "She closed the book and went to sleep.",
        )
        assertThat(prompt).contains("Never repeat, restate, or re-translate this excerpt")
        assertThat(prompt).contains("She closed the book and went to sleep.")
        assertThat(prompt).contains("The next morning she opened the letter.")
        assertThat(prompt).contains("Translate ONLY the new page text")
        assertThat(prompt).doesNotContain("Continue that unfinished sentence")
    }

    @Test
    fun stripModelArtifactsRemovesFences() {
        val cleaned = TranslationPrompt.stripModelArtifacts("```\nXin chào.\n```")
        assertThat(cleaned).isEqualTo("Xin chào.")
    }
}
