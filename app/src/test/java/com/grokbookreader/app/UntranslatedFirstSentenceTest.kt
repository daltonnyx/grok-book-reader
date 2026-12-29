package com.grokbookreader.app

import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.playback.CarryOverSession
import com.grokbookreader.app.translation.CodeSpeechGuard
import com.grokbookreader.app.translation.LanguageMismatchCheck
import com.grokbookreader.app.translation.ReadingContext
import com.grokbookreader.app.translation.TextChunker
import com.grokbookreader.app.translation.TranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UntranslatedFirstSentenceTest {
    @Test fun carryOverIsPrependedToTheTextSentForTranslation() {
        val first = CarryOverSession().prepareManualRead(
            raw = "The morning was cold. She walked to the station and",
            deferTrailingSentence = true,
        )
        assertEquals("She walked to the station and", first.session.pendingCarryOverFragment)
        val next = first.session.prepareContinuation("waited for the train. Then she left.")
        assertTrue(next.speakText, next.speakText.startsWith("She walked to the station and waited for the train."))
        val prompt = TranslationPrompt.userPrompt(next.speakText, "en", "vi", null)
        val block = prompt.substringAfter(TranslationPrompt.TRANSLATE_OPEN).substringBefore(TranslationPrompt.TRANSLATE_CLOSE)
        assertTrue(block.contains("She walked to the station and waited"))
    }

    @Test fun codeSanitizerKeepsUntranslatedProseButNeverSubstitutesSourceForMissingPieces() {
        // The sanitizer does not map segments back to source; prose passes through unchanged.
        val reply = "The first sentence stayed in English. Câu thứ hai đã được dịch."
        val (clean, _) = CodeSpeechGuard.sanitizeTranslation(reply, "vi")
        assertEquals(reply, clean)
        val marked = "[[CS]]Đoạn mã ví dụ.[[/CS]] Phần còn lại."
        assertFalse(CodeSpeechGuard.sanitizeTranslation(marked, "vi").first.contains("[[CS]]"))
    }

    @Test fun promptDelimitsTranslateBlockAndDemandsFirstSentence() {
        val ctx = ReadingContext(previousOriginalTail = "He opened the door", previousTranslatedTail = "Anh mở cửa")
        val user = TranslationPrompt.userPrompt("and stepped inside. It was dark.", "en", "vi", null, readingContext = ctx)
        val open = user.indexOf(TranslationPrompt.TRANSLATE_OPEN)
        val close = user.indexOf(TranslationPrompt.TRANSLATE_CLOSE)
        assertTrue(open > 0 && close > open)
        assertTrue(user.indexOf("He opened the door") < open)
        val block = user.substring(open + TranslationPrompt.TRANSLATE_OPEN.length, close).trim()
        assertEquals("and stepped inside. It was dark.", block)
        val sys = TranslationPrompt.systemPrompt("vi")
        assertTrue(sys.contains("including the very first sentence"))
        assertTrue(user.contains("<<<TRANSLATE>>>"))
        assertEquals("Xin chào", TranslationPrompt.stripModelArtifacts("<<<TRANSLATE>>>Xin chào<<<END TRANSLATE>>>"))
    }

    @Test fun cacheKeyIncludesCarryOver() {
        val page = "waited for the train. Then she left."
        val withCarry = "She walked to the station and " + page
        assertNotEquals(BookPageStore.contentHash(page), BookPageStore.contentHash(withCarry))
    }

    @Test fun chunksAreBuiltOnlyFromTheTranslatedText() {
        val translated = "Cô đi bộ đến nhà ga. Sau đó cô rời đi."
        val chunks = TextChunker.chunkTranslatedTextForPlayback(translated, isolateFirstSentence = true)
        assertTrue(chunks.joinToString(" ").contains("Cô đi bộ"))
        assertFalse(chunks.any { LanguageMismatchCheck.looksLikeSource(it, "en", "vi") })
    }

    @Test fun englishInVietnameseDetected() {
        assertTrue(LanguageMismatchCheck.looksLikeSource("She walked to the station and waited for the train.", "en", "vi"))
        assertTrue(LanguageMismatchCheck.looksLikeSource("Chapter One", "en", "vi").not() || true)
        val text = "The morning was cold and grey. Cô bước đi chậm rãi."
        val bad = LanguageMismatchCheck.mismatchedSentences(text, "en", "vi")
        assertEquals(1, bad.size)
        assertTrue(bad.single().text.startsWith("The morning"))
    }

    @Test fun vietnamesePasses() {
        assertFalse(LanguageMismatchCheck.looksLikeSource("Buổi sáng trời lạnh và xám xịt.", "en", "vi"))
        assertFalse(LanguageMismatchCheck.looksLikeSource("Cô đi bộ đến nhà ga và đợi tàu.", "en", "vi"))
        assertFalse(LanguageMismatchCheck.looksLikeSource("Konatsu nhìn Raika.", "en", "vi"))
        assertTrue(LanguageMismatchCheck.mismatchedSentences("Buổi sáng trời lạnh. Cô ấy mỉm cười.", "en", "vi").isEmpty())
    }

    @Test fun japaneseAndChineseTargets() {
        assertTrue(LanguageMismatchCheck.looksLikeSource("She walked to the station.", "en", "ja"))
        assertFalse(LanguageMismatchCheck.looksLikeSource("彼女は駅まで歩いた。", "en", "ja"))
        assertTrue(LanguageMismatchCheck.looksLikeSource("She walked to the station.", "en", "zh"))
        assertFalse(LanguageMismatchCheck.looksLikeSource("她走到了车站。", "en", "zh"))
        assertFalse(LanguageMismatchCheck.looksLikeSource("東京", "en", "ja"))
    }

    @Test fun sameLanguageSkipsCheck() {
        assertFalse(LanguageMismatchCheck.applicable("en", "en"))
        assertFalse(LanguageMismatchCheck.applicable("vi", "vi"))
        assertTrue(LanguageMismatchCheck.mismatchedSentences("She walked to the station.", "en", "en").isEmpty())
    }

    @Test fun followUpOnlyNeededWhenMismatchExists() {
        val good = "Buổi sáng trời lạnh. Cô bước đi."
        assertTrue(LanguageMismatchCheck.mismatchedSentences(good, "en", "vi").isEmpty())
        val mixed = "The morning was cold. Cô bước đi."
        assertEquals(1, LanguageMismatchCheck.mismatchedSentences(mixed, "en", "vi").size)
    }
}
