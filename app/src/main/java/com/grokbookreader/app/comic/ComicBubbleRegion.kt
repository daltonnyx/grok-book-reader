package com.grokbookreader.app.comic

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/**
 * v75: bubble-first placement support for white, outlined speech bubbles.
 *
 * Finds the white interior of the speech bubble that contains an OCR group by flood-filling
 * near-white cells (glyphs count as interior) from several seeds inside the OCR union, stopping at
 * the dark bubble outline and at the page-art frame. Leaked or implausible regions are rejected.
 * The largest inscribed axis-aligned rectangle of the region is where the translation is laid out.
 *
 * Pure grid logic ([detect]) is JVM-testable; [detect] with a Bitmap is the Android wrapper.
 */
object ComicBubbleRegion {
    private const val WHITE_LUM_MIN = 200
    private const val WHITE_CHROMA_MAX = 50
    private const val MAX_GRID_CELLS = 60000
    private const val MAX_REGION_TO_UNION_AREA = 8f
    private const val MAX_REGION_TO_UNION_AREA_THIN = 40f
    private const val MAX_ART_FRACTION = 0.30f
    private const val MIN_UNION_COVERAGE = 0.60f

    enum class Status { OK, NO_SEED, LEAK_FRAME, LEAK_AREA, NOT_ENCLOSING, TOO_SMALL }

    data class Result(
        val status: Status,
        /** Bounding box of the filled bubble interior (bitmap pixels). */
        val region: ComicRect? = null,
        /** Largest inscribed axis-aligned rectangle inside the interior, inset from the outline. Debug only. */
        val inscribed: ComicRect? = null,
        /**
         * v76: rectangle the translation is laid out in. Grown outward from the OCR union while the
         * new edge stays inside the bubble region, so it always contains the union.
         */
        val layout: ComicRect? = null,
    ) {
        val ok: Boolean get() = status == Status.OK && layout != null
    }

    fun detect(
        bitmap: Bitmap,
        union: ComicRect,
        lineBoxes: List<ComicRect> = emptyList(),
        artBounds: ComicRect? = null,
    ): Result {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return Result(Status.NO_SEED)
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return detect(union, lineBoxes, w, h, artBounds) { x, y -> pixels[y * w + x] }
    }

