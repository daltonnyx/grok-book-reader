package com.grokbookreader.app

import com.grokbookreader.app.playback.CarryOverSession
import com.grokbookreader.app.translation.CodeSpeechGuard
import com.grokbookreader.app.translation.PageSegmentKind
import com.grokbookreader.app.translation.TranslationPrompt
import com.grokbookreader.app.translation.UnspeakableBlockDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeSpeechGuardTest {
    // OCR-style: consecutive code lines joined by spaces, no indentation.
    private val pythonJoined = "def count_words(path): with open(path) as handle: text = handle.read() return len(text.split())"
    private val kotlinJoined = "fun total(items: List<Item>): Int { var sum = 0 for (item in items) { sum += item.price } return sum }"
    private val javaJoined = "public class Main { public static void main(String[] args) { System.out.println(\"Hello\"); } }"
    private val jsJoined = "const fs = require('fs'); function read(p) { return fs.readFileSync(p, 'utf8'); } console.log(read('a.txt'));"
    private val shellJoined = "\$ git status On branch main nothing to commit \$ git log --oneline"
    private val jsonJoined = "{ \"name\": \"Mara\", \"scores\": [12, 9], \"city\": \"Lisbon\" }"
    private val sqlJoined = "SELECT name, score FROM players WHERE score > 10 ORDER BY score DESC;"
    private val prose = "The harbor lights came on while Mara folded the letter and waited by the door."

    private fun hasCode(text: String) =
        UnspeakableBlockDetector.segment(text).segments.any { it.kind == PageSegmentKind.UNSPEAKABLE }

    @Test
    fun detectsOcrJoinedCodeInSeveralLanguages() {
        listOf(pythonJoined, kotlinJoined, javaJoined, jsJoined, shellJoined, jsonJoined, sqlJoined).forEach {
            assertTrue(it, hasCode(it))
        }
    }

    @Test
    fun detectsCodeWithoutIndentationLineByLine() {
        val python = "def retry(times):\nfor attempt in range(times):\nif attempt > 0:\nsleep(1)\ncall_service()"
        assertTrue(UnspeakableBlockDetector.isEntirelyUnspeakable(python))
    }

    @Test
    fun ordinaryProseIsNotCode() {
        listOf(
            prose,
            "She asked if he would return before dinner, and he said he would.",
            "Chapter 3. The class met again on Monday morning.",
            "He paid 12 dollars for the book (a used copy) and walked home.",
            "\"Where are you going?\" she asked, turning from the window.",
        ).forEach {
            assertFalse(it, CodeSpeechGuard.looksLikeCode(it))
            assertFalse(it, hasCode(it))
        }
    }

    @Test
    fun mixedProseAndCodePageIsSegmentedPerBlock() {
        val page = prose + "\n\n" + pythonJoined + "\n\n" + "The function above counts the words in a file."
        val segments = UnspeakableBlockDetector.segment(page).segments.filter { it.text.isNotBlank() }
        assertEquals(listOf(PageSegmentKind.PROSE, PageSegmentKind.UNSPEAKABLE, PageSegmentKind.PROSE), segments.map { it.kind })
        val wrapped = UnspeakableBlockDetector.wrapUnspeakableBlocks(page)
        assertTrue(wrapped.contains(UnspeakableBlockDetector.OPEN_MARKER))
        assertTrue(wrapped.contains("The function above counts"))
    }

    @Test
    fun proseAndCodeJoinedIntoOneParagraphAreSplit() {
        val line = "Here is how the retry works. " + pythonJoined
        val segments = UnspeakableBlockDetector.segment(line).segments.filter { it.text.isNotBlank() }
        assertEquals(listOf(PageSegmentKind.PROSE, PageSegmentKind.UNSPEAKABLE), segments.map { it.kind })
    }

    @Test
    fun codeBlockSplitAcrossTwoPagesIsHeldThenSummarizedOnce() {
        val first = prose + "\n\n" + "def count_words(path):\nwith open(path) as handle:"
        val second = "text = handle.read()\nreturn len(text.split())\n\n" + "That was the whole function."
        val start = CarryOverSession().prepareManualRead(
            raw = first,
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertTrue(start.session.pendingUnspeakableBlock.isNotBlank())
        assertFalse(start.speakText.contains("def count_words"))
        val next = start.session.prepareContinuation(
            raw = second,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertTrue(next.speakText.contains(UnspeakableBlockDetector.OPEN_MARKER))
        assertTrue(next.speakText.contains("return len"))
        assertTrue(next.speakText.contains("That was the whole function."))
        assertTrue(next.session.pendingUnspeakableBlock.isBlank())
    }

    @Test
    fun ocrJoinedCodeAtPageBottomIsDeferred() {
        val first = prose + "\n\n" + kotlinJoined
        val start = CarryOverSession().prepareManualRead(
            raw = first,
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
        )
        assertTrue(start.session.pendingUnspeakableBlock.contains("fun total"))
    }

    @Test
    fun validatorCatchesVerbatimCodeInModelReply() {
        val reply = "Đây là hàm. " // prose
        val verbatim = "Đây là hàm.\n" + pythonJoined + "\n" + sqlJoined
        assertFalse(CodeSpeechGuard.containsRawCode(reply + "Hàm này đếm số từ trong tệp."))
        assertTrue(CodeSpeechGuard.containsRawCode(verbatim))
        val (safe, replaced) = CodeSpeechGuard.sanitizeTranslation(verbatim, "vi")
        assertTrue(replaced)
        assertFalse(safe.contains("def count_words"))
        assertFalse(safe.contains("SELECT"))
        assertTrue(safe.contains("Đoạn mã ở đây được bỏ qua."))
        assertTrue(safe.startsWith("Đây là hàm."))
        assertFalse(CodeSpeechGuard.containsRawCode(safe))
    }

    @Test
    fun validatorLeavesGoodSummariesAlone() {
        val summary = "Ví dụ mã: một hàm Python đọc tệp và đếm số từ.\nSau đó chương trình in kết quả."
        val (safe, replaced) = CodeSpeechGuard.sanitizeTranslation(summary, "vi")
        assertFalse(replaced)
        assertEquals(summary, safe)
    }

    @Test
    fun cachedVerbatimCodeIsRejectedOnlyWhenSummariesAreOn() {
        assertTrue(CodeSpeechGuard.cachedTranslationIsVerbatimCode(jsJoined, summarizeEnabled = true))
        assertFalse(CodeSpeechGuard.cachedTranslationIsVerbatimCode(jsJoined, summarizeEnabled = false))
        assertFalse(CodeSpeechGuard.cachedTranslationIsVerbatimCode("Ví dụ mã: một hàm đọc tệp.", summarizeEnabled = true))
    }

    @Test
    fun everyPromptPathCarriesTheCodeSummaryRule() {
        val system = TranslationPrompt.systemPrompt("vi")
        val user = TranslationPrompt.userPrompt("Some page text.", "en", "vi", null)
        assertTrue(system.contains("HARD, NON-NEGOTIABLE RULE"))
        assertTrue(system.contains("NEVER output any of the original code"))
        assertTrue(user.endsWith(TranslationPrompt.codeSummaryReminder("vi")))
        listOf(system, user).forEach { assertTrue(it.contains("Vietnamese")) }
    }

    @Test
    fun fallbackPhraseIsLocalized() {
        assertEquals("Code block skipped.", CodeSpeechGuard.skippedCodePhrase("en"))
        assertEquals("Đoạn mã ở đây được bỏ qua.", CodeSpeechGuard.skippedCodePhrase("vi"))
    }
}
