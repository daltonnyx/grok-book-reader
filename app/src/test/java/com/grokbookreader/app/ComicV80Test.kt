package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.comic.ComicNameGuardPolicy
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampGeometry
import com.grokbookreader.app.comic.ComicWhiteRegions
import com.grokbookreader.app.memory.CharacterGraph
import com.grokbookreader.app.memory.CharacterGraphOps
import com.grokbookreader.app.memory.CharacterNode
import com.grokbookreader.app.memory.GraphOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicV80Test {
    private val white = 0xFFFFFFFF.toInt()
    private val dark = 0xFF101010.toInt()
    private val art = 0xFF2E6B45.toInt()

    private class Canvas(val w: Int, val h: Int, bg: Int) {
        val px = IntArray(w * h) { bg }
        fun fill(l: Int, t: Int, r: Int, b: Int, color: Int) {
            for (y in t until b) for (x in l until r) {
                if (x in 0 until w && y in 0 until h) px[y * w + x] = color
            }
        }
        fun rect(l: Int, t: Int, r: Int, b: Int, fill: Int, border: Int) {
            fill(l, t, r, b, border)
            fill(l + 3, t + 3, r - 3, b - 3, fill)
        }
    }

    private fun regions(c: Canvas, blocks: List<ComicOcrBlock>) =
        ComicWhiteRegions.fromPixels(c.w, c.h, blocks.map { it.bounds }) { x, y -> c.px[y * c.w + x] }

    @Test fun adjacentBubblesInDifferentPanelsStaySeparate() {
        val c = Canvas(640, 420, art)
        c.rect(20, 30, 300, 390, white, dark)
        c.rect(330, 30, 620, 390, white, dark)
        // Panel border between them.
        c.fill(300, 0, 330, 420, dark)
        val blocks = listOf(
            ComicOcrBlock("LADY SHANG'GUAN", ComicRect(70, 90, 250, 126)),
            ComicOcrBlock("IS GOING TO", ComicRect(80, 140, 240, 176)),
            ComicOcrBlock("COME OUT OF", ComicRect(75, 190, 245, 226)),
            ComicOcrBlock("SECLUSION", ComicRect(90, 240, 230, 276)),
            ComicOcrBlock("NGUOI HIEU LAM", ComicRect(370, 92, 580, 128)),
            ComicOcrBlock("ROI TA SE KHONG", ComicRect(365, 142, 585, 178)),
            ComicOcrBlock("TRONG VONG VAI", ComicRect(380, 192, 570, 228)),
        )
        val groups = ComicBubbleGrouper.group(blocks, false, regions = regions(c, blocks))
        assertEquals(groups.joinToString(" | ") { it.sourceText }, 2, groups.size)
        assertTrue(groups.none { it.sourceText.contains("LADY") && it.sourceText.contains("NGUOI") })
    }

    @Test fun oneBubbleCrossingPanelBorderJoins() {
        val c = Canvas(640, 420, art)
        // Panel border down the middle, interrupted by the bubble.
        c.fill(316, 0, 324, 420, dark)
        // One white bubble crossing the border.
        c.rect(180, 80, 470, 330, white, dark)
        val blocks = listOf(
            ComicOcrBlock("IF YO", ComicRect(210, 120, 300, 156)),
            ComicOcrBlock("SINCERI", ComicRect(205, 170, 305, 206)),
            ComicOcrBlock("THIS, I", ComicRect(215, 220, 300, 256)),
            ComicOcrBlock("H", ComicRect(240, 270, 270, 306)),
            ComicOcrBlock("U'RE", ComicRect(345, 120, 430, 156)),
            ComicOcrBlock("OUS ABOUT", ComicRect(340, 170, 450, 206)),
            ComicOcrBlock("CAN HELP YOU", ComicRect(335, 220, 455, 256)),
        )
        val groups = ComicBubbleGrouper.group(
            blocks,
            false,
            hasBoundaryBetween = { _, _ -> true },
            hasLongPanelBorder = { _, _ -> true },
            regions = regions(c, blocks),
        )
        assertEquals(groups.joinToString(" | ") { it.sourceText }, 1, groups.size)
        assertTrue(groups.single().boundsPx.left <= 210)
        assertTrue(groups.single().boundsPx.right >= 450)
    }

    @Test fun clippedLeftPiecesStillJoinInsideOneWhiteBubble() {
        val c = Canvas(420, 340, art)
        c.rect(20, 60, 380, 310, white, dark)
        val blocks = listOf(
            ComicOcrBlock("BR", ComicRect(40, 100, 78, 136)),
            ComicOcrBlock("OTHER LING. I", ComicRect(96, 102, 340, 138)),
            ComicOcrBlock("WON", ComicRect(36, 150, 80, 186)),
            ComicOcrBlock("DER IF BROTHER", ComicRect(98, 148, 350, 188)),
            ComicOcrBlock("L", ComicRect(48, 200, 72, 234)),
            ComicOcrBlock("ING KNOWS WHERE", ComicRect(94, 198, 346, 236)),
            ComicOcrBlock("YUNING IS!", ComicRect(140, 248, 300, 284)),
        )
        val groups = ComicBubbleGrouper.group(
            blocks,
            false,
            hasBoundaryBetween = { a, b ->
                val horizontalGap = if (a.right < b.left) b.left - a.right else if (b.right < a.left) a.left - b.right else 0
                val verticalGap = if (a.bottom < b.top) b.top - a.bottom else if (b.bottom < a.top) a.top - b.bottom else 0
                horizontalGap > 0 && verticalGap == 0
            },
            hasLongPanelBorder = { _, _ -> false },
            regions = regions(c, blocks),
        )
        assertEquals(groups.joinToString(" | ") { it.sourceText }, 1, groups.size)
    }

    @Test fun flameDragonFragmentStillJoinsInsideOneWhiteBubble() {
        val c = Canvas(520, 400, art)
        c.rect(80, 60, 490, 370, white, dark)
        val lines = listOf(
            ComicOcrBlock("FLAME, DRAGON,", ComicRect(120, 100, 420, 140)),
            ComicOcrBlock("AND STAR MARTIAL", ComicRect(110, 150, 430, 190)),
            ComicOcrBlock("ARTS; THERE ARE", ComicRect(115, 200, 425, 240)),
            ComicOcrBlock("THREE WHOLE", ComicRect(150, 250, 400, 290)),
            ComicOcrBlock("STACKS HERE!", ComicRect(145, 300, 410, 340)),
            ComicOcrBlock("L", ComicRect(448, 104, 466, 138)),
            ComicOcrBlock(",", ComicRect(450, 154, 464, 188)),
            ComicOcrBlock("S", ComicRect(449, 204, 467, 238)),
            ComicOcrBlock("S", ComicRect(450, 254, 466, 288)),
            ComicOcrBlock("!", ComicRect(451, 304, 465, 338)),
        )
        val boundary: (ComicRect, ComicRect) -> Boolean = { a, b ->
            val gap = if (a.right < b.left) b.left - a.right else if (b.right < a.left) a.left - b.right else 0
            gap in 1..40 && (a.right <= 440 || b.right <= 440) && (a.left >= 440 || b.left >= 440)
        }
        val groups = ComicBubbleGrouper.group(lines, false, hasBoundaryBetween = boundary, regions = regions(c, lines))
        assertEquals(groups.joinToString(" | ") { it.sourceText }, 1, groups.size)
    }

    @Test fun regionBuildOnPhoneSizedPageIsFast() {
        val c = Canvas(1080, 1920, art)
        c.rect(40, 40, 500, 700, white, dark)
        c.rect(540, 40, 1040, 700, white, dark)
        val blocks = listOf(
            ComicOcrBlock("HELLO THERE", ComicRect(120, 200, 420, 250)),
            ComicOcrBlock("OTHER SIDE", ComicRect(640, 210, 960, 260)),
        )
        repeat(3) { regions(c, blocks) }
        val t0 = System.nanoTime()
        val built = regions(c, blocks)
        val ms = (System.nanoTime() - t0) / 1_000_000.0
        println("v80 region build 1080x1920: " + ms + " ms")
        assertEquals(ComicWhiteRegions.Relation.DIFFERENT, built.relation(blocks[0].bounds, blocks[1].bounds))
        assertTrue("region build should stay cheap, was " + ms, ms < 250.0)
    }

    @Test fun translatedNotesAreRecognizedAndStripped() {
        assertTrue(ComicStampGeometry.isTranslatorNote("*Ghi chú: Nguyên văn 'cô gia quả nhân, thế lực mỏng manh'."))
        assertTrue(ComicStampGeometry.isTranslatorNote("*Tl Note: Literally, \"emerge from the mountain(s)\"."))
        assertFalse(ComicStampGeometry.isTranslatorNote("Tiểu thư Thượng Quan sẽ xuất sơn để giúp ta?"))
        val stripped = ComicStampGeometry.stripAppendedNotes("Ta sẽ giúp ngươi.\n*Ghi chú: Nguyên văn 'xuất sơn'.")
        assertEquals("Ta sẽ giúp ngươi.", stripped)
    }

    @Test fun nameGuardRejectsNameNotInThisBubble() {
        val names = listOf(
            ComicConsistency.KnownName("YE XINGHE", listOf("YE XINGHE", "Diệp Tinh Hà"), "Diệp Tinh Hà", true),
            ComicConsistency.KnownName("SHANGGUAN", listOf("SHANGGUAN", "Thượng Quan"), "Thượng Quan", true),
        )
        val rejected = ComicNameGuardPolicy.review(
            source = "I CAN HELP YOU",
            before = "Ta có thể giúp ngươi.",
            after = "Thượng Quan có thể giúp ngươi.",
            names = names,
        )
        assertFalse(rejected.accepted)
        assertEquals("Ta có thể giúp ngươi.", rejected.text)

        val swap = ComicNameGuardPolicy.review(
            source = "YE XINGHE AND SHANGGUAN",
            before = "Thượng Quan và Diệp Tinh Hà",
            after = "Diệp Tinh Hà và Thượng Quan",
            names = names,
        )
        assertTrue(swap.accepted)
    }

    @Test fun edgePronounThatIsACharacterNameIsRejected() {
        val graph = CharacterGraph(
            bookId = "b",
            nodes = listOf(
                CharacterNode("C1", "YE XINGHE", "Diệp Tinh Hà"),
                CharacterNode("C2", "SHANGGUAN", "Thượng Quan"),
            ),
        )
        val result = CharacterGraphOps.applyOps(
            graph,
            listOf(
                GraphOp.SetEdge(
                    fromId = "C1",
                    toId = "C2",
                    selfPronoun = "Diệp Tinh Hà",
                    evidence = "YE XINGHE",
                ),
            ),
            sourceText = "YE XINGHE",
            targetLanguage = "vi",
        )
        assertTrue(result.graph.edges.isEmpty())
    }
}
