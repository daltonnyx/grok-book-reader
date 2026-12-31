package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.comic.ComicSpeakers
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.RelationshipEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicConsistencyV59Test {
    private val chars = listOf(
        CharacterNote("Linh", "Linh", "younger sister, female"),
        CharacterNote("Minh", "Minh", "older brother, male"),
        CharacterNote("Hana", "Hana", "classmate"),
        CharacterNote("Ken", "Ken", "classmate"),
    )

    private fun rel(
        from: String,
        to: String,
        relation: String = "",
        age: String = "",
        self: String = "",
        calls: String = "",
        confirmed: Boolean = false,
        userEdited: Boolean = false,
    ) = RelationshipEntry(
        from = from,
        to = to,
        relation = relation,
        ageOrStatus = age,
        fromSelf = self,
        fromCallsTo = calls,
        userEdited = userEdited,
        formsConfirmed = confirmed,
        selfCandidates = if (confirmed && self.isNotBlank()) mapOf(self.lowercase() to 2) else emptyMap(),
        callsCandidates = if (confirmed && calls.isNotBlank()) mapOf(calls.lowercase() to 2) else emptyMap(),
    )

    private fun profile(vararg rels: RelationshipEntry) = BookProfile(
        id = "b",
        title = "Book",
        charactersAndAddress = chars,
        relationships = rels.toList(),
        glossary = listOf(GlossaryEntry("Linh", "Linh"), GlossaryEntry("Minh", "Minh")),
    )

    @Test fun swappedSourceNameIsCorrectedLocally() {
        val names = ComicConsistency.knownNames(profile())
        val fix = ComicConsistency.fixNames("Linh, wait for me!", "Minh, đợi em với!", names)
        assertEquals("Linh, đợi em với!", fix.text)
        assertTrue(fix.notes.single().contains("Minh"))
    }

    @Test fun sourceNameKeptWhenTranslationUsesGlossaryForm() {
        val p = profile().copy(
            charactersAndAddress = chars.map { if (it.name == "Linh") it.copy(targetName = "Linh-chan") else it },
        )
        val fix = ComicConsistency.fixNames("Linh!", "Linh-chan!", ComicConsistency.knownNames(p))
        assertEquals("Linh-chan!", fix.text)
        assertTrue(fix.notes.isEmpty())
    }

    @Test fun missingNameWithoutWrongNameIsFlaggedNotRewritten() {
        val fix = ComicConsistency.fixNames("Linh, come here.", "Lại đây nào.", ComicConsistency.knownNames(profile()))
        assertEquals("Lại đây nào.", fix.text)
        assertTrue(fix.notes.single().startsWith("name mismatch"))
    }

    @Test fun youngerSpeakerWithoutConfirmedFormUsesEmNotMinh() {
        val p = profile(rel("Linh", "Minh", relation = "older brother", age = "from is younger"))
        val fix = ComicConsistency.fixPronouns("Mình xin lỗi.", "Linh", "Minh", 0.9, p, "vi")
        assertEquals("Em xin lỗi.", fix.text)
        val guide = ComicConsistency.addressGuide(p, p.relationships, "vi")
        assertTrue(guide.contains("self \"em\""))
        assertTrue(guide.contains("anh"))
    }

    @Test fun confirmedFormOverridesSeniorityDefault() {
        val p = profile(rel("Linh", "Minh", relation = "older brother", age = "from is younger", self = "con", calls = "anh", confirmed = true))
        val fix = ComicConsistency.fixPronouns("Mình xin lỗi.", "Linh", "Minh", 0.9, p, "vi")
        assertEquals("Mình xin lỗi.", fix.text)
        val guide = ComicConsistency.addressGuide(p, p.relationships, "vi")
        assertTrue(guide.contains("self \"con\""))
        assertTrue(guide.contains("confirmed"))
        assertFalse(guide.contains("self \"em\""))
    }

    @Test fun unknownPairStaysNeutral() {
        val p = profile()
        val fix = ComicConsistency.fixPronouns("Mình không biết.", "Linh", "Hana", 0.9, p, "vi")
        assertEquals("Mình không biết.", fix.text)
        assertEquals("", ComicConsistency.addressGuide(p, emptyList(), "vi"))
        val peer = profile(rel("Hana", "Ken", relation = "classmates", age = "same age"))
        assertEquals("Mình không biết.", ComicConsistency.fixPronouns("Mình không biết.", "Hana", "Ken", 0.9, peer, "vi").text)
    }

    @Test fun nonVietnameseTargetIsNotChangedByVietnameseTable() {
        val p = profile(rel("Linh", "Minh", relation = "older brother", age = "from is younger"))
        val fix = ComicConsistency.fixPronouns("Mình xin lỗi.", "Linh", "Minh", 0.9, p, "en")
        assertEquals("Mình xin lỗi.", fix.text)
        val guide = ComicConsistency.addressGuide(p, p.relationships, "ja")
        assertFalse(guide.contains("\"em\""))
        assertTrue(guide.contains("honorific and seniority"))
    }

    @Test fun lowConfidenceSpeakerDoesNotForcePronounOrRememberedName() {
        val p = profile(rel("Linh", "Minh", relation = "older brother", age = "from is younger"))
        val fix = ComicConsistency.fixPronouns("Mình xin lỗi.", "Linh", "Minh", 0.3, p, "vi")
        assertEquals("Mình xin lỗi.", fix.text)
        assertEquals("unknown", ComicConsistency.reliableSpeaker("Linh", 0.3))
        assertEquals("Linh", ComicConsistency.reliableSpeaker("Linh", 0.9))
        assertTrue(ComicSpeakers.decentConfidence(null))
        val prompt = ComicTranslationPrompt.systemPrompt("vi", "", hasVisionImage = true)
        assertTrue(prompt.contains("If unsure, write \"unknown\""))
    }

    @Test fun pluralMinhIsNotRewritten() {
        val p = profile(rel("Linh", "Minh", relation = "older brother", age = "from is younger"))
        assertEquals("Chúng mình đi thôi.", ComicConsistency.fixPronouns("Chúng mình đi thôi.", "Linh", "Minh", 0.9, p, "vi").text)
    }
}
