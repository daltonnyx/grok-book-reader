package com.grokbookreader.app.network

import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.translation.ReadingContext
import com.grokbookreader.app.translation.TranslationPrompt
import com.grokbookreader.app.usage.TokenUsage
import com.grokbookreader.app.usage.XaiUsageParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class GrokApiException(
    message: String,
    val statusCode: Int? = null,
    val rawBody: String = "",
    val endpoint: String = "",
) : IOException(message)

data class EndpointCheck(
    val name: String,
    val ok: Boolean,
    val statusCode: Int?,
    val detail: String,
    val rawBody: String = "",
    val endpoint: String = "",
)

data class LlmCallResult(
    val text: String,
    val usage: TokenUsage,
    val model: String,
    /** v60: scene parsed from the same response, or null if missing/malformed. */
    val scene: com.grokbookreader.app.translation.SceneContext? = null,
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
    /** Supplies the user's per-model reasoning effort choices. */
    @Volatile
    var reasoningEfforts: () -> Map<String, String> = { emptyMap() }
    /** Called when a request had to be retried without its reasoning effort. */
    @Volatile
    var onReasoningRetry: ((model: String, endpoint: String, errorBody: String) -> Unit)? = null
    /** v68: called when a comic stream request fails, with the HTTP status and body. */
    @Volatile
    var onStreamFailure: ((status: Int, endpoint: String, body: String) -> Unit)? = null

    private fun executeTranslation(original: Request, payload: JSONObject, endpoint: String, responses: Boolean): Response {
        val model = payload.optString("model")
        val effort = ReasoningEffort.effective(model, reasoningEfforts())
        val bodyPayload = JSONObject(payload.toString())
        if (effort != null) {
            if (responses) {
                bodyPayload.put("reasoning", JSONObject().put("effort", effort))
            } else {
                bodyPayload.put("reasoning_effort", effort)
            }
        }
        val client = if (effort != null && http.readTimeoutMillis in 1 until REASONING_READ_TIMEOUT_MS) {
            http.newBuilder().readTimeout(REASONING_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS).build()
        } else {
            http
        }
        val request = original.newBuilder().post(bodyPayload.toString().toRequestBody(JSON)).build()
        val response = com.grokbookreader.app.playback.PageWork.execute(client, request)
        if (effort == null || response.code != 400) return response
        val errorBody = response.peekBody(64 * 1024L).string()
        if (!ReasoningEffort.isReasoningError(response.code, errorBody)) return response
        response.close()
        com.grokbookreader.app.playback.PageWork.current()?.ensureActive()
        runCatching { onReasoningRetry?.invoke(model, endpoint, errorBody) }
        payload.remove("reasoning")
        payload.remove("reasoning_effort")
        val retry = original.newBuilder().post(payload.toString().toRequestBody(JSON)).build()
        return com.grokbookreader.app.playback.PageWork.execute(client, retry)
    }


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

    fun listModels(token: String): List<String> = wrapNetwork("GET /v1/models") {
        val request = Request.Builder()
            .url("$baseUrl/models")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw httpError("GET /v1/models", body, response.code)
            }
            parseModelIds(body)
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
                throw httpError("GET /v1/tts/voices", body, response.code)
            }
            return parseVoices(body).ifEmpty { VoiceInfo.FALLBACK }
        }
    }

    fun listCustomVoices(token: String): List<VoiceInfo> {
        val result = mutableListOf<VoiceInfo>()
        try {
            val seen = HashSet<String>()
            var pagination: String? = null
            for (page in 0 until 10) {
                val builder = requireNotNull(("$baseUrl/custom-voices").toHttpUrlOrNull())
                    .newBuilder().addQueryParameter("limit", "100")
                if (pagination != null) builder.addQueryParameter("pagination_token", pagination)
                val url = builder.build()
                val request = Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .get()
                    .build()
                val next = http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string().orEmpty()
                    result += parseVoices(body).map { it.copy(isCustom = true) }
                    val json = JSONObject(body)
                    if (json.isNull("pagination_token")) null else json.optString("pagination_token").ifBlank { null }
                }
                if (next == null || !seen.add(next)) break
                pagination = next
            }
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Custom voice listing is optional; keep any voices already retrieved.
        }
        return result.distinctBy { it.voiceId.lowercase() }
    }

    fun listAllVoices(token: String): List<VoiceInfo> {
        val builtIn = try {
            listVoices(token)
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            VoiceInfo.FALLBACK
        }
        return (builtIn + listCustomVoices(token)).distinctBy { it.voiceId.lowercase() }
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
        mandatoryGlossary: String = "",
        onAttemptFailed: ((GrokApiException) -> Unit)? = null,
        sceneContext: Boolean = false,
        sceneLine: String = "",
    ): LlmCallResult = wrapNetwork("POST /v1/chat/completions") {
        translateOrFallback(
            token = token,
            model = model,
            pageText = pageText,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            previousContext = previousContext,
            allowResponsesFallback = allowResponsesFallback,
            readingContext = readingContext,
            bookMemory = bookMemory,
            mandatoryGlossary = mandatoryGlossary,
            onAttemptFailed = onAttemptFailed,
            sceneContext = sceneContext,
            sceneLine = sceneLine,
        )
    }

    private fun translateOrFallback(
        token: String,
        model: String,
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        allowResponsesFallback: Boolean,
        readingContext: ReadingContext?,
        bookMemory: String,
        mandatoryGlossary: String,
        onAttemptFailed: ((GrokApiException) -> Unit)?,
        sceneContext: Boolean = false,
        sceneLine: String = "",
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
                mandatoryGlossary = mandatoryGlossary,
                sceneContext = sceneContext,
                sceneLine = sceneLine,
            )
        } catch (error: GrokApiException) {
            val canFallback = allowResponsesFallback &&
                error.statusCode != null &&
                error.statusCode !in 200..299
            if (!canFallback) throw error
            onAttemptFailed?.invoke(error)
            try {
                wrapNetwork("POST /v1/responses") {
                    translateWithResponses(
                        token = token,
                        model = model,
                        pageText = pageText,
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage,
                        previousContext = previousContext,
                        readingContext = readingContext,
                        bookMemory = bookMemory,
                        mandatoryGlossary = mandatoryGlossary,
                        sceneContext = sceneContext,
                        sceneLine = sceneLine,
                    )
                }
            } catch (fallback: GrokApiException) {
                throw GrokApiException(
                    "Chat Completions failed (${error.statusCode}: ${error.message}). Responses fallback failed (${fallback.statusCode}: ${fallback.message}).",
                    fallback.statusCode ?: error.statusCode,
                    fallback.rawBody.ifBlank { error.rawBody },
                    fallback.endpoint.ifBlank { error.endpoint },
                )
            }
        }
    }

    fun translateComicBubbles(
        token: String,
        model: String,
        bubbles: List<ComicBubble>,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        bookMemory: String,
        mandatoryGlossary: String,
        imageDataUri: String?,
        allowResponsesFallback: Boolean,
        onAttemptFailed: ((GrokApiException) -> Unit)? = null,
        sceneContext: Boolean = false,
        sceneLine: String = "",
        recentCast: String = "",
        cacheKey: String? = null,
        stream: Boolean = false,
        onPartialText: ((String) -> Unit)? = null,
        onFirstByte: (() -> Unit)? = null,
        onStreamOutcome: ((deltas: Int, fallbackReason: String?) -> Unit)? = null,
    ): LlmCallResult = wrapNetwork("POST /v1/chat/completions") {
        try {
            comicChatCompletions(
                token = token,
                model = model,
                bubbles = bubbles,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                previousContext = previousContext,
                bookMemory = bookMemory,
                mandatoryGlossary = mandatoryGlossary,
                imageDataUri = imageDataUri,
                sceneContext = sceneContext,
                sceneLine = sceneLine,
                // v68: v65-v67 dropped these, so comic requests were sent without stream=true.
                stream = stream,
                onPartialText = onPartialText,
                onFirstByte = onFirstByte,
                onStreamOutcome = onStreamOutcome,
            )
        } catch (error: GrokApiException) {
            val canFallback = allowResponsesFallback &&
                error.statusCode != null &&
                error.statusCode !in 200..299
            if (!canFallback) throw error
            onAttemptFailed?.invoke(error)
            runCatching { onStreamOutcome?.invoke(0, "Responses API fallback after HTTP " + error.statusCode) }
            try {
                wrapNetwork("POST /v1/responses") {
                    comicResponses(
                        token = token,
                        model = model,
                        bubbles = bubbles,
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage,
                        previousContext = previousContext,
                        bookMemory = bookMemory,
                        mandatoryGlossary = mandatoryGlossary,
                        imageDataUri = imageDataUri,
                sceneContext = sceneContext,
                sceneLine = sceneLine,
                recentCast = recentCast,
                cacheKey = cacheKey,
                    )
                }
            } catch (fallback: GrokApiException) {
                throw GrokApiException(
                    "Chat Completions failed (${error.statusCode}: ${error.message}). Responses fallback failed (${fallback.statusCode}: ${fallback.message}).",
                    fallback.statusCode ?: error.statusCode,
                    fallback.rawBody.ifBlank { error.rawBody },
                    fallback.endpoint.ifBlank { error.endpoint },
                )
            }
        }
    }

    fun extractBookMemory(
        token: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
    ): LlmCallResult = wrapNetwork("POST /v1/chat/completions") {
        extractBookMemoryCall(token, model, systemPrompt, userPrompt)
    }

    private fun extractBookMemoryCall(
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
        executeTranslation(request, payload, "POST /v1/chat/completions", responses = false).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw httpError("POST /v1/chat/completions", body, response.code)
            }
            return try {
                LlmCallResult(
                    text = parseChatContent(body),
                    usage = XaiUsageParser.parseChatCompletions(body),
                    model = model,
                )
            } catch (error: Exception) {
                throw GrokApiException(
                    error.message ?: "Could not parse the Grok response.",
                    response.code,
                    body,
                    "POST /v1/chat/completions",
                )
            }
        }
    }

    @Volatile
    var ttsOptions: () -> TtsOptions = { TtsOptions() }
    @Volatile
    var onTtsRetry: ((errorBody: String) -> Unit)? = null

    fun synthesize(
        token: String,
        text: String,
        voiceId: String,
        language: String,
        speed: Float,
        pauseAfter: Boolean = false,
        options: TtsOptions? = null,
    ): ByteArray = wrapNetwork("POST /v1/tts") {
        synthesizeCall(token, text, voiceId, language, speed, pauseAfter, options ?: ttsOptions())
    }

    private fun synthesizeCall(
        token: String,
        text: String,
        voiceId: String,
        language: String,
        speed: Float,
        pauseAfter: Boolean,
        options: TtsOptions,
    ): ByteArray {
        val payload = TtsRequest.build(text, voiceId, language, speed, options, pauseAfter)
        try {
            return sendTts(token, payload)
        } catch (error: GrokApiException) {
            if (error.statusCode != 400 || !TtsRequest.isNewParameterError(error.rawBody)) throw error
            val legacy = TtsRequest.build(text, voiceId, language, speed, options, pauseAfter, legacy = true)
            if (legacy.toString() == payload.toString()) throw error
            runCatching { onTtsRetry?.invoke(error.rawBody) }
            return sendTts(token, legacy)
        }
    }

    private fun sendTts(token: String, payload: JSONObject): ByteArray {
        val request = Request.Builder()
            .url("$baseUrl/tts")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON))
            .build()

        com.grokbookreader.app.playback.PageWork.execute(http, request).use { response ->
            val bytes = response.body?.bytes() ?: ByteArray(0)
            if (!response.isSuccessful) {
                val message = bytes.toString(Charsets.UTF_8)
                throw httpError("POST /v1/tts", message, response.code)
            }
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.contains("application/json")) {
                return decodeJsonAudio(bytes.toString(Charsets.UTF_8))
            }
            if (bytes.isEmpty()) {
                throw GrokApiException("Grok TTS returned empty audio.", response.code, "", "POST /v1/tts")
            }
            return bytes
        }
    }

    private fun <T> wrapNetwork(endpoint: String, block: () -> T): T {
        return try {
            block()
        } catch (error: GrokApiException) {
            throw error
        } catch (error: IOException) {
            throw GrokApiException(
                error.message ?: "Network request failed.",
                null,
                error.toString(),
                endpoint,
            )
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
        mandatoryGlossary: String = "",
        sceneContext: Boolean = false,
        sceneLine: String = "",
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
                            .put("content", TranslationPrompt.systemPrompt(targetLanguage, bookMemory, sceneContext)),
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
                                    mandatoryGlossary = mandatoryGlossary,
                                    sceneLine = sceneLine,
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

        executeTranslation(request, payload, "POST /v1/chat/completions", responses = false).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw httpError("POST /v1/chat/completions", body, response.code)
            }
            val content = try {
                parseChatContent(body)
            } catch (error: Exception) {
                throw GrokApiException(
                    error.message ?: "Could not parse the Grok translation.",
                    response.code,
                    body,
                    "POST /v1/chat/completions",
                )
            }
            val scene = if (sceneContext) com.grokbookreader.app.translation.SceneContext.parseFromText(content) else null
            val cleaned = TranslationPrompt.stripModelArtifacts(content)
            if (cleaned.isBlank()) {
                throw GrokApiException("Grok returned an empty translation.", response.code, body, "POST /v1/chat/completions")
            }
            return LlmCallResult(
                text = cleaned,
                scene = scene,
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
        mandatoryGlossary: String = "",
        sceneContext: Boolean = false,
        sceneLine: String = "",
    ): LlmCallResult {
        val payload = JSONObject()
            .put("model", model)
            .put("store", false)
            .put("instructions", TranslationPrompt.systemPrompt(targetLanguage, bookMemory, sceneContext))
            .put(
                "input",
                TranslationPrompt.userPrompt(
                    pageText = pageText,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    previousContext = previousContext,
                    readingContext = readingContext,
                    mandatoryGlossary = mandatoryGlossary,
                    sceneLine = sceneLine,
                ),
            )

        val request = Request.Builder()
            .url("$baseUrl/responses")
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON))
            .build()

        executeTranslation(request, payload, "POST /v1/responses", responses = true).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw httpError("POST /v1/responses", body, response.code)
            }
            val content = try {
                parseResponsesContent(body)
            } catch (error: Exception) {
                throw GrokApiException(
                    error.message ?: "Could not parse the Grok Responses translation.",
                    response.code,
                    body,
                    "POST /v1/responses",
                )
            }
            val scene = if (sceneContext) com.grokbookreader.app.translation.SceneContext.parseFromText(content) else null
            val cleaned = TranslationPrompt.stripModelArtifacts(content)
            if (cleaned.isBlank()) {
                throw GrokApiException(
                    "Grok Responses API returned an empty translation.",
                    response.code,
                    body,
                    "POST /v1/responses",
                )
            }
            return LlmCallResult(
                text = cleaned,
                scene = scene,
                usage = XaiUsageParser.parseResponses(body),
                model = model,
            )
        }
    }

    private fun comicChatCompletions(
        token: String,
        model: String,
        bubbles: List<ComicBubble>,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        bookMemory: String,
        mandatoryGlossary: String,
        imageDataUri: String?,
        sceneContext: Boolean = false,
        sceneLine: String = "",
        recentCast: String = "",
        cacheKey: String? = null,
        stream: Boolean = false,
        onPartialText: ((String) -> Unit)? = null,
        onFirstByte: (() -> Unit)? = null,
        onStreamOutcome: ((deltas: Int, fallbackReason: String?) -> Unit)? = null,
    ): LlmCallResult {
        val userText = ComicTranslationPrompt.userPrompt(
            bubbles = bubbles,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            previousContext = previousContext,
            mandatoryGlossary = mandatoryGlossary,
            hasVisionImage = !imageDataUri.isNullOrBlank(),
            sceneLine = sceneLine,
            recentCast = recentCast,
        )
        val userContent: Any = if (imageDataUri.isNullOrBlank()) {
            userText
        } else {
            JSONArray()
                .put(JSONObject().put("type", "text").put("text", userText))
                .put(
                    JSONObject()
                        .put("type", "image_url")
                        .put(
                            "image_url",
                            JSONObject()
                                .put("url", imageDataUri)
                                .put("detail", "high"),
                        ),
                )
        }
        val payload = JSONObject()
            .put("model", model)
            .put("temperature", 0.2)
            .put(
                "messages",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("role", "system")
                            .put(
                                "content",
                                ComicTranslationPrompt.systemPrompt(
                                    targetLanguage,
                                    bookMemory,
                                    hasVisionImage = !imageDataUri.isNullOrBlank(),
                                    sceneContext = sceneContext,
                                ),
                            ),
                    )
                    .put(
                        JSONObject()
                            .put("role", "user")
                            .put("content", userContent),
                    ),
            )
        if (stream) payload.put("stream", true)
        return postComic(token, "$baseUrl/chat/completions", "POST /v1/chat/completions", payload, model, chat = true,
            cacheKey = cacheKey, stream = stream, onPartialText = onPartialText, onFirstByte = onFirstByte,
            onStreamOutcome = onStreamOutcome)
    }

    private fun comicResponses(
        token: String,
        model: String,
        bubbles: List<ComicBubble>,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        bookMemory: String,
        mandatoryGlossary: String,
        imageDataUri: String?,
        sceneContext: Boolean = false,
        sceneLine: String = "",
        recentCast: String = "",
        cacheKey: String? = null,
    ): LlmCallResult {
        val userText = ComicTranslationPrompt.userPrompt(
            bubbles = bubbles,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
            previousContext = previousContext,
            mandatoryGlossary = mandatoryGlossary,
            hasVisionImage = !imageDataUri.isNullOrBlank(),
            sceneLine = sceneLine,
            recentCast = recentCast,
        )
        val content = JSONArray()
            .put(JSONObject().put("type", "input_text").put("text", userText))
        if (!imageDataUri.isNullOrBlank()) {
            content.put(
                JSONObject()
                    .put("type", "input_image")
                    .put("image_url", imageDataUri),
            )
        }
        val payload = JSONObject()
            .put("model", model)
            .put("store", false)
            .put(
                "instructions",
                ComicTranslationPrompt.systemPrompt(
                    targetLanguage,
                    bookMemory,
                    hasVisionImage = !imageDataUri.isNullOrBlank(),
                    sceneContext = sceneContext,
                ),
            )
            .put(
                "input",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", content),
                ),
            )
        return postComic(token, "$baseUrl/responses", "POST /v1/responses", payload, model, chat = false, cacheKey = cacheKey)
    }

    private fun postComic(
        token: String,
        url: String,
        endpoint: String,
        payload: JSONObject,
        model: String,
        chat: Boolean,
        cacheKey: String? = null,
        stream: Boolean = false,
        onPartialText: ((String) -> Unit)? = null,
        onFirstByte: (() -> Unit)? = null,
        onStreamOutcome: ((deltas: Int, fallbackReason: String?) -> Unit)? = null,
    ): LlmCallResult {
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Content-Type", "application/json")
            .apply { if (!cacheKey.isNullOrBlank()) header("x-grok-conv-id", cacheKey) }
            .post(payload.toString().toRequestBody(JSON))
            .build()
        if (stream && chat) {
            return postComicStream(request, payload, endpoint, model, onPartialText, onFirstByte, onStreamOutcome)
        }
        executeTranslation(request, payload, endpoint, responses = !chat).use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw httpError(endpoint, body, response.code)
            }
            val content = try {
                if (chat) parseChatContent(body) else parseResponsesContent(body)
            } catch (error: Exception) {
                throw GrokApiException(
                    error.message ?: "Could not parse the Grok comic translation.",
                    response.code,
                    body,
                    endpoint,
                )
            }
            if (content.isBlank()) {
                throw GrokApiException("Grok returned an empty comic translation.", response.code, body, endpoint)
            }
            return LlmCallResult(
                text = content,
                usage = if (chat) XaiUsageParser.parseChatCompletions(body) else XaiUsageParser.parseResponses(body),
                model = model,
            )
        }
    }


    /**
     * v65: streaming chat completion (SSE). Emits the accumulated content after each delta.
     * Falls back to reading a plain JSON body if the server did not stream.
     */
    private fun postComicStream(
        request: Request,
        payload: JSONObject,
        endpoint: String,
        model: String,
        onPartialText: ((String) -> Unit)?,
        onFirstByte: (() -> Unit)?,
        onStreamOutcome: ((deltas: Int, fallbackReason: String?) -> Unit)?,
    ): LlmCallResult {
        val bodyPayload = JSONObject(payload.toString())
        val effort = ReasoningEffort.effective(model, reasoningEfforts())
        if (effort != null) bodyPayload.put("reasoning_effort", effort)
        var streamed = request.newBuilder().post(bodyPayload.toString().toRequestBody(JSON)).build()
        var response = com.grokbookreader.app.playback.PageWork.executeStreaming(http, streamed)
        // v68: same one-shot retry without reasoning_effort as the non-stream path.
        if (effort != null && response.code == 400) {
            val errorBody = response.peekBody(64 * 1024L).string()
            if (ReasoningEffort.isReasoningError(response.code, errorBody)) {
                response.close()
                com.grokbookreader.app.playback.PageWork.current()?.ensureActive()
                runCatching { onReasoningRetry?.invoke(model, endpoint, errorBody) }
                bodyPayload.remove("reasoning_effort")
                streamed = request.newBuilder().post(bodyPayload.toString().toRequestBody(JSON)).build()
                response = com.grokbookreader.app.playback.PageWork.executeStreaming(http, streamed)
            }
        }
        response.use { resp ->
            if (!resp.isSuccessful) {
                val body = resp.body?.string().orEmpty()
                runCatching { onStreamFailure?.invoke(resp.code, endpoint, body) }
                throw httpError(endpoint, body, resp.code)
            }
            val source = resp.body?.source() ?: throw GrokApiException("Empty stream.", resp.code, "", endpoint)
            val contentType = resp.body?.contentType()?.toString().orEmpty()
            val looksLikeSse = contentType.contains("event-stream") || runCatching {
                source.request(5)
                source.buffer.clone().readUtf8(minOf(5L, source.buffer.size)).startsWith("data:")
            }.getOrDefault(false)
            if (!looksLikeSse) {
                val body = resp.body?.string().orEmpty()
                onFirstByte?.invoke()
                val content = parseChatContent(body)
                onPartialText?.invoke(content)
                runCatching {
                    onStreamOutcome?.invoke(0, "server returned a full JSON body (" + contentType.ifBlank { "no content-type" } + ")")
                }
                return LlmCallResult(text = content, usage = XaiUsageParser.parseChatCompletions(body), model = model)
            }
            val content = StringBuilder()
            var deltas = 0
            var usage: com.grokbookreader.app.usage.TokenUsage? = null
            var first = true
            while (true) {
                com.grokbookreader.app.playback.PageWork.current()?.ensureActive()
                val line = try {
                    source.readUtf8Line()
                } catch (error: java.io.IOException) {
                    com.grokbookreader.app.playback.PageWork.current()?.ensureActive()
                    throw error
                } ?: break
                if (first) {
                    first = false
                    onFirstByte?.invoke()
                }
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val delta = com.grokbookreader.app.comic.ComicStreamParser.chatDelta(data)
                if (delta != null) {
                    deltas++
                    content.append(delta)
                    onPartialText?.invoke(content.toString())
                }
                val obj = runCatching { JSONObject(data) }.getOrNull()
                if (obj != null && obj.has("usage") && !obj.isNull("usage")) {
                    usage = runCatching { XaiUsageParser.parseChatCompletions(data) }.getOrNull() ?: usage
                }
            }
            if (content.isBlank()) {
                runCatching { onStreamFailure?.invoke(resp.code, endpoint, "SSE stream ended with no content deltas.") }
                throw GrokApiException("Grok returned an empty comic translation.", resp.code, content.toString(), endpoint)
            }
            runCatching {
                onStreamOutcome?.invoke(deltas, if (deltas > 0) null else "no content deltas in the stream")
            }
            return LlmCallResult(text = content.toString(), usage = usage ?: XaiUsageParser.parseChatCompletions("{}"), model = model)
        }
    }

    /** v65: opens (or refreshes) a pooled TLS connection to api.x.ai. No token cost. */
    fun warmConnection() {
        runCatching {
            val request = Request.Builder().url("$baseUrl/models").get().build()
            http.newCall(request).execute().close()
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
                    rawBody = body,
                    endpoint = endpointLabel(url, "GET"),
                )
            }
        } catch (error: Exception) {
            EndpointCheck(name, false, null, error.message ?: "Request failed.", error.toString(), endpointLabel(url, "GET"))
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
            EndpointCheck(
                "Translation",
                false,
                error.statusCode,
                error.message ?: "Translation failed.",
                error.rawBody,
                error.endpoint,
            )
        } catch (error: Exception) {
            EndpointCheck("Translation", false, null, error.message ?: "Translation failed.", error.toString())
        }
    }

    private fun runTtsCheck(token: String, voiceId: String, language: String): EndpointCheck {
        return try {
            val options = ttsOptions()
            var sample = "Xin chào.\n\nĐây là bài kiểm tra giọng đọc."
            if (options.useBookPronunciations) {
                val example = com.grokbookreader.app.memory.BookMemoryPrompt.prioritizeGlossary(options.glossary)
                    .firstOrNull {
                        TtsRequest.validKey(it.targetTerm.trim()) &&
                            it.pronunciation.isNotBlank() &&
                            it.pronunciation.trim().length <= TtsRequest.MAX_VALUE_CHARS
                    }
                if (example != null) sample += " " + example.targetTerm.trim() + "."
            }
            val audio = synthesize(
                token = token,
                text = sample,
                voiceId = voiceId,
                language = language,
                speed = 1.0f,
                options = options,
            )
            EndpointCheck(
                name = "TTS",
                ok = audio.isNotEmpty(),
                statusCode = 200,
                detail = if (audio.isNotEmpty()) "OK (${audio.size} bytes)" else "Empty audio.",
            )
        } catch (error: GrokApiException) {
            EndpointCheck("TTS", false, error.statusCode, error.message ?: "TTS failed.", error.rawBody, error.endpoint)
        } catch (error: Exception) {
            EndpointCheck("TTS", false, null, error.message ?: "TTS failed.", error.toString(), "POST /v1/tts")
        }
    }

    companion object {
        const val BASE_URL = "https://api.x.ai/v1"
        private const val REASONING_READ_TIMEOUT_MS = 180_000
        private val JSON = "application/json; charset=utf-8".toMediaType()

        /** v65: one shared client so comic pages reuse pooled HTTP/2 keep-alive connections. */
        val sharedClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .connectionPool(okhttp3.ConnectionPool(5, 5, TimeUnit.MINUTES))
                .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
                .retryOnConnectionFailure(true)
                .build()
        }

        fun defaultClient(): OkHttpClient = sharedClient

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

        fun httpError(endpoint: String, body: String, code: Int): GrokApiException =
            GrokApiException(errorMessage(body, code), code, body, endpoint)

        fun endpointLabel(url: String, method: String = "POST"): String {
            val path = url.substringAfter("api.x.ai", url).substringAfter("auth.x.ai", url)
            return if (path.startsWith("/")) "$method $path" else url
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
                throw GrokApiException("Grok TTS JSON response did not include audio.", null, body, "POST /v1/tts")
            }
            return android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
        }
    }
}
