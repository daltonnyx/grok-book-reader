package com.grokbookreader.app

import android.content.SharedPreferences
import com.grokbookreader.app.comic.*
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.TtsPreferences
import com.grokbookreader.app.memory.*
import com.grokbookreader.app.translation.TranslationPrompt
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.security.MessageDigest

class PronounAutoFixV74Test {
    private val relationship = RelationshipEntry(
        from = "Linh",
        to = "Minh",
        relation = "older brother",
        ageOrStatus = "from is younger",
    )
    private val profile = BookProfile(
        id = "b",
        title = "Book",
        charactersAndAddress = listOf(
            CharacterNote("Linh", "Linh", "younger sister, female"),
            CharacterNote("Minh", "Minh", "older brother, male"),
        ),
        relationships = listOf(relationship),
        glossary = listOf(GlossaryEntry("Linh", "Linh"), GlossaryEntry("Minh", "Minh")),
    )
    private val graph = CharacterGraph(
        bookId = "b",
        nextNodeNumber = 3,
        nodes = listOf(
            CharacterNode("C1", "LINH", "Linh"),
            CharacterNode("C2", "MINH", "Minh"),
        ),
        edges = listOf(RelationshipEdge("C1", "C2", relation = "best friend", selfPronoun = "tớ", addressPronoun = "cậu")),
    )

    private fun seniority(settings: AppSettings, text: String = "Mình xin lỗi.") =
        PronounAutoFix.apply(settings.autoFixPronouns, text, "Linh", "Minh", 0.9, profile, null, "vi")

    private fun edge(settings: AppSettings) =
        PronounAutoFix.apply(settings.autoFixPronouns, "Ta lo cho cậu lắm.", "C1", "C2", 0.9, profile, graph, "vi")

    @Test fun defaultOffKeepsGroksPronouns() {
        val defaults = AppSettings()
        assertFalse(defaults.autoFixPronouns)
        val s = seniority(defaults)
        assertEquals("Mình xin lỗi.", s.text)
        assertTrue(s.notes.isEmpty())
        val e = edge(defaults)
        assertEquals("Ta lo cho cậu lắm.", e.text)
        assertTrue(e.notes.isEmpty())
    }

    @Test fun enabledSettingRestoresBothRewrites() {
        val on = AppSettings(autoFixPronouns = true)
        assertEquals("Em xin lỗi.", seniority(on).text)
        assertEquals("Tớ lo cho cậu lắm.", edge(on).text)
        assertEquals("Mình xin lỗi.", seniority(on.copy(autoFixPronouns = false)).text)
    }

    @Test fun existingInstallDefaultsOffAndUserChoicePersists() {
        val data = mutableMapOf<String, Any>("voice_id" to "eve", "target_language" to "vi", "use_scene_context" to true)
        lateinit var editor: SharedPreferences.Editor
        editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, method, args ->
            if (method.name.startsWith("put")) {
                data[args[0] as String] = args[1]
                editor
            } else null
        } as SharedPreferences.Editor
        val prefs = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getString", "getBoolean" -> data[args[0] as String] ?: args[1]
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences

        assertFalse(TtsPreferences.read(prefs, AppSettings()).autoFixPronouns)
        TtsPreferences.write(prefs.edit(), AppSettings(autoFixPronouns = true))
        assertTrue(TtsPreferences.read(prefs, AppSettings()).autoFixPronouns)
        TtsPreferences.write(prefs.edit(), AppSettings(autoFixPronouns = false))
        assertFalse(TtsPreferences.read(prefs, AppSettings()).autoFixPronouns)
    }

    @Test fun nameGuardAndPromptHintsRemainWhenDisabled() {
        val graphNamed = CharacterGraphGuard.guardNames("LINH, wait!", "Minh, đợi tôi với!", graph, targetLanguage = "vi")
        // v80: Minh is not written in this source, so the swap is not applied.
        assertEquals("Minh, đợi tôi với!", graphNamed.text)
        val result = PronounAutoFix.apply(false, graphNamed.text, "C1", "C2", 0.9, profile, graph, "vi")
        assertEquals("Minh, đợi tôi với!", result.text)
        val names = ComicConsistency.fixNames("Linh, wait for me!", "Minh, đợi mình với!", ComicConsistency.knownNames(profile))
        assertEquals("Linh, đợi mình với!", names.text)

        assertTrue(ComicConsistency.addressGuide(profile, profile.relationships, "vi").contains("self \"em\""))
        assertTrue(CharacterGraphPrompt.formatSubgraph(CharacterGraphPrompt.selectSubgraph(graph, "LINH and MINH")).contains("tớ / cậu"))
        assertTrue(TranslationPrompt.pronounGuidance().contains("pronouns"))
        assertTrue(ComicTranslationPrompt.pronounGuidance().contains("pronouns"))
    }

    @Test fun cacheSeparatesToggleStatesAndRejectsV73Stamps() {
        val bubbles = listOf(ComicBubble(id = 1, sourceText = "Sorry.", boundsPx = ComicRect(0, 0, 100, 100)))
        val off = ComicStampCacheKey("b", ComicStampCache.fingerprint(bubbles, false), "vi", 0L)
        val on = ComicStampCacheKey("b", ComicStampCache.fingerprint(bubbles, true), "vi", 0L)
        val legacyRaw = "v73\n1|0,0,100,100|Sorry."
        val legacy = ComicStampCacheKey(
            "b",
            MessageDigest.getInstance("SHA-256").digest(legacyRaw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) },
            "vi",
            0L,
        )
        assertNotEquals(off, on)
        assertNotEquals(off, legacy)
        assertNotEquals(on, legacy)
        assertEquals(off.ocrFingerprint, ComicStampCache.fingerprint(bubbles))

        val dir = kotlin.io.path.createTempDirectory("v74-cache").toFile()
        try {
            fun stamp(text: String) = listOf(ComicStamp(1, "Sorry.", text, ComicRect(0, 0, 100, 100), 0, 0))
            val cache = ComicStampCache(storageDir = dir)
            cache.put(legacy, stamp("Em xin lỗi."))
            assertNull(cache.get(off))
            cache.put(off, stamp("Mình xin lỗi."))
            assertNull(cache.get(on))
            cache.put(on, stamp("Em xin lỗi."))
            val reloaded = ComicStampCache(storageDir = dir)
            assertEquals("Mình xin lỗi.", reloaded.get(off)!!.single().translatedText)
            assertEquals("Em xin lỗi.", reloaded.get(on)!!.single().translatedText)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun readerEngineRoutesAllPronounRewritesThroughToggle() {
        val candidates = listOf(
            File("src/main/java/com/grokbookreader/app/playback/ReaderEngine.kt"),
            File("app/src/main/java/com/grokbookreader/app/playback/ReaderEngine.kt"),
        )
        val source = candidates.first { it.exists() }.readText()
        assertFalse(source.contains("ComicConsistency.fixPronouns("))
        assertFalse(source.contains("CharacterGraphGuard.applyEdgePronouns("))
        assertEquals(2, Regex("PronounAutoFix\\.apply\\(").findAll(source).count())
        assertEquals(2, Regex("enabled = autoFixPronouns \\?: settings\\.autoFixPronouns").findAll(source).count())
        val novel = source.substringAfter("private suspend fun translatePage(").substringBefore("private fun notifyPageTranslated(")
        assertTrue(novel.contains("CharacterGraphGuard.guardNames("))
        assertFalse(novel.contains("PronounAutoFix"))
    }
}
