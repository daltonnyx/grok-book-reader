package com.grokbookreader.app.comic

import android.graphics.Bitmap

/**
 * Connected near-white regions of a comic page, built from the shared [ComicPageGrid].
 *
 * Cells covered by OCR line boxes are forced interior so dark glyphs do not split a bubble.
 * The fill travels only through near-white cells (and forced interior cells), so it stops at
 * dark bubble outlines and panel borders. A speech bubble that crosses a panel border stays
 * one region because its white interior is continuous through the gap.
 */
class ComicWhiteRegions private constructor(
    private val cols: Int,
    private val rows: Int,
    private val step: Int,
    private val labels: IntArray,
    private val regionOfBlock: Map<Long, Int>,
    private val regionBounds: Map<Int, ComicRect>,
) {
    enum class Relation { SAME, DIFFERENT, UNKNOWN }

    fun relation(a: ComicRect, b: ComicRect): Relation {
        val ra = regionOf(a)
        val rb = regionOf(b)
        if (ra < 0 || rb < 0) return Relation.UNKNOWN
        return if (ra == rb) Relation.SAME else Relation.DIFFERENT
    }

    fun regionOf(box: ComicRect): Int {
        regionOfBlock[key(box)]?.let { return it }
        return regionUnder(box)
    }

    /** Bounding box of the white region containing [box], for debug overlay display. */
    fun boundsOf(box: ComicRect): ComicRect? {
        val id = regionOf(box)
        if (id < 0) return null
        return regionBounds[id]
    }

    private fun regionUnder(box: ComicRect): Int {
        if (cols <= 0 || rows <= 0) return -1
        val c0 = (box.left / step).coerceIn(0, cols - 1)
        val c1 = ((box.right - 1) / step).coerceIn(0, cols - 1)
        val r0 = (box.top / step).coerceIn(0, rows - 1)
        val r1 = ((box.bottom - 1) / step).coerceIn(0, rows - 1)
        val counts = HashMap<Int, Int>()
        var labeled = 0
        for (r in r0..r1) {
            for (c in c0..c1) {
                val label = labels[r * cols + c]
                if (label < 0) continue
                counts[label] = (counts[label] ?: 0) + 1
                labeled++
            }
        }
        if (labeled == 0) return -1
        return counts.maxByOrNull { it.value }?.key ?: -1
    }

    companion object {
        const val STEP_PX = ComicPageGrid.STEP_PX
        private const val NEAR_WHITE_MIN = 225
        private const val WHITE_FRACTION = 0.28f

        fun fromBitmap(bitmap: Bitmap, blocks: List<ComicRect>): ComicWhiteRegions? {
            val grid = ComicPageGrid.fromBitmap(bitmap, STEP_PX) ?: return null
            return fromGrid(grid, blocks)
        }

        fun fromPixels(
            width: Int,
            height: Int,
            blocks: List<ComicRect>,
            pixelAt: (Int, Int) -> Int,
        ): ComicWhiteRegions = fromGrid(ComicPageGrid.fromPixels(width, height, STEP_PX, pixelAt), blocks)

        fun fromGrid(
            grid: ComicPageGrid,
            blocks: List<ComicRect>,
        ): ComicWhiteRegions {
            val cols = grid.cols
            val rows = grid.rows
            val step = grid.step
            val lum = grid.lum
            val total = cols * rows
            val forced = BooleanArray(total)
            for (box in blocks) {
                val c0 = (box.left / step).coerceIn(0, cols - 1)
                val c1 = ((box.right - 1).coerceAtLeast(box.left) / step).coerceIn(0, cols - 1)
                val r0 = (box.top / step).coerceIn(0, rows - 1)
                val r1 = ((box.bottom - 1).coerceAtLeast(box.top) / step).coerceIn(0, rows - 1)
                for (r in r0..r1) {
                    val off = r * cols
                    for (c in c0..c1) forced[off + c] = true
                }
            }
            val open = BooleanArray(total) { i -> lum[i] >= NEAR_WHITE_MIN || forced[i] }
            val labels = IntArray(total) { -1 }
            val queue = IntArray(total)
            val regionBounds = HashMap<Int, ComicRect>()
            var nextLabel = 0
            for (start in 0 until total) {
                if (!open[start] || labels[start] >= 0) continue
                val label = nextLabel++
                var head = 0
                var tail = 0
                labels[start] = label
                queue[tail++] = start
                var minC = start % cols
                var maxC = minC
                var minR = start / cols
                var maxR = minR
                while (head < tail) {
                    val cur = queue[head++]
                    val r = cur / cols
                    val c = cur - r * cols
                    if (c < minC) minC = c
                    if (c > maxC) maxC = c
                    if (r < minR) minR = r
                    if (r > maxR) maxR = r
                    if (c > 0) {
                        val n = cur - 1
                        if (open[n] && labels[n] < 0) { labels[n] = label; queue[tail++] = n }
                    }
                    if (c + 1 < cols) {
                        val n = cur + 1
                        if (open[n] && labels[n] < 0) { labels[n] = label; queue[tail++] = n }
                    }
                    if (r > 0) {
                        val n = cur - cols
                        if (open[n] && labels[n] < 0) { labels[n] = label; queue[tail++] = n }
                    }
                    if (r + 1 < rows) {
                        val n = cur + cols
                        if (open[n] && labels[n] < 0) { labels[n] = label; queue[tail++] = n }
                    }
                }
                regionBounds[label] = ComicRect(
                    left = (minC * step).coerceAtLeast(0),
                    top = (minR * step).coerceAtLeast(0),
                    right = ((maxC + 1) * step).coerceAtMost(grid.width),
                    bottom = ((maxR + 1) * step).coerceAtMost(grid.height),
                )
            }
            val blockMap = HashMap<Long, Int>(blocks.size * 2)
            for (box in blocks) {
                val c0 = (box.left / step).coerceIn(0, cols - 1)
                val c1 = ((box.right - 1).coerceAtLeast(box.left) / step).coerceIn(0, cols - 1)
                val r0 = (box.top / step).coerceIn(0, rows - 1)
                val r1 = ((box.bottom - 1).coerceAtLeast(box.top) / step).coerceIn(0, rows - 1)
                var cells = 0
                var white = 0
                var majorityLabel = -1
                val counts = HashMap<Int, Int>()
                for (r in r0..r1) {
                    val off = r * cols
                    for (c in c0..c1) {
                        val idx = off + c
                        cells++
                        if (lum[idx] >= NEAR_WHITE_MIN) white++
                        val lb = labels[idx]
                        if (lb >= 0) counts[lb] = (counts[lb] ?: 0) + 1
                    }
                }
                if (cells > 0 && white.toFloat() / cells >= WHITE_FRACTION) {
                    majorityLabel = counts.maxByOrNull { it.value }?.key ?: -1
                }
                blockMap[key(box)] = majorityLabel
            }
            return ComicWhiteRegions(cols, rows, step, labels, blockMap, regionBounds)
        }

        private fun key(b: ComicRect): Long {
            var h = b.left.toLong()
            h = h * 31L + b.top
            h = h * 31L + b.right
            h = h * 31L + b.bottom
            return h
        }
    }
}
