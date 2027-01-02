package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.memory.BackgroundMetadataBatcher
import com.grokbookreader.app.memory.BookMemoryExtractorPrompt
import com.grokbookreader.app.memory.BookMemoryJson
import com.grokbookreader.app.memory.BookMemoryMerger
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookMemorySnapshot
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.BookMemoryUpdate
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryCopyGuard
import com.grokbookreader.app.memory.GlossaryCopyRepair
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.GlossaryRewritePrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlossaryCopyGuardV85Test {
    private fun g(s: String, t: String, user: Boolean = false, status: String = "") =
        GlossaryEntry(s, t, userEdited = user, copyRepair = status)

    private val ancestor = g("Venerable Ancestor", "Venerable Ancestor")
    private val patriarch = g("Uncle Patriarch", "uncle patriarch!")

    @Test fun copyDetectionFoldsCaseAccentsAndPunctuation() {
        assertTrue(GlossaryCopyGuard.isCopy("Venerable Ancestor", "venerable ancestor"))
        assertTrue(GlossaryCopyGuard.isCopy("Patriarch", "Patriarch."))
        assertTrue(GlossaryCopyGuard.isCopy("Tông chủ", "Tong Chu"))
        assertFalse(GlossaryCopyGuard.isCopy("Patriarch", "Lão tổ"))
        assertTrue(GlossaryCopyGuard.languagesDiffer("en", "vi"))
        assertTrue(GlossaryCopyGuard.languagesDiffer("auto", "vi"))
        assertFalse(GlossaryCopyGuard.languagesDiffer("en", "en"))
        assertFalse(GlossaryCopyGuard.languagesDiffer("es", "es-MX"))
    }

    @Test fun blockedOnlyForNonUserCopiesAcrossLanguages() {
        assertTrue(GlossaryCopyGuard.isBlockedGlossaryCopy(ancestor, emptyList(), "en", "vi"))
        assertTrue(GlossaryCopyGuard.isBlockedGlossaryCopy(patriarch, emptyList(), "en", "vi"))
        assertFalse(GlossaryCopyGuard.isBlockedGlossaryCopy(ancestor.copy(userEdited = true), emptyList(), "en", "vi"))
        assertFalse(GlossaryCopyGuard.isBlockedGlossaryCopy(ancestor, emptyList(), "en", "en"))
        assertFalse(GlossaryCopyGuard.isBlockedGlossaryCopy(g("Patriarch", "Lão tổ"), emptyList(), "en", "vi"))
    }

    @Test fun nameExceptionRequiresConfirmedIdenticalCharacterAndLatinTarget() {
        val harry = CharacterNote("Harry", "Harry", "")
        assertTrue(GlossaryCopyGuard.isConfirmedIdenticalName("Harry", listOf(harry), "vi"))
        assertFalse(GlossaryCopyGuard.isConfirmedIdenticalName("Harry", emptyList(), "vi"))
        assertFalse(GlossaryCopyGuard.isConfirmedIdenticalName("Harry", listOf(harry), "ja"))
        assertFalse(GlossaryCopyGuard.isConfirmedIdenticalName("Harry", listOf(CharacterNote("Harry", "Harry Potter", "")), "vi"))
        val alias = CharacterNote("Harry Potter", "Harry Potter", "", aliases = listOf("Harry"))
        assertTrue(GlossaryCopyGuard.isConfirmedIdenticalName("Harry", listOf(alias), "en"))
        // Titles are never accepted as copies, even if stored as a character.
        val title = CharacterNote("Uncle Patriarch", "Uncle Patriarch", "")
        assertFalse(GlossaryCopyGuard.isConfirmedIdenticalName("Uncle Patriarch", listOf(title), "vi"))
        assertTrue(GlossaryCopyGuard.isBlockedGlossaryCopy(patriarch, listOf(title), "en", "vi"))
        assertFalse(GlossaryCopyGuard.isBlockedGlossaryCopy(g("Harry", "Harry"), listOf(harry), "en", "vi"))
    }

    @Test fun mergeRejectsCopiedIncomingUpdates() {
        val profile = BookProfile("b", "Book", glossary = listOf(g("Sect Master", "Tông chủ")))
        val update = BookMemoryUpdate(
            glossaryUpdates = listOf(ancestor, patriarch, g("Sect Master", "Sect Master"), g("Elder", "Trưởng lão")),
        )
        val merged = BookMemoryMerger.merge(profile, update, 1L, sourceLanguage = "en", targetLanguage = "vi")
        val terms = merged.glossary.associate { it.sourceTerm to it.targetTerm }
        assertFalse(terms.containsKey("Venerable Ancestor"))
        assertFalse(terms.containsKey("Uncle Patriarch"))
        assertEquals("Tông chủ", terms["Sect Master"])
        assertEquals("Trưởng lão", terms["Elder"])
    }

    @Test fun mergeKeepsCopiesWhenLanguagesAreTheSame() {
        val merged = BookMemoryMerger.merge(
            BookProfile("b", "Book"),
            BookMemoryUpdate(glossaryUpdates = listOf(ancestor)),
            1L, sourceLanguage = "en", targetLanguage = "en",
        )
        assertEquals(1, merged.glossary.size)
    }

    @Test fun userEditedEntriesAlwaysWin() {
        val profile = BookProfile("b", "Book", glossary = listOf(ancestor.copy(userEdited = true)))
        val merged = BookMemoryMerger.merge(
            profile,
            BookMemoryUpdate(glossaryUpdates = listOf(g("Venerable Ancestor", "Lão tổ"))),
            1L, sourceLanguage = "en", targetLanguage = "vi",
        )
        assertEquals("Venerable Ancestor", merged.glossary.single().targetTerm)
        // A copied user entry is still mandatory.
        val matches = BookMemoryPrompt.matchTermsForPage(profile, "The Venerable Ancestor arrived.", "en", "vi")
        assertTrue(BookMemoryPrompt.formatMandatoryGlossary(matches).contains("Venerable Ancestor => Venerable Ancestor"))
    }

    @Test fun mandatoryGlossaryExcludesCopiesForComicAndBookPaths() {
        val profile = BookProfile(
            "b", "Book",
            glossary = listOf(ancestor, g("Patriarch", "Patriarch"), g("Azure Cloud Sect", "Phái Thanh Vân"), g("Harry", "Harry")),
            charactersAndAddress = listOf(
                CharacterNote("Harry", "Harry", ""),
                CharacterNote("Uncle Patriarch", "Uncle Patriarch", ""),
                CharacterNote("Ye Xinghe", "Diệp Tinh Hà", ""),
            ),
        )
        val page = "Venerable Ancestor, Patriarch, Azure Cloud Sect, Harry, Uncle Patriarch and Ye Xinghe."
        val matches = BookMemoryPrompt.matchTermsForPage(profile, page, "en", "vi")
        val text = BookMemoryPrompt.formatMandatoryGlossary(matches)
        assertFalse(text.contains("Venerable Ancestor =>"))
        assertFalse(text.contains("Patriarch => Patriarch"))
        assertFalse(text.contains("Uncle Patriarch =>"))
        assertTrue(text.contains("Azure Cloud Sect => Phái Thanh Vân"))
        assertTrue(text.contains("Harry => Harry"))
        assertTrue(text.contains("Ye Xinghe => Diệp Tinh Hà"))
        val debug = BookMemoryPrompt.debugMandatoryGlossary(matches).joinToString()
        assertFalse(debug.contains("Venerable Ancestor"))
    }

    @Test fun comicKnownNamesNeverRestoreCopiedEnglish() {
        val profile = BookProfile(
            "b", "Book",
            glossary = listOf(g("Azure Dragon", "Azure Dragon"), g("Lin Feng", "Lâm Phong")),
            charactersAndAddress = listOf(CharacterNote("Uncle Patriarch", "Uncle Patriarch", "")),
        )
        val names = ComicConsistency.knownNames(profile, "en", "vi")
        assertTrue(names.none { it.canonical == "Azure Dragon" })
        assertTrue(names.none { it.canonical == "Uncle Patriarch" })
        assertTrue(names.any { it.canonical == "Lin Feng" })
    }

    @Test fun repairAppliesTranslationsAndMarksFailures() {
        val profile = BookProfile("b", "Book", glossary = listOf(ancestor, g("Patriarch", "Patriarch"), g("Sect Master", "Tông chủ")))
        val candidates = GlossaryCopyGuard.repairCandidates(profile, "en", "vi")
        assertEquals(setOf("Venerable Ancestor", "Patriarch"), candidates.map { it.sourceTerm }.toSet())
        val out = GlossaryCopyRepair.apply(
            profile, candidates,
            listOf(g("Venerable Ancestor", "Lão tổ"), g("Patriarch", "Patriarch")),
            "en", "vi", 5L,
        )
        val byTerm = out.profile.glossary.associateBy { it.sourceTerm }
        assertEquals("Lão tổ", byTerm["Venerable Ancestor"]!!.targetTerm)
        assertEquals(GlossaryCopyGuard.STATUS_AUTO_FIXED, byTerm["Venerable Ancestor"]!!.copyRepair)
        assertEquals(GlossaryCopyGuard.STATUS_NEEDS_TRANSLATION, byTerm["Patriarch"]!!.copyRepair)
        assertEquals("", byTerm["Sect Master"]!!.copyRepair)
        assertEquals(listOf("Venerable Ancestor" to "Lão tổ"), out.fixed)
        assertEquals(listOf("Patriarch"), out.unresolved)
        // Needs-translation copies stay out of mandatory and are not retried.
        val matches = BookMemoryPrompt.matchTermsForPage(out.profile, "Patriarch and Venerable Ancestor", "en", "vi")
        val text = BookMemoryPrompt.formatMandatoryGlossary(matches)
        assertFalse(text.contains("Patriarch => Patriarch"))
        assertTrue(text.contains("Venerable Ancestor => Lão tổ"))
        assertTrue(GlossaryCopyGuard.repairCandidates(out.profile, "en", "vi").isEmpty())
        // Round-trip persistence of the marker.
        val decoded = BookMemoryJson.decode(BookMemoryJson.encode(BookMemorySnapshot(listOf(out.profile), "b")))!!
        assertEquals(out.profile.glossary, decoded.activeProfile()!!.glossary)
    }

    @Test fun promptsRequireTargetLanguageRendering() {
        val prompts = listOf(
            BackgroundMetadataBatcher.buildSystemPrompt("en", "vi"),
            BookMemoryExtractorPrompt.systemPrompt("en", "vi"),
            GlossaryRewritePrompt.systemPrompt("vi"),
        )
        prompts.forEach { p ->
            assertTrue(p.contains("targetTerm must be the translation or rendering in the TARGET language"))
            assertTrue(p.contains("Never copy the source term"))
        }
    }
}
