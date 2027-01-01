package com.grokbookreader.app.comic

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * v69: stamp geometry guards.
 * Horizontal Latin source text must get a horizontal stamp. A Latin bubble whose box is
 * far too narrow for its text (a clipped sliver) is widened to fit the text.
 */
object ComicStampGeometry {
    const val NARROW_RATIO = 1.6f

    fun isLatin(text: String): Boolean {
        val glyphs = text.filter { it.isLetterOrDigit() }
        if (glyphs.isEmpty()) return false
        return glyphs.none { ComicTextOrientation.isCjk(it) }
    }

    /** True when a stamp for [sourceText] may be drawn rotated or vertical. */
    fun allowRotation(sourceText: String, bounds: ComicRect, angleDegrees: Float): Boolean {
        if (isLatin(sourceText)) return false
        if (!ComicTextOrientation.isMostlyCjk(sourceText)) return false
        val angle = ComicTextOrientation.normalizeAngle(angleDegrees)
        return ComicTextOrientation.isNearVertical(angle) ||
            ComicTextOrientation.isCjkVerticalColumn(ComicOcrBlock(sourceText, bounds, angleDegrees))
    }

    fun isTranslatorNote(text: String): Boolean {
        val t = text.trim().trimStart('*', '＊', '※').trim()
        return Regex("(?i)^(tl|t/l|tn|translator'?s?)\\s*note\\b").containsMatchIn(t) ||
            Regex("(?i)^note\\s*:").containsMatchIn(t)
    }

    fun isVoiceNote(source: String, translation: String): Boolean {
        val s = (source + " " + translation).lowercase()
        val patterns = listOf(
            "deep voice", "low voice", "in a low voice", "whisper", "voice:",
            "giọng trầm", "giọng nhỏ", "thì thầm", "nói nhỏ",
        )
        val short = translation.trim().length <= 24 && source.trim().length <= 32
        return short && patterns.any { it in s }
    }

    /**
     * Widen a Latin bubble box that is too narrow for its text.
     * Keeps the box centre when possible and clamps to the page.
     */
    fun repairLatinBox(sourceText: String, bounds: ComicRect, lineHeightPx: Int, pageWidth: Int): ComicRect {
        if (!isLatin(sourceText)) return bounds
        val text = sourceText.trim()
        if (text.length < 6) return bounds
        val narrow = bounds.height > bounds.width * NARROW_RATIO
        val line = when {
            lineHeightPx > 0 && !narrow -> lineHeightPx
            narrow -> bounds.width.coerceAtLeast(8)
            else -> bounds.height.coerceAtLeast(8)
        }
        val chars = text.count { !it.isWhitespace() }
        val lines = if (narrow) {
            max(1, (bounds.height.toFloat() / line).roundToInt())
        } else {
            max(1, (bounds.height.toFloat() / line.coerceAtLeast(1)).roundToInt())
        }
        val charsPerLine = max(1, chars / lines)
        val estimatedWidth = (charsPerLine * line * 0.62f).roundToInt()
        val tooSmall = bounds.width < estimatedWidth * 0.55f
        if (!narrow && !tooSmall) return bounds
        val targetWidth = max(bounds.width, estimatedWidth).coerceAtMost(pageWidth.coerceAtLeast(bounds.width))
        if (targetWidth <= bounds.width) return bounds
        val extra = targetWidth - bounds.width
        var left = bounds.left - extra / 2
        var right = left + targetWidth
        if (left < 0) {
            right -= left
            left = 0
        }
        if (right > pageWidth) {
            val shift = right - pageWidth
            left = (left - shift).coerceAtLeast(0)
            right = pageWidth
        }
        return bounds.copy(left = left, right = right)
    }
}
