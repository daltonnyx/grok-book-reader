package com.grokbookreader.app.comic

import android.graphics.Bitmap

/**
 * v64: finds the comic page art area (the outer panel frame) and marks OCR text outside it
 * (margin watermarks, site URLs, scanlator credits, page numbers) as non-translatable.
 * Pure Kotlin core so it can be unit-tested without Android.
 */
object ComicPageArt {
    private const val DARK = 110
    private const val MIN_RUN_FRACTION = 0.18f
    private const val MIN_RUN_PX = 120
    private const val GAP_TOLERANCE = 4
    /** Blocks may stick out of the frame by this many px (bubble tails, OCR padding). */
    const val OUTSIDE_TOLERANCE_PX = 6

    data class ArtArea(val bounds: ComicRect, val detected: Boolean, val rejection: String? = null)

    private const val DETECT_MAX_SIDE_PX = 360

    /**
     * v73: downscale to <=360px long side and bulk-read via getPixels() into one IntArray
     * (~100k pixels in <3 ms instead of 8.5M JNI bitmap.getPixel() calls taking ~4.6 s).
     */
    fun detect(bitmap: Bitmap): ArtArea {
        val grid = ComicPageGrid.fromBitmap(bitmap)
            ?: return ArtArea(ComicRect(0, 0, bitmap.width.coerceAtLeast(0), bitmap.height.coerceAtLeast(0)), false)
        return detect(grid)
    }

    /** v83: detect page art frame directly from the shared [ComicPageGrid] (no bitmap copy). */
    fun detect(grid: ComicPageGrid): ArtArea {
        val w = grid.width
        val h = grid.height
        val cols = grid.cols
        val rows = grid.rows
        if (cols <= 0 || rows <= 0) return ArtArea(ComicRect(0, 0, w.coerceAtLeast(0), h.coerceAtLeast(0)), false)
        val maxGrid = maxOf(cols, rows)
        val sub = if (maxGrid > DETECT_MAX_SIDE_PX) DETECT_MAX_SIDE_PX.toFloat() / maxGrid else 1f
        val sw = (cols * sub).toInt().coerceAtLeast(1)
        val sh = (rows * sub).toInt().coerceAtLeast(1)
        val lum = grid.lum
        val small = detect(sw, sh) { x, y ->
            val gx = if (sub < 1f) (x / sub).toInt().coerceIn(0, cols - 1) else x
            val gy = if (sub < 1f) (y / sub).toInt().coerceIn(0, rows - 1) else y
            lum[gy * cols + gx]
        }
        if (!small.detected) return ArtArea(ComicRect(0, 0, w, h), false)
        val invX = w.toFloat() / sw.toFloat()
        val invY = h.toFloat() / sh.toFloat()
        val mapped = ComicRect(
            left = (small.bounds.left * invX).toInt().coerceIn(0, w - 1),
            top = (small.bounds.top * invY).toInt().coerceIn(0, h - 1),
            right = (small.bounds.right * invX).toInt().coerceIn(1, w),
            bottom = (small.bounds.bottom * invY).toInt().coerceIn(1, h),
        )
        return ArtArea(mapped, true)
    }

    private class Line(val pos: Int, val start: Int, val end: Int)

    /** Longest dark run along a scanline, tolerating small gaps. Returns start..end or null. */
    /**
     * Extent of a border line: first..last dark pixel when dark pixels make up most of that span.
     * Panel gutters and bubble outlines crossing the border leave gaps, so a single run is not enough.
     */
    private fun borderSpan(length: Int, dark: (Int) -> Boolean): Pair<Int, Int>? {
        var first = -1
        var last = -1
        var count = 0
        for (i in 0 until length) {
            if (dark(i)) {
                if (first < 0) first = i
                last = i
                count++
            }
        }
        if (first < 0) return null
        val span = last - first + 1
        return if (count >= span * 0.6f) first to last else longestRun(length, dark)
    }

    private fun longestRun(length: Int, dark: (Int) -> Boolean): Pair<Int, Int>? {
        var bestStart = -1
        var bestEnd = -1
        var start = -1
        var lastDark = -1
        for (i in 0 until length) {
            if (dark(i)) {
                if (start < 0 || i - lastDark > GAP_TOLERANCE) start = i
                lastDark = i
                if (bestStart < 0 || lastDark - start > bestEnd - bestStart) {
                    bestStart = start
                    bestEnd = lastDark
                }
            }
        }
        return if (bestStart < 0) null else bestStart to bestEnd
    }

