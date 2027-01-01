package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicPageTiming
import com.grokbookreader.app.comic.ComicStreamParser
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.memory.BackgroundMetadataBatcher
import com.grokbookreader.app.memory.BackgroundPageEntry
import com.grokbookreader.app.memory.BookMemoryExtractorPrompt
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterGraph
import com.grokbookreader.app.memory.CharacterNode
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.RelationshipEdge
import com.grokbookreader.app.memory.RelationshipEntry
import com.grokbookreader.app.translation.TranslationPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicV73Test {

    @Test fun downscaledArtDetectIsFastAndAccurate() {
        val sw = 288
        val sh = 360
        val pixels = IntArray(sw * sh) { 0xFFFFFF }
        for (y in 15..345) {
            pixels[y * sw + 20] = 0x101010
            pixels[y * sw + 268] = 0x101010
        }
        for (x in 20..268) {
            pixels[15 * sw + x] = 0x101010
            pixels[345 * sw + x] = 0x101010
        }
        val t0 = System.nanoTime()
        val area = ComicPageArt.detect(sw, sh) { x, y ->
            val p = pixels[y * sw + x]
            ((p shr 16 and 0xFF) * 299 + (p shr 8 and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertTrue("Frame detected", area.detected)
        assertEquals(20, area.bounds.left)
        assertEquals(269, area.bounds.right)
        assertTrue("Downscaled art detect must be fast (<100ms, was " + elapsedMs + "ms)", elapsedMs < 100L)
    }

    @Test fun timingSummaryShowsNamedPrepSubSteps() {
        var now = 0L
        val timing = ComicPageTiming { now }
        now = 600L; timing.markCaptureEnd()
        now = 860L; timing.markOcrEnd()
        timing.artDetectMs = 3L
        timing.groupMs = 8L
        timing.visionWaitMs = 12L
        now = 900L; timing.markRequestSent()
        val line = timing.summary()
        assertTrue(line.contains("art 3 ms"))
        assertTrue(line.contains("group 8 ms"))
        assertTrue(line.contains("visionWait 12 ms"))
    }

    @Test fun slimComicFormatParsesInBothBatchAndStreamParsers() {
        val raw = """{"bubbles":[{"id":"b1","t":"Cậu đang tìm Tuyết Vân à?","s":"C3"},{"id":"b2","t":"Đúng vậy."}],"extra":[{"box":[100,200,300,400],"t":"Âm thanh"}]}"""
        val parsed = ComicTranslationPrompt.parseResult(raw)
        assertEquals("Cậu đang tìm Tuyết Vân à?", parsed.translations[1])
        assertEquals("C3", parsed.speakers[1]?.speaker)
        assertEquals("Đúng vậy.", parsed.translations[2])
        assertEquals(1, parsed.extraBubbles.size)
        assertEquals("Âm thanh", parsed.extraBubbles.single().translation)

        val stream = ComicStreamParser()
        val items = stream.append(raw)
        assertEquals(2, items.size)
        assertEquals("Cậu đang tìm Tuyết Vân à?", items[0].optString("t"))
        assertEquals("C3", items[0].optString("s"))
    }

    @Test fun backgroundBatcherBatchesThreePagesFlushesAndCutsPromptCost() {
        val batcher = BackgroundMetadataBatcher { 3 }
        assertNull(batcher.enqueue(BackgroundPageEntry("b1", "ARE YOU LOOKING FOR XUEYUN?", isComic = true)))
        assertNull(batcher.enqueue(BackgroundPageEntry("b1", "XUEYUN REALLY CARES ABOUT YOU.", isComic = true)))
        assertEquals(2, batcher.pendingCount("b1"))
        val batch = batcher.enqueue(BackgroundPageEntry("b1", "XIA YUNING, DON'T BE SO NOBLE.", isComic = true))
        assertNotNull(batch)
        assertEquals(3, batch!!.pages.size)
        assertEquals(0, batcher.pendingCount("b1"))

        assertNull(batcher.enqueue(BackgroundPageEntry("b1", "Chapter 2 starts here.", isComic = false)))
        val flushed = batcher.flush("b1")
        assertEquals(1, flushed.size)
        assertEquals(1, flushed.single().pages.size)

        val largeProfile = BookProfile(
            id = "b1",
            title = "Star Martial God",
            charactersAndAddress = (1..20).map { i ->
                CharacterNote("CHAR_" + i, "Nhân Vật " + i, "formal address style for character " + i)
            } + CharacterNote("AN XUEYUN", "An Tuyết Vân", "noble"),
            glossary = (1..30).map { i -> GlossaryEntry("TERM_" + i, "Thuật Ngữ " + i, "note " + i) },
            relationships = (1..15).map { i ->
                RelationshipEntry("CHAR_" + i, "CHAR_" + (i + 1), "peer", fromSelf = "tớ", fromCallsTo = "cậu")
            },
            rollingSummary = "A long rolling summary of earlier chapters and events across the martial arts academy.",
        )
        val graph = CharacterGraph(
            bookId = "b1",
            nextNodeNumber = 22,
            nodes = (1..20).map { i -> CharacterNode("C" + i, "CHAR_" + i, "Nhân Vật " + i) } +
                CharacterNode("C21", "AN XUEYUN", "An Tuyết Vân"),
            edges = (1..15).map { i -> RelationshipEdge("C" + i, "C" + (i + 1), "peer", "tớ", "cậu") },
        )
        val old3PagesChars = batch.pages.sumOf { page ->
            BookMemoryExtractorPrompt.userPrompt(largeProfile, page.sourceText, "", "en", "vi").length
        }
        val newBatchedChars = BackgroundMetadataBatcher.buildUserPrompt(batch, graph, "en", "vi").length
        assertTrue(
            "Batched subgraph prompt (" + newBatchedChars + " chars) must cut Book Memory input by >50% vs 3x old (" + old3PagesChars + " chars)",
            newBatchedChars * 2 < old3PagesChars,
        )
    }

    @Test fun foregroundBookPromptDropsGraphTrailer() {
        val prompt = TranslationPrompt.userPrompt(
            pageText = "Are you looking for Xueyun?",
            sourceLanguage = "en",
            targetLanguage = "vi",
            previousContext = null,
            mandatoryGlossary = "CHARACTERS ON THIS PAGE\n[C2] AN XUEYUN → An Tuyết Vân",
        )
        assertFalse("Foreground novel prompt must not request <<<GRAPH>>>", prompt.contains("<<<GRAPH>>>"))
    }
}
