package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.translation.TextChunker
import org.junit.Test

class TextChunkerTest {
    @Test
    fun chunksRespectParagraphsAndMaxSize() {
        val text = """
            First paragraph is short.

            Second paragraph is also reasonably short.

            Third paragraph continues the page.
        """.trimIndent()
        val chunks = TextChunker.chunk(text, maxChars = 80)
        assertThat(chunks).isNotEmpty()
        assertThat(chunks.all { it.length <= 80 }).isTrue()
        assertThat(chunks.joinToString(" ")).contains("First paragraph")
        assertThat(chunks.joinToString(" ")).contains("Third paragraph")
        assertThat(chunks).containsExactly(
            "First paragraph is short.",
            "Second paragraph is also reasonably short.",
            "Third paragraph continues the page.",
        ).inOrder()
    }

    @Test
    fun paragraphBreaksStaySeparateEvenWithoutTerminalPunctuation() {
        val chunks = TextChunker.chunk(
            "Chapter 5\n\nHe walked down the hall\n\nThe door was open",
            maxChars = 700,
        )
        assertThat(chunks).containsExactly(
            "Chapter 5",
            "He walked down the hall",
            "The door was open",
        ).inOrder()
    }

    @Test
    fun lastSentencesKeepsContinuityContext() {
        val text = "Hello there. This is page one. The story continues here!"
        assertThat(TextChunker.lastSentences(text, 2))
            .isEqualTo("This is page one. The story continues here!")
    }

    @Test
    fun fingerprintIgnoresPunctuationAndCase() {
        val a = TextChunker.fingerprint("Hello, World!")
        val b = TextChunker.fingerprint("hello world")
        assertThat(a).isEqualTo(b)
    }

    @Test
    fun insufficientBodyDetectsTinyUiText() {
        assertThat(TextChunker.isInsufficientBody("Menu")).isTrue()
        assertThat(
            TextChunker.isInsufficientBody(
                "It is a truth universally acknowledged, that a single man in possession of a good fortune, must be in want of a wife.",
            ),
        ).isFalse()
    }
}
