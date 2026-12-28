package com.grokbookreader.app.comic

object ComicBubbleColorSampler {
    const val DARK_INK: Int = 0xFF1A1A1A.toInt()
    const val LIGHT_INK: Int = 0xFFF7F4EC.toInt()

    fun chooseColors(samples: IntArray): ComicBubbleColors {
        val background = dominantColor(samples)
        return ComicBubbleColors(
            backgroundColor = ComicStampLayout.opaque(background),
            textColor = textColorFor(background),
        )
    }

    fun textColorFor(background: Int): Int {
        return if (luminance(background) >= 150) DARK_INK else LIGHT_INK
    }

    fun luminance(color: Int): Int {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    fun dominantColor(samples: IntArray): Int {
        if (samples.isEmpty()) return 0xFFFFFFFF.toInt()
        val buckets = HashMap<Int, IntArray>()
        for (sample in samples) {
            val key = quantize(sample)
            val bucket = buckets.getOrPut(key) { intArrayOf(0, 0, 0, 0) }
            bucket[0] += (sample shr 16) and 0xFF
            bucket[1] += (sample shr 8) and 0xFF
            bucket[2] += sample and 0xFF
            bucket[3] += 1
        }
        val winner = buckets.maxBy { it.value[3] }.value
        val count = winner[3].coerceAtLeast(1)
        val r = winner[0] / count
        val g = winner[1] / count
        val b = winner[2] / count
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun sampleBounds(
        bounds: ComicRect,
        width: Int,
        height: Int,
        pixelAt: (Int, Int) -> Int,
    ): IntArray {
        if (width <= 0 || height <= 0) return IntArray(0)
        val samples = ArrayList<Int>(64)
        val inset = 2
        val left = (bounds.left + inset).coerceIn(0, width - 1)
        val top = (bounds.top + inset).coerceIn(0, height - 1)
        val right = (bounds.right - 1 - inset).coerceIn(left, width - 1)
        val bottom = (bounds.bottom - 1 - inset).coerceIn(top, height - 1)
        val stepX = ((right - left) / 6).coerceAtLeast(1)
        val stepY = ((bottom - top) / 6).coerceAtLeast(1)
        var x = left
        while (x <= right) {
            samples += pixelAt(x, top)
            samples += pixelAt(x, bottom)
            x += stepX
        }
        var y = top
        while (y <= bottom) {
            samples += pixelAt(left, y)
            samples += pixelAt(right, y)
            y += stepY
        }
        val midX = ((left + right) / 2).coerceIn(0, width - 1)
        val midY = ((top + bottom) / 2).coerceIn(0, height - 1)
        samples += pixelAt(midX, top)
        samples += pixelAt(midX, bottom)
        samples += pixelAt(left, midY)
        samples += pixelAt(right, midY)
        return samples.toIntArray()
    }

    private fun quantize(color: Int): Int {
        val r = ((color shr 16) and 0xFF) shr 4
        val g = ((color shr 8) and 0xFF) shr 4
        val b = (color and 0xFF) shr 4
        return (r shl 8) or (g shl 4) or b
    }
}
