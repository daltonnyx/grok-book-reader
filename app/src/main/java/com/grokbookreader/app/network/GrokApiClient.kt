package com.grokbookreader.app.network

import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.translation.ReadingContext
import com.grokbookreader.app.translation.TranslationPrompt
import com.grokbookreader.app.usage.TokenUsage
import com.grokbookreader.app.usage.XaiUsageParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class GrokApiException(message: String, val statusCode: Int? = null) : IOException(message)

data class EndpointCheck(
    val name: String,
    val ok: Boolean,
    val statusCode: Int?,
    val detail: String,
)

data class LlmCallResult(
    val text: String,
    val usage: TokenUsage,
    val model: String,
)

data class ConnectionTestReport(
    val authOk: Boolean,
    val translationOk: Boolean,
    val ttsOk: Boolean,
    val checks: List<EndpointCheck>,
) {
    fun summary(): String = buildString {
        append(if (authOk) "Auth succeeded." else "Auth failed.")
        append(' ')
        append(if (translationOk) "Translation succeeded." else "Translation failed.")
        append(' ')
        append(if (ttsOk) "TTS succeeded." else "TTS failed.")
        checks.forEach { check ->
            append('\n')
            append(check.name)
            append(": ")
            if (check.statusCode != null) {
                append("HTTP ")
                append(check.statusCode)
                append(" — ")
            }
            append(check.detail)
        }
    }
}

