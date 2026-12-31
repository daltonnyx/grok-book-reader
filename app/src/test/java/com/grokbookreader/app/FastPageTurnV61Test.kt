package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicAutoTurnFilter
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.playback.PAGE_SETTLE_DEBOUNCE_MS
import com.grokbookreader.app.playback.PageTurnCoordinator
import com.grokbookreader.app.playback.PageWork
import com.grokbookreader.app.playback.PageWorkCancelledException
import com.grokbookreader.app.playback.commitPage
import com.grokbookreader.app.playback.isPageCancellation
import com.grokbookreader.app.translation.SceneContext
import com.grokbookreader.app.translation.SceneStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class FastPageTurnV61Test {
    @Test fun rapidPageChangesProcessOnlyTheLastPage() = runTest(StandardTestDispatcher()) {
        assertEquals(50L, PAGE_SETTLE_DEBOUNCE_MS)
        val turns = PageTurnCoordinator(this)
        val processed = mutableListOf<Int>()
        var cancelledFirst = false
        turns.start(debounce = false) {
            try {
                awaitCancellation()
            } finally {
                cancelledFirst = true
            }
        }
        runCurrent()
        for (page in 1..5) {
            turns.start(debounce = true) { processed += page }
            runCurrent()
            advanceTimeBy(20)
        }
        assertTrue(cancelledFirst)
        assertTrue(processed.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf(5), processed)
    }

    @Test fun anotherPageChangeRestartsTheFiftyMillisecondWait() = runTest(StandardTestDispatcher()) {
        val turns = PageTurnCoordinator(this)
        val processed = mutableListOf<String>()
        turns.start(debounce = true) { processed += "first" }
        runCurrent()
        advanceTimeBy(49)
        runCurrent()
        assertTrue(processed.isEmpty())

        turns.start(debounce = true) { processed += "second" }
        runCurrent()
        advanceTimeBy(49)
        runCurrent()
        assertTrue(processed.isEmpty())
        assertTrue(turns.isSettling)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("second"), processed)
        assertFalse(turns.isSettling)
    }

    @Test fun pageChangeWhileInFlightIsAccepted() {
        fun decide(inFlight: Boolean = true, scroll: Boolean = false, settling: Boolean = false) =
            ComicAutoTurnFilter.decide(
                sessionActive = true,
                eventPackage = "reader",
                ownPackage = "own",
                targetPackage = "reader",
                scrollOrWindowChange = true,
                captureInFlight = inFlight,
                nowMs = 1_100L,
                lastStampMutationMs = 1_000L,
                autoTranslateEnabled = true,
                replaceInFlight = true,
                debouncePending = settling,
                userScroll = scroll,
            )
        assertTrue(decide().scheduleRetranslate)
        assertTrue(decide(inFlight = false, scroll = true).scheduleRetranslate)
        assertTrue(decide(inFlight = false, settling = true).scheduleRetranslate)
        // Noisy window changes right after showing stamps are still ignored.
        assertTrue(decide(inFlight = false).ignore)
    }

    @Test fun lateOldPageResultsAreNotAppliedCachedOrWritten() = runTest(StandardTestDispatcher()) {
        val turns = PageTurnCoordinator(this)
        val dir = Files.createTempDirectory("v61").toFile()
        val scenes = SceneStore(dir)
        val stamps = mutableMapOf<String, String>()
        var context = ""
        var shown = ""
        val errors = mutableListOf<Throwable>()

        turns.start(debounce = false) {
            // Simulate a result that arrives even though the page was cancelled.
            withContext(NonCancellable) { delay(100) }
            val work = currentCoroutineContext()[PageWork]!!
            try {
                work.commit {
                    stamps["old"] = "old translation"
                    context = "old"
                    scenes.update("book", SceneContext(setting = "old", mood = "tense", formality = "hostile"))
                    shown = "old"
                }
            } catch (error: Throwable) {
                if (!error.isPageCancellation()) errors += error
            }
        }
        runCurrent()
        turns.start(debounce = true) {
            commitPage {
                stamps["new"] = "cached translation"
                context = "new"
                scenes.update("book", SceneContext(setting = "new", mood = "calm", formality = "casual"))
                shown = "new"
            }
        }
        advanceUntilIdle()

        assertNull(stamps["old"])
        assertEquals("cached translation", stamps["new"])
        assertEquals("new", context)
        assertEquals("new", scenes.current("book")!!.setting)
        assertEquals("new", shown)
        assertTrue(errors.isEmpty())
        dir.deleteRecursively()
    }

    @Test fun pageChangeStopsOldPageSpeechImmediately() = runTest(StandardTestDispatcher()) {
        val turns = PageTurnCoordinator(this)
        var playing = true
        var processing = true
        turns.interrupt {
            playing = false
            processing = false
        }
        turns.start(debounce = true) { processing = true }
        assertFalse(playing)
        assertFalse(processing)
        advanceUntilIdle()
        assertTrue(processing)
    }

    private fun call(api: GrokApiClient, onFailed: (Throwable) -> Unit = {}) = api.translateComicBubbles(
        token = "test",
        model = "test",
        bubbles = emptyList(),
        sourceLanguage = "en",
        targetLanguage = "vi",
        previousContext = null,
        bookMemory = "",
        mandatoryGlossary = "",
        imageDataUri = null,
        allowResponsesFallback = true,
        onAttemptFailed = { onFailed(it) },
    )

    @Test fun cancellingPageCancelsTheUnderlyingHttpCall() = runBlocking {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val received = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    readRequest(socket)
                    received.countDown()
                    // Hold the response. The client cancelling must close this connection.
                    if (socket.getInputStream().read() == -1) disconnected.countDown()
                }
            } catch (_: Exception) {
                disconnected.countDown()
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val api = GrokApiClient(baseUrl = "http://127.0.0.1:" + server.localPort)
            val turns = PageTurnCoordinator(scope)
            var thrown: Throwable? = null
            var fallbackLogged = false
            var applied = false
            turns.start(debounce = false) {
                try {
                    call(api) { fallbackLogged = true }
                    applied = true
                } catch (error: Throwable) {
                    thrown = error
                    throw error
                }
            }
            val job: Job = turns.job!!
            assertTrue(received.await(5, TimeUnit.SECONDS))
            turns.cancel()
            withTimeout(5_000) { job.join() }
            assertTrue(disconnected.await(5, TimeUnit.SECONDS))
            assertFalse(applied)
            assertFalse(fallbackLogged)
            assertTrue("Expected cancellation, got " + thrown, thrown is PageWorkCancelledException)
            assertTrue(thrown!!.isPageCancellation())
        } finally {
            scope.cancel()
            server.close()
        }
    }

    @Test fun receivedResponseKeepsUsageWhenPageWasCancelled() = runBlocking {
        val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                server.accept().use { socket ->
                    readRequest(socket)
                    val body = JSONObject()
                        .put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", "{\"bubbles\":[]}"))))
                        .put("usage", JSONObject().put("prompt_tokens", 12).put("completion_tokens", 3).put("total_tokens", 15))
                        .toString().toByteArray()
                    val header = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + body.size + "\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(header.toByteArray() + body)
                    socket.getOutputStream().flush()
                }
            } catch (_: Exception) {
            }
        }
        try {
            val api = GrokApiClient(baseUrl = "http://127.0.0.1:" + server.localPort)
            val work = PageWork()
            val result = withContext(Dispatchers.IO + PageWork.context(work)) { call(api) }
            work.cancel()
            assertTrue(result.text.contains("bubbles"))
            var committed = false
            try {
                work.commit<Unit> { committed = true }
                fail("Expected cancellation")
            } catch (_: PageWorkCancelledException) {
            }
            assertFalse(committed)
        } finally {
            server.close()
        }
    }

    @Test fun cancellationIsDistinctFromRealErrors() {
        assertTrue(CancellationException("stop").isPageCancellation())
        assertTrue(PageWorkCancelledException().isPageCancellation())
        assertFalse(IllegalStateException("failed").isPageCancellation())
    }

    private fun readRequest(socket: Socket) {
        val input = socket.getInputStream()
        var tail = 0
        val bytes = ArrayList<Byte>()
        while (true) {
            val b = input.read()
            if (b < 0) return
            bytes.add(b.toByte())
            tail = (tail shl 8) or b
            if (tail == 0x0d0a0d0a) break
        }
        val headers = String(bytes.toByteArray())
        val length = headers.lineSequence()
            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
            ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
        repeat(length) { input.read() }
    }
}