    fun detect(
        union: ComicRect,
        lineBoxes: List<ComicRect>,
        width: Int,
        height: Int,
        artBounds: ComicRect?,
        pixelAt: (Int, Int) -> Int,
    ): Result {
        if (width <= 0 || height <= 0 || union.width <= 0 || union.height <= 0) return Result(Status.NO_SEED)
        val frame = (artBounds ?: ComicRect(0, 0, width, height)).let {
            ComicRect(
                max(0, it.left),
                max(0, it.top),
                min(width, it.right),
                min(height, it.bottom),
            )
        }
        if (frame.width < 4 || frame.height < 4) return Result(Status.NO_SEED)

        var step = 3
        while (((frame.width + step - 1) / step) * ((frame.height + step - 1) / step) > MAX_GRID_CELLS) step++
        val cols = (frame.width + step - 1) / step
        val rows = (frame.height + step - 1) / step

        fun nearWhite(x: Int, y: Int): Boolean {
            val p = pixelAt(x.coerceIn(0, width - 1), y.coerceIn(0, height - 1))
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val lum = (r * 299 + g * 587 + b * 114) / 1000
            if (lum < WHITE_LUM_MIN) return false
            return max(r, max(g, b)) - min(r, min(g, b)) <= WHITE_CHROMA_MAX
        }

        // Pass 1: near-white samples per cell (3x3 samples).
        val whiteCount = IntArray(cols * rows)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                var count = 0
                for (sy in 0..2) {
                    for (sx in 0..2) {
                        val x = frame.left + c * step + (sx * step) / 3
                        val y = frame.top + r * step + (sy * step) / 3
                        if (x < frame.right && y < frame.bottom && nearWhite(x, y)) count++
                    }
                }
                whiteCount[r * cols + c] = count
            }
        }
        // Pass 2: interior cells are near-white, or dark glyphs surrounded by near-white cells.
        // A dark outline cell has dark neighbours along the outline, so it is not surrounded.
        val interior = BooleanArray(cols * rows)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val idx = r * cols + c
                if (whiteCount[idx] >= 4) {
                    interior[idx] = true
                    continue
                }
                var around = 0
                for (dr in -1..1) {
                    for (dc in -1..1) {
                        if (dr == 0 && dc == 0) continue
                        val nr = r + dr
                        val nc = c + dc
                        if (nr in 0 until rows && nc in 0 until cols && whiteCount[nr * cols + nc] >= 4) around++
                    }
                }
                interior[idx] = around >= 5
            }
        }

        fun cellCol(x: Int) = ((x - frame.left) / step).coerceIn(0, cols - 1)
        fun cellRow(y: Int) = ((y - frame.top) / step).coerceIn(0, rows - 1)

        // v76: OCR line boxes and the gaps between the group's lines are interior even when thick
        // dark glyphs would otherwise split the white bubble into pockets beside the text.
        fun forceInterior(box: ComicRect) {
            if (box.width <= 0 || box.height <= 0) return
            if (box.right <= frame.left || box.left >= frame.right || box.bottom <= frame.top || box.top >= frame.bottom) return
            val c0 = cellCol(box.left)
            val c1 = cellCol(box.right - 1)
            val r0 = cellRow(box.top)
            val r1 = cellRow(box.bottom - 1)
            for (r in r0..r1) {
                for (c in c0..c1) interior[r * cols + c] = true
            }
        }
        // Only bridge glyphs when the OCR union sits on a mostly white bubble.
        var unionSamples = 0
        var unionWhite = 0
        run {
            val sx = max(1, union.width / 8)
            val sy = max(1, union.height / 8)
            var y = union.top
            while (y < union.bottom) {
                var x = union.left
                while (x < union.right) {
                    unionSamples++
                    if (nearWhite(x, y)) unionWhite++
                    x += sx
                }
                y += sy
            }
        }
        val bridgeGlyphs = unionSamples > 0 && unionWhite * 5 >= unionSamples
        if (bridgeGlyphs) {
            forceInterior(union)
            for (line in lineBoxes) forceInterior(line)
        }
        val orderedLines = lineBoxes.sortedBy { it.top }
        if (bridgeGlyphs) {
            for (i in 0 until orderedLines.size - 1) {
                val gapTop = orderedLines[i].bottom
                val gapBottom = orderedLines[i + 1].top
                if (gapBottom > gapTop) {
                    forceInterior(ComicRect(union.left, gapTop, union.right, gapBottom))
                }
            }
        }

        // Seeds: union centre, a grid of points inside the union, and gaps between OCR lines.
        val seeds = ArrayList<Pair<Int, Int>>()
        fun addSeed(x: Int, y: Int) {
            if (x < frame.left || x >= frame.right || y < frame.top || y >= frame.bottom) return
            seeds += cellCol(x) to cellRow(y)
        }
        addSeed(union.centerX, union.centerY)
        for (fy in listOf(0.25f, 0.5f, 0.75f)) {
            for (fx in listOf(0.2f, 0.35f, 0.5f, 0.65f, 0.8f)) {
                addSeed(
                    union.left + (union.width * fx).toInt(),
                    union.top + (union.height * fy).toInt(),
                )
            }
        }
        val lines = lineBoxes.sortedBy { it.top }
        for (i in 0 until lines.size - 1) {
            val gapTop = lines[i].bottom
            val gapBottom = lines[i + 1].top
            if (gapBottom > gapTop) {
                val y = (gapTop + gapBottom) / 2
                addSeed(union.centerX, y)
                addSeed(union.left + union.width / 4, y)
                addSeed(union.right - union.width / 4, y)
            }
        }

        val visited = BooleanArray(cols * rows)
        val queue = IntArray(cols * rows)
        var filled = 0
        for ((sc, sr) in seeds) {
            val start = sr * cols + sc
            if (visited[start] || !interior[start]) continue
            var head = 0
            var tail = 0
            visited[start] = true
            queue[tail++] = start
            while (head < tail) {
                val idx = queue[head++]
                filled++
                val r = idx / cols
                val c = idx % cols
                val nb = intArrayOf(
                    if (c > 0) idx - 1 else -1,
                    if (c < cols - 1) idx + 1 else -1,
                    if (r > 0) idx - cols else -1,
                    if (r < rows - 1) idx + cols else -1,
                )
                for (n in nb) {
                    if (n < 0 || visited[n] || !interior[n]) continue
                    visited[n] = true
                    queue[tail++] = n
                }
            }
        }
        if (filled == 0) return Result(Status.NO_SEED)

        var minC = cols
        var maxC = -1
        var minR = rows
        var maxR = -1
        var touchLeft = false
        var touchRight = false
        var touchTop = false
        var touchBottom = false
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (!visited[r * cols + c]) continue
                if (c < minC) minC = c
                if (c > maxC) maxC = c
                if (r < minR) minR = r
                if (r > maxR) maxR = r
                if (c == 0) touchLeft = true
                if (c == cols - 1) touchRight = true
                if (r == 0) touchTop = true
                if (r == rows - 1) touchBottom = true
            }
        }
        fun px(c: Int) = (frame.left + c * step).coerceAtMost(frame.right)
        fun py(r: Int) = (frame.top + r * step).coerceAtMost(frame.bottom)
        val region = ComicRect(px(minC), py(minR), px(maxC + 1), py(maxR + 1))

        // Leak: the fill escaped the bubble and ran along the page-art frame.
        val touches = listOf(touchLeft, touchRight, touchTop, touchBottom).count { it }
        if (touches >= 2) return Result(Status.LEAK_FRAME, region)

        // Leak: area far larger than the text. A thin edge fragment legitimately has a tiny union,
        // so allow a larger ratio when the union is thin and the region stays bubble-sized.
        val unionArea = union.area.coerceAtLeast(1).toFloat()
        val thinUnion = union.width * 3 < union.height
        val ratioLimit = if (thinUnion) MAX_REGION_TO_UNION_AREA_THIN else MAX_REGION_TO_UNION_AREA
        val artArea = frame.area.coerceAtLeast(1).toFloat()
        if (filled.toFloat() * step * step > unionArea * ratioLimit) return Result(Status.LEAK_AREA, region)
        if (filled.toFloat() * step * step > artArea * MAX_ART_FRACTION) return Result(Status.LEAK_AREA, region)

        // The region must enclose most of the OCR union.
        val uc0 = cellCol(union.left)
        val uc1 = cellCol(union.right - 1)
        val ur0 = cellRow(union.top)
        val ur1 = cellRow(union.bottom - 1)
        var unionCells = 0
        var coveredCells = 0
        for (r in ur0..ur1) {
            for (c in uc0..uc1) {
                unionCells++
                if (visited[r * cols + c]) coveredCells++
            }
        }
        val horizontalInside = region.intersectionArea(union).toFloat() / unionArea
        if (unionCells == 0 || coveredCells.toFloat() / unionCells < MIN_UNION_COVERAGE * 0.5f ||
            horizontalInside < MIN_UNION_COVERAGE
        ) {
            return Result(Status.NOT_ENCLOSING, region)
        }
        if (region.width < union.width || region.height < union.height / 2) return Result(Status.TOO_SMALL, region)

        val inscribedCells = largestInscribedRect(visited, cols, rows, uc0, uc1)
        val inset = max(2, step)
        val inscribed = inscribedCells?.let {
            ComicRect(
                px(it[0]) + inset,
                py(it[1]) + inset,
                px(it[2] + 1) - inset,
                py(it[3] + 1) - inset,
            )
        }

        // v76: layout rect grows out from the OCR union, never from the largest empty rectangle.
        val grown = growFromUnion(visited, cols, rows, uc0, ur0, uc1, ur1)
            ?: return Result(Status.TOO_SMALL, region, inscribed)
        var layout = ComicRect(px(grown[0]), py(grown[1]), px(grown[2] + 1), py(grown[3] + 1))
        // Inset only the grown margins, never inside the OCR union.
        layout = ComicRect(
            left = if (layout.left < union.left) min(union.left, layout.left + inset) else min(layout.left, union.left),
            top = if (layout.top < union.top) min(union.top, layout.top + inset) else min(layout.top, union.top),
            right = if (layout.right > union.right) max(union.right, layout.right - inset) else max(layout.right, union.right),
            bottom = if (layout.bottom > union.bottom) max(union.bottom, layout.bottom - inset) else max(layout.bottom, union.bottom),
        )
        layout = layout.union(union)
        if (layout.width < 8 || layout.height < 8) return Result(Status.TOO_SMALL, region, inscribed, layout)
        return Result(Status.OK, region, inscribed, layout)
    }

    /**
     * Expand the OCR union cell rectangle in each direction while the whole new edge is inside the region.
     * Returns [c0, r0, c1, r1] inclusive.
     */
    private fun growFromUnion(
        mask: BooleanArray,
        cols: Int,
        rows: Int,
        uc0: Int,
        ur0: Int,
        uc1: Int,
        ur1: Int,
    ): IntArray? {
        if (cols <= 0 || rows <= 0) return null
        var c0 = uc0.coerceIn(0, cols - 1)
        var c1 = uc1.coerceIn(c0, cols - 1)
        var r0 = ur0.coerceIn(0, rows - 1)
        var r1 = ur1.coerceIn(r0, rows - 1)
        fun columnInside(c: Int, top: Int, bottom: Int): Boolean {
            if (c !in 0 until cols) return false
            for (r in top..bottom) if (!mask[r * cols + c]) return false
            return true
        }
        fun rowInside(r: Int, left: Int, right: Int): Boolean {
            if (r !in 0 until rows) return false
            for (c in left..right) if (!mask[r * cols + c]) return false
            return true
        }
        var changed = true
        while (changed) {
            changed = false
            if (c0 > 0 && columnInside(c0 - 1, r0, r1)) { c0--; changed = true }
            if (c1 < cols - 1 && columnInside(c1 + 1, r0, r1)) { c1++; changed = true }
            if (r0 > 0 && rowInside(r0 - 1, c0, c1)) { r0--; changed = true }
            if (r1 < rows - 1 && rowInside(r1 + 1, c0, c1)) { r1++; changed = true }
        }
        return intArrayOf(c0, r0, c1, r1)
    }

    /**
     * Largest axis-aligned rectangle of true cells. Among rectangles within 85% of the largest area,
     * prefer the one covering more of the OCR union horizontally ([preferC0]..[preferC1]).
     * Returns [c0, r0, c1, r1] inclusive, or null.
     */
    fun largestInscribedRect(
        mask: BooleanArray,
        cols: Int,
        rows: Int,
        preferC0: Int = 0,
        preferC1: Int = cols - 1,
    ): IntArray? {
        if (cols <= 0 || rows <= 0) return null
        data class Cand(val area: Int, val cover: Int, val rect: IntArray)
        val cands = ArrayList<Cand>()
        val heights = IntArray(cols)
        val stack = IntArray(cols + 1)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                heights[c] = if (mask[r * cols + c]) heights[c] + 1 else 0
            }
            var sp = 0
            for (c in 0..cols) {
                val h = if (c == cols) 0 else heights[c]
                while (sp > 0 && heights[stack[sp - 1]] >= h) {
                    val top = stack[--sp]
                    val hgt = heights[top]
                    val left = if (sp == 0) 0 else stack[sp - 1] + 1
                    val right = c - 1
                    if (hgt > 0) {
                        val area = hgt * (right - left + 1)
                        val cover = (min(right, preferC1) - max(left, preferC0) + 1).coerceAtLeast(0)
                        cands += Cand(area, cover, intArrayOf(left, r - hgt + 1, right, r))
                    }
                }
                stack[sp++] = c
            }
        }
        val best = cands.maxOfOrNull { it.area } ?: return null
        return cands.filter { it.area >= best * 0.85f }
            .maxWithOrNull(compareBy<Cand> { it.cover }.thenBy { it.area })
            ?.rect
    }

    /**
     * v75 sanity guard. Rejects a candidate stamp that is much narrower than its source text
     * (< 50% of the OCR union width) or that would need lines shorter than [MIN_CHARS_PER_LINE].
     */
    const val MIN_CHARS_PER_LINE = 4

    fun thinStampRejected(stamp: ComicRect, union: ComicRect, translatedText: String, fontPx: Float): Boolean {
        if (union.width > 0 && stamp.width * 2 < union.width) return true
        // v76: the layout rect must cover the OCR union. A strip beside the text is rejected.
        if (union.area > 0 && stamp.intersectionArea(union).toFloat() / union.area < 0.85f) return true
        // Centre far from the union centre, and the layout does not contain the union: side strip.
        val containsUnion = stamp.left <= union.left + 2 && stamp.right >= union.right - 2 &&
            stamp.top <= union.top + 2 && stamp.bottom >= union.bottom - 2
        if (!containsUnion && union.width > 0) {
            val dx = kotlin.math.abs(stamp.centerX - union.centerX)
            val dy = kotlin.math.abs(stamp.centerY - union.centerY)
            if (dx > union.width * 0.35f || dy > union.height * 0.45f) return true
        }
        val inset = (fontPx * 0.35f).toInt().coerceAtLeast(2)
        val width = (stamp.width - inset * 2).coerceAtLeast(1)
        val charsPerLine = (width / (fontPx * 0.56f).coerceAtLeast(1f)).toInt()
        val longestWord = translatedText.split(Regex("\\s+")).maxOfOrNull { it.length } ?: 0
        val floor = min(MIN_CHARS_PER_LINE, max(1, longestWord))
        return charsPerLine < floor && translatedText.trim().length > charsPerLine
    }
}
