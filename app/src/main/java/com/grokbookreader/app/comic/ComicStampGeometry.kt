package com.grokbookreader.app.comic

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * v83: single geometry owner for comic stamps.
 *
 * Every stamp (streaming partial, final pass, rescued, or Vision extra) is placed on its OCR union
 * plus small cover padding, clamped only to screen bounds (never to the art frame). Growth beyond
 * the padded OCR box is a <=1.25x symmetric last resort when text does not fit even at the 7sp floor.
 */
object ComicStampGeometry {
    private const val MAX_GROW_LAST_RESORT = ComicStampLayout.MAX_EXPAND
    private const val SFX_CAP_PAD_MULT = 2

    data class PlacedStamp(
        val box: ComicRect,
        val coreBox: ComicRect,
        val fontSizePx: Float,
        val upright: Boolean,
        val renderAngle: Float,
    )

    fun isLatin(text: String): Boolean {
        val glyphs = text.filter { it.isLetterOrDigit() }
        if (glyphs.isEmpty()) return false
        return glyphs.none { ComicTextOrientation.isCjk(it) }
    }

    /** Rotation is allowed ONLY for vertical CJK source. Horizontal Latin always gets a horizontal stamp. */
    fun allowRotation(sourceText: String, bounds: ComicRect, angleDegrees: Float): Boolean {
        if (isLatin(sourceText)) return false
        if (!ComicTextOrientation.isMostlyCjk(sourceText)) return false
        val angle = ComicTextOrientation.normalizeAngle(angleDegrees)
        return ComicTextOrientation.isNearVertical(angle) ||
            ComicTextOrientation.isCjkVerticalColumn(ComicOcrBlock(sourceText, bounds, angleDegrees))
    }

    fun isTranslatorNote(text: String): Boolean {
        val t = text.trim().trimStart('*', '＊', '※').trim()
        if (Regex("""(?i)^(tl|t/l|tn|translator'?s?)\s*note\b""").containsMatchIn(t)) return true
        if (Regex("""(?i)^note\s*:""").containsMatchIn(t)) return true
        // v80: translated notes, e.g. "*Ghi chú: Nguyên văn ...".
        if (Regex("""(?i)^(ghi chú|ghi chu|chú thích|chu thich|translator note)\b""").containsMatchIn(t)) return true
        if (Regex("""(?i)\b(nguyên văn|nguyen van)\b""").containsMatchIn(t) && t.length <= 220) return true
        return false
    }

