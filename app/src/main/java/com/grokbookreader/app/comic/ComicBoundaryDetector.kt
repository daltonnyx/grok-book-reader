package com.grokbookreader.app.comic

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * Looks at the screenshot pixels in the gap between two OCR line boxes and reports
 * whether a panel border, narration-box edge, or speech-bubble outline separates them.
 *
 * The core [hasBoundaryBetween] is pure Kotlin (pixels come from a lambda) so it can be
 * unit-tested on the JVM; [checker] is the thin Android [Bitmap] wrapper.
 */
object ComicBoundaryDetector {
    private const val RAY_COUNT = 6
    private const val HIT_FRACTION = 0.60f
    private const val EDGE_SAMPLE_PX = 2
    private const val LIGHT_BACKGROUND_MIN = 150
    private const val LIGHT_BACKGROUND_DARK_INK_MAX = 115
    private const val DARK_OUTLINE_DELTA = 55
    private const val LIGHT_OUTLINE_DELTA = 75

    /** Android wrapper: builds a boundary predicate backed by [bitmap]. */
    fun checker(bitmap: Bitmap): (ComicRect, ComicRect) -> Boolean {
        val width = bitmap.width
        val height = bitmap.height
        return { a, b ->
            if (bitmap.isRecycled) {
                false
            } else {
                hasBoundaryBetween(a, b, width, height) { x, y -> bitmap.getPixel(x, y) }
            }
        }
    }

    fun hasBoundaryBetween(
        a: ComicRect,
        b: ComicRect,
        width: Int,
        height: Int,
        pixelAt: (Int, Int) -> Int,
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        val horizontalGap = gap(a.left, a.right, b.left, b.right)
        val verticalGap = gap(a.top, a.bottom, b.top, b.bottom)
        val rays: List<IntArray> = when {
            horizontalGap > 0 && verticalGap == 0 -> sideBySideRays(a, b, width, height)
            verticalGap > 0 && horizontalGap == 0 -> stackedRays(a, b, width, height)
            // Diagonal neighbours (or overlapping boxes) have no straight gap to inspect.
            else -> return false
        }
        if (rays.isEmpty()) return false
        val hits = rays.count { rayHitsBarrier(it, pixelAt) }
        return hits.toFloat() / rays.size >= HIT_FRACTION
    }

    /** Horizontal rays from the left box's right edge to the right box's left edge. */
    private fun sideBySideRays(a: ComicRect, b: ComicRect, width: Int, height: Int): List<IntArray> {
        val leftBox = if (a.left <= b.left) a else b
        val rightBox = if (a.left <= b.left) b else a
        val x0 = leftBox.right.coerceIn(0, width - 1)
        val x1 = (rightBox.left - 1).coerceIn(0, width - 1)
        if (x1 < x0) return emptyList()
        val ys = samplePositions(
            overlapStart = maxOf(a.top, b.top),
            overlapEnd = minOf(a.bottom, b.bottom) - 1,
            fallbackA = a.centerY,
            fallbackB = b.centerY,
            limit = height,
        )
        return ys.map { y -> IntArray(x1 - x0 + 1) { i -> pack(x0 + i, y) } }
    }

    /** Vertical rays from the top box's bottom edge to the bottom box's top edge. */
    private fun stackedRays(a: ComicRect, b: ComicRect, width: Int, height: Int): List<IntArray> {
        val topBox = if (a.top <= b.top) a else b
        val bottomBox = if (a.top <= b.top) b else a
        val y0 = topBox.bottom.coerceIn(0, height - 1)
        val y1 = (bottomBox.top - 1).coerceIn(0, height - 1)
        if (y1 < y0) return emptyList()
        val xs = samplePositions(
            overlapStart = maxOf(a.left, b.left),
            overlapEnd = minOf(a.right, b.right) - 1,
            fallbackA = a.centerX,
            fallbackB = b.centerX,
            limit = width,
        )
        return xs.map { x -> IntArray(y1 - y0 + 1) { i -> pack(x, y0 + i) } }
    }

    private fun samplePositions(
        overlapStart: Int,
        overlapEnd: Int,
        fallbackA: Int,
        fallbackB: Int,
        limit: Int,
    ): List<Int> {
        var start = overlapStart
        var end = overlapEnd
        if (end - start < 2) {
            // Little or no overlap: sample a small band around the midpoint of the two centres.
            val mid = (fallbackA + fallbackB) / 2
            start = mid - 2
            end = mid + 2
        }
        start = start.coerceIn(0, limit - 1)
        end = end.coerceIn(start, limit - 1)
        if (end == start) return listOf(start)
        val count = RAY_COUNT
        return (0 until count)
            .map { i -> (start + (end - start).toFloat() * (i + 0.5f) / count).roundToInt().coerceIn(start, end) }
            .distinct()
    }

    private fun rayHitsBarrier(ray: IntArray, pixelAt: (Int, Int) -> Int): Boolean {
        val lums = IntArray(ray.size) { i -> luminance(pixelAt(unpackX(ray[i]), unpackY(ray[i]))) }
        val edge = minOf(EDGE_SAMPLE_PX, lums.size)
        var localBg = 0
        for (i in 0 until edge) {
            localBg = maxOf(localBg, lums[i], lums[lums.size - 1 - i])
        }
        for (lum in lums) {
            val barrier = if (localBg >= LIGHT_BACKGROUND_MIN) {
                lum <= LIGHT_BACKGROUND_DARK_INK_MAX
            } else {
                lum <= localBg - DARK_OUTLINE_DELTA || lum >= localBg + LIGHT_OUTLINE_DELTA
            }
            if (barrier) return true
        }
        return false
    }

    fun luminance(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b).toInt()
    }

    private fun pack(x: Int, y: Int): Int = (x shl 16) or (y and 0xFFFF)
    private fun unpackX(v: Int): Int = v ushr 16
    private fun unpackY(v: Int): Int = v and 0xFFFF

    private fun gap(a0: Int, a1: Int, b0: Int, b1: Int): Int = when {
        a1 < b0 -> b0 - a1
        b1 < a0 -> a0 - b1
        else -> 0
    }
}
