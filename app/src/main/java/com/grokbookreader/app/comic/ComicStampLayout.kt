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
    /** v77: readable floor used when shrinking text into the OCR box. */
    const val READABLE_MIN_FONT_SP = 7f
    const val LINE_SPACING = 1.05f
    const val MAX_EXPAND = 1.25f

    private const val OVERLAP_PASSES = 8
    private const val MIN_TRIMMED_DIM_PX = 24
    private const val MIN_NUDGE_CAP_PX = 24
    private const val MAX_NUDGE_FRACTION = 0.35f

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
        // v69: never rotate a stamp unless the source is vertical CJK. Latin stays horizontal.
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

        // v64: a stamp never grows beyond its own bubble box plus the small cover padding; shrink the font instead.
        val expanded = cover
        val fittedInExpanded = largestFittingFont(text, expanded, floor, cap)
        if (fittedInExpanded != null) {
            return ComicStampPlan(expanded, fittedInExpanded, cover)
        }
        val shrunk = largestFittingFont(text, expanded, absoluteFloor, floor) ?: absoluteFloor
        return ComicStampPlan(expanded, shrunk, cover)
    }

    fun resolveOverlaps(
        plans: List<ComicStampPlan>,
        screenWidth: Int,
        screenHeight: Int,
        gapPx: Int = 4,
    ): List<ComicStampPlan> = resolveOverlaps(
        plans = plans,
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        gapPx = gapPx,
        texts = null,
        density = 1f,
    )

    fun resolveOverlaps(
        plans: List<ComicStampPlan>,
        screenWidth: Int,
        screenHeight: Int,
        gapPx: Int = 4,
        texts: List<String>?,
        density: Float,
    ): List<ComicStampPlan> {
        if (plans.size <= 1) return plans
        val safeGap = gapPx.coerceAtLeast(0)
        val origBoxes = plans.map { it.box }
        val boxes = origBoxes.toMutableList()
        val maxNudgeX = IntArray(plans.size) { i ->
            max(MIN_NUDGE_CAP_PX, (origBoxes[i].width * MAX_NUDGE_FRACTION).toInt())
        }
        val maxNudgeY = IntArray(plans.size) { i ->
            max(MIN_NUDGE_CAP_PX, (origBoxes[i].height * MAX_NUDGE_FRACTION).toInt())
        }

        for (pass in 0 until OVERLAP_PASSES) {
            var changed = false
            for (i in 0 until boxes.size) {
                for (j in i + 1 until boxes.size) {
                    val a = boxes[i]
                    val b = boxes[j]
                    val overlapX = min(a.right, b.right) - max(a.left, b.left) + safeGap
                    val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top) + safeGap
                    if (overlapX <= 0 || overlapY <= 0) continue

                    if (overlapX <= overlapY) {
                        val (leftIdx, rightIdx) = when {
                            a.centerX < b.centerX -> i to j
                            a.centerX > b.centerX -> j to i
                            a.left <= b.left -> i to j
                            else -> j to i
                        }
                        var leftBox = boxes[leftIdx]
                        var rightBox = boxes[rightIdx]

                        val leftDisp = leftBox.centerX - origBoxes[leftIdx].centerX
                        val rightDisp = rightBox.centerX - origBoxes[rightIdx].centerX
                        val availLeft = min(
                            leftBox.left.coerceAtLeast(0),
                            (maxNudgeX[leftIdx] + leftDisp).coerceAtLeast(0),
                        )
                        val availRight = min(
                            (screenWidth - rightBox.right).coerceAtLeast(0),
                            (maxNudgeX[rightIdx] - rightDisp).coerceAtLeast(0),
                        )

                        val wantLeft = overlapX / 2
                        val wantRight = overlapX - wantLeft
                        var moveLeft = min(wantLeft, availLeft)
                        var moveRight = min(wantRight, availRight)
                        var remaining = overlapX - moveLeft - moveRight
                        if (remaining > 0 && availRight > moveRight) {
                            val extra = min(remaining, availRight - moveRight)
                            moveRight += extra
                            remaining -= extra
                        }
                        if (remaining > 0 && availLeft > moveLeft) {
                            val extra = min(remaining, availLeft - moveLeft)
                            moveLeft += extra
                            remaining -= extra
                        }

                        if (moveLeft > 0) {
                            leftBox = leftBox.offset(-moveLeft, 0)
                            changed = true
                        }
                        if (moveRight > 0) {
                            rightBox = rightBox.offset(moveRight, 0)
                            changed = true
                        }

                        if (remaining > 0) {
                            val minWLeft = min(MIN_TRIMMED_DIM_PX, leftBox.width)
                            val minWRight = min(MIN_TRIMMED_DIM_PX, rightBox.width)
                            val canTrimLeft = (leftBox.width - minWLeft).coerceAtLeast(0)
                            val canTrimRight = (rightBox.width - minWRight).coerceAtLeast(0)
                            var trimLeft = min(remaining / 2, canTrimLeft)
                            var trimRight = min(remaining - trimLeft, canTrimRight)
                            var trimRem = remaining - trimLeft - trimRight
                            if (trimRem > 0 && canTrimLeft > trimLeft) {
                                val extra = min(trimRem, canTrimLeft - trimLeft)
                                trimLeft += extra
                                trimRem -= extra
                            }
                            if (trimRem > 0 && canTrimRight > trimRight) {
                                val extra = min(trimRem, canTrimRight - trimRight)
                                trimRight += extra
                            }
                            if (trimLeft > 0) {
                                leftBox = leftBox.copy(right = leftBox.right - trimLeft)
                                changed = true
                            }
                            if (trimRight > 0) {
                                rightBox = rightBox.copy(left = rightBox.left + trimRight)
                                changed = true
                            }
                        }

                        boxes[leftIdx] = leftBox
                        boxes[rightIdx] = rightBox
                    } else {
                        val (topIdx, bottomIdx) = when {
                            a.centerY < b.centerY -> i to j
                            a.centerY > b.centerY -> j to i
                            a.top <= b.top -> i to j
                            else -> j to i
                        }
                        var topBox = boxes[topIdx]
                        var bottomBox = boxes[bottomIdx]

                        val topDisp = topBox.centerY - origBoxes[topIdx].centerY
                        val bottomDisp = bottomBox.centerY - origBoxes[bottomIdx].centerY
                        val availTop = min(
                            topBox.top.coerceAtLeast(0),
                            (maxNudgeY[topIdx] + topDisp).coerceAtLeast(0),
                        )
                        val availBottom = min(
                            (screenHeight - bottomBox.bottom).coerceAtLeast(0),
                            (maxNudgeY[bottomIdx] - bottomDisp).coerceAtLeast(0),
                        )

                        val wantTop = overlapY / 2
                        val wantBottom = overlapY - wantTop
                        var moveTop = min(wantTop, availTop)
                        var moveBottom = min(wantBottom, availBottom)
                        var remaining = overlapY - moveTop - moveBottom
                        if (remaining > 0 && availBottom > moveBottom) {
                            val extra = min(remaining, availBottom - moveBottom)
                            moveBottom += extra
                            remaining -= extra
                        }
                        if (remaining > 0 && availTop > moveTop) {
                            val extra = min(remaining, availTop - moveTop)
                            moveTop += extra
                            remaining -= extra
                        }

                        if (moveTop > 0) {
                            topBox = topBox.offset(0, -moveTop)
                            changed = true
                        }
                        if (moveBottom > 0) {
                            bottomBox = bottomBox.offset(0, moveBottom)
                            changed = true
                        }

                        if (remaining > 0) {
                            val minHTop = min(MIN_TRIMMED_DIM_PX, topBox.height)
                            val minHBottom = min(MIN_TRIMMED_DIM_PX, bottomBox.height)
                            val canTrimTop = (topBox.height - minHTop).coerceAtLeast(0)
                            val canTrimBottom = (bottomBox.height - minHBottom).coerceAtLeast(0)
                            var trimTop = min(remaining / 2, canTrimTop)
                            var trimBottom = min(remaining - trimTop, canTrimBottom)
                            var trimRem = remaining - trimTop - trimBottom
                            if (trimRem > 0 && canTrimTop > trimTop) {
                                val extra = min(trimRem, canTrimTop - trimTop)
                                trimTop += extra
                                trimRem -= extra
                            }
                            if (trimRem > 0 && canTrimBottom > trimBottom) {
                                val extra = min(trimRem, canTrimBottom - trimBottom)
                                trimBottom += extra
                            }
                            if (trimTop > 0) {
                                topBox = topBox.copy(bottom = topBox.bottom - trimTop)
                                changed = true
                            }
                            if (trimBottom > 0) {
                                bottomBox = bottomBox.copy(top = bottomBox.top + trimBottom)
                                changed = true
                            }
                        }

                        boxes[topIdx] = topBox
                        boxes[bottomIdx] = bottomBox
                    }
                }
            }
            if (!changed) break
        }

        val absoluteFloor = ABSOLUTE_MIN_FONT_SP * density
        return plans.mapIndexed { i, plan ->
            val resolvedBox = boxes[i]
            if (resolvedBox == origBoxes[i]) {
                plan
            } else {
                val trimmed = resolvedBox.width < origBoxes[i].width || resolvedBox.height < origBoxes[i].height
                if (trimmed && texts != null && i < texts.size && density > 0f) {
                    val text = texts[i].trim().ifBlank { " " }
                    val cap = plan.fontSizePx.coerceAtLeast(absoluteFloor)
                    val refitFont = largestFittingFont(text, resolvedBox, absoluteFloor, cap) ?: absoluteFloor
                    plan.copy(box = resolvedBox, fontSizePx = refitFont)
                } else {
                    plan.copy(box = resolvedBox)
                }
            }
        }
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
        val inset = (fontPx * 0.28f).toInt().coerceAtLeast(2)
        val width = (box.width - inset * 2).coerceAtLeast(1)
        val height = (box.height - inset * 2).coerceAtLeast(1)
        val charWidth = (fontPx * 0.68f).coerceAtLeast(1f)
        val charsPerLine = (width / charWidth).toInt().coerceAtLeast(1)
        val compact = text.trim().replace(Regex("\\s+"), " ")
        val lines = ((compact.length + charsPerLine - 1) / charsPerLine).coerceAtLeast(1)
        val needed = lines * fontPx * LINE_SPACING
        return needed <= height + 0.5f
    }

    internal fun fits(text: String, box: ComicRect, fontPx: Float): Boolean {
        val inset = (fontPx * 0.35f).toInt().coerceAtLeast(2)
        val width = (box.width - inset * 2).coerceAtLeast(1)
        val height = (box.height - inset * 2).coerceAtLeast(1)
        val charWidth = (fontPx * 0.68f).coerceAtLeast(1f)
        val charsPerLine = (width / charWidth).toInt().coerceAtLeast(1)
        // v72: never break inside a Latin/Vietnamese word when wrapping; shrink font instead.
        val longestWord = text.split(Regex("\\s+")).maxOfOrNull { it.length } ?: 0
        if (longestWord > charsPerLine) return false
        val lines = countWrappedLines(text, charsPerLine)
        val needed = lines * fontPx * LINE_SPACING
        return needed <= height + 0.5f
    }

    private fun countWrappedLines(text: String, charsPerLine: Int): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 1
        var totalLines = 0
        for (paragraph in trimmed.split('\n')) {
            val words = paragraph.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                totalLines += 1
                continue
            }
            var linesInParagraph = 1
            var currentLen = 0
            for (word in words) {
                val wordLen = word.length
                if (currentLen == 0) {
                    if (wordLen <= charsPerLine) {
                        currentLen = wordLen
                    } else {
                        val wrapped = ceil(wordLen.toFloat() / charsPerLine.toFloat()).toInt()
                        linesInParagraph += wrapped - 1
                        val rem = wordLen % charsPerLine
                        currentLen = if (rem == 0) charsPerLine else rem
                    }
                } else if (currentLen + 1 + wordLen <= charsPerLine) {
                    currentLen += 1 + wordLen
                } else {
                    linesInParagraph += 1
                    if (wordLen <= charsPerLine) {
                        currentLen = wordLen
                    } else {
                        val wrapped = ceil(wordLen.toFloat() / charsPerLine.toFloat()).toInt()
                        linesInParagraph += wrapped - 1
                        val rem = wordLen % charsPerLine
                        currentLen = if (rem == 0) charsPerLine else rem
                    }
                }
            }
            totalLines += linesInParagraph
        }
        return totalLines.coerceAtLeast(1)
    }
}