    fun detect(width: Int, height: Int, lumAt: (Int, Int) -> Int): ArtArea {
        val full = ArtArea(ComicRect(0, 0, width, height), false)
        if (width <= 0 || height <= 0) return full
        val minV = maxOf(MIN_RUN_PX, (height * MIN_RUN_FRACTION).toInt())
        val minH = maxOf(MIN_RUN_PX, (width * MIN_RUN_FRACTION).toInt())
        val vertical = mutableListOf<Line>()
        for (x in 0 until width) {
            val run = borderSpan(height) { y -> lumAt(x, y) < DARK } ?: continue
            if (run.second - run.first + 1 >= minV) vertical += Line(x, run.first, run.second)
        }
        val horizontal = mutableListOf<Line>()
        for (y in 0 until height) {
            val run = longestRun(width) { x -> lumAt(x, y) < DARK } ?: continue
            if (run.second - run.first + 1 >= minH) horizontal += Line(y, run.first, run.second)
        }
        if (vertical.size < 2) return full
        // Merge adjacent columns/rows into single border lines; use the outermost pixel of each group.
        fun groups(lines: List<Line>): List<Line> {
            val out = mutableListOf<Line>()
            var cur: MutableList<Line>? = null
            for (l in lines) {
                val c = cur
                if (c != null && l.pos - c.last().pos <= 3) c += l else {
                    cur = mutableListOf(l)
                    out += l
                }
            }
            return out
        }
        val vGroups = groups(vertical)
        if (vGroups.size < 2) return full
        val leftLine = vGroups.first()
        val rightLine = vGroups.last()
        if (rightLine.pos - leftLine.pos < width * 0.3f) return full
        val left = leftLine.pos
        val right = vGroups.filter { it.pos >= rightLine.pos - 3 }.maxOf { it.pos }
        var top = minOf(leftLine.start, rightLine.start)
        var bottom = maxOf(leftLine.end, rightLine.end)
        // Horizontal frame lines that span most of the frame width refine top/bottom.
        val frameW = right - left
        val hFrame = horizontal.filter { it.end - it.start >= frameW * 0.6f && it.start <= left + frameW * 0.2f && it.end >= right - frameW * 0.2f }
        hFrame.minOfOrNull { it.pos }?.let { if (it < top + height * 0.05f) top = minOf(top, it) }
        hFrame.maxOfOrNull { it.pos }?.let { if (it > bottom - height * 0.05f) bottom = maxOf(bottom, it) }
        if (bottom - top < height * 0.3f) return full
        return ArtArea(ComicRect(left, top, right + 1, bottom + 1), true)
    }

    /**
     * v82: reject a frame that leaves out too much real text. The rejected bounds are kept only so
     * the debug overlay can draw them; filtering then behaves as if no frame was detected.
     */
    fun validate(art: ArtArea, blocks: List<ComicOcrBlock>, pageWidth: Int, pageHeight: Int): ArtArea {
        if (!art.detected || pageWidth <= 0 || pageHeight <= 0) return art
        val a = art.bounds
        val tol = OUTSIDE_TOLERANCE_PX
        val tolerant = a.inflate(tol, tol)
        var total = 0L
        var outside = 0L
        var linesOutside = false
        for (block in blocks) {
            if (!ComicBubbleGrouper.isUsable(block)) continue
            if (isMarginText(block.text) || isStrongCredit(block.text) || ComicStampGeometry.isTranslatorNote(block.text)) continue
            val area = block.bounds.area.toLong()
            val out = (area - block.bounds.intersectionArea(tolerant).toLong()).coerceAtLeast(0L)
            total += area
            outside += out
            if (isOutsideArt(block.bounds, art)) linesOutside = true
        }
        if (total <= 0L) return art
        val share = outside.toFloat() / total.toFloat()
        val small = a.width < pageWidth * 0.60f || a.height < pageHeight * 0.60f
        val reason = when {
            share > 0.20f -> (share * 100f).toInt().toString() + "% of OCR text area is outside the frame"
            small && (linesOutside || share > 0f) -> "frame is smaller than 60% of the page width or height and text lies outside it"
            else -> return art
        }
        return art.copy(detected = false, rejection = reason)
    }

