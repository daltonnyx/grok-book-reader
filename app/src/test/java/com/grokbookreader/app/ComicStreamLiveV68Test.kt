package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStreamParser
import com.grokbookreader.app.network.GrokApiClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/** v68: drives the app's real request builder and SSE reader against api.x.ai with a Vision image. */
class ComicStreamLiveV68Test {
    @Test fun liveVisionStreamThroughRealClient() {
        val key = System.getenv("XAI_API_KEY")
        assumeTrue(!key.isNullOrBlank())
        val image = File("/workspace/v68_page.jpg")
        assumeTrue(image.exists())
        val uri = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(image.readBytes())
        val bubbles = listOf(
            "WHY DID YOU COME BACK?!",
            "ELDER BROTHER XINGYUN, STOP HITTING ELDER BROTHER XINGHE!",
            "STOP HITTING HIM!",
            "LET ME GO! JUST LET ME BASH HIM TO DEATH!",
            "ENOUGH! YOU'LL REALLY KILL HIM IF YOU KEEP GOING!",
        ).mapIndexed { i, t -> ComicBubble(i + 1, t, ComicRect(0, 0, 10, 10)) }
        val cases = listOf("grok-4.20-non-reasoning" to null, "grok-4.3" to "none")
        for ((model, effort) in cases) {
            val client = GrokApiClient()
            if (effort != null) client.reasoningEfforts = { mapOf(model to effort) }
            val parser = ComicStreamParser()
            var fed = 0
            var firstByte = -1L
            var firstPartial = -1L
            var firstItem = -1L
            var partials = 0
            val t0 = System.nanoTime()
            fun ms() = (System.nanoTime() - t0) / 1_000_000
            val result = client.translateComicBubbles(
                token = key!!,
                model = model,
                bubbles = bubbles,
                sourceLanguage = "English",
                targetLanguage = "Vietnamese",
                previousContext = null,
                bookMemory = "",
                mandatoryGlossary = "",
                imageDataUri = uri,
                allowResponsesFallback = false,
                cacheKey = "comic-v68-live",
                stream = true,
                onFirstByte = { if (firstByte < 0) firstByte = ms() },
                onPartialText = { full ->
                    partials++
                    if (firstPartial < 0) firstPartial = ms()
                    if (full.length < fed) fed = 0
                    val fresh = parser.append(full.substring(fed))
                    fed = full.length
                    if (fresh.isNotEmpty() && firstItem < 0) firstItem = ms()
                },
            )
            val done = ms()
            println("LIVE " + model + " effort=" + effort + " partials=" + partials + " firstByte=" + firstByte +
                " firstPartial=" + firstPartial + " firstItem=" + firstItem + " done=" + done + " items=" + parser.completed.size)
            println("LIVE TEXT " + result.text.take(160).replace("\n", " "))
            assertTrue(result.text.isNotBlank())
        }
    }
}