    /** v80: drop note lines the model appended to a bubble translation. */
    fun stripAppendedNotes(text: String): String {
        if (text.isBlank()) return text
        val lines = text.lines()
        val kept = lines.filterNot { isTranslatorNote(it) }
        var out = kept.joinToString("\n").trim()
        // Inline trailing note: "... *Ghi chú: ..." or "... (TL Note: ...)"
        out = Regex("""(?is)\s*[\(\[]?\*\s*(tl|t/l|tn|translator'?s?)\s*note\b.*$""").replace(out, "").trim()
        out = Regex("""(?is)\s*\*\s*(ghi chú|ghi chu|chú thích)\s*:.*$""").replace(out, "").trim()
        return out.ifBlank { text.trim() }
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


    fun isSfxSource(sourceText: String, bounds: ComicRect): Boolean =
        ComicBubbleMatch.isFx(sourceText, bounds)

    fun capSfxCover(box: ComicRect, coreBox: ComicRect, padHPx: Int, padVPx: Int): ComicRect {
        val maxH = padHPx * SFX_CAP_PAD_MULT
        val maxV = padVPx * SFX_CAP_PAD_MULT
        return ComicRect(
            left = max(box.left, coreBox.left - maxH),
            top = max(box.top, coreBox.top - maxV),
            right = min(box.right, coreBox.right + maxH),
            bottom = min(box.bottom, coreBox.bottom + maxV),
        ).union(coreBox)
    }

    /** True when a group is a surviving one-column Latin edge fragment that should not be stamped alone. */
    fun isOneColumnLatinFragment(
        sourceText: String,
        bounds: ComicRect,
        lineBoxes: List<ComicRect> = emptyList(),
    ): Boolean {
        if (!isLatin(sourceText)) return false
        val letters = sourceText.filter { it.isLetter() }
        if (letters.isEmpty() || letters.any { ComicTextOrientation.isCjk(it) }) return false
        if (bounds.height <= bounds.width * 1.6f) return false
        val tokens = sourceText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val shortTokens = tokens.isNotEmpty() && tokens.all { it.length <= 2 }
        val narrowLines = lineBoxes.isNotEmpty() && lineBoxes.all { it.width <= maxOf(it.height * 1.4f, 8f) }
        val narrow = bounds.width < maxOf(bounds.height * 0.35f, 12f)
        return shortTokens || narrowLines || narrow
    }

    /**
     * Places one stamp on its screen-clamped OCR union + small cover padding.
     * Chooses the largest fitting font size up to [ComicStampLayout.fontCapPx], growing up to
     * 1.25x symmetrically only if text does not fit even at the 7sp floor.
     */
    fun placeOnOcrBox(
        ocrBounds: ComicRect,
        sourceText: String,
        translatedText: String,
        originalLineHeightPx: Int,
        angleDegrees: Float,
        pageWidth: Int,
        pageHeight: Int,
        neighborBounds: List<ComicRect> = emptyList(),
        padHPx: Int = 8,
        padVPx: Int = 6,
        density: Float = 1f,
    ): PlacedStamp {
        val coreBox = ocrBounds.clamp(pageWidth, pageHeight)
        var box = trimAgainstNeighbors(
            box = ComicRect(
                left = coreBox.left - padHPx,
                top = coreBox.top - padVPx,
                right = coreBox.right + padHPx,
                bottom = coreBox.bottom + padVPx,
            ).clamp(pageWidth, pageHeight),
            coreBox = coreBox,
            neighbors = neighborBounds,
            gapPx = 2,
        ).union(coreBox)

        val rotate = allowRotation(sourceText, coreBox, angleDegrees)
        val renderAngle = if (rotate) {
            ComicStampLayout.renderAngle(ComicTextOrientation.resolvedAngle(sourceText, coreBox, angleDegrees))
        } else {
            0f
        }
        val line = originalLineHeightPx.takeIf { it > 0 }?.toFloat()
            ?: coreBox.height.toFloat().coerceAtLeast(1f)
        val cap = ComicStampLayout.fontCapPx(line, density)
        val floor = ComicStampLayout.READABLE_MIN_FONT_SP * density
        val text = translatedText.trim().ifBlank { " " }

        var font = ComicStampLayout.largestFittingFont(text, box, floor, cap)
        if (font == null && !rotate) {
            // Last resort: grow symmetrically up to 1.25x inside screen bounds, never overlapping neighbors.
            val maxGrowX = ((coreBox.width * (MAX_GROW_LAST_RESORT - 1f)) / 2f).roundToInt()
            val maxGrowY = ((coreBox.height * (MAX_GROW_LAST_RESORT - 1f)) / 2f).roundToInt()
            for (step in 1..3) {
                val frac = step / 3f
                val gx = (maxGrowX * frac).roundToInt()
                val gy = (maxGrowY * frac).roundToInt()
                val grown = trimAgainstNeighbors(
                    box = ComicRect(
                        left = min(box.left, coreBox.left - gx),
                        top = min(box.top, coreBox.top - gy),
                        right = max(box.right, coreBox.right + gx),
                        bottom = max(box.bottom, coreBox.bottom + gy),
                    ).clamp(pageWidth, pageHeight),
                    coreBox = coreBox,
                    neighbors = neighborBounds,
                    gapPx = 2,
                ).union(coreBox)
                val fit = ComicStampLayout.largestFittingFont(text, grown, floor, cap)
                if (fit != null) {
                    box = grown
                    font = fit
                    break
                }
                if (step == 3) box = grown
            }
        }
        val used = font ?: ComicStampLayout.fitFont(text, box, line, density)
        return PlacedStamp(box.union(coreBox), coreBox, used, upright = !rotate, renderAngle = renderAngle)
    }

    /** Trims [box] edges that intrude into any neighbor, never shrinking inside [coreBox]. */
    internal fun trimAgainstNeighbors(
        box: ComicRect,
        coreBox: ComicRect,
        neighbors: List<ComicRect>,
        gapPx: Int,
    ): ComicRect {
        var left = box.left
        var top = box.top
        var right = box.right
        var bottom = box.bottom
        for (n in neighbors) {
            val ox = min(right, n.right) - max(left, n.left) + gapPx
            val oy = min(bottom, n.bottom) - max(top, n.top) + gapPx
            if (ox <= 0 || oy <= 0) continue
            if (ox <= oy) {
                if (coreBox.centerX <= n.centerX) {
                    right = max(coreBox.right, min(right, n.left - gapPx))
                } else {
                    left = min(coreBox.left, max(left, n.right + gapPx))
                }
            } else {
                if (coreBox.centerY <= n.centerY) {
                    bottom = max(coreBox.bottom, min(bottom, n.top - gapPx))
                } else {
                    top = min(coreBox.top, max(top, n.bottom + gapPx))
                }
            }
        }
        return ComicRect(left, top, right, bottom)
    }

    /**
     * Resolves pairwise overlap between upright stamps strictly by trimming their overlapping
     * margins — NEVER by moving a stamp onto art — and refits the font inside each trimmed box.
     */
    fun resolveOverlapsWithoutMoving(
        plans: List<ComicStampPlan>,
        texts: List<String>,
        density: Float,
        gapPx: Int = 2,
    ): List<ComicStampPlan> {
        if (plans.size <= 1) return plans
        val boxes = plans.map { it.box }.toMutableList()
        val floor = ComicStampLayout.READABLE_MIN_FONT_SP * density
        val maxFont = ComicStampLayout.MAX_FONT_SP * density
        repeat(4) {
            var changed = false
            for (i in boxes.indices) {
                for (j in i + 1 until boxes.size) {
                    val a = boxes[i]
                    val b = boxes[j]
                    val ox = min(a.right, b.right) - max(a.left, b.left) + gapPx
                    val oy = min(a.bottom, b.bottom) - max(a.top, b.top) + gapPx
                    if (ox <= 0 || oy <= 0) continue
                    val minSide = 24
                    if (ox <= oy) {
                        val half = (ox + 1) / 2
                        if (a.centerX <= b.centerX) {
                            val newAR = (a.right - half).coerceAtLeast(a.left + minSide)
                            val newBL = (b.left + half).coerceAtMost(b.right - minSide)
                            if (newAR != a.right || newBL != b.left) {
                                boxes[i] = a.copy(right = newAR)
                                boxes[j] = b.copy(left = newBL)
                                changed = true
                            }
                        } else {
                            val newAL = (a.left + half).coerceAtMost(a.right - minSide)
                            val newBR = (b.right - half).coerceAtLeast(b.left + minSide)
                            if (newAL != a.left || newBR != b.right) {
                                boxes[i] = a.copy(left = newAL)
                                boxes[j] = b.copy(right = newBR)
                                changed = true
                            }
                        }
                    } else {
                        val half = (oy + 1) / 2
                        if (a.centerY <= b.centerY) {
                            val newAB = (a.bottom - half).coerceAtLeast(a.top + minSide)
                            val newBT = (b.top + half).coerceAtMost(b.bottom - minSide)
                            if (newAB != a.bottom || newBT != b.top) {
                                boxes[i] = a.copy(bottom = newAB)
                                boxes[j] = b.copy(top = newBT)
                                changed = true
                            }
                        } else {
                            val newAT = (a.top + half).coerceAtMost(a.bottom - minSide)
                            val newBB = (b.bottom - half).coerceAtLeast(b.top + minSide)
                            if (newAT != a.top || newBB != b.bottom) {
                                boxes[i] = a.copy(top = newAT)
                                boxes[j] = b.copy(bottom = newBB)
                                changed = true
                            }
                        }
                    }
                }
            }
            if (!changed) return@repeat
        }
        return plans.mapIndexed { i, plan ->
            val box = boxes[i]
            if (box == plan.box) {
                plan
            } else {
                val text = texts.getOrNull(i).orEmpty()
                val cap = max(plan.fontSizePx, maxFont)
                val refit = ComicStampLayout.largestFittingFont(text, box, floor, cap) ?: floor
                plan.copy(box = box, fontSizePx = refit)
            }
        }
    }

    /** Builds one [ComicStamp] using the shared [ComicPageGrid] for zero-JNI color sampling. */
    fun buildStamp(
        id: Int,
        sourceText: String,
        translatedText: String,
        ocrBounds: ComicRect,
        originalLineHeightPx: Int,
        angleDegrees: Float,
        bitmap: Bitmap,
        neighborBounds: List<ComicRect>,
        density: Float,
        grid: ComicPageGrid? = null,
        regionBounds: ComicRect? = null,
        speaker: String = "",
        listener: String = "",
        speakerConfidence: Double? = null,
        lineBoxes: List<ComicRect> = emptyList(),
        isExtra: Boolean = false,
    ): ComicStamp? {
        val clean = translatedText.trim()
        if (clean.isEmpty()) return null
        if (isTranslatorNote(sourceText) || isTranslatorNote(clean) || isVoiceNote(sourceText, clean)) return null
        if (!isExtra && isOneColumnLatinFragment(sourceText, ocrBounds, lineBoxes)) return null

        val padH = (ComicStampLayout.COVER_PAD_H_DP * density).toInt().coerceAtLeast(6)
        val padV = (ComicStampLayout.COVER_PAD_V_DP * density).toInt().coerceAtLeast(4)
        val placed = placeOnOcrBox(
            ocrBounds = ocrBounds,
            sourceText = sourceText,
            translatedText = clean,
            originalLineHeightPx = originalLineHeightPx,
            angleDegrees = angleDegrees,
            pageWidth = bitmap.width,
            pageHeight = bitmap.height,
            neighborBounds = neighborBounds,
            padHPx = padH,
            padVPx = padV,
            density = density,
        )
        val colors = if (grid != null) {
            ComicBitmapSampler.colorsFor(grid, placed.coreBox)
        } else {
            ComicBitmapSampler.colorsFor(bitmap, placed.coreBox)
        }
        val screenCore = ocrBounds.clamp(bitmap.width, bitmap.height)
        var box = placed.box.union(placed.coreBox).union(screenCore)
        if (isSfxSource(sourceText, ocrBounds)) {
            box = capSfxCover(box, screenCore, padH, padV)
                .clamp(bitmap.width, bitmap.height)
                .union(screenCore)
        }
        return ComicStamp(
            id = id,
            sourceText = sourceText,
            translatedText = clean,
            boundsPx = box,
            placementPath = if (isExtra) "extra" else "box",
            ocrUnionPx = placed.coreBox,
            bubbleRegionPx = regionBounds,
            layoutRectPx = box,
            backgroundColor = colors.backgroundColor,
            textColor = colors.textColor,
            originalLineHeightPx = originalLineHeightPx,
            angleDegrees = if (placed.upright) 0f else placed.renderAngle,
            speaker = speaker,
            listener = listener,
            speakerConfidence = speakerConfidence,
        )
    }
}
