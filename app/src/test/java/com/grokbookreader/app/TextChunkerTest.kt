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
    fun sceneBreaksAreSkippedInTheMiddleAndAtTheStart() {
        val dividers = listOf("* * *", "***", "---", "• • •", "~ ~ ~", "❦", "※")
        for (divider in dividers) {
            val middle = TextChunker.chunk("The door opened.\n\n$divider\n\nShe stepped inside.")
            assertThat(middle).containsExactly("The door opened.", "She stepped inside.").inOrder()
            assertThat(middle.all { TextChunker.hasSpeakableContent(it) }).isTrue()

            val start = TextChunker.chunk("$divider\n\nThe morning was quiet.")
            assertThat(start).containsExactly("The morning was quiet.")
        }
    }

    @Test
    fun playbackChunkingSkipsSceneBreaksWithAndWithoutIsolatedFirstSentence() {
        val text = "* * *\n\nShe closed the book. The room stayed still.\n\n---\n\nMorning came."
        val isolated = TextChunker.chunkTranslatedTextForPlayback(text, isolateFirstSentence = true)
        assertThat(isolated.first()).isEqualTo("She closed the book.")
        assertThat(isolated).doesNotContain("* * *")
        assertThat(isolated).doesNotContain("---")
        assertThat(isolated.joinToString(" ")).contains("The room stayed still.")
        assertThat(isolated.joinToString(" ")).contains("Morning came.")

        val plain = TextChunker.chunkTranslatedTextForPlayback(text, isolateFirstSentence = false)
        assertThat(plain).isEqualTo(TextChunker.chunk(text))
        assertThat(plain).doesNotContain("* * *")
        assertThat(plain).doesNotContain("---")
        assertThat(plain.all { TextChunker.hasSpeakableContent(it) }).isTrue()
    }

    @Test
    fun speakableContentKeepsVietnameseChineseJapaneseAndNumbers() {
        assertThat(TextChunker.hasSpeakableContent("Xin chào")).isTrue()
        assertThat(TextChunker.hasSpeakableContent("東京の朝")).isTrue()
        assertThat(TextChunker.hasSpeakableContent("こんにちは")).isTrue()
        assertThat(TextChunker.hasSpeakableContent("1967")).isTrue()
        assertThat(TextChunker.hasSpeakableContent("* * *")).isFalse()
        assertThat(TextChunker.hasSpeakableContent("---")).isFalse()
        assertThat(TextChunker.hasSpeakableContent("• • •")).isFalse()
        assertThat(TextChunker.hasSpeakableContent("❦")).isFalse()

        val chunks = TextChunker.chunk("Năm 1967.\n\n***\n\n彼女は歩いた。\n\n• • •\n\nXin chào buổi sáng.")
        assertThat(chunks).containsExactly("Năm 1967.", "彼女は歩いた。", "Xin chào buổi sáng.").inOrder()
    }

    @Test
    fun retainPlayableAudioDropsEmptyChunksAndKeepsListsAligned() {
        val kept = TextChunker.retainPlayableAudio(
            chunks = listOf("First sentence.", "* * *", "Second sentence."),
            audio = listOf(byteArrayOf(1, 2), byteArrayOf(), byteArrayOf(3)),
        )
        assertThat(kept.first).containsExactly("First sentence.", "Second sentence.").inOrder()
        assertThat(kept.second.map { it.toList() }).containsExactly(listOf<Byte>(1, 2), listOf<Byte>(3)).inOrder()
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
