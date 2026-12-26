package com.grokbookreader.app.network

import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.translation.TranslationPrompt
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class GrokApiException(message: String, val statusCode: Int? = null) : IOException(message)

class GrokApiClient(
    private val http: OkHttpClient = defaultClient(),
    private val baseUrl: String = BASE_URL,
) {
    fun testConnection(apiKey: String): String {
        val request = Request.Builder()
            .url("$baseUrl/models")
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw GrokApiException(errorMessage(body, response.code), response.code)
            }
            val models = parseModelIds(body)
            return if (models.isEmpty()) {
                "Connected to xAI."
            } else {
                "Connected. ${models.size} models available."
            }
        }
    }

    fun listModels(apiKey: String): List<String> {
        val request = Request.Builder()
            .url("$baseUrl/models")
            .header("Authorization", "Bearer $apiKey")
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

    fun listVoices(apiKey: String): List<VoiceInfo> {
        val request = Request.Builder()
            .url("$baseUrl/tts/voices")
            .header("Authorization", "Bearer $apiKey")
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
        apiKey: String,
        model: String,
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
    ): String {
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.3)
            .put(
                "messages",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("role", "system")
                            .put("content", TranslationPrompt.systemPrompt(targetLanguage)),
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
                                ),
                            ),
                    ),
            )

        val request = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $apiKey")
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
            return cleaned
        }
    }

    fun synthesize(
        apiKey: String,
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
            .header("Authorization", "Bearer $apiKey")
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
