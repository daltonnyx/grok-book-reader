package com.grokbookreader.app.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import com.grokbookreader.app.comic.ComicRect

/**
 * v84: tap-to-peek touch targets.
 *
 * The drawing overlay stays FLAG_NOT_TOUCHABLE. One small transparent window is placed over each
 * stamp rectangle, so only those rectangles receive touches and everything outside them reaches the
 * app underneath. A short tap (< 200 ms, movement within touch slop) toggles that stamp's peek.
 * A swipe that starts on a stamp is received by that small window and cannot be forwarded to the
 * app underneath, so it does not turn the page; swipes that start outside stamps behave as before.
 */
class ComicStampTouchWindows(
    private val context: Context,
    private val windowManager: WindowManager,
    private val type: Int,
    private val onTap: (Int) -> Unit,
) {
    private val windows = LinkedHashMap<Int, View>()
    private var shown: List<Pair<Int, ComicRect>> = emptyList()

    fun sync(rects: List<Pair<Int, ComicRect>>) {
        if (rects == shown) return
        clear()
        for ((id, rect) in rects) {
            if (rect.width <= 0 || rect.height <= 0) continue
            val view = TouchView(context, id, onTap)
            val params = WindowManager.LayoutParams(
                rect.width,
                rect.height,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = rect.left
                y = rect.top
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) fitInsetsTypes = 0
            }
            if (runCatching { windowManager.addView(view, params) }.isSuccess) windows[id] = view
        }
        shown = rects
    }

    fun clear() {
        windows.values.forEach { runCatching { windowManager.removeView(it) } }
        windows.clear()
        shown = emptyList()
    }

    @SuppressLint("ViewConstructor")
    private class TouchView(
        context: Context,
        private val stampId: Int,
        private val onTap: (Int) -> Unit,
    ) : View(context) {
        private var downX = 0f
        private var downY = 0f
        private var downTime = 0L
        private var candidate = false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    downTime = event.eventTime
                    candidate = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (dx * dx + dy * dy > slop * slop) candidate = false
                }
                MotionEvent.ACTION_UP -> {
                    if (candidate && event.eventTime - downTime < TAP_MAX_MS) onTap(stampId)
                    candidate = false
                }
                MotionEvent.ACTION_CANCEL -> candidate = false
            }
            return true
        }
    }

    companion object {
        const val TAP_MAX_MS = 200L
    }
}
