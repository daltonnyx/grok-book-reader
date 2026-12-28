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

object ComicStampLayout {
    const val COVER_PAD_H_DP = 8f
    const val COVER_PAD_V_DP = 6f
    const val MAX_FONT_SP = 26f
    const val MIN_FONT_SP = 11f
    const val ABSOLUTE_MIN_FONT_SP = 9.5f
    const val LINE_SPACING = 1.05f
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

    fun fontCapPx(originalLineHeightPx: Float, density: Float): Float {
        val line = originalLineHeightPx.coerceAtLeast(1f)
        return min(line * 1.15f, MAX_FONT_SP * density)
    }

    fun fontFloorPx(originalLineHeightPx: Float, density: Float): Float {
        val line = originalLineHeightPx.coerceAtLeast(1f)
        return max(MIN_FONT_SP * density, line * 0.68f).coerceAtMost(fontCapPx(line, density))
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
        val cap = fontCapPx(line, density)
        val floor = fontFloorPx(line, density)
        val absoluteFloor = ABSOLUTE_MIN_FONT_SP * density
        val text = translatedText.trim().ifBlank { " " }

        val fittedInCover = largestFittingFont(text, cover, floor, cap)
        if (fittedInCover != null) {
            return ComicStampPlan(cover, fittedInCover, cover)
        }

        val expanded = expandWithinLimit(cover, screenWidth, screenHeight)
        val fittedInExpanded = largestFittingFont(text, expanded, floor, cap)
        if (fittedInExpanded != null) {
            return ComicStampPlan(expanded, fittedInExpanded, cover)
        }
        val shrunk = largestFittingFont(text, expanded, absoluteFloor, floor) ?: absoluteFloor
        return ComicStampPlan(expanded, shrunk, cover)
    }

    fun expandForText(
        bounds: ComicRect,
        sourceText: String,
        translatedText: String,
        screenWidth: Int,
        screenHeight: Int,
        paddingPx: Int,
    ): ComicRect = plan(
        bounds = bounds,
        translatedText = translatedText,
        originalLineHeightPx = bounds.height,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        padHPx = paddingPx,
        padVPx = paddingPx,
        density = 1f,
    ).box

    private fun expandWithinLimit(cover: ComicRect, screenWidth: Int, screenHeight: Int): ComicRect {
        val maxW = (cover.width * MAX_EXPAND).toInt().coerceAtLeast(cover.width)
        val maxH = (cover.height * MAX_EXPAND).toInt().coerceAtLeast(cover.height)
        val extraW = maxW - cover.width
        val extraH = maxH - cover.height
        return ComicRect(
            left = cover.left - extraW / 2,
            top = cover.top - extraH / 2,
            right = cover.left - extraW / 2 + maxW,
            bottom = cover.top - extraH / 2 + maxH,
        ).clamp(screenWidth, screenHeight).let { clamped ->
            ComicRect(
                left = min(clamped.left, cover.left),
                top = min(clamped.top, cover.top),
                right = max(clamped.right, cover.right),
                bottom = max(clamped.bottom, cover.bottom),
            ).clamp(screenWidth, screenHeight)
        }
    }

    private fun largestFittingFont(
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

    internal fun fits(text: String, box: ComicRect, fontPx: Float): Boolean {
        val inset = (fontPx * 0.35f).toInt().coerceAtLeast(2)
        val width = (box.width - inset * 2).coerceAtLeast(1)
        val height = (box.height - inset * 2).coerceAtLeast(1)
        val charWidth = (fontPx * 0.56f).coerceAtLeast(1f)
        val charsPerLine = (width / charWidth).toInt().coerceAtLeast(1)
        val lines = ceil(text.length.toFloat() / charsPerLine.toFloat()).toInt().coerceAtLeast(1)
        val needed = lines * fontPx * LINE_SPACING
        return needed <= height + 0.5f
    }
}
