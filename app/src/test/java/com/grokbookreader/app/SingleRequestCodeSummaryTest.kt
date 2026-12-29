package com.grokbookreader.app

import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.playback.CarryOverSession
import com.grokbookreader.app.translation.CodeSpeechGuard
import com.grokbookreader.app.translation.TranslationPrompt
import com.grokbookreader.app.translation.UnspeakableBlockDetector
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SingleRequestCodeSummaryTest {
    private val code1 = "def count_words(path): text = open(path).read() return len(text.split())"
    private val code2 = "for item in items: print(item.name)"
    private val sql = "SELECT name, score FROM players WHERE score > 10 ORDER BY score DESC;"
    private val prose = "The harbor lights came on while Mara folded the letter and waited by the door."
    private val vi = "Đoạn mã ở đây được bỏ qua."

    private data class Call(val path: String, val system: String, val user: String)
    private val calls = mutableListOf<Call>()
    private var reply = ""
    private var failChat = false
    private val tempDirs = mutableListOf<File>()

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val json = JSONObject(buffer.readUtf8())
        val path = request.url.encodedPath
        val chat = path.endsWith("/chat/completions")
        if (chat) {
            val messages = json.getJSONArray("messages")
            calls += Call(path, messages.getJSONObject(0).getString("content"), messages.getJSONObject(1).getString("content"))
        } else {
            calls += Call(path, json.getString("instructions"), json.getString("input"))
        }
        val failing = chat && failChat
        val body = when {
            failing -> "{}"
            chat -> JSONObject().put("choices", JSONArray().put(
                JSONObject().put("message", JSONObject().put("content", reply)),
            )).toString()
            else -> JSONObject().put("output_text", reply).toString()
        }
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(if (failing) 400 else 200)
            .message(if (failing) "Bad Request" else "OK")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }.build()

    private val api = GrokApiClient(http = http, baseUrl = "https://example.invalid")

    @After fun cleanup() {
        tempDirs.forEach { it.deleteRecursively() }
    }

    private fun count(text: String, part: String): Int = text.windowed(part.length).count { it == part }

    private fun translate(page: String, fallback: Boolean = false): String = runBlocking {
        CodeSpeechGuard.translateOnce("vi", summarizeEnabled = true) {
            api.translate(
                token = "test",
                model = "test",
                pageText = page,
                sourceLanguage = "en",
                targetLanguage = "vi",
                previousContext = null,
                allowResponsesFallback = fallback,
            ).text
        }
    }

    private fun leakyReply() =
        "Đây là đoạn mở đầu.\n" + code1 + "\n\n" + code2 + "\n}\n" +
            "Bây giờ chúng ta xem truy vấn.\n" + sql + "\n" + sql + "\nĐây là đoạn kết."

    private fun assertOnePlaceholderPerBlock(out: String) {
        assertEquals(out, 2, count(out, vi))
        assertFalse(out, out.contains("count_words"))
        assertFalse(out, out.contains("SELECT"))
        assertTrue(out, out.contains("Đây là đoạn mở đầu."))
        assertTrue(out, out.contains("Đây là đoạn kết."))
    }

    @Test fun chatReplyWithCodeMakesOneRequestAndOnePlaceholderPerBlock() {
        reply = leakyReply()
        val out = translate(UnspeakableBlockDetector.wrapUnspeakableBlocks(prose + "\n\n" + code1))
        assertEquals(1, calls.size)
        assertOnePlaceholderPerBlock(out)
    }

    @Test fun responsesFallbackDoesNotAddAnotherRequestForCode() {
        failChat = true
        reply = leakyReply()
        val out = translate(UnspeakableBlockDetector.wrapCompleteBlock(code1), fallback = true)
        assertEquals(1, calls.count { it.path.endsWith("/chat/completions") })
        assertEquals(1, calls.count { it.path.endsWith("/responses") })
        assertOnePlaceholderPerBlock(out)
        val call = calls.last()
        assertTrue(call.system.contains("HARD, NON-NEGOTIABLE RULE"))
        assertTrue(call.user.contains("<code_block>"))
        assertTrue(call.user.endsWith(TranslationPrompt.codeSummaryReminder("vi")))
    }

    @Test fun manualPrefetchAndCarryOverPagesEachMakeOneRequest() {
        val manual = CarryOverSession().prepareManualRead(
            raw = prose + "\n\n" + code1 + "\n\n" + prose,
            deferTrailingSentence = false,
            summarizeUnspeakable = true,
        )
        reply = leakyReply()
        assertOnePlaceholderPerBlock(translate(manual.speakText))
        assertEquals(1, calls.size)

        // Prefetch and manual page turns both prepare the next page as a continuation.
        calls.clear()
        val prefetched = CarryOverSession(lastRawCapturedPage = prose).prepareContinuation(
            raw = code1 + "\n\nThe next paragraph explains what the function does.",
            summarizeUnspeakable = true,
            deferUnspeakable = false,
            deferTrailingSentence = false,
        )
        assertOnePlaceholderPerBlock(translate(prefetched.speakText))
        assertEquals(1, calls.size)

        calls.clear()
        val first = CarryOverSession().prepareManualRead(
            raw = prose + "\n\ndef count_words(path):\nwith open(path) as handle:",
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertTrue(first.session.pendingUnspeakableBlock.isNotBlank())
        val second = first.session.prepareContinuation(
            raw = "text = handle.read()\nreturn len(text.split())\n\nThat was the whole function.",
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertOnePlaceholderPerBlock(translate(second.speakText))
        assertEquals(1, calls.size)
        assertTrue(calls.single().user.contains("<code_block>"))
        assertTrue(calls.single().user.contains("</code_block>"))

        calls.clear()
        val flushed = first.session.flushPendingUnspeakable()
        assertOnePlaceholderPerBlock(translate(flushed.speakText))
        assertEquals(1, calls.size)
    }

    @Test fun oldVerbatimCacheEntryIsReplacedWithOneRequest() {
        val dir = Files.createTempDirectory("v50-cache").toFile()
        tempDirs += dir
        val store = BookPageStore(dir)
        val source = UnspeakableBlockDetector.wrapCompleteBlock(code1)
        store.savePage(
            bookId = "book", sourceText = source, translatedText = code1,
            sourceLanguage = "en", targetLanguage = "vi", translationModel = "test",
            ttsVoice = "eve", summarizeUnspeakableBlocks = true, carryOverSplitRatio = 0f,
            audioChunks = listOf(byteArrayOf(1)),
        )
        val cached = store.findCachedPage(
            bookId = "book", normalizedText = source, targetLanguage = "vi",
            summarizeUnspeakableBlocks = true, ttsVoice = "eve",
        )!!
        reply = code1 + "\n" + code2
        val out = if (CodeSpeechGuard.cachedTranslationIsVerbatimCode(cached.page.translatedText, true)) {
            translate(source)
        } else {
            cached.page.translatedText
        }
        assertEquals(1, calls.size)
        assertEquals(1, count(out, vi))
    }

    @Test fun markedSummariesAreUnwrappedAndNeverSpokenAsMarkers() = runBlocking {
        var requests = 0
        val out = CodeSpeechGuard.translateOnce("vi", true) {
            requests++
            "Đầu trang.\n[[CS]]Ví dụ mã Python: một hàm đọc tệp và đếm số từ.[[/CS]]\nCuối trang."
        }
        assertEquals(1, requests)
        assertEquals("Đầu trang.\nVí dụ mã Python: một hàm đọc tệp và đếm số từ.\nCuối trang.", out)

        val leaked = CodeSpeechGuard.translateOnce("en", true) {
            "Before.\n[[CS]]" + code1 + "[[/CS]]\nAfter the first block.\n<code_block>\n" + sql + "\n" + code2 + "\n</code_block>"
        }
        assertEquals(leaked, 2, count(leaked, "Code block skipped."))
        assertFalse(leaked.contains("[["))
        assertFalse(leaked.contains("code_block"))
    }

    @Test fun disabledSummariesStillStripMarkers() = runBlocking {
        val out = CodeSpeechGuard.translateOnce("en", false) { "[[CS]]A short summary.[[/CS]]" }
        assertEquals("A short summary.", out)
    }

    @Test fun promptContainsHardRuleJoinedParagraphNoteAndDelimiters() {
        val system = TranslationPrompt.systemPrompt("vi", bookMemory = "Some book memory.")
        val hard = system.indexOf("HARD, NON-NEGOTIABLE RULE")
        assertTrue(hard >= 0)
        assertTrue(hard < system.indexOf("Preserve the author's tone"))
        listOf(
            "pseudocode", "terminal/shell", "logs", "stack traces", "JSON, YAML, XML, HTML", "SQL",
            "regexes", "file paths", "lists of identifiers", "config files", "data tables",
            "joined code lines into one paragraph with no indentation",
            "<code_block>…</code_block>", "at most 20 words", "Inline code words",
            "Shell session", "JSON data", "[[CS]]",
        ).forEach { assertTrue(it, system.contains(it)) }

        val page = UnspeakableBlockDetector.wrapUnspeakableBlocks(prose + "\n\n" + code1)
        val user = TranslationPrompt.userPrompt(page, "en", "vi", null)
        assertTrue(user.contains("<code_block>\n"))
        assertTrue(user.contains("\n</code_block>"))
        assertFalse(user.contains("[UNSPEAKABLE_BLOCK]"))
        assertTrue(user.substring(user.indexOf(TranslationPrompt.TRANSLATE_OPEN)).contains("<code_block>"))
        assertTrue(user.endsWith(TranslationPrompt.codeSummaryReminder("vi")))
    }

    @Test fun readerEngineHasOnlyTheSingleTranslationCall() {
        val file = listOf(
            File("src/main/java/com/grokbookreader/app/playback/ReaderEngine.kt"),
            File("app/src/main/java/com/grokbookreader/app/playback/ReaderEngine.kt"),
        ).first { it.exists() }
        val source = file.readText()
        assertEquals(1, Regex("\\bapi\\.translate\\(").findAll(source).count())
        assertTrue(source.contains("CodeSpeechGuard.translateOnce("))
    }
}
