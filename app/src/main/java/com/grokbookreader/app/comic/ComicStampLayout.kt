package com.grokbookreader.app.comic

object ComicStampLayout {
    fun expandForText(
        bounds: ComicRect,
        sourceText: String,
        translatedText: String,
        screenWidth: Int,
        screenHeight: Int,
        paddingPx: Int,
    ): ComicRect {
        val padded = bounds.inflate(paddingPx, paddingPx)
        val sourceLen = sourceText.trim().length.coerceAtLeast(1)
        val translatedLen = translatedText.trim().length.coerceAtLeast(1)
        val ratio = translatedLen.toFloat() / sourceLen.toFloat()
        if (ratio <= 1.15f) return padded.clamp(screenWidth, screenHeight)
        val extra = ((ratio - 1f).coerceAtMost(0.8f) * 0.5f)
        val growX = (padded.width * extra * 0.35f).toInt()
        val growY = (padded.height * extra).toInt().coerceAtLeast(paddingPx)
        return ComicRect(
            left = padded.left - growX,
            top = padded.top - growY / 3,
            right = padded.right + growX,
            bottom = padded.bottom + growY,
        ).clamp(screenWidth, screenHeight)
    }
}
