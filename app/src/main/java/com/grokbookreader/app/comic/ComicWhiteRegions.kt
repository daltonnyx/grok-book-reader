package com.grokbookreader.app.comic

import android.graphics.Bitmap

/**
 * v80: connected near-white regions of a comic page.
 *
 * One coarse luminance grid is built per page. Cells covered by OCR line boxes are forced
 * interior so dark glyphs do not split a bubble. The fill only travels through near-white
 * cells (and those forced interior cells), so it stops at dark bubble outlines and panel
 * borders. A speech bubble that itself crosses a panel border stays one region, because its
 * white interior is continuous through the gap.
 *
 * Two text pieces in white bubbles belong together only when they sit in the same region.
 */
class ComicWhiteRegions private constructor(
    private val cols: Int,
    private val rows: Int,
    private val step: Int,
    private val labels: IntArray,
    private val regionOfBlock: Map<Long, Int>,
) {
    enum class Relation { SAME, DIFFERENT, UNKNOWN }

    /** Compare two text boxes (OCR lines or group unions). */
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
        const val STEP_PX = 4
        private const val NEAR_WHITE_MIN = 225
        private const val WHITE_FRACTION = 0.28f

        fun fromBitmap(bitmap: Bitmap, blocks: List<ComicRect>): ComicWhiteRegions? {
            if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            return fromPixels(w, h, blocks) { x, y -> pixels[y * w + x] }
        }

        fun fromPixels(
            width: Int,
            height: Int,
            blocks: List<ComicRect>,
            pixelAt: (Int, Int) -> Int,
        ): ComicWhiteRegions {
            val step = STEP_PX
            val cols = ((width + step - 1) / step).coerceAtLeast(1)
            val rows = ((height + step - 1) / step).coerceAtLeast(1)
            val lum = IntArray(cols * rows)
            for (r in 0 until rows) {
                val y = (r * step + step / 2).coerceAtMost(height - 1)
                for (c in 0 until cols) {
                    val x = (c * step + step / 2).coerceAtMost(width - 1)
                    lum[r * cols + c] = luminance(pixelAt(x, y))
                }
            }
            val forced = BooleanArray(cols * rows)
            for (box in blocks) {
                val c0 = (box.left / step).coerceIn(0, cols - 1)
                val c1 = ((box.right - 1).coerceAtLeast(box.left) / step).coerceIn(0, cols - 1)
                val r0 = (box.top / step).coerceIn(0, rows - 1)
                val r1 = ((box.bottom - 1).coerceAtLeast(box.top) / step).coerceIn(0, rows - 1)
                for (r in r0..r1) for (c in c0..c1) forced[r * cols + c] = true
            }
            val passable = BooleanArray(cols * rows) { i -> lum[i] >= NEAR_WHITE_MIN || forced[i] }
            // A forced cell that is dark and touches no near-white cell is just ink/art, not bubble interior.
            // Keep forced cells passable so glyphs inside a white bubble connect; a forced cell on dark art
            // is still passable, but it cannot cross a dark outline unless the outline is inside an OCR box.
            val labels = IntArray(cols * rows) { -1 }
            var next = 0
            val queue = IntArray(cols * rows)
            for (start in passable.indices) {
                if (!passable[start] || labels[start] >= 0) continue
                var head = 0
                var tail = 0
                queue[tail++] = start
                labels[start] = next
                while (head < tail) {
                    val idx = queue[head++]
                    val r = idx / cols
                    val c = idx % cols
                    fun visit(nc: Int, nr: Int) {
                        if (nc < 0 || nc >= cols || nr < 0 || nr >= rows) return
                        val n = nr * cols + nc
                        if (!passable[n] || labels[n] >= 0) return
                        labels[n] = next
                        queue[tail++] = n
                    }
                    visit(c - 1, r)
                    visit(c + 1, r)
                    visit(c, r - 1)
                    visit(c, r + 1)
                }
                next++
            }
            val regions = ComicWhiteRegions(cols, rows, step, labels, emptyMap())
            val map = HashMap<Long, Int>()
            for (box in blocks) {
                map[key(box)] = classify(box, cols, rows, step, lum, labels)
            }
            return ComicWhiteRegions(cols, rows, step, labels, map)
        }

        private fun classify(
            box: ComicRect,
            cols: Int,
            rows: Int,
            step: Int,
            lum: IntArray,
            labels: IntArray,
        ): Int {
            val c0 = (box.left / step).coerceIn(0, cols - 1)
            val c1 = ((box.right - 1).coerceAtLeast(box.left) / step).coerceIn(0, cols - 1)
            val r0 = (box.top / step).coerceIn(0, rows - 1)
            val r1 = ((box.bottom - 1).coerceAtLeast(box.top) / step).coerceIn(0, rows - 1)
            var total = 0
            var white = 0
            val counts = HashMap<Int, Int>()
            for (r in r0..r1) {
                for (c in c0..c1) {
                    total++
                    val i = r * cols + c
                    if (lum[i] >= NEAR_WHITE_MIN) white++
                    val label = labels[i]
                    if (label >= 0) counts[label] = (counts[label] ?: 0) + 1
                }
            }
            if (total == 0 || white.toFloat() / total < WHITE_FRACTION) return -1
            return counts.maxByOrNull { it.value }?.key ?: -1
        }

        private fun key(box: ComicRect): Long =
            (box.left.toLong() and 0xFFFF) or
                ((box.top.toLong() and 0xFFFF) shl 16) or
                ((box.right.toLong() and 0xFFFF) shl 32) or
                ((box.bottom.toLong() and 0xFFFF) shl 48)

        private fun luminance(color: Int): Int {
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            return (0.299 * r + 0.587 * g + 0.114 * b).toInt()
        }
    }
}
