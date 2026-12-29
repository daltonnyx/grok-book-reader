package com.grokbookreader.app

import com.grokbookreader.app.memory.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelationshipFormsV55Test {
    private val chars = listOf(
        CharacterNote("Konatsu", "Konatsu", ""),
        CharacterNote("Raika", "Raika", ""),
        CharacterNote("Ken", "Ken", ""),
        CharacterNote("Taro", "Taro", ""),
    )

    private fun merge(existing: List<RelationshipEntry>, vararg updates: RelationshipEntry, page: Int = 3) =
        RelationshipRules.merge(existing, updates.toList(), chars, 60, 1000L, page)

    private fun direct(self: String, calls: String, relation: String = "classmate / peer", age: String = "same age (15)") =
        RelationshipEntry("Konatsu", "Raika", relation, age, self, calls, direct = true, evidence = "Cậu đi đâu thế, tớ đợi mãi")

    @Test fun gossipAndThirdPersonUpdatesDoNotRecordForms() {
        val gossip = RelationshipEntry(
            "Konatsu", "Raika", "classmate / peer", "same age (15)", "cậu", "chị ấy",
            since = "first on-page dialogue revealing group gossip about Raika",
            direct = false, evidence = "",
        )
        val rel = merge(emptyList(), gossip).single()
        assertEquals("", rel.fromSelf)
        assertEquals("", rel.fromCallsTo)
        assertEquals("classmate / peer", rel.relation)
        // Missing direct flag (old-style response) is treated as not direct.
        val missing = merge(emptyList(), gossip.copy(direct = false, evidence = "some line")).single()
        assertEquals("", missing.fromCallsTo)
        // direct=true without evidence is rejected too.
        val noEvidence = merge(emptyList(), gossip.copy(direct = true, evidence = "")).single()
        assertEquals("", noEvidence.fromSelf)
    }

    @Test fun parserRequiresDirectTrueAndKeepsEvidence() {
        val update = BookMemoryJson.parseUpdate(
            """{"relationshipUpdates":[
              {"from":"Konatsu","to":"Raika","relation":"classmate","fromSelf":"tớ","fromCallsTo":"cậu","direct":true,"evidence":"Cậu ổn chứ? Tớ lo quá"},
              {"from":"Raika","to":"Konatsu","relation":"classmate","fromSelf":"cậu","fromCallsTo":"chị ấy","evidence":"gossip"}
            ]}""",
        )!!
        assertTrue(update.relationshipUpdates[0].direct)
        assertEquals("Cậu ổn chứ? Tớ lo quá", update.relationshipUpdates[0].evidence)
        assertFalse(update.relationshipUpdates[1].direct)
        val merged = merge(emptyList(), *update.relationshipUpdates.toTypedArray())
        assertEquals("tớ", merged.first { it.from == "Konatsu" }.fromSelf)
        assertEquals("", merged.first { it.from == "Raika" }.fromCallsTo)
    }

    @Test fun extractionPromptDefinesDirectAddressOnly() {
        val sys = BookMemoryPrompt.buildExtractionPrompt(BookProfile("b", "B"), "s", "t", "ja", "vi").system
        assertTrue(sys.contains("fromSelf = the word from uses for \"I/me\" when talking directly to to"))
        assertTrue(sys.contains("fromCallsTo = the word from uses for \"you\" when talking directly to to"))
        assertTrue(sys.contains("ONLY from lines where from speaks directly to to"))
        assertTrue(sys.contains("chị ấy"))
        assertTrue(sys.contains("direct"))
        assertTrue(sys.contains("evidence"))
    }

    @Test fun formsConfirmAfterTwoDirectSightings() {
        val first = merge(emptyList(), direct("tớ", "cậu"))
        assertEquals("tớ", first.single().fromSelf)
        assertFalse(first.single().selfConfirmed())
        assertTrue(first.single().hasUnconfirmedForms())
        assertFalse(RelationshipRules.formatLine(first.single(), "vi").contains("self"))
        val second = merge(first, direct("tớ", "cậu"))
        assertTrue(second.single().selfConfirmed())
        assertTrue(second.single().callsConfirmed())
        assertTrue(second.single().formsConfirmed)
        val line = RelationshipRules.formatLine(second.single(), "vi")
        assertTrue(line, line.contains("self \"tớ\"") && line.contains("calls \"cậu\""))
    }

    @Test fun differentFormSwitchesAfterTwoSightingsWithSinceNote() {
        var rels = merge(emptyList(), direct("tôi", "cậu", "strangers", ""))
        rels = merge(rels, direct("tôi", "cậu", "strangers", ""))
        assertTrue(rels.single().selfConfirmed())
        rels = merge(rels, direct("tớ", "cậu", "friends", ""), page = 8)
        assertEquals("tôi", rels.single().fromSelf)
        rels = merge(rels, direct("tớ", "cậu", "friends", ""), page = 9)
        assertEquals("tớ", rels.single().fromSelf)
        assertEquals("cậu", rels.single().fromCallsTo)
        assertTrue(rels.single().since, rels.single().since.contains("changed from tôi/cậu"))
        assertTrue(rels.single().selfConfirmed())
    }

    @Test fun promptIncludesFormsOnlyWhenConfirmedOrUserEdited() {
        val unconfirmed = RelationshipEntry("Konatsu", "Raika", "classmate / peer", "same age (15)", "tớ", "cậu")
        val line = RelationshipRules.formatLine(unconfirmed, "vi")
        assertTrue(line.contains("classmate / peer"))
        assertTrue(line.contains("same age (15)"))
        assertTrue(line.contains("infer forms from relation/age"))
        assertFalse(line.contains("tớ"))
        val edited = unconfirmed.copy(userEdited = true)
        assertTrue(RelationshipRules.formatLine(edited, "vi").contains("self \"tớ\""))
        val confirmed = unconfirmed.copy(selfCandidates = mapOf("tớ" to 2), callsCandidates = mapOf("cậu" to 2), formsConfirmed = true)
        assertTrue(RelationshipRules.formatLine(confirmed, "vi").contains("calls \"cậu\""))
        val profile = BookProfile("b", "B", charactersAndAddress = chars, relationships = listOf(confirmed))
        val memory = BookMemoryPrompt.formatBookMemoryForPrompt(profile, "vi", 5000, listOf(confirmed))
        assertTrue(memory.contains("self \"tớ\""))
    }

    @Test fun ageRelationConflictCheck() {
        val bad = RelationshipEntry("Konatsu", "Raika", "classmate / peer", "same age (15)", "cậu", "chị ấy")
        assertTrue(AddressFormCheck.conflict(bad, "vi") != null)
        val ok = RelationshipEntry("Konatsu", "Raika", "classmate / peer", "same age (15)", "tớ", "cậu")
        assertNull(AddressFormCheck.conflict(ok, "vi"))
        val brothers = RelationshipEntry("Ken", "Taro", "older brother", "from is older", "anh", "em")
        assertNull(AddressFormCheck.conflict(brothers, "vi"))
        val youngerCallsSenior = RelationshipEntry("Konatsu", "Raika", "friends", "same age", "tớ", "anh")
        assertEquals("doesn't match same age", AddressFormCheck.conflict(youngerCallsSenior, "vi"))
        // Generic fallback does nothing.
        assertNull(AddressFormCheck.conflict(bad, "en"))
        // Flagged confirmed forms are not injected, unless user-edited.
        val flaggedConfirmed = bad.copy(selfCandidates = mapOf("cậu" to 3), callsCandidates = mapOf("chị ấy" to 3))
        val line = RelationshipRules.formatLine(flaggedConfirmed, "vi")
        assertFalse(line, line.contains("chị ấy"))
        assertTrue(line.contains("infer forms from relation/age"))
        assertTrue(RelationshipRules.formatLine(flaggedConfirmed.copy(userEdited = true), "vi").contains("chị ấy"))
    }

    @Test fun migrationCleansKonatsuRaikaAndMarksRestUnconfirmed() {
        val konatsu = RelationshipEntry(
            "Konatsu", "Raika", "classmate / peer", "same age (15)", "cậu", "chị ấy",
            since = "first on-page dialogue revealing group gossip about Raika",
        )
        val cleaned = RelationshipFormsMigration.cleanPair(konatsu, "vi")
        assertEquals("", cleaned.fromSelf)
        assertEquals("", cleaned.fromCallsTo)
        assertEquals("classmate / peer", cleaned.relation)
        assertEquals("same age (15)", cleaned.ageOrStatus)
        assertEquals(konatsu.since, cleaned.since)

        val fine = RelationshipEntry("Ken", "Taro", "friends", "same age", "tớ", "cậu", since = "met at school")
        val kept = RelationshipFormsMigration.cleanPair(fine, "vi")
        assertEquals("tớ", kept.fromSelf)
        assertEquals(1, kept.selfCandidates["tớ"])
        assertFalse(kept.selfConfirmed())

        val locked = konatsu.copy(userEdited = true)
        val lockedClean = RelationshipFormsMigration.cleanPair(locked, "vi")
        assertEquals("cậu", lockedClean.fromSelf)
        assertEquals("chị ấy", lockedClean.fromCallsTo)
        assertTrue(lockedClean.userEdited)

        val snap = BookMemorySnapshot(listOf(BookProfile("b", "Sekai", charactersAndAddress = chars, relationships = listOf(konatsu, fine), userGlossaryRevision = 4)), "b")
        val migrated = RelationshipFormsMigration.migrate(snap, "vi")
        assertEquals(5, migrated.profiles.single().userGlossaryRevision)
        assertEquals(RelationshipFormsMigration.VERSION, migrated.relationshipFormsVersion)
        val again = RelationshipFormsMigration.migrate(migrated, "vi")
        assertEquals(migrated, again)
    }

    @Test fun migrationRunsOnceOnRepositoryLoad() {
        val raw = """{"activeBookProfileId":"b","profiles":[{"id":"b","title":"Sekai","userGlossaryRevision":2,"charactersAndAddress":[{"name":"Konatsu","targetName":"Konatsu","addressStyle":""},{"name":"Raika","targetName":"Raika","addressStyle":""}],"relationships":[{"from":"Konatsu","to":"Raika","relation":"classmate / peer","ageOrStatus":"same age (15)","fromSelf":"cậu","fromCallsTo":"chị ấy","since":"first on-page dialogue revealing group gossip about Raika"}]}]}"""
        val persistence = InMemoryBookMemoryPersistence(raw)
        val repo = BookMemoryRepository(persistence)
        val p = repo.current().profiles.single()
        assertEquals("", p.relationships.single().fromSelf)
        assertEquals("", p.relationships.single().fromCallsTo)
        assertEquals(3, p.userGlossaryRevision)
        val repo2 = BookMemoryRepository(persistence)
        assertEquals(3, repo2.current().profiles.single().userGlossaryRevision)
    }

    @Test fun jsonRoundTripAndBackwardCompatibility() {
        val rel = RelationshipEntry(
            "Konatsu", "Raika", "classmate", "same age", "tớ", "cậu",
            selfCandidates = mapOf("tớ" to 2), callsCandidates = mapOf("cậu" to 2), formsConfirmed = true, evidence = "Cậu ơi",
        )
        val snap = BookMemorySnapshot(listOf(BookProfile("b", "B", relationships = listOf(rel))), "b", relationshipFormsVersion = 1)
        val decoded = BookMemoryJson.decode(BookMemoryJson.encode(snap))!!
        assertEquals(rel, decoded.profiles.single().relationships.single())
        assertEquals(1, decoded.relationshipFormsVersion)
        val old = BookMemoryJson.decode("""{"profiles":[{"id":"b","title":"B","relationships":[{"from":"A","to":"B","fromSelf":"tôi"}]}]}""")!!
        val oldRel = old.profiles.single().relationships.single()
        assertEquals("tôi", oldRel.fromSelf)
        assertTrue(oldRel.selfCandidates.isEmpty())
        assertFalse(oldRel.formsConfirmed)
        assertEquals(0, old.relationshipFormsVersion)
    }
}
