package com.grokbookreader.app.comic

data class ComicOcrTile(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val scale: Float,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

object ComicOcrTiles {
    const val WIDE_RATIO = 1.1f
    const val LARGE_WIDTH_PX = 1200
    const val OVERLAP_FRACTION = 0.06f
    const val UPSCALE = 1.5f
    const val UPSCALE_BELOW_WIDTH_PX = 1400

    fun shouldTile(width: Int, height: Int): Boolean =
        width > height * WIDE_RATIO || width >= LARGE_WIDTH_PX

    fun leftRightTiles(width: Int, height: Int): List<ComicOcrTile> {
        val safeWidth = width.coerceAtLeast(1)
        val safeHeight = height.coerceAtLeast(1)
        val overlap = (safeWidth * OVERLAP_FRACTION).toInt().coerceAtLeast(1)
        val mid = safeWidth / 2
        val leftRight = (mid + overlap / 2).coerceIn(1, safeWidth)
        val rightLeft = (mid - overlap / 2).coerceIn(0, safeWidth - 1)
        return listOf(
            tile(0, 0, leftRight, safeHeight),
            tile(rightLeft, 0, safeWidth, safeHeight),
        )
    }

    fun mapBoxToCrop(box: ComicRect, tile: ComicOcrTile): ComicRect {
        val scale = tile.scale.takeIf { it > 0f } ?: 1f
        return ComicRect(
            left = tile.left + (box.left / scale).toInt(),
            top = tile.top + (box.top / scale).toInt(),
            right = tile.left + (box.right / scale).toInt(),
            bottom = tile.top + (box.bottom / scale).toInt(),
        )
    }

    private fun tile(left: Int, top: Int, right: Int, bottom: Int): ComicOcrTile {
        val tileWidth = (right - left).coerceAtLeast(1)
        val scale = if (tileWidth < UPSCALE_BELOW_WIDTH_PX) UPSCALE else 1f
        return ComicOcrTile(left, top, right, bottom, scale)
    }
}

object ComicOcrMerger {
    const val IOU_MERGE = 0.50f
    const val CONTAIN_MERGE = 0.80f

    fun merge(vararg groups: List<ComicOcrBlock>): List<ComicOcrBlock> =
        merge(groups.flatMap { it })

    fun merge(blocks: List<ComicOcrBlock>): List<ComicOcrBlock> {
        val usable = blocks.filter { it.text.isNotBlank() && it.bounds.width > 0 && it.bounds.height > 0 }
        if (usable.isEmpty()) return emptyList()
        val parent = IntArray(usable.size) { it }
        fun find(index: Int): Int {
            var current = index
            while (parent[current] != current) {
                parent[current] = parent[parent[current]]
                current = parent[current]
            }
            return current
        }
        fun union(a: Int, b: Int) {
            val rootA = find(a)
            val rootB = find(b)
            if (rootA != rootB) parent[rootB] = rootA
        }
        for (i in usable.indices) {
            for (j in i + 1 until usable.size) {
                if (shouldMerge(usable[i], usable[j])) union(i, j)
            }
        }
        return usable.indices
            .groupBy { find(it) }
            .values
            .map { indices -> combine(indices.map { usable[it] }) }
            .sortedWith(compareBy<ComicOcrBlock> { it.bounds.top }.thenBy { it.bounds.left })
    }

    /** v66: never merge a credit/watermark line with other text, so one credit line cannot drop a bubble. */
    fun shouldMerge(a: ComicOcrBlock, b: ComicOcrBlock): Boolean {
        if (ComicPageArt.isMarginText(a.text) != ComicPageArt.isMarginText(b.text)) return false
        if (ComicStampGeometry.isTranslatorNote(a.text) != ComicStampGeometry.isTranslatorNote(b.text)) return false
        return shouldMerge(a.bounds, b.bounds)
    }

    fun shouldMerge(a: ComicRect, b: ComicRect): Boolean {
        if (a.iou(b) >= IOU_MERGE) return true
        if (a.mostlyContains(b, CONTAIN_MERGE) || b.mostlyContains(a, CONTAIN_MERGE)) return true
        // v72: merge left/right tile-split halves of the same line that overlap horizontally in the tile seam.
        val vOverlap = (minOf(a.bottom, b.bottom) - maxOf(a.top, b.top)).coerceAtLeast(0)
        val hOverlap = (minOf(a.right, b.right) - maxOf(a.left, b.left)).coerceAtLeast(0)
        val minH = minOf(a.height, b.height).coerceAtLeast(1)
        return hOverlap > 0 && vOverlap.toFloat() / minH >= 0.65f
    }

    private fun combine(cluster: List<ComicOcrBlock>): ComicOcrBlock {
        val bounds = cluster.map { it.bounds }.reduce { acc, rect -> acc.union(rect) }
        val text = cluster.map { it.text.trim() }.reduce { acc, next -> betterText(acc, next) }
        val angle = cluster.maxBy { kotlin.math.abs(it.angleDegrees) }.angleDegrees
        return ComicOcrBlock(text = text, bounds = bounds, angleDegrees = angle)
    }

    internal fun betterText(left: String, right: String): String {
        val a = left.trim()
        val b = right.trim()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        if (a.contains(b, ignoreCase = true) && a.length >= b.length) return a
        if (b.contains(a, ignoreCase = true) && b.length >= a.length) return b
        return if (b.length > a.length) b else a
    }
}
