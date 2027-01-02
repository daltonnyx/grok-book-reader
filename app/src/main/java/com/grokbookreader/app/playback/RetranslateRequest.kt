package com.grokbookreader.app.playback

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** v81: a long press retranslates; releasing after it must not also run the normal click. */
class TranslatePressGesture {
    private var longPressed = false

    fun onDown() {
        longPressed = false
    }

    fun onLongPress(action: () -> Unit) {
        if (longPressed) return
        longPressed = true
        action()
    }

    fun onClick(action: () -> Unit) {
        if (longPressed) {
            longPressed = false
            return
        }
        action()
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
