package com.grokbookreader.app

import com.grokbookreader.app.playback.CarryOverSession
import com.grokbookreader.app.translation.CodeSpeechGuard
import com.grokbookreader.app.translation.InlineCode
import com.grokbookreader.app.translation.PageSegmentKind
import com.grokbookreader.app.translation.TranslationPrompt
import com.grokbookreader.app.translation.UnspeakableBlockDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v51: inline code inside prose is read in full; only real code blocks are summarized. */
class InlineCodeMixedProseTest {
    private val english = listOf(
        "Call getUser() to fetch the current user from the server.",
        "The method getUser() returns a User object, and user_id is its key.",
        "A HashMap<String, Int> maps each name to a score, which is handy for counting.",
        "On Linux the host names are stored in /etc/hosts, which you can edit as root.",
        "Pass --verbose to the command if you want to see every step it takes.",
        "Run npm install in the project folder before you start the development server.",
        "The expression x = y + 1 simply adds one to the previous value of y.",
        "Please call `retry()` with a backoff before you open the next chapter.",
    )
    private val vietnamese = listOf(
        "Gọi hàm getUser() để lấy thông tin người dùng hiện tại từ máy chủ.",
        "Biến user_id được lưu trong tệp /etc/hosts và dùng làm khóa chính.",
        "Bạn có thể thêm cờ --verbose khi chạy lệnh npm install để xem chi tiết.",
    )
    private val french = "La méthode getUser() renvoie l'utilisateur courant, et user_id est sa clé."

    private fun assertReadInFull(sentence: String) {
        val seg = UnspeakableBlockDetector.segment(sentence)
        assertFalse(sentence, seg.segments.any { it.kind == PageSegmentKind.UNSPEAKABLE })
        assertFalse(sentence, seg.endsWithUnspeakable)
        assertFalse(sentence, UnspeakableBlockDetector.containsMarkedBlock(UnspeakableBlockDetector.wrapUnspeakableBlocks(sentence)))
        val (sanitized, replaced) = CodeSpeechGuard.sanitizeTranslation(sentence, "vi")
        assertFalse(sentence, replaced)
        assertEquals(sentence, sanitized)
        assertFalse(sentence, CodeSpeechGuard.containsRawCode(sentence))
    }

    @Test fun englishSentencesWithInlineCodeAreReadInFull() = english.forEach { assertReadInFull(it) }

    @Test fun vietnameseAndFrenchSentencesWithInlineCodeAreReadInFull() =
        (vietnamese + french).forEach { assertReadInFull(it) }

    @Test fun inlineCodeIsNormalizedForSpeech() {
        assertEquals("Call get user and read user id.", InlineCode.normalizeForSpeech("Call getUser() and read user_id."))
        assertEquals("A HashMap of String, Int maps names.", InlineCode.normalizeForSpeech("A HashMap<String, Int> maps names."))
        assertEquals("Open etc hosts now.", InlineCode.normalizeForSpeech("Open /etc/hosts now."))
        assertEquals("Pass verbose to it.", InlineCode.normalizeForSpeech("Pass --verbose to it."))
        assertEquals("Use print here.", InlineCode.normalizeForSpeech("Use `print` here."))
        assertEquals(
            "Gọi hàm get user để lấy user id.",
            InlineCode.normalizeForSpeech("Gọi hàm getUser() để lấy user_id."),
        )
        // Ordinary prose and URLs are untouched.
        assertEquals("She walked home before dinner.", InlineCode.normalizeForSpeech("She walked home before dinner."))
        assertEquals("Visit https://example.com/a/b today.", InlineCode.normalizeForSpeech("Visit https://example.com/a/b today."))
    }

    @Test fun embeddedBlockIsSummarizedButProseOnBothSidesIsKept() {
        val mixed = "Here is the function as shown below: def foo(x): return x*2 print(foo(3)) This prints 6."
        val seg = UnspeakableBlockDetector.segment(mixed)
        assertEquals(listOf(PageSegmentKind.PROSE, PageSegmentKind.UNSPEAKABLE, PageSegmentKind.PROSE), seg.segments.map { it.kind })
        assertEquals("Here is the function as shown below:", seg.segments[0].text)
        assertEquals("def foo(x): return x*2 print(foo(3))", seg.segments[1].text)
        assertEquals("This prints 6.", seg.segments[2].text)
        assertFalse(seg.endsWithUnspeakable)

        val (out, replaced) = CodeSpeechGuard.sanitizeTranslation(mixed, "en")
        assertTrue(replaced)
        assertEquals("Here is the function as shown below:\nCode block skipped.\nThis prints 6.", out)
    }

    @Test fun inlineCodeAtPageBottomIsNotDeferredAsCode() {
        val page = "Mara opened the book and began to read.\nCall getUser() to fetch the current user from the server."
        assertFalse(UnspeakableBlockDetector.endsWithUnspeakable(page))
        val codeEnd = "Mara opened the book and began to read.\ndef foo(x): return x*2 print(foo(3))"
        assertTrue(UnspeakableBlockDetector.endsWithUnspeakable(codeEnd))
    }

    @Test fun realCodeBlocksAreStillDetected() {
        listOf(
            "def retry(times, backoff): for attempt in range(times): if attempt > 0: sleep(backoff) call_service()",
            "fun total(items: List<Item>): Int { var sum = 0 for (item in items) { sum += item.price } return sum }",
            "public class Main { public static void main(String[] args) { System.out.println(\"Hello\"); } }",
            "const fs = require('fs'); function read(p) { return fs.readFileSync(p, 'utf8'); } console.log(read('a.txt'));",
            "\$ git status On branch main nothing to commit \$ git log --oneline",
            "{ \"name\": \"Mara\", \"scores\": [12, 9], \"city\": \"Lisbon\" }",
            "SELECT name, score FROM players WHERE score > 10 ORDER BY score DESC;",
            "x = 5\ny = 10\nprint(x + y)",
        ).forEach {
            assertTrue(it, UnspeakableBlockDetector.segment(it).segments.any { s -> s.kind == PageSegmentKind.UNSPEAKABLE })
            assertTrue(it, CodeSpeechGuard.sanitizeTranslation(it, "en").second)
        }
    }

    @Test fun promptStatesInlineCodeRule() {
        val system = TranslationPrompt.systemPrompt("vi")
        assertTrue(system.contains("EQUALLY FIRM RULE"))
        assertTrue(system.contains("NOT a code block"))
        assertTrue(system.contains("never summarize or drop it"))
    }

    @Test fun carryOverDoesNotDeferInlineCodeButStillDefersTrailingRealCode() {
        val inline = CarryOverSession().prepareManualRead(
            raw = "Mara opened the book and began to read.\nGọi hàm getUser() để lấy thông tin người dùng hiện tại từ máy chủ.",
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertTrue(inline.session.pendingUnspeakableBlock.isBlank())
        assertTrue(inline.speakText.contains("getUser()"))
        assertFalse(inline.speakText.contains(UnspeakableBlockDetector.OPEN_MARKER))

        val code = CarryOverSession().prepareManualRead(
            raw = "Mara opened the book and began to read.\ndef foo(x): return x*2 print(foo(3))",
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertTrue(code.session.pendingUnspeakableBlock.isNotBlank())
    }
}
