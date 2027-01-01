package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicBubbleMatch
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicOcrMerger
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicTranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicSkippedBubbleV66Test {
    private val w = 1248
    private val h = 1972

    // Page 6/10 layout: frame x 64..1184, y 161..1813. CASVAL-SUBS sits above the top-right panel.
    private fun lum(x: Int, y: Int): Int {
        val vertical = (x in 64..66 || x in 1182..1184) && y in 161..1813
        val horizontal = (y in 161..163 || y in 1811..1813) && x in 64..1184
        return if (vertical || horizontal) 20 else 250
    }

    private val art = ComicPageArt.detect(w, h, ::lum)
    private fun block(text: String, l: Int, t: Int, r: Int, b: Int) = ComicOcrBlock(text, ComicRect(l, t, r, b))

    private val casval = block("CASVAL-SUBS", 936, 130, 1183, 153)
    private val topLeft = block("Vo Thuat Sao Than Quyet Chan", 200, 190, 560, 230)
    private val sure = listOf(
        block("SURE,", 1020, 286, 1130, 306),
        block("THERE ARE", 1015, 314, 1135, 334),
        block("SIXTEEN", 1025, 338, 1130, 358),
        block("DIFFERENT", 1010, 362, 1140, 382),
        block("TECHNIQUES", 1005, 386, 1145, 406),
    )
    private val middle = block("THE STAR MARTIAL GOD TECHNIQUE IS THE LOWEST ONE?", 80, 700, 470, 820)
    private val bottom = block("WHY IS THE MIDDLE ONE WEAKER?", 80, 1500, 470, 1700)
    private val footer = block("This image is hosted at mangafox.com, we take no credit.", 120, 1887, 1120, 1905)
    private val pageNo = block("6/10", 584, 1940, 661, 1956)
    private val watermark = block("fast update manhuatai.com", 160, 100, 1100, 128)

    @Test fun topRightBubbleUnderCreditIsKept() {
        assertTrue(art.detected)
        val blocks = listOf(casval, topLeft) + sure + listOf(middle, bottom, footer, pageNo)
        val kept = ComicPageArt.filter(blocks, art)
        assertFalse(kept.contains(casval))
        assertFalse(kept.contains(footer))
        assertFalse(kept.contains(pageNo))
        sure.forEach { assertTrue(it.text, kept.contains(it)) }
        val bubbles = ComicBubbleGrouper.group(kept, rightToLeft = false)
        assertTrue(bubbles.any { it.sourceText.contains("SIXTEEN") })
        assertEquals(4, bubbles.size)
    }

    @Test fun bubbleTouchingRightEdgeIsNotDroppedEvenIfTextLooksLikeCredit() {
        val edge = block("WE SUBSCRIBE TO THE OLD WAYS", 1000, 300, 1183, 340)
        assertFalse(ComicPageArt.isNonTranslatable(edge, art))
        val insideCreditWord = block("THE SCANLATOR SAID SUBS", 300, 300, 600, 340)
        assertFalse(ComicPageArt.isNonTranslatable(insideCreditWord, art))
    }

    @Test fun watermarkOutsideArtStillIgnored() {
        assertTrue(ComicPageArt.isNonTranslatable(watermark, art))
        assertTrue(ComicPageArt.isNonTranslatable(casval, art))
    }

    @Test fun creditLineIsNotMergedWithBubbleText() {
        val credit = block("CASVAL-SUBS", 1000, 280, 1130, 320)
        val line = block("SURE,", 1005, 300, 1130, 340)
        assertFalse(ComicOcrMerger.shouldMerge(credit, line))
    }

    @Test fun translationOfBubbleWithoutLocalBoxIsNotStampedElsewhere() {
        // Local boxes: top-left, middle narration, bottom narration. The top-right bubble was not detected.
        val bubbles = listOf(
            ComicBubble(1, "VO THUAT SAO THAN QUYET CHAN TRUYEN", ComicRect(200, 190, 560, 300)),
            ComicBubble(2, "THE STAR MARTIAL GOD TECHNIQUE IS THE LOWEST ONE?", ComicRect(80, 700, 470, 820)),
            ComicBubble(3, "WHY IS THE MIDDLE ONE WEAKER?", ComicRect(80, 1500, 470, 1700)),
        )
        val raw = """{"bubbles":[
          {"id":"b1","src":"VO THUAT SAO THAN QUYET","translation":"Top left"},
          {"id":"b2","src":"SURE, THERE ARE SIXTEEN DIFFERENT","translation":"Dung vay, muoi sau ky thuat"},
          {"id":"b3","src":"THE STAR MARTIAL GOD TECHNIQUE IS","translation":"Middle"},
          {"id":"b4","src":"WHY IS THE MIDDLE ONE WEAKER?","translation":"Bottom"}
        ]}"""
        val parsed = ComicTranslationPrompt.parseResult(raw)
        val items = ComicBubbleMatch.resolveItems(
            bubbles,
            parsed.items.map { ComicBubbleMatch.RawItem(it.rawId, it.translation, it.echo, it.speaker) },
        )
        val out = ComicBubbleMatch.reconcile(bubbles, items)
        assertEquals("Top left", out.translations[1])
        assertFalse(out.translations.values.any { it.contains("muoi sau") })
        assertTrue(out.translations[2] != "Dung vay, muoi sau ky thuat")
    }
}
