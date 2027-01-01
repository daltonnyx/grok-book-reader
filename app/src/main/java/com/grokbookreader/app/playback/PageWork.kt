package com.grokbookreader.app.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** v61: time the screen must stay unchanged before a new comic page is captured. */
const val PAGE_SETTLE_DEBOUNCE_MS = 50L

class PageWorkCancelledException : CancellationException("Page changed")

fun Throwable.isPageCancellation(): Boolean =
    this is CancellationException || cause is PageWorkCancelledException

/** Cancellation and commit guard for one page. */
class PageWork : AbstractCoroutineContextElement(PageWork) {
    companion object Key : CoroutineContext.Key<PageWork> {
        private val local = ThreadLocal<PageWork?>()
        fun current(): PageWork? = local.get()
        fun context(work: PageWork): CoroutineContext = work + local.asContextElement(work)

        /** Executes a request, cancelling the underlying OkHttp call if its page is cancelled. */
        fun executeStreaming(client: OkHttpClient, request: Request): Response {
            val work = current() ?: return client.newCall(request).execute()
            return work.executeStreaming(client, request)
        }

        fun execute(client: OkHttpClient, request: Request): Response {
            val work = current() ?: return client.newCall(request).execute()
            return work.executeCall(client, request)
        }
    }

    private val lock = Any()
    private val calls = HashSet<Call>()

    @Volatile
    var isCancelled: Boolean = false
        private set

    fun cancel() {
        val pending = synchronized(lock) {
            isCancelled = true
            calls.toList().also { calls.clear() }
        }
        pending.forEach { it.cancel() }
    }

    fun ensureActive() {
        if (isCancelled) throw PageWorkCancelledException()
    }

    fun <T> commit(block: () -> T): T = synchronized(lock) {
        ensureActive()
        block()
    }

    private fun executeCall(client: OkHttpClient, request: Request): Response {
        val call = client.newCall(request)
        synchronized(lock) {
            ensureActive()
            calls.add(call)
        }
        try {
            val response = call.execute()
            return response.use {
                val body = it.body
                if (body == null) {
                    it
                } else {
                    val type = body.contentType()
                    val bytes = body.bytes()
                    it.newBuilder().body(bytes.toResponseBody(type)).build()
                }
            }
        } catch (error: IOException) {
            if (isCancelled) throw PageWorkCancelledException()
            throw error
        } finally {
            synchronized(lock) { calls.remove(call) }
        }
    }

    /**
     * v65: executes a request and returns the response with its body still streaming.
     * The call stays registered, so cancelling the page aborts the stream. Close the response when done.
     */
    fun executeStreaming(client: OkHttpClient, request: Request): Response {
        val call = client.newCall(request)
        synchronized(lock) {
            ensureActive()
            calls.add(call)
        }
        try {
            return call.execute()
        } catch (error: IOException) {
            synchronized(lock) { calls.remove(call) }
            if (isCancelled) throw PageWorkCancelledException()
            throw error
        }
    }

    /** Links cancellation of the surrounding coroutine to the blocking HTTP calls. */
    suspend fun <T> watched(block: suspend () -> T): T = coroutineScope {
        val finished = AtomicBoolean(false)
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!finished.get()) cancel()
            }
        }
        try {
            block()
        } finally {
            finished.set(true)
            watcher.cancel()
        }
    }
}

suspend fun ensurePageActive() {
    val work = currentCoroutineContext()[PageWork] ?: return
    work.ensureActive()
    if (currentCoroutineContext()[Job]?.isActive == false) throw PageWorkCancelledException()
}

suspend fun <T> commitPage(block: () -> T): T {
    val work = currentCoroutineContext()[PageWork] ?: return block()
    if (currentCoroutineContext()[Job]?.isActive == false) throw PageWorkCancelledException()
    return work.commit(block)
}

/** Latest page wins: a new page immediately cancels the previous one. */
class PageTurnCoordinator(private val scope: CoroutineScope) {
    var generation: Int = 0
        private set
    var job: Job? = null
        private set
    private var current: PageWork? = null
    private var settling = false

    val isActive: Boolean get() = job?.isActive == true
    val isSettling: Boolean get() = settling && job?.isActive == true

    fun cancel() {
        generation++
        current?.cancel()
        current = null
        job?.cancel()
        job = null
        settling = false
    }

    /** Immediately abandons the current page, stopping its speech and clearing its state. */
    fun interrupt(onInterrupted: () -> Unit) {
        cancel()
        onInterrupted()
    }

    fun start(debounce: Boolean, block: suspend (Int) -> Unit) {
        cancel()
        val page = generation
        val work = PageWork()
        current = work
        settling = debounce
        job = scope.launch(PageWork.context(work)) {
            work.watched {
                if (debounce) {
                    delay(PAGE_SETTLE_DEBOUNCE_MS)
                    work.ensureActive()
                    if (page == generation) settling = false
                }
                work.ensureActive()
                block(page)
            }
        }
    }
}
