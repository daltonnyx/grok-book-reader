package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicPageContext
import org.junit.Test

class ComicPageContextTest {
    @Test
    fun formatsPairedSourceAndTranslationAndDropsBlankLines() {
        val formatted = ComicPageContext.format(
            source = "  Are you coming?\n\nNot yet.  ",
            translated = "Cậu đi không?\n\nChưa.",
        )
        assertThat(formatted).contains("Source:")
        assertThat(formatted).contains("Are you coming?")
        assertThat(formatted).contains("Not yet.")
        assertThat(formatted).contains("Translation:")
        assertThat(formatted).contains("Cậu đi không?")
        assertThat(formatted).contains("Chưa.")
        assertThat(formatted).doesNotContain("\n\n\n")
    }

    @Test
    fun boundsRecentLinesAndCharactersCleanly() {
        val source = (1..30).joinToString("\n") { "source line $it" }
        val translated = (1..30).joinToString("\n") { "translated line $it" }
        val formatted = ComicPageContext.format(source, translated)
        assertThat(formatted.length).isAtMost(ComicPageContext.MAX_CHARS)
        assertThat(formatted).doesNotContain("source line 1\n")
        assertThat(formatted).contains("translated line 30")
        assertThat(ComicPageContext.cleanLines(source)).hasSize(ComicPageContext.MAX_LINES)
        assertThat(ComicPageContext.cleanLines(source).first()).isEqualTo("source line 15")
        assertThat(ComicPageContext.format("", "   ")).isEmpty()
    }
}
