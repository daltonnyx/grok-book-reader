package com.grokbookreader.app

import android.content.SharedPreferences
import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.cache.BookPageCachePolicy
import com.grokbookreader.app.cache.BookPageCacheUse
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.AudioQuality
import com.grokbookreader.app.data.TtsPreferences
import com.grokbookreader.app.memory.*
import com.grokbookreader.app.network.*
import com.grokbookreader.app.translation.TextChunker
import com.grokbookreader.app.translation.TranslationPrompt
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

class BetterVoicesV58Test {
    private data class Call(val path: String, val query: String?, val json: JSONObject?)
    private val calls = mutableListOf<Call>()
    private var ttsResponse: (JSONObject) -> Pair<Int, String> = { 200 to "audio" }
    private var customResponse: (Call) -> Pair<Int, String> = { 200 to """{"voices":[]}""" }

    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val body = request.body?.let {
            val buffer = Buffer()
            it.writeTo(buffer)
            JSONObject(buffer.readUtf8())
        }
        val call = Call(request.url.encodedPath, request.url.encodedQuery, body)
        calls += call
        val path = call.path
        val result = when {
            path.endsWith("/tts") -> ttsResponse(body!!)
            path.endsWith("/custom-voices") -> customResponse(call)
            path.endsWith("/tts/voices") -> 200 to """{"voices":[{"voice_id":"eve","name":"Eve"}]}"""
            path.endsWith("/models") -> 200 to """{"data":[]}"""
            else -> 200 to """{"choices":[{"message":{"content":"OK"}}],"output_text":"OK"}"""
        }
        val type = if (path.endsWith("/tts") && result.first == 200) "audio/mpeg" else "application/json"
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(result.first).message("test")
            .body(result.second.toResponseBody(type.toMediaType())).build()
    }.build()
    private val api = GrokApiClient(http = http, baseUrl = "https://example.invalid/v1")

    private fun speak(text: String = "Xin chào.", voice: String = "eve") =
        api.synthesize("t", text, voice, "vi", 1.0f)

    private fun ttsCalls() = calls.filter { it.path.endsWith("/tts") }.map { it.json!! }

    private fun term(name: String, pronunciation: String = "") =
        GlossaryEntry(sourceTerm = name, targetTerm = name, pronunciation = pronunciation)

    @Test fun defaultRequestNormalizesAndUsesHighQuality() {
        speak()
        val body = ttsCalls().single()
        assertTrue(body.getBoolean("text_normalization"))
        assertEquals("eve", body.getString("voice_id"))
        val format = body.getJSONObject("output_format")
        assertEquals("mp3", format.getString("codec"))
        assertEquals(44100, format.getInt("sample_rate"))
        assertEquals(192000, format.getInt("bit_rate"))
        assertFalse(body.has("replace"))
    }

    @Test fun disabledNormalizationAndStandardQualityAreSent() {
        api.ttsOptions = {
            TtsOptions.from(AppSettings(textNormalization = false, audioQuality = AudioQuality.STANDARD), null)
        }
        speak()
        val body = ttsCalls().single()
        assertFalse(body.getBoolean("text_normalization"))
        val format = body.getJSONObject("output_format")
        assertEquals(24000, format.getInt("sample_rate"))
        assertEquals(128000, format.getInt("bit_rate"))
    }

    @Test fun customVoiceOverridesPickedVoiceAndClearingRestoresIt() {
        val settings = AppSettings(voiceId = "orion", customVoiceId = " nlbqfwie ")
        api.ttsOptions = { TtsOptions.from(settings, null) }
        speak(voice = settings.voiceId)
        assertEquals("nlbqfwie", ttsCalls().last().getString("voice_id"))
        assertEquals("nlbqfwie", settings.effectiveVoiceId())

        val cleared = settings.copy(customVoiceId = "")
        api.ttsOptions = { TtsOptions.from(cleared, null) }
        speak(voice = cleared.voiceId)
        assertEquals("orion", ttsCalls().last().getString("voice_id"))
    }

    @Test fun replacementsContainOnlyPresentTermsWithPronunciations() {
        val glossary = listOf(
            term("Hermione", "/hɜːˈmaɪəni/"),
            term("Dumbledore", "Đăm bồ đo"),
            term("Hogwarts"),
            term("Ann", "An"),
            GlossaryEntry("Ship", "Tàu", pronunciation = ""),
        )
        val map = TtsRequest.replacements("Hermione đến Hogwarts cùng Anna.", glossary)
        assertEquals(mapOf("Hermione" to "/hɜːˈmaɪəni/"), map)

        api.ttsOptions = { TtsOptions.from(AppSettings(), BookProfile("b", "Book", glossary = glossary)) }
        speak("hermione cười.")
        assertEquals("/hɜːˈmaɪəni/", ttsCalls().last().getJSONObject("replace").getString("Hermione"))

        api.ttsOptions = {
            TtsOptions.from(AppSettings(useBookPronunciations = false), BookProfile("b", "Book", glossary = glossary))
        }
        speak("Hermione cười.")
        assertFalse(ttsCalls().last().has("replace"))
    }

    @Test fun replacementsRespectCapAndApiLimits() {
        val many = (1..70).map { term("Name" + (10 + it), "Nêm " + it) }
        val text = many.joinToString(" ") { it.targetTerm }
        assertEquals(50, TtsRequest.replacements(text, many).size)

        val longKey = "a".repeat(101)
        val invalid = listOf(
            term(longKey, "x"),
            term("C++", "see"),
            term("Jean-Luc", "Jean Luc"),
            term("Long", "x".repeat(129)),
            term("Valid", "Vơ"),
            term("VALID", "duplicate"),
        )
        val all = invalid.joinToString(" ") { it.targetTerm }
        assertEquals(mapOf("VALID" to "duplicate"), TtsRequest.replacements(all, invalid))

        val prioritized = listOf(
            term("Alpha", "model").copy(seenCount = 20),
            term("alpha", "user").copy(userEdited = true, pronunciationUserEdited = true),
        )
        assertEquals(mapOf("alpha" to "user"), TtsRequest.replacements("Alpha", prioritized))
    }

    @Test fun replacementMatchingSupportsUnspacedScriptsAndTranslatedTerms() {
        assertEquals(
            mapOf("東京" to "ドンキョウ"),
            TtsRequest.replacements("私は東京です", listOf(term("東京", "ドンキョウ"))),
        )
        val translated = GlossaryEntry("Hermione", "Hermione Granger", pronunciation = "Hơ mi ôn")
        assertTrue(TtsRequest.replacements("Hôm nay trời đẹp.", listOf(translated)).isEmpty())
        assertEquals(1, TtsRequest.replacements("Hermione Granger came.", listOf(translated)).size)
        assertTrue(TtsRequest.replacements("Jean-Luc", listOf(term("Jean", "Gian"))).isEmpty())
    }

    @Test fun pausesBetweenParagraphsAndDialogue() {
        assertEquals(
            "Trời tối rồi. [pause]\nAnh ấy về nhà.",
            NaturalPauses.apply("Trời tối rồi.\n\nAnh ấy về nhà."),
        )
        assertEquals(
            "Chapter One [pause]\nIt began.",
            NaturalPauses.apply("Chapter One\n\nIt began."),
        )
        assertEquals(
            "Cô ấy dừng lại. [pause] “Đi thôi!” [pause] Anh quay đi.",
            NaturalPauses.apply("Cô ấy dừng lại. “Đi thôi!” Anh quay đi."),
        )
        assertEquals(
            "“Where are you?” [pause] “Here.”",
            NaturalPauses.apply("“Where are you?” “Here.”"),
        )
    }

    @Test fun noPausesInsideSentences() {
        val samples = listOf(
            "He called the place “home” and left.",
            "“Hello,” he said to her.",
            "“Really?” she asked.",
            "He said: “Come here.”",
            "A wrapped line\ncontinues here.",
            "One sentence. Another sentence.",
        )
        samples.forEach { assertEquals(it, NaturalPauses.apply(it)) }
    }

    @Test fun pausesAreNeverDoubled() {
        val existing = "First.\n\n[pause] [pause] “Second.” [long-pause] Third."
        val result = NaturalPauses.apply(existing)
        assertEquals(1, Regex(Regex.escape("[pause]")).findAll(result).count())
        assertEquals(1, Regex(Regex.escape("[long-pause]")).findAll(result).count())
        assertFalse(Regex("""\[(?:pause|long-pause)\]\s*\[(?:pause|long-pause)\]""").containsMatchIn(result))

        val once = NaturalPauses.apply("She left.\n\n“Wait!” He stopped.", pauseAfter = true)
        assertEquals(once, NaturalPauses.apply(once, pauseAfter = true))
        assertEquals(3, Regex(Regex.escape("[pause]")).findAll(once).count())
    }

    @Test fun pausesCrossPlaybackChunksOnlyAtParagraphs() {
        val long = (1..30).joinToString(" ") { "This is sentence number $it." }
        val page = long + "\n\n“Hello there.”\n\nThe end."
        val chunks = TextChunker.chunkTranslatedTextForPlayback(page, isolateFirstSentence = true)
        val ends = NaturalPauses.paragraphEnds(page, chunks)
        assertEquals(2, ends.count { it })
        assertFalse(ends.first())
        assertFalse(ends.last())
        val index = chunks.indexOf("“Hello there.”")
        assertTrue(ends[index - 1])
        assertTrue(ends[index])

        for ((i, chunk) in chunks.withIndex()) {
            api.synthesize("t", chunk, "eve", "en", 1f, pauseAfter = ends[i])
        }
        assertEquals(2, ttsCalls().count { it.getString("text").endsWith("[pause]") })
    }

    @Test fun pausesStayOutOfTranscriptPromptsAndCache() {
        val page = "First paragraph.\n\n“Second paragraph.” He left."
        val chunks = TextChunker.chunk(page)
        speak(page)
        assertTrue(ttsCalls().single().getString("text").contains("[pause]"))
        assertFalse(chunks.any { it.contains("[pause]") })

        api.ttsOptions = { TtsOptions(naturalPauses = false) }
        speak(page)
        assertEquals(page, ttsCalls().last().getString("text"))

        val profile = BookProfile("b", "Book", glossary = listOf(term("Hermione", "Hơ mi ôn")))
        val memory = BookMemoryPrompt.formatBookMemoryForPrompt(profile, "vi")
        assertFalse(memory.contains("Hơ mi ôn"))
        assertFalse(TranslationPrompt.systemPrompt("vi", memory).contains("[pause]"))
        val extraction = BookMemoryPrompt.buildExtractionPrompt(profile, page, page, "en", "vi")
        assertFalse(extraction.user.contains("[pause]"))

        withStore { dir, store ->
            save(store, page, AppSettings())
            assertEquals(page, store.listPages("b").single().translatedText)
            assertFalse(File(dir, "b/pages.json").readText().contains("[pause]"))
        }
    }

    @Test fun rejectedNewParametersRetryOnceWithBasicRequest() {
        val glossary = listOf(term("Hermione", "Hơ mi ôn"))
        api.ttsOptions = {
            TtsOptions.from(AppSettings(customVoiceId = "nlbqfwie"), BookProfile("b", "Book", glossary = glossary))
        }
        val logs = mutableListOf<String>()
        api.onTtsRetry = { logs += it }
        val errors = listOf(
            "Unknown parameter text_normalization",
            "replace key is invalid",
            "output_format.sample_rate is unsupported",
            "Invalid bit_rate",
            "Unsupported speech tag [pause]",
        )
        for (error in errors) {
            calls.clear()
            logs.clear()
            ttsResponse = { body ->
                if (body.has("text_normalization")) 400 to JSONObject().put("error", error).toString()
                else 200 to "audio"
            }
            val audio = speak("Hermione left.\n\nNight fell.")
            assertEquals("audio", audio.toString(Charsets.UTF_8))
            val sent = ttsCalls()
            assertEquals(2, sent.size)
            val retry = sent[1]
            assertFalse(retry.has("text_normalization"))
            assertFalse(retry.has("replace"))
            assertEquals("Hermione left.\n\nNight fell.", retry.getString("text"))
            assertEquals(24000, retry.getJSONObject("output_format").getInt("sample_rate"))
            assertEquals(128000, retry.getJSONObject("output_format").getInt("bit_rate"))
            assertEquals("nlbqfwie", retry.getString("voice_id"))
            assertEquals(1, logs.size)
        }
    }

    @Test fun fallbackIsLimitedAndUnrelatedErrorsDoNotRetry() {
        val logs = mutableListOf<String>()
        api.onTtsRetry = { logs += it }
        ttsResponse = { 400 to """{"error":"text_normalization unsupported"}""" }
        assertTrue(runCatching { speak() }.exceptionOrNull() is GrokApiException)
        assertEquals(2, calls.size)
        assertEquals(1, logs.size)

        calls.clear()
        ttsResponse = { 400 to """{"error":"text is empty"}""" }
        assertTrue(runCatching { speak() }.isFailure)
        assertEquals(1, calls.size)

        calls.clear()
        ttsResponse = { 500 to """{"error":"text_normalization"}""" }
        assertTrue(runCatching { speak() }.isFailure)
        assertEquals(1, calls.size)
    }

    @Test fun connectivityCheckUsesCurrentSpeechOptions() {
        val profile = BookProfile("b", "Book", glossary = listOf(term("Hermione", "Hơ mi ôn")))
        api.ttsOptions = { TtsOptions.from(AppSettings(customVoiceId = "nlbqfwie"), profile) }
        val report = api.testConnection("t", AuthMode.API_KEY, "grok-4.20-non-reasoning", "vi", "eve", "vi")
        assertTrue(report.ttsOk)
        val body = ttsCalls().single()
        assertEquals("nlbqfwie", body.getString("voice_id"))
        assertTrue(body.getBoolean("text_normalization"))
        assertEquals(44100, body.getJSONObject("output_format").getInt("sample_rate"))
        assertTrue(body.getString("text").contains("[pause]"))
        assertTrue(body.getJSONObject("replace").has("Hermione"))
    }

    @Test fun customVoicesAreListedAndErrorsAreSilent() {
        customResponse = { call ->
            if (call.query.orEmpty().contains("pagination_token")) {
                200 to """{"voices":[{"voice_id":"second01","name":"Second"}],"pagination_token":null}"""
            } else {
                200 to """{"voices":[{"voice_id":"nlbqfwie","name":"Narrator"}],"pagination_token":"next"}"""
            }
        }
        val voices = api.listAllVoices("t")
        assertEquals(listOf("eve", "nlbqfwie", "second01"), voices.map { it.voiceId })
        assertTrue(voices[1].isCustom)

        customResponse = { 403 to """{"error":"unavailable"}""" }
        assertEquals(listOf("eve"), api.listAllVoices("t").map { it.voiceId })
        customResponse = { 200 to "not json" }
        assertEquals(listOf("eve"), api.listAllVoices("t").map { it.voiceId })
    }

    @Test fun newUsersAndExistingUsersGetDefaultsAndExistingVoiceIsKept() {
        fun check(s: AppSettings, voice: String) {
            assertEquals(voice, s.voiceId)
            assertEquals(voice, s.effectiveVoiceId())
            assertEquals("", s.customVoiceId)
            assertTrue(s.textNormalization)
            assertTrue(s.useBookPronunciations)
            assertTrue(s.naturalPauses)
            assertEquals(AudioQuality.HIGH, s.audioQuality)
        }
        check(AppSettings(), "eve")
        check(TtsPreferences.read(FakePrefs().prefs, AppSettings()), "eve")

        val legacy = FakePrefs(mutableMapOf("voice_id" to "eve", "target_language" to "vi"))
        check(TtsPreferences.read(legacy.prefs, AppSettings()), "eve")
        legacy.data["voice_id"] = "luna"
        check(TtsPreferences.read(legacy.prefs, AppSettings()), "luna")
    }

    @Test fun speechSettingsPersist() {
        val fake = FakePrefs(mutableMapOf("voice_id" to "luna"))
        val changed = AppSettings(
            voiceId = "luna",
            customVoiceId = "nlbqfwie",
            textNormalization = false,
            useBookPronunciations = false,
            audioQuality = AudioQuality.STANDARD,
            naturalPauses = false,
        )
        TtsPreferences.write(fake.prefs.edit(), changed)
        assertEquals(changed, TtsPreferences.read(fake.prefs, AppSettings()))
        TtsPreferences.write(fake.prefs.edit(), changed.copy(customVoiceId = ""))
        assertEquals("luna", TtsPreferences.read(fake.prefs, AppSettings()).effectiveVoiceId())
        fake.data["tts_audio_quality"] = "unknown"
        assertEquals(AudioQuality.HIGH, TtsPreferences.read(fake.prefs, AppSettings()).audioQuality)
    }

    @Test fun memoryJobSuggestsPronunciationsAndPreservesUserEdits() {
        val prompt = BookMemoryExtractorPrompt.systemPrompt("en", "Japanese")
        assertTrue(prompt.contains("pronunciation"))
        val update = BookMemoryJson.parseUpdate(
            """{"glossaryUpdates":[
                {"sourceTerm":"Hermione","targetTerm":"Hermione","pronunciation":"ハーマイオニー"},
                {"sourceTerm":"Harry","targetTerm":"Harry","pronunciation":null}
            ],"characterUpdates":[{"name":"Luna","targetName":"Luna","addressStyle":"","pronunciation":"Lunae"},{"name":"Hermione","targetName":"Hermione","addressStyle":""},{"name":"Harry","targetName":"Harry","addressStyle":""}]}""",
        )!!
        var profile = BookMemoryMerger.merge(BookProfile("b", "Book"), update, 1L)
        assertEquals("ハーマイオニー", profile.glossary.first { it.sourceTerm == "Hermione" }.pronunciation)
        assertEquals("", profile.glossary.first { it.sourceTerm == "Harry" }.pronunciation)
        assertEquals("Lunae", TtsRequest.replacements("Luna", TtsOptions.from(AppSettings(), profile).glossary)["Luna"])

        profile = profile.copy(glossary = profile.glossary.map {
            if (it.sourceTerm == "Hermione") it.copy(pronunciation = "", userEdited = true, pronunciationUserEdited = true)
            else it
        })
        profile = BookMemoryMerger.merge(profile, update, 2L)
        assertEquals("", profile.glossary.first { it.sourceTerm == "Hermione" }.pronunciation)

        val encoded = BookMemoryJson.encode(BookMemorySnapshot(listOf(profile), "b"))
        assertEquals(profile.glossary, BookMemoryJson.decode(encoded)!!.activeProfile()!!.glossary)
        assertEquals(profile.charactersAndAddress, BookMemoryJson.decode(encoded)!!.activeProfile()!!.charactersAndAddress)
    }

    @Test fun audioCacheIsKeyedByFormatAndKeepsOldTranslationsReadable() {
        withStore { dir, store ->
            val high = AppSettings()
            val standard = high.copy(audioQuality = AudioQuality.STANDARD)
            save(store, "Hello.", high)
            fun lookup(settings: AppSettings) = BookPageCachePolicy.classify(
                true,
                store.findCachedPage("b", "Hello.", "vi", true, settings.effectiveVoiceId(),
                    audioCacheKey = TtsOptions.audioCacheKey(settings)),
            )
            assertEquals(BookPageCacheUse.FULL_HIT, lookup(high))
            assertEquals(BookPageCacheUse.TRANSLATION_ONLY, lookup(standard))
            assertEquals(BookPageCacheUse.TRANSLATION_ONLY, lookup(high.copy(naturalPauses = false)))

            // Simulate metadata written by v57, which had no audio format key.
            val index = File(dir, "b/pages.json")
            val json = JSONObject(index.readText())
            json.getJSONArray("pages").getJSONObject(0).remove("audioCacheKey")
            index.writeText(json.toString())
            assertEquals(BookPageCacheUse.TRANSLATION_ONLY, lookup(high))
            val legacy = store.listPages("b").single()
            assertNotNull(store.readAudioChunks("b", legacy))

            save(store, "Hello.", standard)
            assertEquals(BookPageCacheUse.FULL_HIT, lookup(standard))
        }
    }

    private fun withStore(block: (File, BookPageStore) -> Unit) {
        val dir = Files.createTempDirectory("tts-v58").toFile()
        try {
            block(dir, BookPageStore(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun save(store: BookPageStore, text: String, settings: AppSettings) {
        store.savePage(
            bookId = "b", sourceText = text, translatedText = text,
            sourceLanguage = "en", targetLanguage = "vi", translationModel = "m",
            ttsVoice = settings.effectiveVoiceId(), summarizeUnspeakableBlocks = true,
            carryOverSplitRatio = 0f, audioChunks = listOf(byteArrayOf(1, 2, 3)),
            audioCacheKey = TtsOptions.audioCacheKey(settings),
        )
    }

    private class FakePrefs(val data: MutableMap<String, Any> = mutableMapOf()) {
        val prefs: SharedPreferences
        init {
            val editor = Proxy.newProxyInstance(
                javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, args ->
                when {
                    method.name.startsWith("put") -> {
                        data[args[0] as String] = args[1]
                        proxy
                    }
                    else -> null
                }
            } as SharedPreferences.Editor
            prefs = Proxy.newProxyInstance(
                javaClass.classLoader, arrayOf(SharedPreferences::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getString", "getBoolean" -> data[args[0] as String] ?: args[1]
                    "edit" -> editor
                    else -> null
                }
            } as SharedPreferences
        }
    }
}
