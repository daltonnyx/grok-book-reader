package com.grokbookreader.app.comic

import android.graphics.Bitmap
import kotlin.math.roundToInt

/**
 * Looks at the screenshot pixels in the gap between two OCR line boxes and reports
 * whether a continuous panel border, narration-box edge, or speech-bubble outline
 * separates them.
 *
 * The core [hasBoundaryBetween] is pure Kotlin (pixels come from a lambda) so it can be
 * unit-tested on the JVM; [checker] is the thin Android [Bitmap] wrapper.
 */
object ComicBoundaryDetector {
    private const val SAMPLE_COUNT = 9
    private const val EDGE_MARGIN_PX = 2
    private const val HORIZONTAL_HIT_FRACTION = 0.75f
    private const val HORIZONTAL_BAND_RADIUS = 1
    private const val VERTICAL_HIT_FRACTION = 0.70f
    private const val VERTICAL_BAND_RADIUS = 2
    private const val LIGHT_BACKGROUND_MIN = 150
    private const val LIGHT_BACKGROUND_DARK_INK_MAX = 115
    private const val DARK_OUTLINE_DELTA = 55
    private const val LIGHT_OUTLINE_DELTA = 75

    /** v83: boundary predicate backed by the shared [ComicPageGrid] (zero getPixel JNI calls). */
    fun checker(grid: ComicPageGrid): (ComicRect, ComicRect) -> Boolean = { a, b ->
        hasBoundaryBetween(a, b, grid.width, grid.height, grid::pixelAt)
    }

