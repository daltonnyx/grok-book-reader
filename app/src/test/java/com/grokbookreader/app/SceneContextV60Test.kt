package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.RelationshipEntry
import com.grokbookreader.app.translation.SceneContext
import com.grokbookreader.app.translation.SceneStore
import com.grokbookreader.app.translation.TranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SceneContextV60Test {
    private val calm = SceneContext(setting = "school rooftop", mood = "calm", formality = "casual")
    private val fight = SceneContext(setting = "street", mood = "tense", formality = "hostile", shift = true)

    @Test fun parsesValidDelimitedScene() {
        val raw = "Xin chào.\n<<<SCENE>>>{\"setting\":\"classroom\",\"mood\":\"playful\",\"formality\":\"casual\",\"shift\":false}<<<END SCENE>>>"
        val scene = SceneContext.parseFromText(raw)!!
        assertEquals("classroom", scene.setting)
        assertEquals("playful", scene.mood)
        assertEquals("casual", scene.formality)
        assertFalse(scene.shift)
    }

    @Test fun parsesComicJsonScene() {
        val parsed = ComicTranslationPrompt.parseResult(
            "{\"bubbles\":[{\"id\":1,\"translation\":\"Chào\"}],\"scene\":{\"setting\":\"bedroom\",\"mood\":\"romantic\",\"formality\":\"intimate\",\"shift\":true}}",
        )
        assertEquals("Chào", parsed.translations[1])
        assertEquals("intimate", parsed.scene!!.formality)
        assertTrue(parsed.scene!!.shift)
        assertTrue(parsed.scene!!.intimate)
    }

    @Test fun missingOrMalformedKeepsPrevious() {
        assertNull(SceneContext.parseFromText("Xin chào."))
        assertNull(SceneContext.parseFromText("Xin chào.\n<<<SCENE>>>{not json<<<END SCENE>>>"))
        assertNull(SceneContext.parseFromText("<<<SCENE>>>{\"setting\":\"\"}<<<END SCENE>>>"))
        assertNull(ComicTranslationPrompt.parseResult("{\"bubbles\":[{\"id\":1,\"translation\":\"Chào\"}],\"scene\":\"oops\"}").scene)
        assertEquals(calm, SceneContext.next(calm, null, chapterChanged = false))
        assertEquals(fight, SceneContext.next(calm, fight, chapterChanged = false))
    }

    @Test fun rollingPersistenceAndReset() {
        val dir = Files.createTempDirectory("scene").toFile()
        val store = SceneStore(dir)
        store.update("book1", calm)
        store.update("book1", null) // malformed page keeps previous
        val reloaded = SceneStore(dir)
        assertEquals(calm, reloaded.current("book1"))
        assertNull(reloaded.current("book2"))
        reloaded.update("book1", fight)
        assertEquals("street", reloaded.current("book1")!!.setting)
        assertFalse(reloaded.current("book1")!!.shift)
        assertEquals(calm, reloaded.previous("book1"))
        reloaded.update("book1", SceneContext(setting = "office", mood = "formal", formality = "formal"), chapterChanged = true)
        assertEquals("office", reloaded.current("book1")!!.setting)
        assertNull(reloaded.previous("book1"))
        reloaded.update("book1", null, chapterChanged = true)
        assertNull(reloaded.current("book1"))
        reloaded.update("book1", calm)
        reloaded.reset("book1")
        assertNull(SceneStore(dir).current("book1"))
        assertTrue(dir.walkTopDown().none { it.extension in setOf("png", "jpg", "webp") })
        assertTrue(File(dir, "book1").listFiles().orEmpty().all { it.name.startsWith("scene.json") })
    }

    @Test fun promptInjection() {
        val line = SceneContext.promptLine(calm, "vi")
        assertTrue(line.startsWith("Current scene (from the previous page): school rooftop · calm · casual"))
        assertTrue(line.contains("update it if this page changes it", ignoreCase = true))
        val book = TranslationPrompt.userPrompt("Hello", "en", "vi", null, sceneLine = line)
        assertTrue(book.contains(line))
        val comic = ComicTranslationPrompt.userPrompt(emptyList(), "en", "vi", null, hasVisionImage = true, sceneLine = line)
        assertTrue(comic.contains(line))
        assertFalse(TranslationPrompt.userPrompt("Hello", "en", "vi", null).contains("Current scene"))
        assertTrue(TranslationPrompt.systemPrompt("vi", sceneContext = true).contains("<<<SCENE>>>"))
        assertFalse(TranslationPrompt.systemPrompt("vi").contains("<<<SCENE>>>"))
        assertTrue(ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = true, sceneContext = true).contains("\"scene\""))
        assertEquals("", SceneContext.promptLine(null, "vi"))
    }

    @Test fun sceneNeverInTranslationText() {
        val raw = "<<<TRANSLATE>>>Xin chào.<<<END TRANSLATE>>>\n<<<SCENE>>>{\"setting\":\"street\",\"mood\":\"tense\",\"formality\":\"hostile\"}<<<END SCENE>>>"
        val cleaned = TranslationPrompt.stripModelArtifacts(raw)
        assertEquals("Xin chào.", cleaned)
        assertEquals("Xin chào.", TranslationPrompt.stripModelArtifacts("Xin chào.\n<<<SCENE>>>{\"mood\":\"sad\"}"))
        assertEquals("Xin chào.", TranslationPrompt.stripModelArtifacts("Xin chào.\n{\"scene\":{\"setting\":\"street\",\"mood\":\"tense\"}}"))
        assertFalse(cleaned.contains("scene", ignoreCase = true))
    }

    @Test fun guidanceWordingByLanguage() {
        val vi = SceneContext.promptLine(fight, "vi")
        assertTrue(vi.contains("tao/mày"))
        assertTrue(vi.contains("never mood alone"))
        val en = SceneContext.promptLine(fight, "en")
        assertTrue(en.contains("adjust register/honorifics to the scene's formality"))
        listOf("tao", "mày", "anh", "em").forEach { w ->
            assertFalse(Regex("\\b$w\\b").containsMatchIn(en))
        }
        val memory = BookMemoryPrompt.buildExtractionPrompt(
            profile = BookProfile(id = "b", title = "Book"),
            sourceText = "Hi",
            translatedText = "Chào",
            sourceLanguage = "en",
            targetLanguage = "vi",
            maxPromptChars = 4000,
        )
        assertTrue((memory.system + memory.user).contains("one-page register shift"))
    }

    @Test fun minhToEmSkippedWhenSceneIsIntimate() {
        val chars = listOf(
            CharacterNote("Linh", "Linh", "younger sister, female"),
            CharacterNote("Minh", "Minh", "older brother, male"),
        )
        val p = BookProfile(
            id = "b",
            title = "Book",
            charactersAndAddress = chars,
            relationships = listOf(RelationshipEntry(from = "Linh", to = "Minh", relation = "older brother", ageOrStatus = "from is younger")),
        )
        assertEquals("Em xin lỗi.", ComicConsistency.fixPronouns("Mình xin lỗi.", "Linh", "Minh", 0.9, p, "vi").text)
        assertEquals("Mình xin lỗi.", ComicConsistency.fixPronouns("Mình xin lỗi.", "Linh", "Minh", 0.9, p, "vi", intimateScene = true).text)
        assertTrue(SceneContext(mood = "romantic", formality = "neutral").intimate)
        assertFalse(calm.intimate)
    }
}
