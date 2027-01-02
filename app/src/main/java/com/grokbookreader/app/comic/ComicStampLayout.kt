package com.grokbookreader.app.comic

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class ComicStampPlan(
    val box: ComicRect,
    val fontSizePx: Float,
    val coverBox: ComicRect,
)

data class ComicOrientedFrame(
    val localBounds: ComicRect,
    val centerX: Float,
    val centerY: Float,
    val renderAngle: Float,
    val upright: Boolean,
)

/**
 * v83: font sizing, line-break balancing, and coordinate helpers for comic stamps.
 *
 * Font fill picks the largest font size in [READABLE_MIN_FONT_SP, fontCapPx] that fits the
 * stamp's inner box without mid-word breaks (falling back to mid-word breaks only at the floor).
 */
object ComicStampLayout {
    const val COVER_PAD_H_DP = 8f
    const val COVER_PAD_V_DP = 6f
    const val MAX_FONT_SP = 30f
    const val MAX_FONT_HARD_SP = 44f
    const val READABLE_MIN_FONT_SP = 7f
    const val LINE_SPACING = 1.05f
    /** v84: conservative average glyph width (fraction of font size) so the JVM estimate stays below StaticLayout. */
    const val CONSERVATIVE_CHAR_WIDTH = 0.80f
    /** v84: conservative line height (fraction of font size) versus StaticLayout font metrics. */
    const val CONSERVATIVE_LINE_HEIGHT = 1.45f
    const val MAX_EXPAND = 1.25f

    fun opaque(color: Int): Int = color or 0xFF000000.toInt()

    fun alpha(color: Int): Int = (color ushr 24) and 0xFF

    fun backgroundAlpha(opacity: Float): Int {
        val safe = opacity.coerceIn(0.30f, 1.0f)
        return kotlin.math.round(safe * 255f).toInt().coerceIn(0, 255)
    }

    fun withBackgroundOpacity(color: Int, opacity: Float): Int {
        val rgb = opaque(color) and 0x00FFFFFF
        return (backgroundAlpha(opacity) shl 24) or rgb
    }

    fun toViewCoords(bounds: ComicRect, viewOriginX: Int, viewOriginY: Int): ComicRect = ComicRect(
        left = bounds.left - viewOriginX,
        top = bounds.top - viewOriginY,
        right = bounds.right - viewOriginX,
        bottom = bounds.bottom - viewOriginY,
    )

    fun isUprightAngle(angleDegrees: Float): Boolean =
        abs(ComicTextOrientation.normalizeAngle(angleDegrees)) < ComicTextOrientation.UPRIGHT_MAX_DEGREES

    fun renderAngle(angleDegrees: Float): Float {
        val angle = ComicTextOrientation.normalizeAngle(angleDegrees)
        if (abs(abs(angle) - 90f) <= 0.51f) return if (angle >= 0f) 90f else -90f
        return when {
            angle > 90f -> angle - 180f
            angle < -90f -> angle + 180f
            else -> angle
        }
    }

    fun orientedFrame(
        bounds: ComicRect,
        angleDegrees: Float,
        originalLineHeightPx: Int,
        sourceText: String,
    ): ComicOrientedFrame {
        val resolved = ComicTextOrientation.resolvedAngle(sourceText, bounds, angleDegrees)
        val centerX = (bounds.left + bounds.right) / 2f
        val centerY = (bounds.top + bounds.bottom) / 2f
        if (!ComicStampGeometry.allowRotation(sourceText, bounds, angleDegrees)) {
            return ComicOrientedFrame(bounds, centerX, centerY, 0f, upright = true)
        }
        if (isUprightAngle(resolved) && !ComicTextOrientation.isRotatedLatinBanner(sourceText, bounds, angleDegrees)) {
            return ComicOrientedFrame(bounds, centerX, centerY, 0f, upright = true)
        }
        val (localW, localH) = localOrientedSize(bounds, resolved, originalLineHeightPx, sourceText)
        return ComicOrientedFrame(
            localBounds = ComicRect(0, 0, localW.coerceAtLeast(1), localH.coerceAtLeast(1)),
            centerX = centerX,
            centerY = centerY,
            renderAngle = renderAngle(resolved),
            upright = false,
        )
    }

