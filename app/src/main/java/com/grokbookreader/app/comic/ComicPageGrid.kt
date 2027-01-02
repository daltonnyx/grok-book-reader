package com.grokbookreader.app.comic

import android.graphics.Bitmap

/**
 * v83: one coarse ARGB + luminance grid per comic page, shared by art-frame detection,
 * white-region connectivity, boundary checks, and bubble color sampling.
 *
 * Built once from a [Bitmap] by reading one row every [step] rows into a single reusable
 * row buffer (no full-page IntArray allocation and no per-pixel getPixel JNI calls).
 */
class ComicPageGrid private constructor(
    val width: Int,
    val height: Int,
    val step: Int,
    val cols: Int,
    val rows: Int,
    val argb: IntArray,
    val lum: IntArray,
) {
    @Volatile
    private var cachedArtArea: ComicPageArt.ArtArea? = null

    fun artArea(): ComicPageArt.ArtArea {
        cachedArtArea?.let { return it }
        return ComicPageArt.detect(this).also { cachedArtArea = it }
    }

    fun pixelAt(x: Int, y: Int): Int {
        val c = (x / step).coerceIn(0, cols - 1)
        val r = (y / step).coerceIn(0, rows - 1)
        return argb[r * cols + c]
    }

    fun luminanceAt(x: Int, y: Int): Int {
        val c = (x / step).coerceIn(0, cols - 1)
        val r = (y / step).coerceIn(0, rows - 1)
        return lum[r * cols + c]
    }

    companion object {
        const val STEP_PX = 4

        fun fromBitmap(bitmap: Bitmap, step: Int = STEP_PX): ComicPageGrid? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
            val w = bitmap.width
            val h = bitmap.height
            val safeStep = step.coerceAtLeast(1)
            val cols = ((w + safeStep - 1) / safeStep).coerceAtLeast(1)
            val rows = ((h + safeStep - 1) / safeStep).coerceAtLeast(1)
            val argb = IntArray(cols * rows)
            val lum = IntArray(cols * rows)
            val rowBuf = IntArray(w)
            val half = safeStep / 2
            for (r in 0 until rows) {
                val y = (r * safeStep + half).coerceAtMost(h - 1)
                bitmap.getPixels(rowBuf, 0, w, 0, y, w, 1)
                val rowOffset = r * cols
                for (c in 0 until cols) {
                    val x = (c * safeStep + half).coerceAtMost(w - 1)
                    val px = rowBuf[x]
                    argb[rowOffset + c] = px
                    lum[rowOffset + c] = luminance(px)
                }
            }
            return ComicPageGrid(w, h, safeStep, cols, rows, argb, lum)
        }

        fun fromPixels(
            width: Int,
            height: Int,
            step: Int = STEP_PX,
            pixelAt: (Int, Int) -> Int,
        ): ComicPageGrid {
            val safeStep = step.coerceAtLeast(1)
            val cols = ((width + safeStep - 1) / safeStep).coerceAtLeast(1)
            val rows = ((height + safeStep - 1) / safeStep).coerceAtLeast(1)
            val argb = IntArray(cols * rows)
            val lum = IntArray(cols * rows)
            val half = safeStep / 2
            for (r in 0 until rows) {
                val y = (r * safeStep + half).coerceAtMost(height - 1)
                val rowOffset = r * cols
                for (c in 0 until cols) {
                    val x = (c * safeStep + half).coerceAtMost(width - 1)
                    val px = pixelAt(x, y)
                    argb[rowOffset + c] = px
                    lum[rowOffset + c] = luminance(px)
                }
            }
            return ComicPageGrid(width, height, safeStep, cols, rows, argb, lum)
        }

        fun luminance(color: Int): Int {
            val r = (color ushr 16) and 0xFF
            val g = (color ushr 8) and 0xFF
            val b = color and 0xFF
            return (r * 77 + g * 150 + b * 29) ushr 8
        }
    }
}
