package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.errors.ErrorLogFilter
import com.grokbookreader.app.errors.ErrorLogRepository
import com.grokbookreader.app.errors.ErrorLogSource
import com.grokbookreader.app.errors.FileErrorLogPersistence
import com.grokbookreader.app.errors.InMemoryErrorLogPersistence
import com.grokbookreader.app.network.GrokApiClient
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ErrorLogTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun recordsPersistsAndReloadsNewestFirst() {
        val file = temp.newFile("error_logs.json")
        val clock = AtomicLong(1_000L)
        val ids = AtomicInteger(0)
        val repository = ErrorLogRepository(
            persistence = FileErrorLogPersistence(file),
            clock = { clock.getAndIncrement() },
            idFactory = { "id-${ids.incrementAndGet()}" },
        )

        repository.record(ErrorLogSource.TRANSLATION, "first", endpoint = "POST /v1/chat/completions", httpStatus = 500)
        repository.record(ErrorLogSource.TTS, "second", endpoint = "POST /v1/tts", httpStatus = 429)
        repository.record(ErrorLogSource.AUTH, "third", endpoint = "POST /oauth2/token", httpStatus = 401)

        assertThat(repository.entries.value.map { it.message }).containsExactly("third", "second", "first").inOrder()

        val reloaded = ErrorLogRepository(FileErrorLogPersistence(file))
        assertThat(reloaded.entries.value.map { it.message }).containsExactly("third", "second", "first").inOrder()
        assertThat(reloaded.entries.value.map { it.httpStatus }).containsExactly(401, 429, 500).inOrder()
        assertThat(file.readText()).contains("\"entries\"")
    }

    @Test
    fun ringBufferKeepsTwoHundredNewestAndDropsOldest() {
        val persistence = InMemoryErrorLogPersistence()
        val clock = AtomicLong(1L)
        val ids = AtomicInteger(0)
        val repository = ErrorLogRepository(
            persistence = persistence,
            clock = { clock.getAndIncrement() },
            idFactory = { "id-${ids.incrementAndGet()}" },
        )

        repeat(205) { index ->
            repository.record(ErrorLogSource.OTHER, "entry-$index")
        }

        val entries = repository.entries.value
        assertThat(entries).hasSize(ErrorLogRepository.MAX_ENTRIES)
        assertThat(entries.first().message).isEqualTo("entry-204")
        assertThat(entries.last().message).isEqualTo("entry-5")
        assertThat(entries.map { it.message }).doesNotContain("entry-0")
        assertThat(entries.map { it.message }).doesNotContain("entry-4")

        val reloaded = ErrorLogRepository(persistence)
        assertThat(reloaded.entries.value).hasSize(200)
        assertThat(reloaded.entries.value.first().message).isEqualTo("entry-204")
        assertThat(reloaded.entries.value.last().message).isEqualTo("entry-5")
    }

    @Test
    fun redactsBearerKeysAndOAuthTokensInMessageAndRawBody() {
        val repository = ErrorLogRepository(InMemoryErrorLogPersistence())
        val entry = repository.record(
            source = ErrorLogSource.AUTH,
            message = "Rejected Bearer abc.def-token and key xai-secretKey_1",
            endpoint = "POST /v1/chat/completions Authorization: Bearer live-token",
            rawBody = """{"error":"denied","access_token":"oauth-access","refresh_token":"oauth-refresh","hint":"Bearer xyz"}""",
            bookTitle = "Dune",
        )

        assertThat(entry.message).doesNotContain("abc.def-token")
        assertThat(entry.message).doesNotContain("xai-secretKey_1")
        assertThat(entry.message).contains("Bearer [REDACTED]")
        assertThat(entry.message).contains("[REDACTED]")
        assertThat(entry.endpoint).doesNotContain("live-token")
        assertThat(entry.rawBody).doesNotContain("oauth-access")
        assertThat(entry.rawBody).doesNotContain("oauth-refresh")
        assertThat(entry.rawBody).doesNotContain("xyz")
        assertThat(entry.rawBody).contains("[REDACTED]")

        val copied = repository.formatForClipboard()
        assertThat(copied).doesNotContain("abc.def-token")
        assertThat(copied).doesNotContain("xai-secretKey_1")
        assertThat(copied).doesNotContain("oauth-access")
        assertThat(copied).doesNotContain("live-token")
        assertThat(copied).contains("[REDACTED]")
    }

    @Test
    fun filtersBySourceAndClearsLogs() {
        val persistence = InMemoryErrorLogPersistence()
        val repository = ErrorLogRepository(persistence)
        repository.record(ErrorLogSource.TRANSLATION, "translate")
        repository.record(ErrorLogSource.TTS, "speak")
        repository.record(ErrorLogSource.BOOK_MEMORY, "memory")
        repository.record(ErrorLogSource.AUTH, "auth")
        repository.record(ErrorLogSource.GLOSSARY_REWRITE, "rewrite")
        repository.record(ErrorLogSource.CAPTURE_PLAYBACK, "capture")

        assertThat(repository.filtered(ErrorLogFilter.TRANSLATION).map { it.message }).containsExactly("translate")
        assertThat(repository.filtered(ErrorLogFilter.TTS).map { it.message }).containsExactly("speak")
        assertThat(repository.filtered(ErrorLogFilter.BOOK_MEMORY).map { it.message }).containsExactly("memory")
        assertThat(repository.filtered(ErrorLogFilter.AUTH).map { it.message }).containsExactly("auth")
        assertThat(repository.filtered(ErrorLogFilter.OTHER).map { it.message }).containsExactly("capture", "rewrite").inOrder()
        assertThat(repository.filtered(ErrorLogFilter.ALL)).hasSize(6)

        repository.clear()
        assertThat(repository.entries.value).isEmpty()
        assertThat(repository.filtered(ErrorLogFilter.ALL)).isEmpty()
        assertThat(ErrorLogRepository(persistence).entries.value).isEmpty()
    }

    @Test
    fun grokApiErrorLoggingPreservesHttpStatusAndRawBody() {
        val raw = """{"code":"rate_limit","error":{"message":"Too many requests","type":"rate_limit_error"}}"""
        val failure = GrokApiClient.httpError("POST /v1/chat/completions", raw, 429)
        val repository = ErrorLogRepository(InMemoryErrorLogPersistence())

        val entry = repository.record(
            source = ErrorLogSource.TRANSLATION,
            message = failure.message ?: "Translation failed.",
            endpoint = failure.endpoint,
            httpStatus = failure.statusCode,
            rawBody = failure.rawBody,
            bookTitle = "The Hobbit",
        )

        assertThat(entry.httpStatus).isEqualTo(429)
        assertThat(entry.statusLabel()).isEqualTo("HTTP 429")
        assertThat(entry.endpoint).isEqualTo("POST /v1/chat/completions")
        assertThat(entry.rawBody).isEqualTo(raw)
        assertThat(entry.message).contains("Too many requests")
        assertThat(entry.bookTitle).isEqualTo("The Hobbit")

        val reloaded = ErrorLogRepository(
            InMemoryErrorLogPersistence(
                """{"entries":[{"id":"keep","timestampMs":9,"source":"TTS","endpoint":"POST /v1/tts","httpStatus":500,"message":"TTS failed","rawBody":${org.json.JSONObject.quote(raw)},"bookTitle":"The Hobbit"}]}""",
            ),
        )
        assertThat(reloaded.entries.value.single().httpStatus).isEqualTo(500)
        assertThat(reloaded.entries.value.single().rawBody).isEqualTo(raw)
    }
}
