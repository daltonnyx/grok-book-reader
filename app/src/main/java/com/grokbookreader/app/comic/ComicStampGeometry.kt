package com.grokbookreader.app.comic

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * v70: single owner for comic stamp geometry, filtering, orientation, white-bubble interior
 * detection, bounded local growth, and non-nudging overlap resolution.
 *
 * Used identically by both streaming early stamps and the final pass.
 */
object ComicStampGeometry {
    const val MAX_GROW_FACTOR = 1.6f
    private const val FLOOD_STEP_PX = 8
    private const val MAX_FLOOD_CELLS = 10000
    private const val WHITE_LUM_MIN = 205
    private const val WHITE_CHROMA_MAX = 45
    private const val NEIGHBOR_GAP_PX = 4
    private const val INTERIOR_INSET_PX = 2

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

    /** Android wrapper for [detectBubbleInterior]. */
    fun detectBubbleInterior(
        bitmap: Bitmap,
        seed: ComicRect,
        artBounds: ComicRect? = null,
        neighbors: List<ComicRect> = emptyList(),
    ): ComicRect? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val w = bitmap.width
        val h = bitmap.height
        return detectBubbleInterior(seed, w, h, artBounds, neighbors) { x, y -> bitmap.getPixel(x, y) }
    }

    /**
     * Cheap, bounded coarse-grid flood fill over near-white pixels starting from [seed].
     * Stops at dark bubble outlines, colored art, [artBounds], [neighbors], and the 1.6x hard cap.
     * Returns null when [seed] does not sit on a near-white background (e.g. FX over artwork).
     */
    fun detectBubbleInterior(
        seed: ComicRect,
        width: Int,
        height: Int,
        artBounds: ComicRect? = null,
        neighbors: List<ComicRect> = emptyList(),
        pixelAt: (Int, Int) -> Int,
    ): ComicRect? {
        if (width <= 0 || height <= 0 || seed.width <= 0 || seed.height <= 0) return null
        val clampedSeed = seed.clamp(width, height)
        if (clampedSeed.width <= 0 || clampedSeed.height <= 0) return null

        // Verify the bubble actually has a near-white interior before flood-filling.
        var samples = 0
        var whiteSamples = 0
        val sxStep = max(1, clampedSeed.width / 6)
        val syStep = max(1, clampedSeed.height / 6)
        var sy = clampedSeed.top
        while (sy < clampedSeed.bottom) {
            var sx = clampedSeed.left
            while (sx < clampedSeed.right) {
                samples++
                if (isNearWhite(pixelAt(sx, sy))) whiteSamples++
                sx += sxStep
            }
            sy += syStep
        }
        if (samples == 0 || whiteSamples * 4 < samples) return null

        val maxGrowX = max(max(32, (clampedSeed.width * 2.5f).roundToInt()), (width * 0.40f).roundToInt())
        val maxGrowY = max(max(32, (clampedSeed.height * 1.5f).roundToInt()), (height * 0.18f).roundToInt())
        var winLeft = (clampedSeed.left - maxGrowX).coerceAtLeast(0)
        var winTop = (clampedSeed.top - maxGrowY).coerceAtLeast(0)
        var winRight = (clampedSeed.right + maxGrowX).coerceAtMost(width)
        var winBottom = (clampedSeed.bottom + maxGrowY).coerceAtMost(height)
        if (artBounds != null) {
            winLeft = max(winLeft, artBounds.left)
            winTop = max(winTop, artBounds.top)
            winRight = min(winRight, artBounds.right)
            winBottom = min(winBottom, artBounds.bottom)
        }
        if (winRight <= winLeft || winBottom <= winTop) return null

        val step = FLOOD_STEP_PX
        val cols = ((winRight - winLeft + step - 1) / step).coerceAtLeast(1)
        val rows = ((winBottom - winTop + step - 1) / step).coerceAtLeast(1)
        if (cols * rows > MAX_FLOOD_CELLS * 4) return null

        val visited = BooleanArray(cols * rows)
        val queue = IntArray(min(cols * rows, MAX_FLOOD_CELLS + cols * rows))
        var head = 0
        var tail = 0

        fun cellX(c: Int) = (winLeft + c * step + step / 2).coerceIn(0, width - 1)
        fun cellY(r: Int) = (winTop + r * step + step / 2).coerceIn(0, height - 1)

        fun hitsNeighbor(px: Int, py: Int): Boolean {
            for (n in neighbors) {
                if (px >= n.left - NEIGHBOR_GAP_PX && px < n.right + NEIGHBOR_GAP_PX &&
                    py >= n.top - NEIGHBOR_GAP_PX && py < n.bottom + NEIGHBOR_GAP_PX
                ) return true
            }
            return false
        }

        // Seed all grid cells inside the OCR box (ignoring dark text strokes inside the seed).
        val c0 = ((clampedSeed.left - winLeft) / step).coerceIn(0, cols - 1)
        val c1 = ((clampedSeed.right - 1 - winLeft) / step).coerceIn(0, cols - 1)
        val r0 = ((clampedSeed.top - winTop) / step).coerceIn(0, rows - 1)
        val r1 = ((clampedSeed.bottom - 1 - winTop) / step).coerceIn(0, rows - 1)
        for (r in r0..r1) {
            for (c in c0..c1) {
                val idx = r * cols + c
                if (!visited[idx]) {
                    visited[idx] = true
                    queue[tail++] = idx
                }
            }
        }

        var minC = c0
        var maxC = c1
        var minR = r0
        var maxR = r1
        var expanded = 0

        val dc = intArrayOf(-1, 1, 0, 0)
        val dr = intArrayOf(0, 0, -1, 1)

        while (head < tail && expanded < MAX_FLOOD_CELLS) {
            val idx = queue[head++]
            val r = idx / cols
            val c = idx % cols
            for (k in 0..3) {
                val nc = c + dc[k]
                val nr = r + dr[k]
                if (nc < 0 || nc >= cols || nr < 0 || nr >= rows) continue
                val nIdx = nr * cols + nc
                if (visited[nIdx]) continue
                val px = cellX(nc)
                val py = cellY(nr)
                if (hitsNeighbor(px, py)) continue
                if (!isNearWhite(pixelAt(px, py))) continue
                visited[nIdx] = true
                queue[tail++] = nIdx
                expanded++
                if (nc < minC) minC = nc
                if (nc > maxC) maxC = nc
                if (nr < minR) minR = nr
                if (nr > maxR) maxR = nr
            }
        }

        val rawLeft = (winLeft + minC * step).coerceAtLeast(winLeft)
        val rawTop = (winTop + minR * step).coerceAtLeast(winTop)
        val rawRight = (winLeft + (maxC + 1) * step).coerceAtMost(winRight)
        val rawBottom = (winTop + (maxR + 1) * step).coerceAtMost(winBottom)

        // Inset grown edges slightly so we don't paint over the black bubble border, while always covering seed.
        val left = if (rawLeft < clampedSeed.left) min(clampedSeed.left, rawLeft + INTERIOR_INSET_PX) else clampedSeed.left
        val top = if (rawTop < clampedSeed.top) min(clampedSeed.top, rawTop + INTERIOR_INSET_PX) else clampedSeed.top
        val right = if (rawRight > clampedSeed.right) max(clampedSeed.right, rawRight - INTERIOR_INSET_PX) else clampedSeed.right
        val bottom = if (rawBottom > clampedSeed.bottom) max(clampedSeed.bottom, rawBottom - INTERIOR_INSET_PX) else clampedSeed.bottom
        return ComicRect(left, top, right, bottom)
    }

    private fun isNearWhite(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        val lum = (r * 299 + g * 587 + b * 114) / 1000
        if (lum < WHITE_LUM_MIN) return false
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        return (maxC - minC) <= WHITE_CHROMA_MAX
    }

    /** Clamps [box] to page bounds and, when detected, to [artArea] (unless that would collapse it). */
    fun clampToArt(box: ComicRect, artArea: ComicPageArt.ArtArea?, pageWidth: Int, pageHeight: Int): ComicRect {
        val onPage = box.clamp(pageWidth, pageHeight)
        if (artArea == null || !artArea.detected) return onPage
        val a = artArea.bounds
        val clipped = ComicRect(
            left = max(onPage.left, a.left),
            top = max(onPage.top, a.top),
            right = min(onPage.right, a.right),
            bottom = min(onPage.bottom, a.bottom),
        )
        return if (clipped.width >= 8 && clipped.height >= 8) clipped else onPage
    }

    /**
     * Single geometry owner for one stamp box.
     *
     * 1. Starts from [ocrBounds] (union of OCR lines) + small padding.
     * 2. Shrinks font down to min and wraps text.
     * 3. Only if text still doesn't fit at the comfortable floor, grows within local free area:
     *    bounded by [bubbleInterior], [neighborBounds], [artArea]/page bounds, and 1.6x hard cap.
     * 4. Never rotates horizontal Latin source.
     */
    fun computeStampBox(
        ocrBounds: ComicRect,
        sourceText: String,
        translatedText: String,
        originalLineHeightPx: Int,
        angleDegrees: Float,
        pageWidth: Int,
        pageHeight: Int,
        artArea: ComicPageArt.ArtArea? = null,
        neighborBounds: List<ComicRect> = emptyList(),
        bubbleInterior: ComicRect? = null,
        padHPx: Int = 8,
        padVPx: Int = 6,
        density: Float = 1f,
    ): PlacedStamp {
        val coreBox = clampToArt(ocrBounds, artArea, pageWidth, pageHeight)
        val padded = trimAgainstNeighbors(
            box = clampToArt(
                ComicRect(
                    left = coreBox.left - padHPx,
                    top = coreBox.top - padVPx,
                    right = coreBox.right + padHPx,
                    bottom = coreBox.bottom + padVPx,
                ),
                artArea,
                pageWidth,
                pageHeight,
            ),
            coreBox = coreBox,
            neighbors = neighborBounds,
            gapPx = 2,
        )

        val rotate = allowRotation(sourceText, coreBox, angleDegrees)
        val renderAngle = if (rotate) {
            ComicStampLayout.renderAngle(ComicTextOrientation.resolvedAngle(sourceText, coreBox, angleDegrees))
        } else {
            0f
        }

        val line = originalLineHeightPx.takeIf { it > 0 }?.toFloat()
            ?: coreBox.height.toFloat().coerceAtLeast(1f)
        val cap = ComicStampLayout.fontCapPx(line, density)
        val floor = ComicStampLayout.fontFloorPx(line, density)
        val absFloor = ComicStampLayout.ABSOLUTE_MIN_FONT_SP * density
        val text = translatedText.trim().ifBlank { " " }

        val fitBase = ComicStampLayout.largestFittingFont(text, padded, floor, cap)
        if (fitBase != null || rotate) {
            val font = fitBase ?: ComicStampLayout.largestFittingFont(text, padded, absFloor, floor) ?: absFloor
            return PlacedStamp(padded, coreBox, font, upright = !rotate, renderAngle = renderAngle)
        }

        // Text didn't fit at the comfortable floor in the padded OCR box: compute bounded local growth.
        // v72: when a bounded near-white bubble interior is positively detected (stopped by the dark
        // bubble border and neighbors), allow expanding into that confirmed interior so a clipped
        // left-edge OCR fragment can still cover its full speech bubble. Without a confirmed white
        // interior, keep the strict 1.6x hard cap. Always keep coreBox (OCR union) as a floor.
        var allowed = if (bubbleInterior != null) {
            clampToArt(bubbleInterior.union(padded), artArea, pageWidth, pageHeight).union(coreBox)
        } else {
            val maxGrowX = (coreBox.width * (MAX_GROW_FACTOR - 1f) / 2f).roundToInt()
            val maxGrowY = (coreBox.height * (MAX_GROW_FACTOR - 1f) / 2f).roundToInt()
            clampToArt(
                ComicRect(
                    left = min(padded.left, coreBox.left - maxGrowX),
                    top = min(padded.top, coreBox.top - maxGrowY),
                    right = max(padded.right, coreBox.right + maxGrowX),
                    bottom = max(padded.bottom, coreBox.bottom + maxGrowY),
                ),
                artArea,
                pageWidth,
                pageHeight,
            ).union(coreBox)
        }
        allowed = trimAgainstNeighbors(allowed, padded, neighborBounds, gapPx = NEIGHBOR_GAP_PX)

        // Grow smoothly within allowed area only as much as needed to fit at >= floor.
        if (allowed.width > padded.width || allowed.height > padded.height) {
            for (step in 1..4) {
                val frac = step / 4f
                val candidate = ComicRect(
                    left = padded.left - ((padded.left - allowed.left) * frac).roundToInt(),
                    top = padded.top - ((padded.top - allowed.top) * frac).roundToInt(),
                    right = padded.right + ((allowed.right - padded.right) * frac).roundToInt(),
                    bottom = padded.bottom + ((allowed.bottom - padded.bottom) * frac).roundToInt(),
                )
                val fitted = ComicStampLayout.largestFittingFont(text, candidate, floor, cap)
                if (fitted != null) {
                    return PlacedStamp(candidate, coreBox, fitted, upright = true, renderAngle = 0f)
                }
            }
        }

        // Still doesn't fit at floor: compare shrunk font in padded vs allowed.
        val shrunkPadded = ComicStampLayout.largestFittingFont(text, padded, absFloor, floor)
        val shrunkAllowed = ComicStampLayout.largestFittingFont(text, allowed, absFloor, floor)
        return when {
            shrunkAllowed != null && (shrunkPadded == null || shrunkAllowed >= shrunkPadded + 2f) ->
                PlacedStamp(allowed, coreBox, shrunkAllowed, upright = true, renderAngle = 0f)
            shrunkPadded != null ->
                PlacedStamp(padded, coreBox, shrunkPadded, upright = true, renderAngle = 0f)
            else ->
                PlacedStamp(allowed, coreBox, absFloor, upright = true, renderAngle = 0f)
        }
    }

    /** Trims [box] edges that intrude into any neighbor, never shrinking inside [coreBox]. */
    private fun trimAgainstNeighbors(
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
        return ComicRect(left, top, max(left + 1, right), max(top + 1, bottom))
    }

    /**
     * Resolves pairwise overlaps between upright stamp plans WITHOUT moving boxes onto art.
     * Trims only the overlapping edges toward each stamp's own center and refits the font.
     */
    fun resolveOverlapsWithoutMoving(
        plans: List<ComicStampPlan>,
        texts: List<String>,
        density: Float,
        gapPx: Int = 2,
    ): List<ComicStampPlan> {
        if (plans.size <= 1) return plans
        val safeGap = gapPx.coerceAtLeast(0)
        val boxes = plans.map { it.box }.toMutableList()
        val minDim = 24

        repeat(4) {
            var changed = false
            for (i in boxes.indices) {
                for (j in i + 1 until boxes.size) {
                    val a = boxes[i]
                    val b = boxes[j]
                    val ox = min(a.right, b.right) - max(a.left, b.left) + safeGap
                    val oy = min(a.bottom, b.bottom) - max(a.top, b.top) + safeGap
                    if (ox <= 0 || oy <= 0) continue
                    if (ox <= oy) {
                        val (li, ri) = if (a.centerX <= b.centerX) i to j else j to i
                        val lb = boxes[li]
                        val rb = boxes[ri]
                        val canL = (lb.width - min(minDim, lb.width)).coerceAtLeast(0)
                        val canR = (rb.width - min(minDim, rb.width)).coerceAtLeast(0)
                        var tL = min(ox / 2, canL)
                        var tR = min(ox - tL, canR)
                        val rem = ox - tL - tR
                        if (rem > 0 && canL > tL) tL += min(rem, canL - tL)
                        else if (rem > 0 && canR > tR) tR += min(rem, canR - tR)
                        if (tL > 0) { boxes[li] = lb.copy(right = lb.right - tL); changed = true }
                        if (tR > 0) { boxes[ri] = rb.copy(left = rb.left + tR); changed = true }
                    } else {
                        val (ti, bi) = if (a.centerY <= b.centerY) i to j else j to i
                        val tb = boxes[ti]
                        val bb = boxes[bi]
                        val canT = (tb.height - min(minDim, tb.height)).coerceAtLeast(0)
                        val canB = (bb.height - min(minDim, bb.height)).coerceAtLeast(0)
                        var tT = min(oy / 2, canT)
                        var tB = min(oy - tT, canB)
                        val rem = oy - tT - tB
                        if (rem > 0 && canT > tT) tT += min(rem, canT - tT)
                        else if (rem > 0 && canB > tB) tB += min(rem, canB - tB)
                        if (tT > 0) { boxes[ti] = tb.copy(bottom = tb.bottom - tT); changed = true }
                        if (tB > 0) { boxes[bi] = bb.copy(top = bb.top + tB); changed = true }
                    }
                }
            }
            if (!changed) return@repeat
        }

        val absFloor = ComicStampLayout.ABSOLUTE_MIN_FONT_SP * density
        return plans.mapIndexed { i, plan ->
            val b = boxes[i]
            if (b == plan.box) plan
            else {
                val text = texts.getOrNull(i)?.trim().orEmpty().ifBlank { " " }
                val cap = plan.fontSizePx.coerceAtLeast(absFloor)
                val refit = ComicStampLayout.largestFittingFont(text, b, absFloor, cap) ?: absFloor
                plan.copy(box = b, fontSizePx = refit)
            }
        }
    }

    /**
     * v75 bubble-first placement for white outlined speech bubbles.
     * Returns null when no confirmed bubble region exists or the sanity guard rejects the result,
     * so the caller falls back to the v70-v74 path (SFX, non-white bubbles, text without background).
     */
    private fun bubbleFirstStamp(
        id: Int,
        sourceText: String,
        clean: String,
        ocrBounds: ComicRect,
        originalLineHeightPx: Int,
        angleDegrees: Float,
        bitmap: Bitmap,
        artArea: ComicPageArt.ArtArea?,
        neighborBounds: List<ComicRect>,
        density: Float,
        speaker: String,
        listener: String,
        speakerConfidence: Double?,
        lineBoxes: List<ComicRect>,
    ): ComicStamp? {
        if (bitmap.isRecycled) return null
        // Rotated vertical CJK keeps the legacy orientation path.
        if (allowRotation(sourceText, ocrBounds, angleDegrees)) return null
        // Short single-token text (SFX such as "Shaa") keeps the legacy path.
        val compact = sourceText.filter { !it.isWhitespace() }
        if (compact.length <= 8 && sourceText.trim().none { it.isWhitespace() }) return null
        val union = clampToArt(ocrBounds, artArea, bitmap.width, bitmap.height)
        val found = ComicBubbleRegion.detect(
            bitmap = bitmap,
            union = union,
            lineBoxes = lineBoxes,
            artBounds = artArea?.takeIf { it.detected }?.bounds,
        )
        val layout = found.layout ?: return null
        if (!found.ok) return null
        // v76: text is laid out in the rect grown from the OCR union, which always contains the union.
        var box = layout.union(union)
        // Do not extend into neighbouring bubbles that are outside this bubble region.
        val region = found.region ?: layout
        for (n in neighborBounds) {
            if (region.mostlyContains(n, 0.6f) || n.mostlyContains(region, 0.9f)) continue
            if (box.intersectionArea(n) <= 0) continue
            // Trim only the part that sticks out beyond the OCR union.
            val trimmed = trimAgainstNeighbors(box, union, listOf(n), gapPx = 2)
            box = trimmed
        }
        box = clampToArt(box, artArea, bitmap.width, bitmap.height)
        val line = originalLineHeightPx.takeIf { it > 0 }?.toFloat() ?: union.height.toFloat().coerceAtLeast(1f)
        val cap = ComicStampLayout.fontCapPx(line, density)
        val absFloor = ComicStampLayout.ABSOLUTE_MIN_FONT_SP * density
        val font = ComicStampLayout.largestFittingFont(clean, layout, absFloor, cap) ?: absFloor
        if (ComicBubbleRegion.thinStampRejected(layout, union, clean, font)) return null
        if (layout.intersectionArea(union).toFloat() / union.area.coerceAtLeast(1) < 0.85f) return null
        val colors = ComicBitmapSampler.colorsFor(bitmap, union)
        return ComicStamp(
            id = id,
            sourceText = sourceText,
            translatedText = clean,
            boundsPx = box,
            backgroundColor = colors.backgroundColor,
            textColor = colors.textColor,
            originalLineHeightPx = originalLineHeightPx,
            angleDegrees = 0f,
            speaker = speaker,
            listener = listener,
            speakerConfidence = speakerConfidence,
            placementPath = "bubble",
            ocrUnionPx = union,
            bubbleRegionPx = found.region,
            inscribedPx = found.inscribed,
            layoutRectPx = layout,
        )
    }


    /** v76: short single-token source or an FX label. These stay on the fallback path and must not grow into a huge cover. */
    fun isSfxSource(sourceText: String, bounds: ComicRect? = null): Boolean {
        val compact = sourceText.filter { !it.isWhitespace() }
        if (compact.length <= 8 && sourceText.trim().none { it.isWhitespace() }) return true
        return ComicBubbleMatch.isFx(sourceText, bounds)
    }

    /**
     * v76: SFX cover is the source box plus small padding, with growth limited to about 1.3x the source.
     * The result always contains [core].
     */
    fun capSfxCover(box: ComicRect, core: ComicRect, padHPx: Int, padVPx: Int): ComicRect {
        val padded = ComicRect(
            core.left - padHPx,
            core.top - padVPx,
            core.right + padHPx,
            core.bottom + padVPx,
        )
        val maxW = max(padded.width, (core.width * 1.3f).roundToInt())
        val maxH = max(padded.height, (core.height * 1.3f).roundToInt())
        val limit = ComicRect(
            core.centerX - maxW / 2,
            core.centerY - maxH / 2,
            core.centerX - maxW / 2 + maxW,
            core.centerY - maxH / 2 + maxH,
        ).union(padded)
        val left = max(box.left, limit.left)
        val top = max(box.top, limit.top)
        val right = min(box.right, limit.right)
        val bottom = min(box.bottom, limit.bottom)
        return ComicRect(left, top, max(left + 1, right), max(top + 1, bottom)).union(core).union(padded)
    }

    /**
     * Shared stamp builder called by BOTH streaming early stamps and the final pass in OverlayService.
     * Returns null when the item is non-dialogue (translator note or short voice note).
     */

    /**
     * v77 base placement: OCR union + small padding. Shrink is handled by the overlay using real text measurement.
     * Grow only as a last resort, symmetrically, at most 1.25x, inside the art frame.
     */
    fun placeOnOcrBox(
        ocrBounds: ComicRect,
        sourceText: String,
        translatedText: String,
        originalLineHeightPx: Int,
        angleDegrees: Float,
        pageWidth: Int,
        pageHeight: Int,
        artArea: ComicPageArt.ArtArea? = null,
        neighborBounds: List<ComicRect> = emptyList(),
        padHPx: Int = 8,
        padVPx: Int = 6,
        density: Float = 1f,
    ): PlacedStamp {
        val coreBox = clampToArt(ocrBounds, artArea, pageWidth, pageHeight)
        var box = trimAgainstNeighbors(
            box = clampToArt(
                ComicRect(
                    left = coreBox.left - padHPx,
                    top = coreBox.top - padVPx,
                    right = coreBox.right + padHPx,
                    bottom = coreBox.bottom + padVPx,
                ),
                artArea,
                pageWidth,
                pageHeight,
            ),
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
        val line = originalLineHeightPx.takeIf { it > 0 }?.toFloat() ?: coreBox.height.toFloat().coerceAtLeast(1f)
        val cap = ComicStampLayout.fontCapPx(line, density)
        val floor = ComicStampLayout.READABLE_MIN_FONT_SP * density
        val text = translatedText.trim().ifBlank { " " }
        var font = ComicStampLayout.largestFittingFont(text, box, floor, cap)
        if (font == null && !rotate) {
            // Allow mid-word wrapping at the floor before growing.
            if (!ComicStampLayout.fitsAllowingMidWord(text, box, floor)) {
                val maxW = (box.width * 1.25f).roundToInt().coerceAtLeast(box.width)
                val maxH = (box.height * 1.25f).roundToInt().coerceAtLeast(box.height)
                var grown = box
                for (step in 1..5) {
                    val frac = step / 5f
                    val w = box.width + ((maxW - box.width) * frac).roundToInt()
                    val h = box.height + ((maxH - box.height) * frac).roundToInt()
                    val cx = box.centerX
                    val cy = box.centerY
                    val candidate = clampToArt(
                        ComicRect(cx - w / 2, cy - h / 2, cx - w / 2 + w, cy - h / 2 + h).union(coreBox),
                        artArea,
                        pageWidth,
                        pageHeight,
                    )
                    grown = candidate
                    if (ComicStampLayout.fitsAllowingMidWord(text, candidate, floor)) break
                }
                box = grown.union(coreBox)
            }
            font = ComicStampLayout.largestFittingFont(text, box, floor, cap)
                ?: floor
        }
        val used = font ?: ComicStampLayout.largestFittingFont(text, box, floor, cap) ?: floor
        return PlacedStamp(box, coreBox, used, upright = !rotate, renderAngle = renderAngle)
    }


    fun isOneColumnLatinFragment(sourceText: String, bounds: ComicRect, lineBoxes: List<ComicRect>): Boolean {
        val letters = sourceText.filter { it.isLetter() }
        if (letters.isEmpty() || letters.any { ComicTextOrientation.isCjk(it) }) return false
        if (bounds.height <= bounds.width * 1.6f) return false
        val tokens = sourceText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val shortTokens = tokens.isNotEmpty() && tokens.all { it.length <= 2 }
        val narrowLines = lineBoxes.isNotEmpty() && lineBoxes.all { it.width <= maxOf(it.height * 1.4f, 8f) }
        val narrow = bounds.width < maxOf(bounds.height * 0.35f, 12f)
        return shortTokens || narrowLines || narrow
    }

    fun buildStamp(
        id: Int,
        sourceText: String,
        translatedText: String,
        ocrBounds: ComicRect,
        originalLineHeightPx: Int,
        angleDegrees: Float,
        bitmap: Bitmap,
        artArea: ComicPageArt.ArtArea?,
        neighborBounds: List<ComicRect>,
        density: Float,
        speaker: String = "",
        listener: String = "",
        speakerConfidence: Double? = null,
        /** v75: OCR line boxes of this group, used to seed between lines. */
        lineBoxes: List<ComicRect> = emptyList(),
        /** v75: Vision extras keep the legacy path. */
        allowBubblePath: Boolean = true,
    ): ComicStamp? {
        val clean = translatedText.trim()
        if (clean.isEmpty()) return null
        if (isTranslatorNote(sourceText) || isTranslatorNote(clean) || isVoiceNote(sourceText, clean)) return null
        // v77: a surviving one-column Latin fragment is not stamped.
        if (allowBubblePath && isOneColumnLatinFragment(sourceText, ocrBounds, lineBoxes)) return null
        // v77: the stamp box is the group's OCR union plus the small cover padding.
        // No flood-fill growth and no inscribed-rectangle layout.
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
            artArea = artArea,
            neighborBounds = neighborBounds,
            padHPx = padH,
            padVPx = padV,
            density = density,
        )
        val colors = ComicBitmapSampler.colorsFor(bitmap, placed.coreBox)
        // v76: fallback layout must cover the OCR union, never a thinner strip.
        var fallbackBox = placed.box.union(placed.coreBox)
        if (isSfxSource(sourceText, ocrBounds)) {
            fallbackBox = capSfxCover(fallbackBox, placed.coreBox, padH, padV)
        }
        return ComicStamp(
            id = id,
            sourceText = sourceText,
            translatedText = clean,
            boundsPx = fallbackBox,
            placementPath = if (allowBubblePath) "box" else "extra",
            ocrUnionPx = placed.coreBox,
            layoutRectPx = fallbackBox,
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
