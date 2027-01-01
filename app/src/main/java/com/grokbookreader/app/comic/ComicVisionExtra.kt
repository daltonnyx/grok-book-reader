package com.grokbookreader.app.comic

import kotlin.math.roundToInt

data class ComicVisionExtra(
    val boxNorm: ComicRect,
    val source: String,
    val translation: String,
    val speaker: String = "",
    val listener: String = "",
    val speakerConfidence: Double? = null,
)

data class ComicBubbleSpeaker(
    val speaker: String = "",
    val listener: String = "",
    val confidence: Double? = null,
)

data class ComicAppearanceUpdate(
    val name: String,
    val appearance: String,
)

data class ComicTranslationResult(
    val translations: Map<Int, String>,
    val extraBubbles: List<ComicVisionExtra> = emptyList(),
    /** True when the model reported the screenshot is not a comic/manga page. */
    val nonComicScreen: Boolean = false,
    /** v54: speaker/listener per bubble id. */
    val speakers: Map<Int, ComicBubbleSpeaker> = emptyMap(),
    /** v54: appearance notes proposed by the Vision request. */
    val appearanceUpdates: List<ComicAppearanceUpdate> = emptyList(),
    /** v60: scene reported by the same Vision/translation response. */
    val scene: com.grokbookreader.app.translation.SceneContext? = null,
    /** v62: returned bubble items with their raw id label and echoed source snippet. */
    val items: List<ComicReturnedItem> = emptyList(),
    val bubbleNames: Map<Int, List<String>> = emptyMap(),
)

data class ComicReturnedItem(
    val rawId: String,
    val translation: String,
    val echo: String = "",
    val speaker: ComicBubbleSpeaker? = null,
    val names: List<String> = emptyList(),
)

object ComicVisionExtraMapper {
    const val MIN_BOX_PX = 12
    const val MAX_PAGE_AREA_FRACTION = 0.45f
    const val OVERLAP_IOU = 0.25f
    const val NORM_MAX = 1000

    fun toCropPixels(norm: ComicRect, cropWidth: Int, cropHeight: Int): ComicRect {
        val width = cropWidth.coerceAtLeast(1)
        val height = cropHeight.coerceAtLeast(1)
        return ComicRect(
            left = mapNorm(norm.left, width),
            top = mapNorm(norm.top, height),
            right = mapNorm(norm.right, width),
            bottom = mapNorm(norm.bottom, height),
        )
    }

    fun toFullBitmap(cropPixels: ComicRect, cropLeft: Int, cropTop: Int): ComicRect =
        cropPixels.offset(cropLeft, cropTop)

    fun isAcceptable(
        rect: ComicRect,
        pageWidth: Int,
        pageHeight: Int,
        existing: List<ComicRect>,
    ): Boolean {
        if (rect.left >= rect.right || rect.top >= rect.bottom) return false
        if (rect.width < MIN_BOX_PX || rect.height < MIN_BOX_PX) return false
        val pageArea = pageWidth.toLong() * pageHeight.toLong()
        if (pageArea > 0L && rect.area.toFloat() / pageArea.toFloat() > MAX_PAGE_AREA_FRACTION) return false
        existing.forEach { bubble ->
            if (rect.iou(bubble) >= OVERLAP_IOU) return false
            if (bubble.containsPoint(rect.centerX, rect.centerY)) return false
        }
        return true
    }

    fun estimateLineHeightPx(bounds: ComicRect, source: String): Int {
        val lines = source.lineSequence().count { it.isNotBlank() }.coerceAtLeast(1)
        return (bounds.height / lines).coerceAtLeast(MIN_BOX_PX)
    }

    fun acceptedExtras(
        extras: List<ComicVisionExtra>,
        cropLeft: Int,
        cropTop: Int,
        cropWidth: Int,
        cropHeight: Int,
        existingBubbles: List<ComicRect>,
    ): List<Pair<ComicVisionExtra, ComicRect>> {
        val accepted = mutableListOf<Pair<ComicVisionExtra, ComicRect>>()
        val occupied = existingBubbles.toMutableList()
        extras.forEach { extra ->
            if (extra.translation.isBlank()) return@forEach
            val cropPixels = toCropPixels(extra.boxNorm, cropWidth, cropHeight)
            val full = toFullBitmap(cropPixels, cropLeft, cropTop)
            if (!isAcceptable(full, cropWidth, cropHeight, occupied)) return@forEach
            accepted += extra to full
            occupied += full
        }
        return accepted
    }

    private fun mapNorm(value: Int, size: Int): Int =
        ((value.coerceIn(0, NORM_MAX) / NORM_MAX.toFloat()) * size).roundToInt()
}
