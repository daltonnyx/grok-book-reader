package com.grokbookreader.app

import com.grokbookreader.app.memory.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelationshipMemoryTest {
    private val chars = listOf(
        CharacterNote("Naruto", "Naruto", ""),
        CharacterNote("Sasuke", "Sasuke", ""),
        CharacterNote("Sakura", "Sakura", ""),
        CharacterNote("Kakashi", "Kakashi", ""),
    )

    private fun profile(rels: List<RelationshipEntry>) =
        BookProfile(id = "b", title = "Book", charactersAndAddress = chars, relationships = rels)

    private fun merge(existing: List<RelationshipEntry>, vararg updates: RelationshipEntry, cap: Int = 60, page: Int = 5) =
        RelationshipRules.merge(existing, updates.toList(), chars, cap, nowMs = 1000L + page, page = page)

    @Test fun jsonRoundTripKeepsRelationships() {
        val rel = RelationshipEntry("Naruto", "Sasuke", "rivals", "same age", "tao", "mày", true, 3, 42L, "since academy")
        val snap = BookMemorySnapshot(listOf(profile(listOf(rel))), "b")
        val decoded = BookMemoryJson.decode(BookMemoryJson.encode(snap))!!
        assertEquals(listOf(rel), decoded.profiles.single().relationships)
    }

    @Test fun oldMemoryWithoutRelationshipsMigratesToEmptyList() {
        val old = """{"activeBookProfileId":"b","profiles":[{"id":"b","title":"Book","glossary":[{"sourceTerm":"chakra","targetTerm":"chakra"}],"charactersAndAddress":[{"name":"Naruto","targetName":"Naruto","addressStyle":"tao"}],"rollingSummary":"Kept"}]}"""
        val p = BookMemoryJson.decode(old)!!.profiles.single()
        assertTrue(p.relationships.isEmpty())
        assertEquals(1, p.glossary.size)
        assertEquals("Naruto", p.charactersAndAddress.single().name)
        assertEquals("Kept", p.rollingSummary)
    }

    @Test fun extractionParsesRelationshipUpdatesAndToleratesMissingField() {
        val with = BookMemoryJson.parseUpdate(
            """{"glossaryUpdates":[],"characterUpdates":[],"relationshipUpdates":[{"from":"Naruto","to":"Sasuke","relation":"rivals","fromSelf":"tao","fromCallsTo":"mày"}],"toneAndStyle":"","rollingSummary":""}""",
        )!!
        assertEquals("mày", with.relationshipUpdates.single().fromCallsTo)
        val without = BookMemoryJson.parseUpdate("""{"glossaryUpdates":[],"characterUpdates":[],"toneAndStyle":"x","rollingSummary":"y"}""")!!
        assertTrue(without.relationshipUpdates.isEmpty())
        assertEquals("y", without.rollingSummary)
    }

    @Test fun mergeResolvesAliasesAndIgnoresGenericSpeakers() {
        val aliased = chars.map { if (it.name == "Sasuke") it.copy(targetName = "Sasuke Uchiha") else it }
        val merged = RelationshipRules.merge(
            emptyList(),
            listOf(
                RelationshipEntry("naruto", "Sasuke Uchiha", "rivals", fromSelf = "tao", fromCallsTo = "mày"),
                RelationshipEntry("Naruto", "the boy", "friends"),
                RelationshipEntry("someone", "Sakura", "likes"),
                RelationshipEntry("Hinata", "Naruto", "admires"),
            ),
            aliased, 60, 1L, 1,
        )
        assertEquals(listOf("Naruto→Sasuke", "Hinata→Naruto"), merged.map { it.from + "→" + it.to })
    }

    @Test fun changedFormsUpdatePairWithSinceNote() {
        val first = merge(emptyList(), RelationshipEntry("Naruto", "Sasuke", "strangers", fromSelf = "tôi", fromCallsTo = "anh", direct = true, evidence = "Tôi chào anh"), page = 1)
        assertEquals(1, first.single().seenCount)
        // v55: a different form switches only after it is seen twice in direct dialogue.
        val once = merge(first, RelationshipEntry("Naruto", "Sasuke", "friends", fromSelf = "tao", fromCallsTo = "mày", direct = true, evidence = "Tao thắng mày"), page = 6)
        assertEquals("tôi", once.single().fromSelf)
        val second = merge(once, RelationshipEntry("Naruto", "Sasuke", "friends", fromSelf = "tao", fromCallsTo = "mày", direct = true, evidence = "Tao đây, mày"), page = 7)
        val rel = second.single()
        assertEquals("friends", rel.relation)
        assertEquals("tao", rel.fromSelf)
        assertEquals("mày", rel.fromCallsTo)
        assertEquals(3, rel.seenCount)
        assertTrue(rel.since, rel.since.contains("tôi/anh") && rel.since.contains("page 7"))
        val third = merge(second, RelationshipEntry("Naruto", "Sasuke", fromCallsTo = "cậu", since = "after the confession", direct = true, evidence = "Cậu ổn chứ"), page = 9)
        assertEquals("after the confession", third.single().since)
        // One sighting of "cậu" does not replace the confirmed "mày"; the since note is kept.
        assertEquals("mày", third.single().fromCallsTo)
    }

    @Test fun userEditedPairIsNeverOverwrittenOrEvicted() {
        val locked = RelationshipEntry("Naruto", "Sasuke", "rivals", fromSelf = "tao", fromCallsTo = "mày", userEdited = true, seenCount = 1)
        val merged = merge(listOf(locked), RelationshipEntry("Naruto", "Sasuke", "lovers", fromSelf = "anh", fromCallsTo = "em"))
        assertEquals("mày", merged.single().fromCallsTo)
        assertEquals("rivals", merged.single().relation)
        assertEquals(2, merged.single().seenCount)
        val many = listOf(locked) + (1..20).map { RelationshipEntry("C" + it, "D" + it, "x", seenCount = 50) }
        val capped = RelationshipRules.cap(many, 10)
        assertEquals(10, capped.size)
        assertTrue(capped.contains(locked))
    }

    @Test fun capEvictsLowSeenThenOlder() {
        val a = RelationshipEntry("A", "B", "r", seenCount = 1, updatedAtMs = 9)
        val b = RelationshipEntry("C", "D", "r", seenCount = 5, updatedAtMs = 1)
        val c = RelationshipEntry("E", "F", "r", seenCount = 1, updatedAtMs = 2)
        val d = RelationshipEntry("G", "H", "r", seenCount = 1, updatedAtMs = 8)
        assertEquals(listOf(a, b), RelationshipRules.cap(listOf(a, b, c, d), 2))
    }

    @Test fun repositoryAppliesRelationshipCapFromSettings() {
        var ids = 0
        val repo = BookMemoryRepository(InMemoryBookMemoryPersistence(), idFactory = { "id" + (++ids) }, maxRelationships = { 10 })
        val id = repo.activeProfile()!!.id
        repo.mutate(id) { it.copy(relationships = (1..15).map { i -> RelationshipEntry("A" + i, "B" + i, "r", seenCount = i) }) }
        assertEquals(10, repo.activeProfile()!!.relationships.size)
        kotlinx.coroutines.runBlocking {
            repo.applyUpdate(id, BookMemoryUpdate(relationshipUpdates = listOf(RelationshipEntry("Naruto", "Sasuke", "rivals"))))
        }
        assertEquals(10, repo.activeProfile()!!.relationships.size)
        assertFalse(repo.activeProfile()!!.relationships.any { it.from == "A1" })
    }

    @Test fun selectsPairsPresentOnPageByAliasAndPreviousSpeakers() {
        val aliased = chars.map { if (it.name == "Sasuke") it.copy(targetName = "Sasuke-kun") else it }
        val rels = listOf(
            RelationshipEntry("Naruto", "Sasuke", "rivals"),
            RelationshipEntry("Sakura", "Kakashi", "student"),
            RelationshipEntry("Naruto", "Sakura", "friends"),
        )
        val p = profile(rels).copy(charactersAndAddress = aliased)
        val page = RelationshipRules.selectForPage(p, "Naruto glared at Sasuke-kun.", null)
        assertEquals(listOf("Naruto→Sasuke"), page.map { it.from + "→" + it.to })
        val withPrev = RelationshipRules.selectForPage(p, "Sakura sighed.", "Naruto left the room.")
        assertEquals(setOf("Naruto→Sakura"), withPrev.map { it.from + "→" + it.to }.toSet())
        assertTrue(RelationshipRules.selectForPage(p, "The rain fell.", null).isEmpty())
        // Partial name inside another word does not count.
        assertTrue(RelationshipRules.selectForPage(p, "Narutomania and SuperSakura", null).isEmpty())
    }

    @Test fun formatsCompactlyAndTrimsUnderShare() {
        val rel = RelationshipEntry("Naruto", "Sasuke", "rivals", "same age", "tao", "mày", userEdited = true)
        assertEquals("Naruto→Sasuke: rivals, same age; self \"tao\", calls \"mày\"", RelationshipRules.formatLine(rel))
        val unconfirmed = rel.copy(userEdited = false)
        assertEquals("Naruto→Sasuke: rivals, same age; infer forms from relation/age", RelationshipRules.formatLine(unconfirmed))
        val many = (1..40).map { RelationshipEntry("A" + it, "B" + it, "friends", fromSelf = "tôi", fromCallsTo = "cậu", userEdited = it == 40) }
        val block = RelationshipRules.formatBlock(RelationshipRules.prioritize(many), 400)
        assertTrue(block.length <= 400)
        assertTrue(block.contains("A40→B40"))
        assertTrue(block.contains(RelationshipRules.PROMPT_RULE))

        val memory = BookMemoryPrompt.formatBookMemoryForPrompt(profile(many).copy(rollingSummary = "s ".repeat(3000)), "vi", 2000, many)
        assertTrue(memory.length <= 2000)
        assertTrue(memory.contains("Relationships and forms of address"))
        val none = BookMemoryPrompt.formatBookMemoryForPrompt(profile(many), "vi", 2000)
        assertFalse(none.contains("Relationships and forms of address"))
    }

    @Test fun extractionPromptRequestsRelationships() {
        val prompt = BookMemoryPrompt.buildExtractionPrompt(profile(listOf(RelationshipEntry("Naruto", "Sasuke", "rivals"))), "src", "dst", "ja", "vi")
        assertTrue(prompt.system.contains("relationshipUpdates"))
        assertTrue(prompt.user.contains("Known relationships:"))
    }
}