    /** v83: long panel-border predicate backed by the shared [ComicPageGrid]. */
    fun longPanelChecker(grid: ComicPageGrid): (ComicRect, ComicRect) -> Boolean = { a, b ->
        longPanelBorderBetween(a, b, grid.width, grid.height, grid::pixelAt)
    }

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
        return when {
            horizontalGap > 0 && verticalGap == 0 -> hasVerticalBorder(a, b, width, height, pixelAt)
            verticalGap > 0 && horizontalGap == 0 -> hasHorizontalBorder(a, b, width, height, pixelAt)
            // Diagonal neighbours (or overlapping boxes) have no straight gap to inspect.
            else -> false
        }
    }

    /**
     * Checks for a continuous horizontal border in the inset vertical gap between two stacked boxes.
     * Insets by [EDGE_MARGIN_PX] on both sides to ignore letter ascenders/descenders touching box edges.
     */
    private fun hasHorizontalBorder(
        a: ComicRect,
        b: ComicRect,
        width: Int,
        height: Int,
        pixelAt: (Int, Int) -> Int,
    ): Boolean {
        val topBox = if (a.top <= b.top) a else b
        val bottomBox = if (a.top <= b.top) b else a
        val y0 = (topBox.bottom + EDGE_MARGIN_PX).coerceAtLeast(0)
        val y1 = (bottomBox.top - 1 - EDGE_MARGIN_PX).coerceAtMost(height - 1)
        if (y1 < y0 || y0 >= height || y1 < 0) return false

        val xs = samplePositions(
            overlapStart = maxOf(a.left, b.left),
            overlapEnd = minOf(a.right, b.right) - 1,
            fallbackA = a.centerX,
            fallbackB = b.centerX,
            limit = width,
        )
        if (xs.isEmpty()) return false

        val bgSamples = IntArray(xs.size * 2)
        for (i in xs.indices) {
            val x = xs[i]
            bgSamples[i * 2] = luminance(pixelAt(x, y0))
            bgSamples[i * 2 + 1] = luminance(pixelAt(x, y1))
        }
        val localBg = percentile75(bgSamples)

        val rows = y1 - y0 + 1
        val barrier = Array(xs.size) { xi ->
            val x = xs[xi]
            BooleanArray(rows) { dy -> isBarrier(luminance(pixelAt(x, y0 + dy)), localBg) }
        }
        for (dy in 0 until rows) {
            val rStart = (dy - HORIZONTAL_BAND_RADIUS).coerceAtLeast(0)
            val rEnd = (dy + HORIZONTAL_BAND_RADIUS).coerceAtMost(rows - 1)
            var hits = 0
            for (xi in xs.indices) {
                var hit = false
                for (r in rStart..rEnd) {
                    if (barrier[xi][r]) {
                        hit = true
                        break
                    }
                }
                if (hit) hits++
            }
            if (hits.toFloat() / xs.size >= HORIZONTAL_HIT_FRACTION) return true
        }
        return false
    }

    /**
     * Checks for a continuous vertical border (panel line, narration-box edge, or curved bubble wall)
     * in the inset horizontal gap between two side-by-side boxes.
     */
    private fun hasVerticalBorder(
        a: ComicRect,
        b: ComicRect,
        width: Int,
        height: Int,
        pixelAt: (Int, Int) -> Int,
    ): Boolean {
        val leftBox = if (a.left <= b.left) a else b
        val rightBox = if (a.left <= b.left) b else a
        val x0 = (leftBox.right + EDGE_MARGIN_PX).coerceAtLeast(0)
        val x1 = (rightBox.left - 1 - EDGE_MARGIN_PX).coerceAtMost(width - 1)
        if (x1 < x0 || x0 >= width || x1 < 0) return false

        val ys = samplePositions(
            overlapStart = maxOf(a.top, b.top),
            overlapEnd = minOf(a.bottom, b.bottom) - 1,
            fallbackA = a.centerY,
            fallbackB = b.centerY,
            limit = height,
        )
        if (ys.isEmpty()) return false

        val bgSamples = IntArray(ys.size * 2)
        for (i in ys.indices) {
            val y = ys[i]
            bgSamples[i * 2] = luminance(pixelAt(x0, y))
            bgSamples[i * 2 + 1] = luminance(pixelAt(x1, y))
        }
        val localBg = percentile75(bgSamples)

        val cols = x1 - x0 + 1
        val barrier = Array(ys.size) { yi ->
            val y = ys[yi]
            BooleanArray(cols) { dx -> isBarrier(luminance(pixelAt(x0 + dx, y)), localBg) }
        }
        for (dx in 0 until cols) {
            val cStart = (dx - VERTICAL_BAND_RADIUS).coerceAtLeast(0)
            val cEnd = (dx + VERTICAL_BAND_RADIUS).coerceAtMost(cols - 1)
            var hits = 0
            for (yi in ys.indices) {
                var hit = false
                for (c in cStart..cEnd) {
                    if (barrier[yi][c]) {
                        hit = true
                        break
                    }
                }
                if (hit) hits++
            }
            if (hits.toFloat() / ys.size >= VERTICAL_HIT_FRACTION) return true
        }
        return false
    }


    /**
     * v78: true only when a vertical border in the gap continues well above and below the two boxes,
     * i.e. a long panel border. A short bubble outline, clip, or dark glyph gap does not count.
     */
    fun longPanelBorderBetween(
        a: ComicRect,
        b: ComicRect,
        width: Int,
        height: Int,
        pixelAt: (Int, Int) -> Int,
    ): Boolean {
        if (width <= 0 || height <= 0) return false
        val leftBox = if (a.left <= b.left) a else b
        val rightBox = if (a.left <= b.left) b else a
        val gapStart = leftBox.right
        val gapEnd = rightBox.left
        if (gapEnd < gapStart) return false
        val x0 = gapStart.coerceIn(0, width - 1)
        val x1 = gapEnd.coerceIn(x0, width - 1)
        val top = minOf(a.top, b.top)
        val bottom = maxOf(a.bottom, b.bottom)
        val line = maxOf(a.height, b.height).coerceAtLeast(8)
        val extend = (line * 1.6f).toInt().coerceAtLeast(12)
        fun dark(x: Int, y: Int): Boolean {
            if (x !in 0 until width || y !in 0 until height) return false
            return luminance(pixelAt(x, y)) < 90
        }
        fun columnDark(x: Int, y0: Int, y1: Int): Boolean {
            if (y1 < y0) return false
            var hits = 0
            var total = 0
            var y = y0
            while (y <= y1) {
                total++
                if (dark(x, y) || dark(x - 1, y) || dark(x + 1, y)) hits++
                y += 2
            }
            return total > 0 && hits.toFloat() / total >= 0.7f
        }
        for (x in x0..x1) {
            val through = columnDark(x, top, bottom)
            val above = columnDark(x, (top - extend).coerceAtLeast(0), top - 2)
            val below = columnDark(x, bottom + 2, (bottom + extend).coerceAtMost(height - 1))
            if (through && above && below) return true
        }
        return false
    }

    fun longPanelChecker(bitmap: Bitmap): (ComicRect, ComicRect) -> Boolean {
        val width = bitmap.width
        val height = bitmap.height
        return { a, b ->
            if (bitmap.isRecycled) false
            else longPanelBorderBetween(a, b, width, height) { x, y -> bitmap.getPixel(x, y) }
        }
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
        val count = SAMPLE_COUNT
        return (0 until count)
            .map { i -> (start + (end - start).toFloat() * (i + 0.5f) / count).roundToInt().coerceIn(start, end) }
            .distinct()
    }

    private fun percentile75(samples: IntArray): Int {
        if (samples.isEmpty()) return 0
        samples.sort()
        val index = ((samples.size - 1) * 0.75f).roundToInt().coerceIn(0, samples.lastIndex)
        return samples[index]
    }

    private fun isBarrier(lum: Int, localBg: Int): Boolean =
        if (localBg >= LIGHT_BACKGROUND_MIN) {
            lum <= LIGHT_BACKGROUND_DARK_INK_MAX
        } else {
            lum <= localBg - DARK_OUTLINE_DELTA || lum >= localBg + LIGHT_OUTLINE_DELTA
        }

    fun luminance(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (0.299 * r + 0.587 * g + 0.114 * b).toInt()
    }

    private fun gap(a0: Int, a1: Int, b0: Int, b1: Int): Int = when {
        a1 < b0 -> b0 - a1
        b1 < a0 -> a0 - b1
        else -> 0
    }
}
