package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.network.GrokApiException
import com.grokbookreader.app.network.ReasoningEffort
import com.grokbookreader.app.util.LanguageCatalog
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningEffortTest {
    private data class Call(val responses: Boolean, val path: String, val json: JSONObject)
    private val calls = mutableListOf<Call>()
    private var respond: (Call) -> Pair<Int, String>? = { null }

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val path = request.url.encodedPath
        val responses = path.endsWith("/responses")
        val call = Call(responses, path, JSONObject(buffer.readUtf8()))
        calls += call
        val result = respond(call) ?: run {
            val text = """{"bubbles":[{"id":1,"translation":"Xin chào"}]}"""
            200 to if (responses) {
                JSONObject().put("output_text", text).toString()
            } else {
                JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", text)))).toString()
            }
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(result.first).message("test")
            .body(result.second.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private val api = GrokApiClient(http = http, baseUrl = "https://example.invalid")
    private val bubbles = listOf(ComicBubble(1, "Hello", ComicRect(0, 0, 10, 10), 12))

    private fun translate(model: String, fallback: Boolean = false) =
        api.translate("t", model, "Hello.", "en", "vi", null, allowResponsesFallback = fallback)

    private fun comic(model: String, image: String?, fallback: Boolean = false) =
        api.translateComicBubbles("t", model, bubbles, "en", "vi", null, "", "", image, allowResponsesFallback = fallback)

    private fun assertChat(call: Call, effort: String?) {
        assertFalse(call.responses)
        assertFalse(call.json.has("reasoning"))
        if (effort == null) assertFalse(call.json.has("reasoning_effort"))
        else assertEquals(effort, call.json.getString("reasoning_effort"))
    }

    private fun assertResponses(call: Call, effort: String?) {
        assertTrue(call.responses)
        assertFalse(call.json.has("reasoning_effort"))
        if (effort == null) assertFalse(call.json.has("reasoning"))
        else assertEquals(effort, call.json.getJSONObject("reasoning").getString("effort"))
    }

    @Test fun modelListAdds43AndKeepsDefault() {
        assertEquals(
            listOf("grok-4.20-non-reasoning", "grok-4.20-0309-non-reasoning", "grok-4.3", "grok-4.5", "grok-4.6", "grok-4.7"),
            LanguageCatalog.translationModels,
        )
        assertEquals("grok-4.20-non-reasoning", AppSettings().translationModel)
        assertTrue(AppSettings().reasoningEfforts.isEmpty())
    }

    @Test fun defaultsPerModelApplyToTranslationComicAndMemory() {
        val defaults = mapOf("grok-4.3" to "none", "grok-4.5" to "low", "grok-4.6" to "low", "grok-4.7" to "low")
        defaults.forEach { (model, effort) ->
            calls.clear()
            translate(model)
            comic(model, "data:image/jpeg;base64,AAAA")
            comic(model, null)
            api.extractBookMemory("t", model, "system", "user")
            assertEquals(4, calls.size)
            calls.forEach { assertChat(it, effort) }
        }
    }

    @Test fun responsesApiUsesReasoningObject() {
        respond = { call -> if (!call.responses) 500 to """{"error":"server error"}""" else null }
        translate("grok-4.3", fallback = true)
        assertResponses(calls.last(), "none")
        comic("grok-4.7", "data:image/jpeg;base64,AAAA", fallback = true)
        assertResponses(calls.last(), "low")
        translate("grok-4.20-non-reasoning", fallback = true)
        assertResponses(calls.last(), null)
        comic("grok-4-fast", null, fallback = true)
        assertResponses(calls.last(), null)
    }

    @Test fun unsupportedModelsOmitReasoningParameter() {
        listOf(
            "grok-4.20-non-reasoning", "grok-4.20-0309-non-reasoning", "grok-4", "grok-4-fast-reasoning",
            "grok-4-fast-non-reasoning", "grok-3", "grok-5", "",
        ).forEach { model ->
            calls.clear()
            api.reasoningEfforts = { mapOf(model to "high") }
            translate(model)
            comic(model, null)
            api.extractBookMemory("t", model, "system", "user")
            calls.forEach { assertChat(it, null) }
            assertTrue(ReasoningEffort.supportedLevels(model).isEmpty())
        }
    }

    @Test fun settingsListOnlySupportedLevels() {
        assertEquals(listOf("none", "low", "medium", "high", "xhigh"), ReasoningEffort.supportedLevels("grok-4.3"))
        assertEquals(listOf("low", "medium", "high"), ReasoningEffort.supportedLevels("grok-4.5"))
        assertEquals(listOf("low", "medium", "high", "xhigh"), ReasoningEffort.supportedLevels("grok-4.6"))
        assertEquals(listOf("low", "medium", "high", "xhigh"), ReasoningEffort.supportedLevels("grok-4.7"))
        assertTrue(ReasoningEffort.supportedLevels("grok-4.20-non-reasoning").isEmpty())
        assertNull(ReasoningEffort.effective("grok-9", emptyMap()))
    }

    @Test fun choicesArePersistedPerModel() {
        var saved = ReasoningEffort.withChoice(emptyMap(), "grok-4.3", "medium")
        saved = ReasoningEffort.withChoice(saved, "grok-4.6", "xhigh")
        saved = ReasoningEffort.withChoice(saved, "grok-4.5", "none")
        val restored = ReasoningEffort.decode(ReasoningEffort.encode(saved))
        assertEquals(mapOf("grok-4.3" to "medium", "grok-4.6" to "xhigh"), restored)
        assertEquals("medium", ReasoningEffort.effective("grok-4.3", restored))
        assertEquals("low", ReasoningEffort.effective("grok-4.5", restored))
        assertTrue(ReasoningEffort.decode(null).isEmpty())
        assertTrue(ReasoningEffort.decode("broken").isEmpty())
        assertEquals("low", ReasoningEffort.effective("grok-4.5", ReasoningEffort.decode("""{"grok-4.5":"none"}""")))
        api.reasoningEfforts = { restored }
        translate("grok-4.3")
        assertChat(calls.last(), "medium")
        translate("grok-4.7")
        assertChat(calls.last(), "low")
    }

    @Test fun badRequestAboutReasoningRetriesOnceWithoutParameter() {
        val logs = mutableListOf<String>()
        api.onReasoningRetry = { model, endpoint, _ -> logs += "$model $endpoint" }
        respond = { call ->
            if (call.json.has("reasoning_effort") || call.json.has("reasoning")) {
                400 to """{"error":"reasoning_effort is not supported"}"""
            } else null
        }
        translate("grok-4.5")
        assertEquals(2, calls.size)
        assertChat(calls[0], "low")
        assertChat(calls[1], null)
        assertEquals(1, logs.size)

        calls.clear()
        respond = { call ->
            when {
                !call.responses -> 503 to "{}"
                call.json.has("reasoning") -> 400 to """{"error":"Invalid reasoning effort"}"""
                else -> null
            }
        }
        comic("grok-4.3", null, fallback = true)
        assertEquals(3, calls.size)
        assertResponses(calls[1], "none")
        assertResponses(calls[2], null)
        assertEquals(2, logs.size)
    }

    @Test fun retryHappensOnlyOnceAndOtherErrorsAreNotRetried() {
        respond = { 400 to """{"error":"bad reasoning effort"}""" }
        val first = runCatching { translate("grok-4.3") }
        assertTrue(first.exceptionOrNull() is GrokApiException)
        assertEquals(2, calls.size)

        calls.clear()
        respond = { 400 to """{"error":"image too large"}""" }
        assertTrue(runCatching { translate("grok-4.3") }.exceptionOrNull() is GrokApiException)
        assertEquals(1, calls.size)

        calls.clear()
        respond = { 401 to """{"error":"reasoning"}""" }
        assertTrue(runCatching { translate("grok-4.3") }.exceptionOrNull() is GrokApiException)
        assertEquals(1, calls.size)
    }
}
