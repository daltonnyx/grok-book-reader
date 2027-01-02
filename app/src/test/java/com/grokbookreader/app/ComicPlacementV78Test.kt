package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicPlacementV78Test {
    @Test fun leftClippedPiecesJoinTheMainRows() {
        val blocks = listOf(
            ComicOcrBlock("BR", ComicRect(40, 100, 78, 136)),
            ComicOcrBlock("OTHER LING. I", ComicRect(96, 102, 340, 138)),
            ComicOcrBlock("WON", ComicRect(36, 150, 80, 186)),
            ComicOcrBlock("DER IF BROTHER", ComicRect(98, 148, 350, 188)),
            ComicOcrBlock("L", ComicRect(48, 200, 72, 234)),
            ComicOcrBlock("ING KNOWS WHERE", ComicRect(94, 198, 346, 236)),
            ComicOcrBlock("YUNING IS!", ComicRect(140, 248, 300, 284)),
        )
        // A short dark clip between the left pieces and the main lines is not a long panel border.
        val groups = ComicBubbleGrouper.group(
            blocks,
            rightToLeft = false,
            hasBoundaryBetween = { a, b ->
                val horizontalGap = if (a.right < b.left) b.left - a.right else if (b.right < a.left) a.left - b.right else 0
                val verticalGap = if (a.bottom < b.top) b.top - a.bottom else if (b.bottom < a.top) a.top - b.bottom else 0
                horizontalGap > 0 && verticalGap == 0
            },
            hasLongPanelBorder = { _, _ -> false },
        )
        assertEquals(1, groups.size)
        val union = groups.single().boundsPx
        assertTrue("union includes left pieces", union.left <= 42)
        assertTrue("union includes main lines", union.right >= 340)
        assertTrue(groups.single().sourceText.contains("OTHER"))
        assertTrue(groups.single().sourceText.contains("BR"))
    }

    @Test fun separateSideBySideBubblesAreNotMerged() {
        val blocks = listOf(
            ComicOcrBlock("HELLO THERE", ComicRect(40, 100, 220, 140)),
            ComicOcrBlock("FRIEND", ComicRect(60, 150, 200, 190)),
            ComicOcrBlock("OTHER BUBBLE", ComicRect(300, 102, 500, 142)),
            ComicOcrBlock("SPEAKS TOO", ComicRect(320, 152, 480, 192)),
        )
        val groups = ComicBubbleGrouper.group(
            blocks,
            rightToLeft = false,
            hasBoundaryBetween = { a, b ->
                val horizontalGap = if (a.right < b.left) b.left - a.right else if (b.right < a.left) a.left - b.right else 0
                val verticalGap = if (a.bottom < b.top) b.top - a.bottom else if (b.bottom < a.top) a.top - b.bottom else 0
                horizontalGap > 0 && verticalGap == 0
            },
            hasLongPanelBorder = { a, b ->
                val gap = if (a.right < b.left) b.left - a.right else if (b.right < a.left) a.left - b.right else 0
                gap > 0 && ((a.right <= 240 && b.left >= 280) || (b.right <= 240 && a.left >= 280))
            },
        )
        assertEquals(2, groups.size)
    }

    @Test fun translationOnSmallAdjacentGroupCoversTheBigGroup() {
        val small = ComicBubble(
            id = 1,
            sourceText = "BR WON L",
            boundsPx = ComicRect(40, 90, 90, 240),
            originalLineHeightPx = 36,
            lineBoxesPx = listOf(ComicRect(40, 100, 78, 136), ComicRect(36, 150, 80, 186)),
        )
        val big = ComicBubble(
            id = 2,
            sourceText = "OTHER LING",
            boundsPx = ComicRect(96, 100, 360, 300),
            originalLineHeightPx = 36,
            lineBoxesPx = listOf(ComicRect(96, 102, 340, 138)),
        )
        val (bounds, absorbed) = ComicBubbleGrouper.expandTranslatedToAdjacent(
            listOf(small, big),
            translatedIds = setOf(1),
        )
        val box = bounds.getValue(1)
        assertTrue(box.left <= 40 && box.right >= 360)
        assertTrue(2 in absorbed)
    }
}
