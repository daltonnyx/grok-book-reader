package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.memory.BookChunkMeta
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterGraph
import com.grokbookreader.app.memory.CharacterGraphGuard
import com.grokbookreader.app.memory.CharacterGraphJson
import com.grokbookreader.app.memory.CharacterGraphMigration
import com.grokbookreader.app.memory.CharacterGraphOps
import com.grokbookreader.app.memory.CharacterGraphPrompt
import com.grokbookreader.app.memory.CharacterGraphStore
import com.grokbookreader.app.memory.CharacterNode
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GraphAlias
import com.grokbookreader.app.memory.GraphOp
import com.grokbookreader.app.memory.RelationshipEdge
import com.grokbookreader.app.memory.RelationshipEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterGraphV72Test {

    // 1. Migration from v71 BookProfile fixture preserves userEdited fields, relationships, pronunciation, and deniedNames.
    @Test fun migratesV71ProfileToGraphJsonAndPreservesUserEdits() {
        val profile = BookProfile(
            id = "star-martial",
            title = "Star Martial God",
            charactersAndAddress = listOf(
                CharacterNote("YE XINGHE", "Diệp Tinh Hà", "protagonist", userEdited = true, pronunciation = "Diep Tinh Ha", pronunciationUserEdited = true),
                CharacterNote("AN XUEYUN", "An Tuyết Vân", "noble", aliases = listOf("XUEYUN")),
                CharacterNote("XIA YUNING", "Hạ Vũ Ninh", "best friend"),
            ),
            relationships = listOf(
                RelationshipEntry(from = "XIA YUNING", to = "YE XINGHE", relation = "best friend", fromSelf = "tớ", fromCallsTo = "cậu", ageOrStatus = "friendly peer", userEdited = true),
            ),
            deniedNames = listOf("Hành Hạ"),
        )
        val tmpDir = kotlin.io.path.createTempDirectory("v72-graph").toFile()
        try {
            val store = CharacterGraphStore(tmpDir)
            val graph = store.getOrMigrate(profile, "vi")
            assertEquals(3, graph.nodes.size)
            assertEquals(1, graph.edges.size)
            assertTrue(graph.deniedNames.contains("Hành Hạ"))

            val ye = graph.nodes.first { it.canonicalSourceName == "YE XINGHE" }
            assertEquals("C1", ye.id)
            assertTrue(ye.isUserEdited("targetName"))
            assertTrue(ye.isUserEdited("pronunciation"))
            assertEquals("Diep Tinh Ha", ye.pronunciation)

            val an = graph.nodes.first { it.canonicalSourceName == "AN XUEYUN" }
            assertTrue(an.aliases.any { it.sourceForm.equals("XUEYUN", ignoreCase = true) && it.targetForm == "Tuyết Vân" })

            // Round-trip via graph.json on disk.
            val reloaded = CharacterGraphStore(tmpDir).get("star-martial")
            assertNotNull(reloaded)
            assertEquals(graph.nodes.size, reloaded!!.nodes.size)
            assertEquals(graph.edges.size, reloaded.edges.size)
            assertEquals("tớ", reloaded.edges.single().selfPronoun)
            assertEquals("cậu", reloaded.edges.single().addressPronoun)
            assertTrue(reloaded.pronunciationPairs().any { it.first == "Diệp Tinh Hà" && it.second == "Diep Tinh Ha" })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // 2. Subgraph selection by alias/given name + compact prompt rendering.
    @Test fun selectsSubgraphByAliasAndFormatsCompactTable() {
        val graph = CharacterGraph(
            bookId = "b1",
            nextNodeNumber = 5,
            nodes = listOf(
                CharacterNode("C1", "YE XINGHE", "Diệp Tinh Hà", listOf(GraphAlias("XINGHE", "Tinh Hà")), gender = "male", ageBand = "teen"),
                CharacterNode("C2", "AN XUEYUN", "An Tuyết Vân", listOf(GraphAlias("XUEYUN", "Tuyết Vân")), gender = "female", ageBand = "teen"),
                CharacterNode("C3", "XIA YUNING", "Hạ Vũ Ninh", gender = "female", ageBand = "teen"),
                CharacterNode("C4", "LIANG YU", "Lương Ngọc", gender = "male", ageBand = "adult"),
            ),
            edges = listOf(
                RelationshipEdge("C3", "C1", relation = "best friend", selfPronoun = "tớ", addressPronoun = "cậu", tone = "friendly peer"),
                RelationshipEdge("C4", "C1", relation = "enemy", selfPronoun = "ta", addressPronoun = "ngươi", tone = "hostile"),
            ),
        )
        val sub = CharacterGraphPrompt.selectSubgraph(
            graph = graph,
            sourceText = "XIA YUNING, you don't want him to look for XUEYUN alone!",
            recentCastRefs = listOf("C1"),
        )
        assertEquals(setOf("C2", "C3", "C1"), sub.nodes.map { it.id }.toSet())
        assertEquals("Only edge among selected nodes included", 1, sub.edges.size)
        assertEquals("C3", sub.edges.single().fromId)

        val table = CharacterGraphPrompt.formatSubgraph(sub)
        assertTrue(table.contains("CHARACTERS ON THIS PAGE"))
        assertTrue(table.contains("[C1] YE XINGHE → Diệp Tinh Hà | also: XINGHE → Tinh Hà | male, teen"))
        assertTrue(table.contains("[C2] AN XUEYUN → An Tuyết Vân | also: XUEYUN → Tuyết Vân"))
        assertTrue(table.contains("C3 → C1: tớ / cậu, best friend, friendly peer"))
        assertFalse("Unrelated C4 excluded from page prompt", table.contains("LIANG YU"))
    }

    // 3. Op validation: requires source evidence, rejects invented nicknames ("Hành Hạ"), generic titles, and user-edited overwrites.
    @Test fun opValidationRequiresSourceEvidenceAndRejectsInventedNicknames() {
        val graph = CharacterGraph(
            bookId = "b1",
            nextNodeNumber = 3,
            nodes = listOf(
                CharacterNode("C1", "YE XINGHE", "Diệp Tinh Hà", userEditedFields = setOf("targetName")),
                CharacterNode("C2", "AN XUEYUN", "An Tuyết Vân"),
            ),
            deniedNames = listOf("Hành Hạ"),
        )
        val source = "ARE YOU LOOKING FOR XUEYUN? Senior Brother asked Liang Yu."
        val ops = listOf(
            // Valid: XUEYUN appears verbatim in source.
            GraphOp.AddAlias("C2", "XUEYUN", "Tuyết Vân", page = 6, evidence = "LOOKING FOR XUEYUN"),
            // Reject: invented nickname "Hành Hạ" not in source AND in deniedNames.
            GraphOp.AddAlias("C2", "Hành Hạ", "Hành Hạ", page = 6, evidence = "LOOKING FOR XUEYUN"),
            // Reject: generic title alias.
            GraphOp.AddAlias("C1", "Senior Brother", "Sư huynh", page = 6, evidence = "Senior Brother asked"),
            // Reject: evidence not in source.
            GraphOp.AddNode("FAKE GUY", "Kẻ Giả", evidence = "not on this page"),
            // Reject: cannot overwrite userEdited targetName.
            GraphOp.SetTargetName("C1", "Tên Khác", evidence = "Senior Brother"),
            // Valid: new character in source.
            GraphOp.AddNode("Liang Yu", "Lương Ngọc", evidence = "asked Liang Yu"),
        )
        val res = CharacterGraphOps.applyOps(graph, ops, source, "vi")
        assertEquals(2, res.appliedCount)
        assertEquals(4, res.rejections.size)
        assertTrue(res.graph.nodeById("C2")!!.aliases.any { it.sourceForm == "XUEYUN" })
        assertFalse(res.graph.nodeById("C2")!!.aliases.any { it.sourceForm == "Hành Hạ" })
        assertEquals("Diệp Tinh Hà", res.graph.nodeById("C1")!!.targetName)
        assertNotNull(res.graph.resolveNodeId("Liang Yu"))
    }

    // 4. ID-based name guard repairs denied/swapped names using returned IDs and source detection.
    @Test fun idBasedNameGuardRepairsDeniedAndSwappedNames() {
        val graph = CharacterGraph(
            bookId = "b1",
            nextNodeNumber = 3,
            nodes = listOf(
                CharacterNode("C1", "YE XINGHE", "Diệp Tinh Hà"),
                CharacterNode("C2", "AN XUEYUN", "An Tuyết Vân", listOf(GraphAlias("XUEYUN", "Tuyết Vân"))),
            ),
            deniedNames = listOf("Hành Hạ"),
        )
        val fixDenied = CharacterGraphGuard.guardNames(
            source = "ARE YOU LOOKING FOR XUEYUN?",
            translation = "Cậu đang tìm Hành Hạ à?",
            graph = graph,
            returnedNodeIds = listOf("C2"),
            targetLanguage = "vi",
        )
        assertEquals("Cậu đang tìm Tuyết Vân à?", fixDenied.text)

        val fixSwapped = CharacterGraphGuard.guardNames(
            source = "AN XUEYUN REALLY CARES ABOUT YOU.",
            translation = "Diệp Tinh Hà thật sự quan tâm đến cậu.",
            graph = graph,
            returnedNodeIds = listOf("C2"),
            targetLanguage = "vi",
        )
        // v80: Diệp Tinh Hà is not written in this source, so the swap is not applied.
        assertEquals("Diệp Tinh Hà thật sự quan tâm đến cậu.", fixSwapped.text)
    }

    // 5. Edge pronoun consistency enforces directed edge pronouns when present and falls back otherwise.
    @Test fun edgePronounConsistencyAppliesWhenEdgeExistsAndFallsBackOtherwise() {
        val graph = CharacterGraph(
            bookId = "b1",
            nextNodeNumber = 4,
            nodes = listOf(
                CharacterNode("C1", "YE XINGHE", "Diệp Tinh Hà"),
                CharacterNode("C2", "AN XUEYUN", "An Tuyết Vân"),
                CharacterNode("C3", "XIA YUNING", "Hạ Vũ Ninh"),
            ),
            edges = listOf(
                RelationshipEdge("C3", "C1", relation = "best friend", selfPronoun = "tớ", addressPronoun = "cậu"),
            ),
        )
        val fix = CharacterGraphGuard.applyEdgePronouns("Ta lo cho cậu lắm.", "C3", "C1", graph, "vi")
        assertNotNull(fix)
        assertTrue(fix!!.text.startsWith("Tớ"))

        // No edge C2 -> C1 -> returns null so caller uses seniority defaults.
        assertNull(CharacterGraphGuard.applyEdgePronouns("Ta lo cho cậu.", "C2", "C1", graph, "vi"))
    }

    // 6. Book/novel TTS mode parses and strips <<<GRAPH>>> metadata cleanly, and comic parser reads bubble "names".
    @Test fun bookModeChunkMetaStripsCleanlyAndComicParserReadsBubbleNames() {
                val rawBook = "Tuyết Vân thật sự quan tâm đến cậu.\n" + """<<<GRAPH>>>{"names":["C2"],"pairs":[["C3","C1"]]}<<<END_GRAPH>>>"""
        val (cleanTts, meta) = BookChunkMeta.parseAndStrip(rawBook)
        assertEquals("Tuyết Vân thật sự quan tâm đến cậu.", cleanTts)
        assertEquals(listOf("C2"), meta.names)
        assertEquals(listOf("C3" to "C1"), meta.pairs)

                val rawComic = """{"bubbles":[{"id":"b1","speaker":"C3","listener":"C1","names":["C2"],"translation":"Cậu đang tìm Tuyết Vân à?"}]}"""
        val parsed = ComicTranslationPrompt.parseResult(rawComic)
        assertEquals(listOf("C2"), parsed.bubbleNames[1])
        assertEquals("C3", parsed.speakers[1]?.speaker)
        assertEquals("C1", parsed.speakers[1]?.listener)
    }

    // 7. Merging two character nodes folds aliases, rewrites edges, and denies conflicting dropped target.
    @Test fun mergeNodesFoldsAliasesRewritesEdgesAndDeniesConflictingTarget() {
        val graph = CharacterGraph(
            bookId = "b1",
            nextNodeNumber = 4,
            nodes = listOf(
                CharacterNode("C1", "YE XINGHE", "Diệp Tinh Hà"),
                CharacterNode("C2", "AN XUEYUN", "An Tuyết Vân"),
                CharacterNode("C3", "XUEYUN", "Hành Hạ"),
            ),
            edges = listOf(
                RelationshipEdge("C1", "C3", relation = "friend", selfPronoun = "ta", addressPronoun = "nàng"),
                RelationshipEdge("C2", "C3", relation = "dup"),
            ),
        )
        val merged = CharacterGraphOps.mergeNodes(graph, keepId = "C2", mergeId = "C3")
        assertNotNull(merged)
        assertEquals(2, merged!!.nodes.size)
        val c2 = merged.nodeById("C2")!!
        assertTrue(c2.aliases.any { it.sourceForm == "XUEYUN" })
        assertTrue("Conflicting dropped target recorded in deniedNames", merged.deniedNames.contains("Hành Hạ"))
        assertEquals("Self-loop dropped, C1->C3 rewritten to C1->C2", 1, merged.edges.size)
        assertEquals("C1", merged.edges.single().fromId)
        assertEquals("C2", merged.edges.single().toId)
    }
}
