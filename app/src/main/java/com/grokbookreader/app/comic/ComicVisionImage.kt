package com.grokbookreader.app.comic

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object ComicVisionImage {
    const val MAX_EDGE_PX = 1024
    const val JPEG_QUALITY = 75

    fun toDataUri(bitmap: Bitmap): String {
        val scaled = downscale(bitmap)
        try {
            val bytes = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, bytes)
            val encoded = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
            return "data:image/jpeg;base64,$encoded"
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    /** Target size for a Vision image: long side at most [MAX_EDGE_PX], never upscaled. */
    fun targetSize(width: Int, height: Int): Pair<Int, Int> {
        val longest = max(width, height)
        if (longest <= MAX_EDGE_PX) return width to height
        val scale = MAX_EDGE_PX.toFloat() / longest.toFloat()
        return (width * scale).roundToInt().coerceAtLeast(1) to (height * scale).roundToInt().coerceAtLeast(1)
    }

    private fun downscale(bitmap: Bitmap): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= MAX_EDGE_PX) return bitmap
        val scale = MAX_EDGE_PX.toFloat() / longest.toFloat()
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }
}