class GrokApiClient(
    private val http: OkHttpClient = defaultClient(),
    private val baseUrl: String = BASE_URL,
) {
    fun testConnection(
        token: String,
        authMode: AuthMode,
        model: String,
        targetLanguage: String,
        voiceId: String,
        ttsLanguage: String,
    ): ConnectionTestReport {
        val checks = mutableListOf<EndpointCheck>()

        val modelsCheck = getJson("$baseUrl/models", token, "Auth / models")
        checks += modelsCheck

        val translationCheck = runTranslationCheck(token, authMode, model, targetLanguage)
        checks += translationCheck

        val voicesCheck = getJson("$baseUrl/tts/voices", token, "TTS voices")
        checks += voicesCheck

        val ttsCheck = runTtsCheck(token, voiceId, ttsLanguage)
        checks += ttsCheck

        val credentialRejected = checks.any { it.statusCode == 401 || it.statusCode == 403 }
        return ConnectionTestReport(
            authOk = !credentialRejected && (modelsCheck.ok || translationCheck.ok || voicesCheck.ok || ttsCheck.ok),
            translationOk = translationCheck.ok,
            ttsOk = ttsCheck.ok,
            checks = checks,
        )
    }

    fun listModels(token: String): List<String> {
        val request = Request.Builder()
            .url("$baseUrl/models")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw GrokApiException(errorMessage(body, response.code), response.code)
            }
            return parseModelIds(body)
        }
    }

    fun listVoices(token: String): List<VoiceInfo> {
        val request = Request.Builder()
            .url("$baseUrl/tts/voices")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw GrokApiException(errorMessage(body, response.code), response.code)
            }
            return parseVoices(body).ifEmpty { VoiceInfo.FALLBACK }
        }
    }

    fun translate(
        token: String,
        model: String,
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        allowResponsesFallback: Boolean,
        readingContext: ReadingContext? = null,
        bookMemory: String = "",
    ): LlmCallResult {
        return try {
            translateWithChatCompletions(
                token = token,
                model = model,
                pageText = pageText,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                previousContext = previousContext,
                readingContext = readingContext,
                bookMemory = bookMemory,
            )
        } catch (error: GrokApiException) {
            if (!allowResponsesFallback) throw error
            try {
                translateWithResponses(
                    token = token,
                    model = model,
                    pageText = pageText,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    previousContext = previousContext,
                    readingContext = readingContext,
                    bookMemory = bookMemory,
                )
            } catch (fallback: GrokApiException) {
                throw GrokApiException(
                    "Chat Completions failed (${error.statusCode}: ${error.message}). Responses fallback failed (${fallback.statusCode}: ${fallback.message}).",
                    fallback.statusCode ?: error.statusCode,
                )
            }
        }
    }

    fun extractBookMemory(
        token: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
    ): LlmCallResult {
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.2)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", userPrompt)),
            )
        val request = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw GrokApiException(errorMessage(body, response.code), response.code)
            }
            return LlmCallResult(
                text = parseChatContent(body),
                usage = XaiUsageParser.parseChatCompletions(body),
                model = model,
            )
        }
    }

    fun synthesize(
        token: String,
        text: String,
        voiceId: String,
        language: String,
        speed: Float,
    ): ByteArray {
        val payload = JSONObject()
            .put("text", text)
            .put("voice_id", voiceId)
            .put("language", language)
            .put(
                "output_format",
                JSONObject()
                    .put("codec", "mp3")
                    .put("sample_rate", 24000)
                    .put("bit_rate", 128000),
            )
            .put("speed", speed.coerceIn(0.7f, 1.5f).toDouble())

        val request = Request.Builder()
            .url("$baseUrl/tts")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON))
            .build()

        http.newCall(request).execute().use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) {
                val message = bytes.toString(Charsets.UTF_8)
                throw GrokApiException(errorMessage(message, response.code), response.code)
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.contains("application/json")) {
                return decodeJsonAudio(bytes.toString(Charsets.UTF_8))
            }
            if (bytes.isEmpty()) {
                throw GrokApiException("Grok TTS returned empty audio.")
            }
            return bytes
        }
    }

    private fun translateWithChatCompletions(
        token: String,
        model: String,
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        readingContext: ReadingContext? = null,
        bookMemory: String = "",
    ): LlmCallResult {
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.3)
            .put(
                "messages",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("role", "system")
                            .put("content", TranslationPrompt.systemPrompt(targetLanguage, bookMemory)),
                    )
                    .put(
                        JSONObject()
                            .put("role", "user")
                            .put(
                                "content",
                                TranslationPrompt.userPrompt(
                                    pageText = pageText,
                                    sourceLanguage = sourceLanguage,
                                    targetLanguage = targetLanguage,
                                    previousContext = previousContext,
                                    readingContext = readingContext,
                                ),
                            ),
                    ),
            )

        val request = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON))
            .build()

        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw GrokApiException(errorMessage(body, response.code), response.code)
            }
            val content = parseChatContent(body)
            val cleaned = TranslationPrompt.stripModelArtifacts(content)
            if (cleaned.isBlank()) {
                throw GrokApiException("Grok returned an empty translation.")
            }
            return LlmCallResult(
                text = cleaned,
                usage = XaiUsageParser.parseChatCompletions(body),
                model = model,
            )
        }
    }

    private fun translateWithResponses(
        token: String,
        model: String,
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        readingContext: ReadingContext? = null,
        bookMemory: String = "",
    ): LlmCallResult {
        val payload = JSONObject()
            .put("model", model)
            .put("store", false)
            .put("instructions", TranslationPrompt.systemPrompt(targetLanguage, bookMemory))
            .put(
                "input",
                TranslationPrompt.userPrompt(
                    pageText = pageText,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    previousContext = previousContext,
                    readingContext = readingContext,
                ),
            )

        val request = Request.Builder()
            .url("$baseUrl/responses")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON))
            .build()

        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw GrokApiException(errorMessage(body, response.code), response.code)
            }
            val content = parseResponsesContent(body)
            val cleaned = TranslationPrompt.stripModelArtifacts(content)
            if (cleaned.isBlank()) {
                throw GrokApiException("Grok Responses API returned an empty translation.")
            }
            return LlmCallResult(
                text = cleaned,
                usage = XaiUsageParser.parseResponses(body),
                model = model,
            )
        }
    }

    private fun getJson(url: String, token: String, name: String): EndpointCheck {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                EndpointCheck(
                    name = name,
                    ok = response.isSuccessful,
                    statusCode = response.code,
                    detail = if (response.isSuccessful) "OK" else errorMessage(body, response.code),
                )
            }
        } catch (error: Exception) {
            EndpointCheck(name, false, null, error.message ?: "Request failed.")
        }
    }

    private fun runTranslationCheck(
        token: String,
        authMode: AuthMode,
        model: String,
        targetLanguage: String,
    ): EndpointCheck {
        return try {
            val translated = translate(
                token = token,
                model = model,
                pageText = "Hello.",
                sourceLanguage = "en",
                targetLanguage = targetLanguage,
                previousContext = null,
                allowResponsesFallback = authMode == AuthMode.OAUTH,
            )
            EndpointCheck(
                name = "Translation",
                ok = translated.text.isNotBlank(),
                statusCode = 200,
                detail = if (translated.text.isNotBlank()) "OK" else "Empty translation.",
            )
        } catch (error: GrokApiException) {
            EndpointCheck("Translation", false, error.statusCode, error.message ?: "Translation failed.")
        } catch (error: Exception) {
            EndpointCheck("Translation", false, null, error.message ?: "Translation failed.")
        }
    }

    private fun runTtsCheck(token: String, voiceId: String, language: String): EndpointCheck {
        return try {
            val audio = synthesize(
                token = token,
                text = "Xin chào.",
                voiceId = voiceId,
                language = language,
                speed = 1.0f,
            )
            EndpointCheck(
                name = "TTS",
                ok = audio.isNotEmpty(),
                statusCode = 200,
                detail = if (audio.isNotEmpty()) "OK (${audio.size} bytes)" else "Empty audio.",
            )
        } catch (error: GrokApiException) {
            EndpointCheck("TTS", false, error.statusCode, error.message ?: "TTS failed.")
        } catch (error: Exception) {
            EndpointCheck("TTS", false, null, error.message ?: "TTS failed.")
        }
    }

    companion object {
        const val BASE_URL = "https://api.x.ai/v1"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()

        fun parseChatContent(body: String): String {
            val json = JSONObject(body)
            val choices = json.optJSONArray("choices") ?: JSONArray()
            if (choices.length() == 0) {
                throw GrokApiException("Grok translation response had no choices.")
            }
            val message = choices.getJSONObject(0).optJSONObject("message")
            val content = message?.opt("content")
            return when (content) {
                is String -> content
                is JSONArray -> buildString {
                    for (i in 0 until content.length()) {
                        val item = content.opt(i)
                        if (item is JSONObject) append(item.optString("text"))
                        else if (item is String) append(item)
                    }
                }
                else -> message?.optString("content").orEmpty()
            }
        }

        fun parseResponsesContent(body: String): String {
            val json = JSONObject(body)
            val direct = json.optString("output_text")
            if (direct.isNotBlank()) return direct
            val output = json.optJSONArray("output") ?: JSONArray()
            val builder = StringBuilder()
            for (i in 0 until output.length()) {
                val item = output.optJSONObject(i) ?: continue
                val content = item.optJSONArray("content") ?: continue
                for (j in 0 until content.length()) {
                    val part = content.optJSONObject(j) ?: continue
                    val text = part.optString("text")
                    if (text.isNotBlank()) {
                        if (builder.isNotEmpty()) builder.append('\n')
                        builder.append(text)
                    }
                }
            }
            return builder.toString()
        }

        fun parseVoices(body: String): List<VoiceInfo> {
            val json = JSONObject(body)
            val array = json.optJSONArray("voices") ?: return emptyList()
            return buildList {
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i) ?: continue
                    val id = item.optString("voice_id").ifBlank { item.optString("id") }
                    if (id.isBlank()) continue
                    add(
                        VoiceInfo(
                            voiceId = id,
                            name = item.optString("name").ifBlank { id.replaceFirstChar { ch -> ch.uppercase() } },
                            language = item.optString("language").ifBlank { "multilingual" },
                            gender = item.optString("gender").ifBlank { null },
                        ),
                    )
                }
            }
        }

        fun parseModelIds(body: String): List<String> {
            val json = JSONObject(body)
            val array = json.optJSONArray("data") ?: json.optJSONArray("models") ?: return emptyList()
            return buildList {
                for (i in 0 until array.length()) {
                    val item = array.opt(i)
                    when (item) {
                        is JSONObject -> {
                            val id = item.optString("id").ifBlank { item.optString("name") }
                            if (id.isNotBlank()) add(id)
                        }
                        is String -> add(item)
                    }
                }
            }
        }

        fun errorMessage(body: String, code: Int): String {
            val parsed = runCatching {
                val json = JSONObject(body)
                json.optString("error").ifBlank {
                    json.optJSONObject("error")?.optString("message").orEmpty()
                }.ifBlank { json.optString("message") }
            }.getOrNull()
            return parsed?.takeIf { it.isNotBlank() } ?: "xAI request failed ($code)."
        }

        private fun decodeJsonAudio(body: String): ByteArray {
            val json = JSONObject(body)
            val encoded = json.optString("audio")
            if (encoded.isBlank()) {
                throw GrokApiException("Grok TTS JSON response did not include audio.")
            }
            return android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        }
    }
}
