package com.grokbookreader.app.comic

import kotlin.math.abs
import kotlin.math.min

object ComicTextOrientation {
    const val UPRIGHT_MAX_DEGREES = 10f
    const val MERGE_ANGLE_LIMIT = 25f
    const val VERTICAL_MIN_DEGREES = 55f
    const val VERTICAL_MAX_DEGREES = 125f

    fun normalizeAngle(angleDegrees: Float): Float {
        var angle = angleDegrees
        while (angle > 180f) angle -= 360f
        while (angle < -180f) angle += 360f
        return angle
    }

    fun angleDiff(a: Float, b: Float): Float {
        val delta = abs(normalizeAngle(a) - normalizeAngle(b))
        return min(delta, 360f - delta)
    }

    fun isMostlyCjk(text: String): Boolean {
        val glyphs = text.filter { it.isLetterOrDigit() }
        if (glyphs.isEmpty()) return false
        val cjk = glyphs.count { isCjk(it) }
        return cjk * 2 >= glyphs.length
    }

    fun isNearVertical(angleDegrees: Float): Boolean {
        val absolute = abs(normalizeAngle(angleDegrees))
        return absolute in VERTICAL_MIN_DEGREES..VERTICAL_MAX_DEGREES
    }

    fun isRotatedLatinBanner(text: String, bounds: ComicRect, angleDegrees: Float): Boolean {
        if (isNearVertical(angleDegrees)) return true
        return bounds.height > bounds.width * 2.5f &&
            text.trim().length >= 6 &&
            !isMostlyCjk(text)
    }

    fun resolvedAngle(text: String, bounds: ComicRect, angleDegrees: Float): Float {
        val normalized = normalizeAngle(angleDegrees)
        if (abs(normalized) >= UPRIGHT_MAX_DEGREES) return normalized
        if (isRotatedLatinBanner(text, bounds, normalized)) return 90f
        return normalized
    }

    fun resolvedAngle(block: ComicOcrBlock): Float =
        resolvedAngle(block.text, block.bounds, block.angleDegrees)

    fun glyphThicknessPx(text: String, bounds: ComicRect, angleDegrees: Float): Int {
        val angle = resolvedAngle(text, bounds, angleDegrees)
        return if (isNearVertical(angle) || isRotatedLatinBanner(text, bounds, angleDegrees)) {
            bounds.width.coerceAtLeast(1)
        } else {
            bounds.height.coerceAtLeast(1)
        }
    }

    fun glyphThicknessPx(block: ComicOcrBlock): Int =
        glyphThicknessPx(block.text, block.bounds, block.angleDegrees)

    fun textRunLengthPx(text: String, bounds: ComicRect, angleDegrees: Float): Int {
        val angle = resolvedAngle(text, bounds, angleDegrees)
        return if (isNearVertical(angle) || isRotatedLatinBanner(text, bounds, angleDegrees)) {
            bounds.height.coerceAtLeast(1)
        } else {
            bounds.width.coerceAtLeast(1)
        }
    }

    fun isCjkVerticalColumn(block: ComicOcrBlock): Boolean =
        isMostlyCjk(block.text) &&
            block.bounds.height > block.bounds.width * 1.25f &&
            !isNearVertical(resolvedAngle(block))

    fun isCjk(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
            block == Character.UnicodeBlock.HANGUL_JAMO ||
            block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
    }
}
