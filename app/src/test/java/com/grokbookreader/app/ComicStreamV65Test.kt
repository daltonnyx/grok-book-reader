package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicStreamParser
import com.grokbookreader.app.comic.ComicVisionImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComicStreamV65Test {
    private val q = "\""
    private val bs = "\\"
    private val json = "{" + q + "bubbles" + q + ":[" +
        "{" + q + "id" + q + ":" + q + "b1" + q + "," + q + "src" + q + ":" + q + "WHAT?!" + q + "," + q + "translation" + q + ":" + q + "Cai gi?!" + q + "}," +
        "{" + q + "id" + q + ":" + q + "f1" + q + "," + q + "src" + q + ":" + q + "FX: POOF" + q + "," + q + "translation" + q + ":" + q + "Pang " + bs + q + "bum" + bs + q + q + "}," +
        "{" + q + "id" + q + ":" + q + "b2" + q + "," + q + "src" + q + ":" + q + "A [bracket] {brace}" + q + "," + q + "translation" + q + ":" + q + "Dong" + bs + "nmoi" + q + "}" +
        "]," + q + "extra" + q + ":[{" + q + "box" + q + ":[1,2,3,4]," + q + "source" + q + ":" + q + "x" + q + "," + q + "translation" + q + ":" + q + "y" + q + "}]," +
        q + "scene" + q + ":{" + q + "label" + q + ":" + q + "calm" + q + "}}"

    private fun feed(chunks: List<String>): Pair<ComicStreamParser, List<Int>> {
        val parser = ComicStreamParser()
        val counts = mutableListOf<Int>()
        chunks.forEach { counts += parser.append(it).size }
        return parser to counts
    }

    @Test fun wholeDocumentYieldsAllBubbleItemsOnly() {
        val (parser, _) = feed(listOf(json))
        assertEquals(3, parser.completed.size)
        assertEquals("b1", parser.completed[0].getString("id"))
        assertEquals("f1", parser.completed[1].getString("id"))
        assertEquals("Pang " + q + "bum" + q, parser.completed[1].getString("translation"))
        assertEquals("b2", parser.completed[2].getString("id"))
    }

    @Test fun partialChunksEmitItemsAsTheyComplete() {
        val cut1 = json.indexOf("Pang")
        val cut2 = json.indexOf(q + "extra" + q)
        println("CUTS " + cut1 + " " + cut2 + " " + json.substring(0, cut1))
        val (parser, counts) = feed(listOf(json.substring(0, cut1), json.substring(cut1, cut2), json.substring(cut2)))
        println("COUNTS " + counts)
        assertEquals(1, counts[0])
        assertEquals(2, counts[1])
        assertEquals(0, counts[2])
        assertEquals(3, parser.completed.size)
    }

    @Test fun splitTokensAndEscapesAcrossChunks() {
        val parser = ComicStreamParser()
        var total = 0
        val escaped = json.replace("WHAT?!", "WHAT?! " + bs + bs + " " + bs + q + " " + bs + "u0041")
        escaped.forEach { total += parser.append(it.toString()).size }
        assertEquals(3, total)
        assertEquals("WHAT?! " + bs + " " + q + " A", parser.completed[0].getString("src"))
    }

    @Test fun keySplitAcrossChunks() {
        val parser = ComicStreamParser()
        val k = json.indexOf(q + "bubbles" + q) + 4
        parser.append(json.substring(0, k))
        val rest = parser.append(json.substring(k))
        assertEquals(3, rest.size)
    }

    @Test fun sseDeltaExtraction() {
        println("DATA " + "{" + q + "choices" + q + ":[{" + q + "delta" + q + ":{" + q + "content" + q + ":" + q + bs + q + "id" + bs + q + ":" + q + "}}]}")
        val data = "{" + q + "choices" + q + ":[{" + q + "delta" + q + ":{" + q + "content" + q + ":" + q + bs + q + "id" + bs + q + ":" + q + "}}]}"
        assertEquals(q + "id" + q + ":", ComicStreamParser.chatDelta(data))
        assertNull(ComicStreamParser.chatDelta("[DONE]"))
        assertNull(ComicStreamParser.chatDelta("{" + q + "choices" + q + ":[{" + q + "delta" + q + ":{" + q + "role" + q + ":" + q + "assistant" + q + "}}]}"))
    }

    @Test fun visionImageDownscale() {
        assertEquals(1024, ComicVisionImage.MAX_EDGE_PX)
        assertEquals(75, ComicVisionImage.JPEG_QUALITY)
        assertEquals(648 to 1024, ComicVisionImage.targetSize(1248, 1972))
        assertEquals(1024 to 512, ComicVisionImage.targetSize(2048, 1024))
        assertEquals(800 to 600, ComicVisionImage.targetSize(800, 600))
        assertEquals(1024 to 1024, ComicVisionImage.targetSize(1024, 1024))
    }
}