    fun localOrientedSize(
        bounds: ComicRect,
        angleDegrees: Float,
        originalLineHeightPx: Int,
        sourceText: String,
    ): Pair<Int, Int> {
        val resolved = ComicTextOrientation.resolvedAngle(sourceText, bounds, angleDegrees)
        if (ComicTextOrientation.isNearVertical(resolved) ||
            ComicTextOrientation.isRotatedLatinBanner(sourceText, bounds, angleDegrees)
        ) {
            return bounds.height.coerceAtLeast(1) to bounds.width.coerceAtLeast(1)
        }
        val line = originalLineHeightPx.takeIf { it > 0 }
            ?: ComicTextOrientation.glyphThicknessPx(sourceText, bounds, angleDegrees)
        val estimatedLines = sourceText.lineSequence().count { it.isNotBlank() }.coerceAtLeast(1)
        val localH = (line * estimatedLines).coerceAtLeast(line)
        val radians = Math.toRadians(resolved.toDouble())
        val cosine = abs(cos(radians)).coerceAtLeast(0.20)
        val sine = abs(sin(radians))
        val projected = ((bounds.width - localH * sine) / cosine).toInt()
        val major = max(bounds.width, bounds.height)
        val localW = projected.coerceIn(line, major)
        return localW to localH
    }

    fun coverBox(
        bounds: ComicRect,
        padHPx: Int,
        padVPx: Int,
        screenWidth: Int,
        screenHeight: Int,
    ): ComicRect = ComicRect(
        left = bounds.left - padHPx,
        top = bounds.top - padVPx,
        right = bounds.right + padHPx,
        bottom = bounds.bottom + padVPx,
    ).clamp(screenWidth, screenHeight)

    /**
     * v83 sensible maximum font size: up to 1.5x the original glyph height or 30sp (whichever is
     * larger), capped at 44sp so a huge SFX or short line in a big bubble stays readable.
     */
    fun fontCapPx(originalLineHeightPx: Float, density: Float): Float {
        val line = originalLineHeightPx.coerceAtLeast(1f)
        val d = density.coerceAtLeast(0.5f)
        return max(line * 1.5f, MAX_FONT_SP * d).coerceAtMost(MAX_FONT_HARD_SP * d)
    }

    fun insetPx(fontPx: Float): Int = (fontPx * 0.28f).toInt().coerceAtLeast(2)

    /** Chooses the largest font size in [7sp, fontCapPx] that fits [box] (JVM conservative estimator). */
    fun fitFont(
        text: String,
        box: ComicRect,
        originalLineHeightPx: Float,
        density: Float,
    ): Float {
        val d = density.coerceAtLeast(0.5f)
        val floor = READABLE_MIN_FONT_SP * d
        val cap = fontCapPx(originalLineHeightPx, d).coerceAtLeast(floor)
        val clean = text.trim().ifBlank { " " }
        largestFittingFont(clean, box, floor, cap)?.let { return it }
        // Fallback: allow mid-word breaks if a single very long word exceeds box width even at 7sp.
        if (fitsAllowingMidWord(clean, box, floor)) {
            var low = floor
            var high = cap
            repeat(10) {
                val mid = (low + high) / 2f
                if (fitsAllowingMidWord(clean, box, mid)) low = mid else high = mid
            }
            return low
        }
        return floor
    }

    fun plan(
        bounds: ComicRect,
        translatedText: String,
        originalLineHeightPx: Int,
        screenWidth: Int,
        screenHeight: Int,
        padHPx: Int,
        padVPx: Int,
        density: Float,
    ): ComicStampPlan {
        val cover = coverBox(bounds, padHPx, padVPx, screenWidth, screenHeight)
        val line = originalLineHeightPx.takeIf { it > 0 }?.toFloat()
            ?: bounds.height.toFloat().coerceAtLeast(1f)
        val fontSize = fitFont(translatedText, cover, line, density)
        return ComicStampPlan(cover, fontSize, cover)
    }

