package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicBubbleMatch
import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicTranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicV68Test {
    private fun bubble(id: Int, text: String) = ComicBubble(id, text, ComicRect(0, id * 100, 100, id * 100 + 80))

    private fun reconcile(bubbles: List<ComicBubble>, raw: String) = ComicBubbleMatch.reconcile(
        bubbles,
        ComicBubbleMatch.resolveItems(
            bubbles,
            ComicTranslationPrompt.parseResult(raw).items.map {
                ComicBubbleMatch.RawItem(it.rawId, it.translation, it.echo, it.speaker)
            },
        ),
    )

    @Test fun partialSrcIsKeptOnItsOwnId() {
        val bubbles = listOf(
            bubble(1, "WHY DID YOU COME BACK?!"),
            bubble(2, "STOP HITTING HIM!"),
        )
        val raw = "{\"bubbles\":[" +
            "{\"id\":\"b1\",\"src\":\"WHY DID YOU\",\"translation\":\"Sao nguoi lai quay lai?!\"}," +
            "{\"id\":\"b2\",\"src\":\"STOP HITTING\",\"translation\":\"Dung danh anh ay!\"}" +
            "]}"
        val out = reconcile(bubbles, raw)
        assertEquals("Sao nguoi lai quay lai?!", out.translations[1])
        assertEquals("Dung danh anh ay!", out.translations[2])
    }

    @Test fun truncatedOcrStillKeepsTranslationOnItsOwnId() {
        // OCR only captured the start of the bubble; the model echoed more of it.
        val bubbles = listOf(
            bubble(1, "WHY DID YOU"),
            bubble(2, "LET ME GO"),
        )
        val raw = "{\"bubbles\":[" +
            "{\"id\":\"b1\",\"src\":\"WHY DID YOU COME BACK?!\",\"translation\":\"Sao quay lai?!\"}," +
            "{\"id\":\"b2\",\"src\":\"LET ME GO!\",\"translation\":\"Tha ta ra!\"}" +
            "]}"
        val out = reconcile(bubbles, raw)
        assertEquals("Sao quay lai?!", out.translations[1])
        assertEquals("Tha ta ra!", out.translations[2])
    }

    @Test fun containedSrcFragmentIsKept() {
        val bubbles = listOf(bubble(1, "ELDER BROTHER XINGYUN STOP HITTING"))
        val raw = "{\"bubbles\":[{\"id\":\"b1\",\"src\":\"XINGYUN STOP\",\"translation\":\"Dung danh\"}]}"
        val out = reconcile(bubbles, raw)
        assertEquals("Dung danh", out.translations[1])
    }

    @Test fun sinoVietnameseNameIsNotAMismatch() {
        val names = listOf(
            ComicConsistency.KnownName("YE XINGHE", listOf("YE XINGHE"), "YE XINGHE", true),
        )
        val fix = ComicConsistency.fixNames("YE XINGHE, STOP!", "Diệp Tinh Hà, dừng lại!", names)
                assertTrue(fix.notes.none { it.contains("name mismatch") })
    }

    @Test fun masterTranslatedAsSuPhuIsNotAMismatch() {
        val names = listOf(
            ComicConsistency.KnownName("Master", listOf("Master"), "Master", true),
        )
        val fix = ComicConsistency.fixNames("Master, wait!", "Sư phụ, đợi đã!", names)
        assertTrue(fix.notes.none { it.contains("name mismatch") })
    }

    @Test fun realMismatchIsStillReported() {
        val names = listOf(
            ComicConsistency.KnownName("YE XINGHE", listOf("YE XINGHE"), "YE XINGHE", true),
            ComicConsistency.KnownName("LIN YUN", listOf("LIN YUN"), "LIN YUN", true),
        )
        val fix = ComicConsistency.fixNames("YE XINGHE, STOP!", "Someone else, stop!", names)
        assertTrue(fix.notes.any { it.contains("name mismatch") })
        assertFalse(fix.notes.any { it.contains("replaced") })
    }
}