    private val domain = Regex("""(?i)(https?://|www\.)|\b[a-z0-9-]+\.(com|net|org|cn|cc|me|io|xyz|top|vip)\b""")
    private val credit = Regex("""(?i)hosted\s+at|scanlat|\bsubs\b|-subs|no credit|credit(s)? (to|goes)|download (it|this) """)
    private val pageNumber = Regex("""^\s*\d{1,3}\s*[/|]\s*\d{1,3}\s*$""")
    private val watermarkPhrase = Regex("""最快更新|正版授权|极速无广告|追漫[画畫]|最新章节|无广告""")

    /** Cheap text heuristics for margin text. */
    fun isMarginText(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return domain.containsMatchIn(t) || credit.containsMatchIn(t) || pageNumber.matches(t) ||
            watermarkPhrase.containsMatchIn(t)
    }

    fun isOutsideArt(bounds: ComicRect, art: ArtArea): Boolean {
        if (!art.detected) return false
        val a = art.bounds
        val tol = OUTSIDE_TOLERANCE_PX
        // Mostly outside: the centre is outside the frame, or less than half the block overlaps it.
        if (bounds.centerX < a.left - tol || bounds.centerX > a.right + tol) return true
        if (bounds.centerY < a.top - tol || bounds.centerY > a.bottom + tol) return true
        return bounds.intersectionArea(a).toFloat() < bounds.area * 0.5f
    }

    /** True when the block must not be translated, stamped, or merged into a bubble. */
    /**
     * v66: drop a block only when it is clearly outside the page art AND matches a credit/watermark
     * pattern. A real bubble is never dropped just because it sits near an edge or its text happens
     * to contain a credit-like word. When no art frame was detected, fall back to the text pattern.
     */
    fun isNonTranslatable(block: ComicOcrBlock, art: ArtArea): Boolean =
        isNonTranslatable(block, art, 0, 0)

    private val strongCredit = Regex("""(?i)-\s?(subs|scans)\b|(https?://|www\.)|\b[a-z0-9-]+\.(com|net|org|cn|cc|me|io|xyz|top|vip)\b|hosted\s+at|scanlat|最快更新|正版授权|极速无广告|追漫[画畫]""")

    /** v67: strong scanlator/site credit patterns (not ordinary dialogue words). */
    fun isStrongCredit(text: String): Boolean = strongCredit.containsMatchIn(text.trim())

    /** Within ~3% of the page size of the art frame border (inside or outside). */
    fun inMarginBand(bounds: ComicRect, art: ArtArea, pageWidth: Int, pageHeight: Int): Boolean {
        if (!art.detected) return false
        if (isOutsideArt(bounds, art)) return true
        val a = art.bounds
        val bandY = (pageHeight * 0.03f).toInt().coerceAtLeast(12)
        val bandX = (pageWidth * 0.03f).toInt().coerceAtLeast(12)
        return bounds.top <= a.top + bandY || bounds.bottom >= a.bottom - bandY ||
            bounds.left <= a.left + bandX || bounds.right >= a.right - bandX
    }

    fun isNonTranslatable(block: ComicOcrBlock, art: ArtArea, pageWidth: Int, pageHeight: Int): Boolean {
        if (!art.detected) return isMarginText(block.text)
        if (isOutsideArt(block.bounds, art) && isMarginText(block.text)) return true
        // v67: strong credit patterns also drop inside the margin band near the frame edge.
        return isStrongCredit(block.text) && pageHeight > 0 && inMarginBand(block.bounds, art, pageWidth, pageHeight)
    }

    fun filter(blocks: List<ComicOcrBlock>, art: ArtArea): List<ComicOcrBlock> =
        filter(blocks, art, 0, 0)

    fun filter(blocks: List<ComicOcrBlock>, art: ArtArea, pageWidth: Int, pageHeight: Int): List<ComicOcrBlock> =
        blocks.filterNot { isNonTranslatable(it, art, pageWidth, pageHeight) }
}
