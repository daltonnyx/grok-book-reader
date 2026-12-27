package com.grokbookreader.app.errors

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class ErrorLogSource {
    TRANSLATION,
    TTS,
    BOOK_MEMORY,
    GLOSSARY_REWRITE,
    AUTH,
    CAPTURE_PLAYBACK,
    OTHER,
}

enum class ErrorLogFilter {
    ALL,
    TRANSLATION,
    TTS,
    BOOK_MEMORY,
    AUTH,
    OTHER,
}

data class ErrorLogEntry(
    val id: String,
    val timestampMs: Long,
    val source: ErrorLogSource,
    val endpoint: String,
    val httpStatus: Int?,
    val message: String,
    val rawBody: String,
    val bookTitle: String,
) {
    fun statusLabel(): String = when {
        httpStatus != null -> "HTTP $httpStatus"
        looksLikeNetwork() -> "Network"
        else -> "Local"
    }

    fun matches(filter: ErrorLogFilter): Boolean = when (filter) {
        ErrorLogFilter.ALL -> true
        ErrorLogFilter.TRANSLATION -> source == ErrorLogSource.TRANSLATION
        ErrorLogFilter.TTS -> source == ErrorLogSource.TTS
        ErrorLogFilter.BOOK_MEMORY -> source == ErrorLogSource.BOOK_MEMORY
        ErrorLogFilter.AUTH -> source == ErrorLogSource.AUTH
        ErrorLogFilter.OTHER -> source == ErrorLogSource.GLOSSARY_REWRITE ||
            source == ErrorLogSource.CAPTURE_PLAYBACK ||
            source == ErrorLogSource.OTHER
    }

    private fun looksLikeNetwork(): Boolean {
        val text = "$message $rawBody".lowercase()
        return listOf(
            "unable to resolve",
            "unknownhost",
            "timeout",
            "timed out",
            "failed to connect",
            "connection",
            "network",
            "unreachable",
        ).any { it in text }
    }
}

object ErrorLogRedactor {
    private val bearer = Regex("(?i)bearer\\s+\\S+")
    private val xaiKey = Regex("xai-[A-Za-z0-9._\\-]+")
    private val namedSecret = Regex(
        "(?i)(\"?\\b(?:access_token|refresh_token|id_token|device_code|api[_-]?key)\\b\"?\\s*[:=]\\s*\"?)([^\"\\s,}]+)",
    )

    fun redact(text: String): String {
        if (text.isEmpty()) return text
        return namedSecret.replace(xaiKey.replace(bearer.replace(text, "Bearer [REDACTED]"), "[REDACTED]")) {
            it.groupValues[1] + "[REDACTED]"
        }
    }
}

interface ErrorLogPersistence {
    fun read(): String?
    fun write(json: String)
}

class FileErrorLogPersistence(
    private val file: File,
) : ErrorLogPersistence {
    override fun read(): String? = file.takeIf { it.isFile }?.readText()

    override fun write(json: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(json)
        try {
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

class InMemoryErrorLogPersistence(
    initial: String? = null,
) : ErrorLogPersistence {
    private var stored: String? = initial
    override fun read(): String? = stored
    override fun write(json: String) {
        stored = json
    }
}

class ErrorLogRepository(
    private val persistence: ErrorLogPersistence,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
) {
    private val _entries = MutableStateFlow(load())
    val entries: StateFlow<List<ErrorLogEntry>> = _entries.asStateFlow()

    @Synchronized
    fun record(
        source: ErrorLogSource,
        message: String,
        endpoint: String = "",
        httpStatus: Int? = null,
        rawBody: String = "",
        bookTitle: String = "",
    ): ErrorLogEntry {
        val entry = ErrorLogEntry(
            id = idFactory(),
            timestampMs = clock(),
            source = source,
            endpoint = ErrorLogRedactor.redact(endpoint).take(MAX_RAW_CHARS),
            httpStatus = httpStatus,
            message = ErrorLogRedactor.redact(message.ifBlank { "Unknown error." }).take(MAX_RAW_CHARS),
            rawBody = ErrorLogRedactor.redact(rawBody).take(MAX_RAW_CHARS),
            bookTitle = bookTitle.trim(),
        )
        val next = (listOf(entry) + _entries.value).take(MAX_ENTRIES)
        persist(next)
        _entries.value = next
        return entry
    }

    @Synchronized
    fun clear() {
        persist(emptyList())
        _entries.value = emptyList()
    }

    fun filtered(filter: ErrorLogFilter): List<ErrorLogEntry> =
        _entries.value.filter { it.matches(filter) }

    fun formatForClipboard(entries: List<ErrorLogEntry> = _entries.value): String {
        if (entries.isEmpty()) return "No errors recorded yet."
        return entries.joinToString("\n\n") { formatEntry(it) }
    }

    fun formatEntry(entry: ErrorLogEntry): String = buildString {
        append(formatTimestamp(entry.timestampMs))
        append(" · ")
        append(entry.source.name)
        append(" · ")
        append(entry.statusLabel())
        append('\n')
        if (entry.endpoint.isNotBlank()) {
            append(ErrorLogRedactor.redact(entry.endpoint))
            append('\n')
        }
        if (entry.bookTitle.isNotBlank()) {
            append("Book: ")
            append(entry.bookTitle)
            append('\n')
        }
        append(ErrorLogRedactor.redact(entry.message))
        if (entry.rawBody.isNotBlank() && entry.rawBody != entry.message) {
            append('\n')
            append(ErrorLogRedactor.redact(entry.rawBody))
        }
    }

    private fun load(): List<ErrorLogEntry> {
        val raw = persistence.read() ?: return emptyList()
        return runCatching {
            val array = JSONObject(raw).optJSONArray("entries") ?: JSONArray()
            buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    decode(item)?.let { add(it) }
                }
            }.sortedByDescending { it.timestampMs }.take(MAX_ENTRIES)
        }.getOrDefault(emptyList())
    }

    private fun persist(entries: List<ErrorLogEntry>) {
        val array = JSONArray()
        entries.forEach { array.put(encode(it)) }
        persistence.write(JSONObject().put("entries", array).toString())
    }

    private fun encode(entry: ErrorLogEntry): JSONObject = JSONObject()
        .put("id", entry.id)
        .put("timestampMs", entry.timestampMs)
        .put("source", entry.source.name)
        .put("endpoint", entry.endpoint)
        .put("httpStatus", entry.httpStatus ?: JSONObject.NULL)
        .put("message", entry.message)
        .put("rawBody", entry.rawBody)
        .put("bookTitle", entry.bookTitle)

    private fun decode(json: JSONObject): ErrorLogEntry? {
        val id = json.optString("id").ifBlank { return null }
        val source = runCatching { ErrorLogSource.valueOf(json.optString("source")) }
            .getOrDefault(ErrorLogSource.OTHER)
        val status = if (json.isNull("httpStatus")) null else json.optInt("httpStatus")
        return ErrorLogEntry(
            id = id,
            timestampMs = json.optLong("timestampMs", 0L),
            source = source,
            endpoint = ErrorLogRedactor.redact(json.optString("endpoint")),
            httpStatus = status,
            message = ErrorLogRedactor.redact(json.optString("message")),
            rawBody = ErrorLogRedactor.redact(json.optString("rawBody")).take(MAX_RAW_CHARS),
            bookTitle = json.optString("bookTitle"),
        )
    }

    companion object {
        const val MAX_ENTRIES = 200
        const val MAX_RAW_CHARS = 2000
        const val FILE_NAME = "error_logs.json"

        fun formatTimestamp(timestampMs: Long): String =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))
    }
}
