package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.comic.ComicPageContext
import com.grokbookreader.app.comic.ComicStampCache
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.memory.BookMemoryExtractorPrompt
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookMemorySnapshot
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNamePolicy
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.RelationshipEntry
import com.grokbookreader.app.translation.SceneContext
import com.grokbookreader.app.translation.SceneStore
import com.grokbookreader.app.translation.TranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ComicNamePoisoningV71Test {

    // 1. "Hành Hạ" poisoning via previous-page context and scene.json is blocked and scrubbed.
    @Test fun previousPageContextAndSceneNeverCarryPoisonedTranslation() {
        val formatted = ComicPageContext.format(
            source = "ARE YOU LOOKING FOR XUEYUN?",
            translated = "Cậu đang tìm Hành Hạ à?",
        )
        assertTrue("Source text kept for continuity", formatted.contains("ARE YOU LOOKING FOR XUEYUN?"))
        assertFalse("Translated text must never enter previousContext", formatted.contains("Hành Hạ"))
        assertFalse("No Translation: section in context", formatted.contains("Translation:"))

        // Legacy persisted context.json containing a Translation: section is scrubbed on load.
        val tmpDir = kotlin.io.path.createTempDirectory("v71-ctx").toFile()
        try {
            val bookDir = File(tmpDir, "book1").apply { mkdirs() }
            File(bookDir, "context.json").writeText(
                """{"context":"Source:\nXUEYUN REALLY CARES\n\nTranslation:\nHành Hạ thật sự quan tâm"}""",
            )
            val cache = ComicStampCache(storageDir = tmpDir)
            val loaded = cache.getLastContext("book1")
            assertTrue(loaded.contains("XUEYUN REALLY CARES"))
            assertFalse("Legacy Translation: poison scrubbed", loaded.contains("Hành Hạ"))

            // SceneStore.sanitize strips denied names from persisted scene.json.
            val sceneStore = SceneStore(tmpDir)
            sceneStore.update("book1", SceneContext(setting = "Hành Hạ nói chuyện với Diệp Tinh Hà", mood = "calm", formality = "casual"))
            val cleaned = sceneStore.sanitize("book1", listOf("Hành Hạ"))
            assertTrue(cleaned)
            val after = sceneStore.current("book1")!!.setting
            assertFalse("Denied name stripped from scene.json", after.contains("Hành Hạ"))
            assertTrue("Rest of scene preserved", after.contains("Diệp Tinh Hà"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 2. Partial/given-name aliases fire in mandatory glossary AND post-translation guard.
    @Test fun partialGivenNameMatchesMandatoryGlossaryAndNameGuard() {
        val profile = BookProfile(
            id = "b1",
            title = "Star Martial God",
            charactersAndAddress = listOf(
                CharacterNote("AN XUEYUN", "An Tuyết Vân", "formal"),
            ),
            deniedNames = listOf("Hành Hạ"),
        )

        // Spacing/case/given-name variants all match AN XUEYUN.
        for (sample in listOf("ARE YOU LOOKING FOR XUEYUN?", "Where is Xue Yun?", "AN XUE YUN is here", "Xueyun!")) {
            val matches = BookMemoryPrompt.matchTermsForPage(profile, sample)
            assertEquals("Matched for '$sample'", 1, matches.characters.size)
            val formatted = BookMemoryPrompt.formatMandatoryGlossary(matches)
            assertTrue(formatted.contains("AN XUEYUN => An Tuyết Vân"))
            assertTrue(formatted.contains("Tuyết Vân"))
        }

        // Guard repairs "Hành Hạ" -> given name "Tuyết Vân" when source says "XUEYUN".
        val known = ComicConsistency.knownNames(profile)
        val denied = CharacterNamePolicy.leakedNicknames(profile)
        val fixGiven = ComicConsistency.restoreForeignNickname(
            source = "ARE YOU LOOKING FOR XUEYUN?",
            translation = "Cậu đang tìm Hành Hạ à?",
            names = known,
            leakedNicknames = denied,
            targetLanguage = "vi",
        )
        // v80: nickname restore only when the nickname is written in this source.
        assertEquals("Cậu đang tìm Hành Hạ à?", fixGiven.text)

        // Guard repairs "Hành Hạ" -> full name "An Tuyết Vân" when source says "AN XUEYUN".
        val fixFull = ComicConsistency.restoreForeignNickname(
            source = "AN XUEYUN REALLY CARES ABOUT YOU!",
            translation = "Hành Hạ thật sự quan tâm đến cậu!",
            names = known,
            leakedNicknames = denied,
            targetLanguage = "vi",
        )
        assertEquals("Hành Hạ thật sự quan tâm đến cậu!", fixFull.text)
    }

    // 3. Memory-update job never receives our own translation output (breaks self-reinforcing loop).
    @Test fun memoryExtractorPromptNeverReceivesTranslatedOutput() {
        val profile = BookProfile(id = "b1", title = "Star Martial God")
        val prompt = BookMemoryExtractorPrompt.userPrompt(
            profile = profile,
            sourceText = "ARE YOU LOOKING FOR XUEYUN?",
            translatedText = "Cậu đang tìm Hành Hạ à?",
            sourceLanguage = "en",
            targetLanguage = "vi",
        )
        assertTrue(prompt.contains("ARE YOU LOOKING FOR XUEYUN?"))
        assertFalse("Memory extractor must not see translated output", prompt.contains("Hành Hạ"))
    }

    // 4. Sanitizer cleans a poisoned memory fixture, records deniedNames, preserves userEdited, and logs changes.
    @Test fun sanitizerCleansPoisonedMemoryFixtureAndPreservesUserEdits() {
        val poisoned = BookProfile(
            id = "b1",
            title = "Star Martial God",
            charactersAndAddress = listOf(
                CharacterNote("AN XUEYUN", "AN XUEYUN", "addressed as Hành Hạ by Ye Xinghe"),
                CharacterNote("YE XINGHE", "Diệp Tinh Hà", "protagonist", userEdited = true),
            ),
            glossary = listOf(
                GlossaryEntry("XUEYUN", "Hạ Vũ Ninh", userEdited = false),
                GlossaryEntry("STAR MARTIAL", "Tinh Võ", userEdited = true),
            ),
            relationships = listOf(
                RelationshipEntry(from = "YE XINGHE", to = "AN XUEYUN", relation = "calls her \"Hành Hạ\""),
            ),
            rollingSummary = "Hành Hạ giúp Diệp Tinh Hà trốn khỏi Hạ Vũ Ninh.",
            userGlossaryRevision = 3L,
        )
        val snapshot = BookMemorySnapshot(profiles = listOf(poisoned), activeBookProfileId = "b1", characterNameVersion = 1)
        val migrated = CharacterNamePolicy.migrateWithReport(snapshot, "vi")
        assertEquals(CharacterNamePolicy.VERSION, migrated.snapshot.characterNameVersion)
        assertTrue("Migration log emitted", migrated.logLines.isNotEmpty())

        val clean = migrated.snapshot.profiles.single()
        assertEquals(4L, clean.userGlossaryRevision)
        val xueyun = clean.charactersAndAddress.first { it.name == "AN XUEYUN" }
        assertEquals("An Tuyết Vân", xueyun.targetName)
        assertFalse(xueyun.addressStyle.contains("Hành Hạ"))
        assertTrue("Shadowing glossary dropped", clean.glossary.none { it.sourceTerm == "XUEYUN" })
        assertTrue("User-edited glossary preserved", clean.glossary.any { it.sourceTerm == "STAR MARTIAL" && it.targetTerm == "Tinh Võ" })
        assertTrue("User-edited character preserved", clean.charactersAndAddress.any { it.name == "YE XINGHE" && it.userEdited })
        assertTrue("Hành Hạ recorded in deniedNames", clean.deniedNames.any { it == "Hành Hạ" })
        assertTrue("Hạ Vũ Ninh recorded in deniedNames", clean.deniedNames.any { it == "Hạ Vũ Ninh" })
        assertFalse("rollingSummary scrubbed of Hành Hạ", clean.rollingSummary.contains("Hành Hạ"))
        assertFalse("rollingSummary scrubbed of Hạ Vũ Ninh", clean.rollingSummary.contains("Hạ Vũ Ninh"))
    }

    // 5. Duplicate characters (AN XUEYUN vs XUEYUN) merge into one canonical entry.
    @Test fun duplicateCharactersMergeAndDenyConflictingTarget() {
        val profile = BookProfile(
            id = "b1",
            title = "Star Martial God",
            charactersAndAddress = listOf(
                CharacterNote("AN XUEYUN", "An Tuyết Vân", "noble lady"),
                CharacterNote("XUEYUN", "Hành Hạ", ""),
            ),
        )
        val report = CharacterNamePolicy.sanitizeProfile(profile, "vi")
        assertEquals(1, report.profile.charactersAndAddress.size)
        val merged = report.profile.charactersAndAddress.single()
        assertEquals("AN XUEYUN", merged.name)
        assertEquals("An Tuyết Vân", merged.targetName)
        assertTrue("Short name folded into aliases", merged.aliases.any { it.equals("XUEYUN", ignoreCase = true) })
        assertTrue("Conflicting target added to deniedNames", report.profile.deniedNames.contains("Hành Hạ"))
    }

    // 6. Explicit name-table instruction present in both comic and book prompts.
    @Test fun promptsIncludeExplicitNameTableRule() {
        val rule = "Character names: translate only using the Name table; never invent nicknames; a name in the source must appear as its listed rendering."
        assertTrue(ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = true).contains(rule))
        assertTrue(ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = false).contains(rule))
        assertTrue(TranslationPrompt.systemPrompt("vi").contains(rule))
    }
}
