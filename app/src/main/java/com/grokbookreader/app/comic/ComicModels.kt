package com.grokbookreader.app.comic

data class ComicRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2

    fun union(other: ComicRect): ComicRect = ComicRect(
        left = minOf(left, other.left),
        top = minOf(top, other.top),
        right = maxOf(right, other.right),
        bottom = maxOf(bottom, other.bottom),
    )

    fun offset(dx: Int, dy: Int): ComicRect = ComicRect(left + dx, top + dy, right + dx, bottom + dy)

    fun inflate(dx: Int, dy: Int): ComicRect = ComicRect(left - dx, top - dy, right + dx, bottom + dy)

    fun clamp(screenWidth: Int, screenHeight: Int): ComicRect {
        val l = left.coerceIn(0, (screenWidth - 1).coerceAtLeast(0))
        val t = top.coerceIn(0, (screenHeight - 1).coerceAtLeast(0))
        val r = right.coerceIn(l + 1, screenWidth.coerceAtLeast(l + 1))
        val b = bottom.coerceIn(t + 1, screenHeight.coerceAtLeast(t + 1))
        return ComicRect(l, t, r, b)
    }
}

data class ComicOcrBlock(
    val text: String,
    val bounds: ComicRect,
)

data class ComicBubble(
    val id: Int,
    val sourceText: String,
    val boundsPx: ComicRect,
    val originalLineHeightPx: Int = 0,
)

data class ComicStamp(
    val id: Int,
    val sourceText: String,
    val translatedText: String,
    val boundsPx: ComicRect,
    val backgroundColor: Int,
    val textColor: Int,
    val originalLineHeightPx: Int = 0,
)

data class ComicBubbleColors(
    val backgroundColor: Int,
    val textColor: Int,
)
