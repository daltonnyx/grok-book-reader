package com.grokbookreader.app.comic

import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object ComicVisionImage {
    const val MAX_EDGE_PX = 1280
    const val JPEG_QUALITY = 78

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

    private fun downscale(bitmap: Bitmap): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= MAX_EDGE_PX) return bitmap
        val scale = MAX_EDGE_PX.toFloat() / longest.toFloat()
        val width = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }
}
