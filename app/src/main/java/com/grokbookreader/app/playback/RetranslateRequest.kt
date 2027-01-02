package com.grokbookreader.app.playback

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** v79: first tap acts immediately; a second tap within the window requests a fresh translation. */
class TranslateDoubleTap(private val windowMs: Long = 300L) {
    private var firstTapAt: Long? = null

    fun isDoubleTap(nowMs: Long): Boolean {
        val first = firstTapAt
        if (first != null && nowMs >= first && nowMs - first <= windowMs) {
            firstTapAt = null
            return true
        }
        return false
    }

    fun recordSingleTap(nowMs: Long, startedReading: Boolean) {
        firstTapAt = if (startedReading) nowMs else null
    }
}

/** Consumed by the first page of a forced retranslation, so following pages use the cache normally. */
class RetranslateRequest : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RetranslateRequest> {
        suspend fun consume(): Boolean {
            val request = coroutineContext[Key] ?: return false
            synchronized(request) {
                if (request.consumed) return false
                request.consumed = true
                return true
            }
        }
    }

    private var consumed = false
}
