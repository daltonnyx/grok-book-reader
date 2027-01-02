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

    val area: Int get() = width * height

    fun intersectionArea(other: ComicRect): Int {
        val overlapW = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0)
        val overlapH = (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0)
        return overlapW * overlapH
    }

    fun iou(other: ComicRect): Float {
        val intersection = intersectionArea(other)
        if (intersection <= 0) return 0f
        val union = area + other.area - intersection
        if (union <= 0) return 0f
        return intersection.toFloat() / union.toFloat()
    }

    fun containsPoint(x: Int, y: Int): Boolean =
        x in left until right && y in top until bottom

    fun mostlyContains(other: ComicRect, threshold: Float = 0.80f): Boolean {
        val smaller = minOf(area, other.area)
        if (smaller <= 0) return false
        return intersectionArea(other).toFloat() / smaller.toFloat() >= threshold
    }
}

data class ComicOcrBlock(
    val text: String,
    val bounds: ComicRect,
    val angleDegrees: Float = 0f,
)

data class ComicBubble(
    val id: Int,
    val sourceText: String,
    val boundsPx: ComicRect,
    val originalLineHeightPx: Int = 0,
    val angleDegrees: Float = 0f,
    /** v75: OCR line boxes that make up this bubble group (debug overlay and bubble seeds). */
    val lineBoxesPx: List<ComicRect> = emptyList(),
)

data class ComicStamp(
    val id: Int,
    val sourceText: String,
    val translatedText: String,
    val boundsPx: ComicRect,
    val backgroundColor: Int,
    val textColor: Int,
    val originalLineHeightPx: Int = 0,
    val angleDegrees: Float = 0f,
    /** v54: who speaks this bubble and who is addressed ("" when not returned). */
    val speaker: String = "",
    val listener: String = "",
    val speakerConfidence: Double? = null,
    /** v75: placement path used (bubble / fallback / legacy / extra) and debug geometry. Not persisted. */
    val placementPath: String = "",
    val ocrUnionPx: ComicRect? = null,
    val bubbleRegionPx: ComicRect? = null,
    val inscribedPx: ComicRect? = null,
    /** v76: rectangle the translation is laid out in. Debug overlay draws it in yellow. */
    val layoutRectPx: ComicRect? = null,
)

data class ComicBubbleColors(
    val backgroundColor: Int,
    val textColor: Int,
)
