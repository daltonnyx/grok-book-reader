package com.grokbookreader.app.comic

import android.graphics.Bitmap

object ComicBitmapSampler {
    fun colorsFor(bitmap: Bitmap, bounds: ComicRect): ComicBubbleColors {
        val samples = ComicBubbleColorSampler.sampleBounds(
            bounds = bounds,
            width = bitmap.width,
            height = bitmap.height,
        ) { x, y -> bitmap.getPixel(x, y) }
        return ComicBubbleColorSampler.chooseColors(samples)
    }
}