    internal fun largestFittingFont(
        text: String,
        box: ComicRect,
        minPx: Float,
        maxPx: Float,
    ): Float? {
        if (maxPx < minPx) return null
        if (!fits(text, box, minPx)) return null
        var low = minPx
        var high = maxPx
        repeat(10) {
            val mid = (low + high) / 2f
            if (fits(text, box, mid)) low = mid else high = mid
        }
        return low
    }

    internal fun fitsAllowingMidWord(text: String, box: ComicRect, fontPx: Float): Boolean {
        val inset = insetPx(fontPx)
        val width = (box.width - inset * 2).coerceAtLeast(1)
        val height = (box.height - inset * 2).coerceAtLeast(1)
        val charWidth = (fontPx * CONSERVATIVE_CHAR_WIDTH).coerceAtLeast(1f)
        val charsPerLine = (width / charWidth).toInt().coerceAtLeast(1)
        val compact = text.trim().replace(Regex("\\s+"), " ")
        val lines = ((compact.length + charsPerLine - 1) / charsPerLine).coerceAtLeast(1)
        val needed = lines * fontPx * CONSERVATIVE_LINE_HEIGHT
        return needed <= height + 0.5f
    }

    internal fun fits(text: String, box: ComicRect, fontPx: Float): Boolean {
        val inset = insetPx(fontPx)
        val width = (box.width - inset * 2).coerceAtLeast(1)
        val height = (box.height - inset * 2).coerceAtLeast(1)
        val charWidth = (fontPx * CONSERVATIVE_CHAR_WIDTH).coerceAtLeast(1f)
        val charsPerLine = (width / charWidth).toInt().coerceAtLeast(1)
        val longestWord = text.split(Regex("\\s+")).maxOfOrNull { it.length } ?: 0
        if (longestWord > charsPerLine) return false
        val lines = balanceLines(text, charsPerLine).size
        val needed = lines * fontPx * CONSERVATIVE_LINE_HEIGHT
        return needed <= height + 0.5f
    }

    /**
     * Wraps [text] to [charsPerLine] and balances the last two lines so a single orphan word is
     * pulled together with the preceding word whenever it fits without adding a line.
     */
    fun balanceLines(text: String, charsPerLine: Int): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return listOf("")
        val limit = charsPerLine.coerceAtLeast(1)
        val out = mutableListOf<String>()
        for (paragraph in trimmed.split('\n')) {
            val words = paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                out += ""
                continue
            }
            val paraLines = mutableListOf<MutableList<String>>()
            var cur = mutableListOf<String>()
            var curLen = 0
            for (word in words) {
                if (cur.isEmpty()) {
                    if (word.length <= limit) {
                        cur += word
                        curLen = word.length
                    } else {
                        var idx = 0
                        while (idx < word.length) {
                            val end = min(idx + limit, word.length)
                            val part = word.substring(idx, end)
                            if (end < word.length) {
                                paraLines += mutableListOf(part)
                            } else {
                                cur = mutableListOf(part)
                                curLen = part.length
                            }
                            idx = end
                        }
                    }
                } else if (curLen + 1 + word.length <= limit) {
                    cur += word
                    curLen += 1 + word.length
                } else {
                    paraLines += cur
                    cur = mutableListOf(word)
                    curLen = word.length
                }
            }
            if (cur.isNotEmpty()) paraLines += cur

            // Avoid a single orphan word on the last line when pulling one word down fits.
            if (paraLines.size >= 2) {
                val prev = paraLines[paraLines.lastIndex - 1]
                val last = paraLines.last()
                if (last.size == 1 && prev.size >= 2) {
                    val moved = prev.last()
                    val combinedLen = moved.length + 1 + last[0].length
                    if (combinedLen <= limit) {
                        prev.removeAt(prev.lastIndex)
                        last.add(0, moved)
                    }
                }
            }
            for (line in paraLines) out += line.joinToString(" ")
        }
        return out.ifEmpty { listOf("") }
    }
}
