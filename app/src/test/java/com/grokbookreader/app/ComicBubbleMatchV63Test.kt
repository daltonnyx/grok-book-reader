package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicBubbleMatch
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicTranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicBubbleMatchV63Test {
    private fun bubble(id: Int, text: String, l: Int, t: Int, r: Int, b: Int) =
        ComicBubble(id, text, ComicRect(l, t, r, b))

    private val page = listOf(
        bubble(1, "WHAT?!", 100, 300, 300, 380),
        bubble(2, "WHAT'S HAPPENING? HOW DID HE MANAGE TO BREAK FREE FROM THE DARK POISON!", 400, 120, 700, 420),
        bubble(3, "FX: HAND SEAL", 900, 200, 980, 300),
        bubble(4, "FX: POOF", 900, 900, 980, 980),
        bubble(5, "EVEN IF YOU WERE ABLE TO BREAK FREE FROM THE DARK POISON, YOU CAN'T POSSIBLY STOP ME!", 50, 1500, 600, 1700),
    )

    private fun place(bubbles: List<ComicBubble>, raw: String): ComicBubbleMatch.Outcome {
        val parsed = ComicTranslationPrompt.parseResult(raw)
        val items = ComicBubbleMatch.resolveItems(
            bubbles,
            parsed.items.map { ComicBubbleMatch.RawItem(it.rawId, it.translation, it.echo, it.speaker) },
        )
        return ComicBubbleMatch.reconcile(bubbles, items)
    }

    private fun stampedCount(out: ComicBubbleMatch.Outcome) = out.translations.values.count { it.isNotBlank() }

    @Test fun fxNextToSpeechBubbleStaysSeparate() {
        val blocks = listOf(
            ComicOcrBlock("I WILL NOT", ComicRect(100, 100, 300, 140)),
            ComicOcrBlock("LOSE HERE", ComicRect(100, 146, 300, 186)),
            ComicOcrBlock("ドン", ComicRect(290, 150, 330, 260)),
        )
        val grouped = ComicBubbleGrouper.group(blocks, rightToLeft = false)
        assertEquals(2, grouped.size)
        val raw = """{"bubbles":[
          {"id":"b1","src":"I WILL NOT LOSE HERE","translation":"Ta sẽ không thua"},
          {"id":"f1","src":"ドン","translation":"Ầm"}
        ]}"""
        val out = place(grouped, raw)
        assertEquals(2, stampedCount(out))
        val speech = grouped.first { it.sourceText.contains("LOSE") }
        val fx = grouped.first { it.sourceText.contains("ドン") }
        assertEquals("Ta sẽ không thua", out.translations[speech.id])
        assertEquals("Ầm", out.translations[fx.id])
    }

    @Test fun conflictNeverDropsATranslation() {
        val raw = """{"bubbles":[
          {"id":"b1","src":"WHAT?!","translation":"A"},
          {"id":"b1","src":"WHAT'S HAPPENING? HOW DID","translation":"B"},
          {"id":"f1","src":"FX: HAND SEAL","translation":"C"},
          {"id":"f2","src":"FX: POOF","translation":"D"},
          {"id":"b3","src":"EVEN IF YOU WERE ABLE","translation":"E"}
        ]}"""
        val out = place(page, raw)
        val all = out.translations.values.joinToString("\n")
        listOf("A", "B", "C", "D", "E").forEach { assertTrue("missing " + it, all.split("\n").contains(it)) }
    }

    @Test fun speechTranslationIsNeverMovedOntoFxBox() {
        // Echo of a speech line that happens to resemble nothing on speech boxes but is not FX: must not land on FX.
        val raw = """{"bubbles":[
          {"id":"b1","src":"WHAT?!","translation":"A"},
          {"id":"b2","src":"WHAT'S HAPPENING?","translation":"B"},
          {"id":"b3","src":"EVEN IF YOU WERE ABLE","translation":"E"},
          {"id":"f1","src":"FX: HAND SEAL","translation":"C"},
          {"id":"f2","src":"FX: POOF","translation":"D"}
        ]}"""
        val out = place(page, raw)
        assertEquals("C", out.translations[3])
        assertEquals("D", out.translations[4])
        // Speech item whose echo is an FX text is allowed back to the FX box only if that box is free; here it is not.
        val raw2 = """{"bubbles":[
          {"id":"f1","src":"WHAT?!","translation":"A"},
          {"id":"b2","src":"WHAT'S HAPPENING?","translation":"B"}
        ]}"""
        val out2 = place(page, raw2)
        assertEquals("A", out2.translations[1])
        assertFalse(out2.translations[3] == "A")
    }

    @Test fun fxTranslationIsNeverMovedOntoSpeechBox() {
        val raw = """{"bubbles":[
          {"id":"b1","src":"FX: POOF","translation":"Pằng"},
          {"id":"b2","src":"WHAT'S HAPPENING?","translation":"B"}
        ]}"""
        val out = place(page, raw)
        // f2 is empty, so the FX text may go back to its own FX box; it must not stay on speech b1 if b1 gets nothing else...
        // Either way the speech box must not show an FX translation while the FX box is empty and matches.
        assertEquals("Pằng", out.translations[4])
        assertTrue(out.translations[1] == null)
    }

    @Test fun lenientIdParsing() {
        listOf("b1", "B1", "b01", "1", "bubble 1", "Bubble 1", "#1", " b1 ").forEach {
            val p = ComicBubbleMatch.parseId(it)
            assertEquals(it, 1, p.number)
        }
        assertEquals('b', ComicBubbleMatch.parseId("B01").kind)
        assertEquals('f', ComicBubbleMatch.parseId("FX 2").kind)
        assertEquals(2, ComicBubbleMatch.parseId("sfx 2").number)
        assertEquals(1, ComicBubbleMatch.resolveLabel("B01", page))
        assertEquals(3, ComicBubbleMatch.resolveLabel("fx 1", page))
        val raw = """{"bubbles":[
          {"id":"B01","src":"WHAT?!","translation":"A"},
          {"id":"bubble 2","translation":"B"},
          {"id":"FX 1","translation":"C"},
          {"id":"f02","translation":"D"},
          {"id":"b3","translation":"E"}
        ]}"""
        val out = place(page, raw)
        assertEquals("A", out.translations[1])
        assertEquals("B", out.translations[2])
        assertEquals("C", out.translations[3])
        assertEquals("D", out.translations[4])
        assertEquals("E", out.translations[5])
    }

    @Test fun unknownIdWithMatchingSrcIsMapped() {
        val out = place(page, """{"bubbles":[{"id":"b9","src":"EVEN IF YOU WERE ABLE TO BREAK","translation":"E"},{"id":"zz","src":"WHAT?!","translation":"A"}]}""")
        assertEquals("E", out.translations[5])
        assertEquals("A", out.translations[1])
    }

    @Test fun missingItemRecoveredBySrcOrOriginalKept() {
        // b1 missing by id, but an item returned under a wrong id carries b1's src and sits on a box it does not fit.
        val raw = """{"bubbles":[
          {"id":"b2","src":"WHAT?!","translation":"A"},
          {"id":"b2","src":"WHAT'S HAPPENING? HOW DID","translation":"B"},
          {"id":"f1","src":"FX: HAND SEAL","translation":"C"}
        ]}"""
        val out = place(page, raw)
        assertEquals("A", out.translations[1])
        assertEquals("B", out.translations[2])
        // Truly missing: original kept (no stamp) and logged.
        val out2 = place(page, """{"bubbles":[{"id":"b2","src":"WHAT'S HAPPENING?","translation":"B"}]}""")
        assertTrue(out2.translations[1] == null)
        assertTrue(out2.notes.any { it.contains("original text kept") })
    }

    @Test fun firstBubbleIsAlwaysStamped() {
        val single = listOf(bubble(1, "HELLO THERE FRIEND", 10, 10, 200, 80))
        assertEquals("Xin chào", place(single, """{"bubbles":[{"id":"b1","src":"HELLO THERE","translation":"Xin chào"}]}""").translations[1])
        assertEquals("Xin chào", place(single, """{"bubbles":[{"id":1,"translation":"Xin chào"}]}""").translations[1])
        assertEquals("Xin chào", place(single, """{"bubbles":[{"id":"1","src":"HELLO THERE FRIEND","translation":"Xin chào"}]}""").translations[1])

        val nextToFx = listOf(
            bubble(1, "FX: BOOM", 10, 10, 60, 120),
            bubble(2, "RUN AWAY NOW EVERYONE", 80, 20, 300, 120),
            bubble(3, "WE CANNOT STAY HERE", 80, 300, 300, 400),
        )
        val labels = ComicBubbleMatch.labels(nextToFx)
        assertEquals("f1", labels[1])
        assertEquals("b1", labels[2])
        val out = place(nextToFx, """{"bubbles":[
          {"id":"f1","src":"FX: BOOM","translation":"Ầm"},
          {"id":"b1","src":"RUN AWAY NOW","translation":"Chạy đi"},
          {"id":"b2","src":"WE CANNOT STAY","translation":"Ở lại"}
        ]}""")
        assertEquals("Ầm", out.translations[1])
        assertEquals("Chạy đi", out.translations[2])
        assertEquals("Ở lại", out.translations[3])

        // Model ignores prefixes and numbers everything 1..n in reading order.
        val bare = place(nextToFx, """{"bubbles":[
          {"id":1,"src":"FX: BOOM","translation":"Ầm"},
          {"id":2,"src":"RUN AWAY NOW","translation":"Chạy đi"},
          {"id":3,"src":"WE CANNOT STAY","translation":"Ở lại"}
        ]}""")
        assertEquals("Ầm", bare.translations[1])
        assertEquals("Chạy đi", bare.translations[2])

        // Model numbers speech only with bare numbers: "1" is b1, decided by src.
        val speechOnly = place(nextToFx, """{"bubbles":[
          {"id":"1","src":"RUN AWAY NOW","translation":"Chạy đi"},
          {"id":"2","src":"WE CANNOT STAY","translation":"Ở lại"},
          {"id":"f1","src":"FX: BOOM","translation":"Ầm"}
        ]}""")
        assertEquals("Chạy đi", speechOnly.translations[2])
        assertEquals("Ầm", speechOnly.translations[1])

        val normal = place(page, """{"bubbles":[
          {"id":"b1","src":"WHAT?!","translation":"A"},
          {"id":"b2","src":"WHAT'S HAPPENING?","translation":"B"},
          {"id":"f1","src":"FX: HAND SEAL","translation":"C"},
          {"id":"f2","src":"FX: POOF","translation":"D"},
          {"id":"b3","src":"EVEN IF YOU WERE","translation":"E"}
        ]}""")
        assertEquals("A", normal.translations[1])
        assertEquals(5, stampedCount(normal))
    }
}
