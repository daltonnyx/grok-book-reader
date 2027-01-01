package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicPageContext
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicSpeakers
import com.grokbookreader.app.comic.ComicStamp
import com.grokbookreader.app.comic.ComicStampCache
import com.grokbookreader.app.comic.ComicStampCacheKey
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.memory.BookMemoryJson
import com.grokbookreader.app.memory.BookMemoryMerger
import com.grokbookreader.app.memory.BookMemorySnapshot
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.RelationshipEntry
import com.grokbookreader.app.network.GrokApiClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class ComicSpeakerTrackingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val chars = listOf(
        CharacterNote("Naruto", "Naruto", "", appearance = "spiky blond hair, orange jacket, whisker marks"),
        CharacterNote("Sasuke", "Sasuke", "", appearance = "black spiky hair, blue shirt"),
        CharacterNote("Sakura", "Sakura", "", appearance = "pink hair, red dress"),
        CharacterNote("Kakashi", "Kakashi", "", appearance = "silver hair, mask, headband over one eye"),
        CharacterNote("Hinata", "Hinata", ""),
    )
    private val rels = listOf(
        RelationshipEntry("Naruto", "Sasuke", "rivals", fromSelf = "tao", fromCallsTo = "mày"),
        RelationshipEntry("Sasuke", "Naruto", "rivals", fromSelf = "ta", fromCallsTo = "ngươi"),
        RelationshipEntry("Sakura", "Naruto", "likes"),
        RelationshipEntry("Hinata", "Kakashi", "student"),
    )
    private val profile = BookProfile(id = "b", title = "Book", charactersAndAddress = chars, relationships = rels)

    @Test fun visionPromptAsksForSpeakersFromVisualCues() {
        val sys = ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = true)
        assertTrue(sys.contains("SPEAKER TRACKING"))
        listOf("bubble tail", "closest to", "reading order", "turn-taking", "facial expressions", "thought bubble", "previous page", "appearance notes").forEach {
            assertTrue(it, sys.contains(it))
        }
        assertTrue(sys.contains("speaker→listener"))
        assertTrue(sys.contains("\"speaker\""))
        assertTrue(sys.contains("appearanceUpdates"))
        val user = ComicTranslationPrompt.userPrompt(emptyList(), "ja", "vi", null, hasVisionImage = true)
        assertTrue(user.contains("\"speaker\":\"...\",\"listener\":\"...\""))
    }

    @Test fun textOnlyPromptAsksForBestGuessSpeaker() {
        val sys = ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = false)
        assertTrue(sys.contains("best guess"))
        assertTrue(sys.contains("\"speaker\""))
        assertFalse(sys.contains("appearanceUpdates"))
        val user = ComicTranslationPrompt.userPrompt(emptyList(), "ja", "vi", null, hasVisionImage = false)
        assertTrue(user.contains("\"speaker\""))
    }

    @Test fun parsesSpeakersListenersAndAppearances() {
        val raw = """{"bubbles":[{"id":1,"translation":"Ê","speaker":"Naruto","listener":"Sasuke","confidence":0.85},
            {"id":2,"translation":"...","speaker":"Sasuke","listener":"Naruto","confidence":"high"}],
            "extra":[{"box":[1,2,300,400],"source":"x","translation":"y","speaker":"Sakura","listener":"unknown"}],
            "appearanceUpdates":[{"name":"Naruto","appearance":"spiky blond hair"}]}"""
        val r = ComicTranslationPrompt.parseResult(raw)
        assertEquals("Naruto", r.speakers[1]!!.speaker)
        assertEquals("Sasuke", r.speakers[1]!!.listener)
        assertEquals(0.85, r.speakers[1]!!.confidence!!, 1e-9)
        assertEquals(0.9, r.speakers[2]!!.confidence!!, 1e-9)
        assertEquals("Sakura", r.extraBubbles.single().speaker)
        assertEquals("unknown", r.extraBubbles.single().listener)
        assertEquals("spiky blond hair", r.appearanceUpdates.single().appearance)
    }

    @Test fun missingSpeakerFieldsParseAsUnknownWithoutBreakingTranslations() {
        val r = ComicTranslationPrompt.parseResult("""{"bubbles":[{"id":1,"translation":"Chào"},{"id":2,"translation":"Ừ","speaker":""}]}""")
        assertEquals("Chào", r.translations[1])
        assertEquals("Ừ", r.translations[2])
        assertNull(r.speakers[1])
        assertEquals("unknown", r.speakers[2]!!.speaker)
        assertEquals("unknown", r.speakers[2]!!.listener)
        assertTrue(r.appearanceUpdates.isEmpty())
        assertEquals("", ComicSpeakers.label("", ""))
        assertEquals("[Naruto→unknown]", ComicSpeakers.label("Naruto", ""))
    }

    @Test fun recentCastComesFromPersistedPagesAndOcrNames() {
        val dir = File(tempFolder.root, "comic")
        val cache = ComicStampCache(storageDir = dir)
        cache.addRecentCastPage("b", listOf("Naruto", "unknown", "Sasuke"))
        cache.addRecentCastPage("b", listOf("narration", "Sakura"))
        val restarted = ComicStampCache(storageDir = dir)
        assertEquals("kept", restarted.getLastContext("b").let { "kept" })
        val pages = restarted.getRecentCast("b")
        assertEquals(listOf(listOf("Naruto", "Sasuke"), listOf("Sakura")), pages)
        val cast = ComicSpeakers.recentCast(profile, pages, "Kakashi-sensei!")
        assertEquals(setOf("Naruto", "Sasuke", "Sakura", "Kakashi"), cast.toSet())
        val selected = ComicSpeakers.selectComicRelationships(profile, cast)
        assertEquals(3, selected.size)
        assertTrue(selected.none { it.from == "Hinata" })
    }

    @Test fun recentCastKeepsOnlyLastFivePages() {
        val cache = ComicStampCache(storageDir = File(tempFolder.root, "c2"))
        (1..7).forEach { cache.addRecentCastPage("b", listOf("C$it")) }
        assertEquals(5, cache.getRecentCast("b").size)
        assertEquals(listOf("C3"), cache.getRecentCast("b").first())
        cache.setLastContext("b", "Source:\nx")
        val restarted = ComicStampCache(storageDir = File(tempFolder.root, "c2"))
        assertEquals(5, restarted.getRecentCast("b").size)
        assertEquals("Source:\nx", restarted.getLastContext("b"))
    }

    @Test fun oldContextFileWithoutRecentCastLoads() {
        val dir = File(tempFolder.root, "c3")
        File(dir, "b").mkdirs()
        File(dir, "b/context.json").writeText("""{"context":"Source:\nold","updatedAt":1}""")
        val cache = ComicStampCache(storageDir = dir)
        assertEquals("Source:\nold", cache.getLastContext("b"))
        assertTrue(cache.getRecentCast("b").isEmpty())
    }

    @Test fun comicMemoryIncludesCastAppearanceAndRecentPairs() {
        val memory = comicMemory(listOf(listOf("Naruto", "Sasuke")), "")
        assertTrue(memory.contains("Cast (use these names for speaker/listener)"))
        assertTrue(memory.contains("whisker marks"))
        assertTrue(memory.contains("Naruto→Sasuke"))
        assertTrue(memory.contains("Sasuke→Naruto"))
        assertFalse(memory.contains("Hinata→Kakashi"))
    }

    @Test fun comicMemoryFallsBackToPageSelectionWhenNoRecentCast() {
        val memory = comicMemory(emptyList(), "Hinata looked at Kakashi")
        assertTrue(memory.contains("Hinata→Kakashi"))
    }

    private fun comicMemory(recent: List<List<String>>, page: String): String {
        return ComicMemoryProbe.format(profile, page, recent)
    }

    @Test fun appearanceMigratesMergesAndRespectsUserEdited() {
        val old = """{"activeBookProfileId":"b","profiles":[{"id":"b","title":"Book","charactersAndAddress":[{"name":"Naruto","targetName":"Naruto","addressStyle":""}]}]}"""
        assertEquals("", BookMemoryJson.decode(old)!!.profiles.single().charactersAndAddress.single().appearance)
        val snap = BookMemorySnapshot(listOf(profile), "b")
        val decoded = BookMemoryJson.decode(BookMemoryJson.encode(snap))!!.profiles.single()
        assertEquals("pink hair, red dress", decoded.charactersAndAddress.first { it.name == "Sakura" }.appearance)

        val update = BookMemoryJson.parseUpdate("""{"appearanceUpdates":[{"name":"Sasuke","appearance":"black hair"}]}""")!!
        assertEquals("black hair", update.appearanceUpdates.single().appearance)

        val locked = chars.map { if (it.name == "Sakura") it.copy(userEdited = true) else it }
        val merged = BookMemoryMerger.mergeAppearances(
            locked,
            listOf(
                CharacterNote("sasuke", "sasuke", "", appearance = "dark hair, white shorts"),
                CharacterNote("Sakura", "Sakura", "", appearance = "changed"),
                CharacterNote("Nobody", "Nobody", "", appearance = "x"),
            ),
        )
        assertEquals("dark hair, white shorts", merged.first { it.name == "Sasuke" }.appearance)
        assertEquals("pink hair, red dress", merged.first { it.name == "Sakura" }.appearance)
        assertEquals(locked.size, merged.size)

        // Character updates without appearance keep the stored appearance.
        val kept = BookMemoryMerger.mergeCharacters(chars, listOf(CharacterNote("Naruto", "Naruto", "tao")))
        assertEquals("spiky blond hair, orange jacket, whisker marks", kept.first { it.name == "Naruto" }.appearance)
        val long = "a".repeat(120)
        val truncated = BookMemoryMerger.mergeAppearances(chars, listOf(CharacterNote("Naruto", "Naruto", "", appearance = long)))
        assertEquals(80, truncated.first { it.name == "Naruto" }.appearance.length)
    }

    @Test fun stampsAndContextSerializeSpeakersBackwardCompatibly() {
        val dir = File(tempFolder.root, "c4")
        val cache = ComicStampCache(storageDir = dir)
        val stamp = ComicStamp(1, "a", "Ê Sasuke", ComicRect(0, 0, 10, 10), 0, 0, 12, speaker = "Naruto", listener = "Sasuke", speakerConfidence = 0.8)
        val key = ComicStampCacheKey("b", "fp", "vi", 0L)
        cache.put(key, listOf(stamp))
        val loaded = ComicStampCache(storageDir = dir).get(key)!!.single()
        assertEquals("Naruto", loaded.speaker)
        assertEquals("Sasuke", loaded.listener)
        assertEquals(0.8, loaded.speakerConfidence!!, 1e-9)

        File(dir, "b/stamps.json").writeText(
            """{"entries":[{"ocrFingerprint":"old","targetLanguage":"vi","userGlossaryRevision":0,"stamps":[{"id":1,"sourceText":"a","translatedText":"b","left":0,"top":0,"right":5,"bottom":5,"backgroundColor":0,"textColor":0,"originalLineHeightPx":10,"angleDegrees":0}]}]}""",
        )
        val oldLoaded = ComicStampCache(storageDir = dir).get(ComicStampCacheKey("b", "old", "vi", 0L))
        assertEquals("", oldLoaded!!.single().speaker)
        assertNull(oldLoaded.single().speakerConfidence)

        val line = ComicSpeakers.annotateContextLine("Naruto", "Sasuke", "Ê Sasuke")
        assertEquals("[Naruto→Sasuke] Ê Sasuke", line)
        assertTrue(ComicPageContext.format(line, "translated").contains("[Naruto→Sasuke] Ê Sasuke"))
        assertEquals("plain", ComicSpeakers.annotateContextLine("narration", "", "plain"))
    }

    @Test fun oneRequestPerComicPageVisionAndTextOnly() {
        val requests = AtomicInteger()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val bodies = mutableListOf<String>()
        val worker = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: Exception) { break }
                socket.use { s ->
                    val input = s.getInputStream()
                    val header = StringBuilder()
                    while (!header.endsWith("\r\n\r\n")) {
                        val b = input.read()
                        if (b < 0) break
                        header.append(b.toChar())
                    }
                    val length = Regex("Content-Length: (\\d+)", RegexOption.IGNORE_CASE).find(header)?.groupValues?.get(1)?.toInt() ?: 0
                    val body = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        val n = input.read(body, read, length - read)
                        if (n < 0) break
                        read += n
                    }
                    synchronized(bodies) { bodies += String(body, Charsets.UTF_8) }
                    requests.incrementAndGet()
                    val content = """{"bubbles":[{"id":1,"translation":"Chào","speaker":"Naruto","listener":"Sasuke"}]}"""
                    val json = org.json.JSONObject().put("choices", org.json.JSONArray().put(org.json.JSONObject().put("message", org.json.JSONObject().put("content", content)))).toString()
                    val bytes = json.toByteArray()
                    s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + bytes.size + "\r\nConnection: close\r\n\r\n").toByteArray() + bytes)
                    s.getOutputStream().flush()
                }
            }
        }
        try {
            val api = GrokApiClient(baseUrl = "http://127.0.0.1:" + server.localPort)
            val bubbles = listOf(ComicBubble(1, "やあ", ComicRect(0, 0, 10, 10), 12))
            api.translateComicBubbles("t", "m", bubbles, "ja", "vi", null, "", "", "data:image/jpeg;base64,AAAA", allowResponsesFallback = false)
            assertEquals(1, requests.get())
            api.translateComicBubbles("t", "m", bubbles, "ja", "vi", null, "", "", null, allowResponsesFallback = false)
            assertEquals(2, requests.get())
            assertTrue(bodies[0].contains("SPEAKER TRACKING"))
            assertTrue(bodies[1].contains("best guess"))
        } finally {
            server.close()
            worker.join(1000)
        }
    }
}

/** Mirrors ReaderEngine.comicBookMemory, which needs Android collaborators to construct. */
private object ComicMemoryProbe {
    fun format(profile: BookProfile, pageText: String, recentCastPages: List<List<String>>): String {
        val recent = ComicSpeakers.recentCast(profile, recentCastPages, pageText)
        val relationships = if (recent.isEmpty()) {
            com.grokbookreader.app.memory.RelationshipRules.selectForPage(profile, pageText, null)
        } else {
            ComicSpeakers.selectComicRelationships(profile, recent)
        }
        val memory = com.grokbookreader.app.memory.BookMemoryPrompt.formatBookMemoryForPrompt(profile, "vi", 5000, relationships = relationships)
        val cast = ComicSpeakers.formatCast(profile, recent)
        return listOf(memory, cast.trim()).filter { it.isNotBlank() }.joinToString("\n")
    }
}
