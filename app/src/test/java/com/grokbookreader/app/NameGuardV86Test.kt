package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterGraph
import com.grokbookreader.app.memory.CharacterGraphGuard
import com.grokbookreader.app.memory.CharacterGraphPrompt
import com.grokbookreader.app.memory.CharacterNamePolicy
import com.grokbookreader.app.memory.CharacterNode
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.GlossaryTermMatcher
import com.grokbookreader.app.memory.GraphAlias
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NameGuardV86Test {
    private val src = "...Just before his death, Hong Guang had realised this, and sent Hong Duan with a letter of surrender*. But the hundred and fifty thousand members of the Imperial Guard were still completely wiped out, with Hong Guang decapitated, while Hong Duan was also imprisoned."
    private val tr = "…Ngay trước khi chết, Hồng Quang đã nhận ra điều này, và đã cử Hồng Đoan mang theo một lá thư đầu hàng*. Nhưng một trăm năm mươi nghìn thành viên của Cấm Vệ Quân vẫn bị tiêu diệt hoàn toàn, Hồng Quang bị chém đầu, còn Hồng Đoan cũng bị giam cầm."

    private val variants = listOf(
        src,
        src.uppercase(),
        src.replace(", ", ",\n"),
        src.replace(" ", "\n"),
        src.replace("Hong", "H0ng"),
        src.replace("surrender", "surren-\nder"),
        "HONG GUANG HAD REALISED THIS, AND SENT HONG DUAN",
    )

    private fun graph(alias: String?) = CharacterGraph(
        bookId = "b",
        nextNodeNumber = 2,
        nodes = listOf(
            CharacterNode("C1", "xinghe", "Tinh Hà", if (alias == null) emptyList() else listOf(GraphAlias(alias, "Tinh Hà"))),
        ),
        deniedNames = listOf("Hồng"),
    )

    @Test fun xingheIsNotDetectedInHongGuangSource() {
        for (v in variants) {
            assertFalse(v, GlossaryTermMatcher.nameAppearsIn(v, "Xinghe"))
            assertFalse(v, GlossaryTermMatcher.nameAppearsIn(v, "xing he"))
            for (alias in listOf(null, "Hong", "Xinghe")) {
                val g = graph(alias)
                assertTrue(v + " alias=" + alias, CharacterGraphPrompt.detectNodesInSource(g, v).isEmpty())
                val profile = BookProfile(
                    "b", "B",
                    charactersAndAddress = listOf(
                        com.grokbookreader.app.memory.CharacterNote("xinghe", "Tinh Hà", "", aliases = listOfNotNull(alias)),
                    ),
                )
                assertTrue(ComicConsistency.knownNames(profile).none { it.matchesSource(v) })
            }
        }
        // Real occurrences still match.
        assertTrue(GlossaryTermMatcher.nameAppearsIn("Xinghe smiled.", "Xinghe"))
        assertTrue(GlossaryTermMatcher.nameAppearsIn("Ye Xinghe smiled.", "Ye Xinghe"))
    }

    @Test fun deniedHongIsNotSwappedIntoTinhHa() {
        for (alias in listOf(null, "Hong")) {
            val g = graph(alias)
            val fix = CharacterGraphGuard.guardNames(src, tr, g, returnedNodeIds = listOf("C1"), targetLanguage = "vi")
            assertEquals(tr, fix.text)
            assertTrue(fix.notes.isEmpty())
        }
        val profile = BookProfile(
            "b", "B",
            charactersAndAddress = listOf(com.grokbookreader.app.memory.CharacterNote("xinghe", "Tinh Hà", "", aliases = listOf("Hong"))),
        )
        val names = ComicConsistency.knownNames(profile)
        assertEquals(tr, ComicConsistency.fixNames(src, tr, names).text)
        assertEquals(tr, ComicConsistency.guardSwappedNames(src, tr, names).text)
        assertEquals(tr, ComicConsistency.restoreForeignNickname(src, tr, names, listOf("Hồng"), "vi").text)
    }

    @Test fun renderingProtectionRecognisesSinoVietnameseAndFoldedTokens() {
        assertTrue(CharacterNamePolicy.isRenderingOfSourceToken("Hồng", src))
        assertTrue(CharacterNamePolicy.isRenderingOfSourceToken("Hong", src))
        assertTrue(CharacterNamePolicy.isRenderingOfSourceToken("Hồng Quang", src))
        assertTrue(CharacterNamePolicy.isRenderingOfSourceToken("Hồng Đoan", src))
        assertFalse(CharacterNamePolicy.isRenderingOfSourceToken("Tinh Hà", src))
        assertTrue(CharacterNamePolicy.isWeakAlias("Hong", "xinghe"))
        assertTrue(CharacterNamePolicy.isWeakAlias("Ye", "Ye Xinghe"))
        assertFalse(CharacterNamePolicy.isWeakAlias("Xinghe", "Ye Xinghe"))
    }

    @Test fun strictNameMatchingKeepsFirstLetterAndSkipsShortFuzzy() {
        // Short given-name form: no fuzzy tolerance.
        assertFalse(GlossaryTermMatcher.nameAppearsIn("The xingha clan", "Xinghe"))
        // First letter differs: not a name match.
        assertFalse(GlossaryTermMatcher.nameAppearsIn("Yartial arts", "Martial"))
        // Glossary matching keeps v79 tolerance.
        assertTrue(GlossaryTermMatcher.appearsIn("HE USED THE MARTIAI GOD STYLE", "MARTIAL"))
    }

    @Test fun deniedCleanupRemovesShortSurnamesAndOtherRenderings() {
        val (kept, removed) = CharacterNamePolicy.deniedCleanup(
            listOf("Hồng", "Hành Hạ"),
            listOf(com.grokbookreader.app.memory.CharacterNote("xinghe", "Tinh Hà", "", aliases = listOf("Hong"))),
            listOf(GlossaryEntry("Hong", "Hồng")),
        )
        assertTrue(removed.contains("Hồng"))
        assertTrue(kept.contains("Hành Hạ"))
    }
}
