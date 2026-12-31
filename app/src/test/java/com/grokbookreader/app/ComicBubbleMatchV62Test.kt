package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicBubbleMatch
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicTranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicBubbleMatchV62Test {
    private fun bubble(id: Int, text: String, l: Int, t: Int, r: Int, b: Int) =
        ComicBubble(id, text, ComicRect(l, t, r, b))

    // Reading order on the reported page (left to right, top to bottom).
    private val page = listOf(
        bubble(1, "WHAT?!", 100, 300, 300, 380),
        bubble(2, "WHAT'S HAPPENING? HOW DID HE MANAGE TO BREAK FREE FROM THE DARK POISON!", 400, 120, 700, 420),
        bubble(3, "FX: HAND SEAL", 900, 200, 980, 300),
        bubble(4, "FX: POOF", 900, 900, 980, 980),
        bubble(5, "EVEN IF YOU WERE ABLE TO BREAK FREE FROM THE DARK POISON, YOU CAN'T POSSIBLY STOP ME!", 50, 1500, 600, 1700),
    )

    private fun place(raw: String): ComicBubbleMatch.Outcome {
        val parsed = ComicTranslationPrompt.parseResult(raw)
        val items = parsed.items.mapNotNull { item ->
            val local = ComicBubbleMatch.resolveLabel(item.rawId, page) ?: return@mapNotNull null
            ComicBubbleMatch.Item(local, item.translation, item.echo, item.speaker)
        }
        return ComicBubbleMatch.reconcile(page, items)
    }

    @Test fun reportedPageShiftedResponseLandsOnTheRightBoxes() {
        // The model rotated the first three translations across ids, but echoed each item's own source.
        val raw = """{"bubbles":[
          {"id":"b1","src":"FX: HAND SEAL","translation":"Kết Ấn"},
          {"id":"b2","src":"WHAT?!","translation":"Chuyện quái gì vậy?!"},
          {"id":"f1","src":"WHAT'S HAPPENING? HOW DID","translation":"Chuyện gì đang xảy ra? Sao hắn lại có thể phá vỡ được độc hắc ám!"},
          {"id":"f2","src":"FX: POOF","translation":"Pằng"},
          {"id":"b3","src":"EVEN IF YOU WERE ABLE","translation":"Dù cậu có thể thoát khỏi độc hắc ám, cậu cũng không thể ngăn được ta!"}
        ]}"""
        val out = place(raw)
        assertEquals("Chuyện quái gì vậy?!", out.translations[1])
        assertEquals("Chuyện gì đang xảy ra? Sao hắn lại có thể phá vỡ được độc hắc ám!", out.translations[2])
        assertEquals("Kết Ấn", out.translations[3])
        assertEquals("Pằng", out.translations[4])
        assertEquals("Dù cậu có thể thoát khỏi độc hắc ám, cậu cũng không thể ngăn được ta!", out.translations[5])
        assertTrue(out.notes.any { it.startsWith("moved translation") })
    }

    @Test fun shuffledResponseWithCorrectIdsStaysPut() {
        val raw = """{"bubbles":[
          {"id":"b3","src":"EVEN IF YOU WERE","translation":"Bottom"},
          {"id":"f2","src":"FX: POOF","translation":"Pằng"},
          {"id":"b1","src":"WHAT?!","translation":"Chuyện quái gì vậy?!"},
          {"id":"f1","src":"FX: HAND SEAL","translation":"Kết Ấn"},
          {"id":"b2","src":"WHAT'S HAPPENING?","translation":"Middle"}
        ]}"""
        val out = place(raw)
        assertEquals("Chuyện quái gì vậy?!", out.translations[1])
        assertEquals("Middle", out.translations[2])
        assertEquals("Kết Ấn", out.translations[3])
        assertEquals("Pằng", out.translations[4])
        assertEquals("Bottom", out.translations[5])
        assertTrue(out.notes.none { it.startsWith("moved") })
    }

    @Test fun missingItemIsNotFilledByPosition() {
        val raw = """{"bubbles":[
          {"id":"b1","src":"WHAT?!","translation":"Chuyện quái gì vậy?!"},
          {"id":"b2","src":"WHAT'S HAPPENING?","translation":"Middle"},
          {"id":"f2","src":"FX: POOF","translation":"Pằng"},
          {"id":"b3","src":"EVEN IF YOU WERE","translation":"Bottom"}
        ]}"""
        val out = place(raw)
        assertNull(out.translations[3])
        assertEquals("Pằng", out.translations[4])
        assertEquals("Bottom", out.translations[5])
        assertTrue(out.notes.any { it.contains("original text kept") })
    }

    @Test fun unknownIdIsDroppedNotPlacedByPosition() {
        val out = place("""{"bubbles":[{"id":"b9","src":"WHAT?!","translation":"X"},{"translation":"Y"}]}""")
        assertTrue(out.translations.isEmpty())
    }

    @Test fun speechAndFxUseSeparateIdRanges() {
        val labels = ComicBubbleMatch.labels(page)
        assertEquals("b1", labels[1])
        assertEquals("b2", labels[2])
        assertEquals("f1", labels[3])
        assertEquals("f2", labels[4])
        assertEquals("b3", labels[5])
        assertEquals(3, ComicBubbleMatch.resolveLabel("f1", page))
        assertEquals(5, ComicBubbleMatch.resolveLabel("b3", page))
        assertEquals(2, ComicBubbleMatch.resolveLabel("2", page))
        assertNull(ComicBubbleMatch.resolveLabel("f7", page))
        val json = ComicTranslationPrompt.bubblesJson(page)
        assertTrue(json.contains("\"id\":\"f1\""))
        assertTrue(json.contains("\"id\":\"b3\""))
        assertFalse(json.contains("\"id\":1"))
    }

    @Test fun similarityEdgeCasesForShortText() {
        assertEquals(1.0, ComicBubbleMatch.similarity("WHAT?!", "WHAT?!"), 0.001)
        assertTrue(ComicBubbleMatch.similarity("WHAT?!", "WHAT'S HAPPENING? HOW DID HE MANAGE") < 0.75)
        assertTrue(ComicBubbleMatch.similarity("WHAT'S HAPPENING? HOW DID", "WHAT'S HAPPENING? HOW DID HE MANAGE TO BREAK FREE FROM THE DARK POISON!") >= 0.75)
        assertTrue(ComicBubbleMatch.similarity("FX: HAND SEAL", "FX: HAND SEAL") == 1.0)
        assertTrue(ComicBubbleMatch.similarity("FX: POOF", "FX: HAND SEAL") < 0.75)
        assertEquals(0.0, ComicBubbleMatch.similarity("", "WHAT?!"), 0.0)
    }

    @Test fun noEchoKeepsTheReturnedId() {
        val out = place("""{"bubbles":[{"id":"b1","translation":"Kết Ấn"},{"id":"b2","translation":"Middle"}]}""")
        assertEquals("Kết Ấn", out.translations[1])
        assertEquals("Middle", out.translations[2])
    }
}
