package com.grokbookreader.app.comic

object ComicBubbleGrouper {
    private const val MIN_BOX_PX = 8
    private const val MIN_AREA_PX = 64

    fun group(
        blocks: List<ComicOcrBlock>,
        rightToLeft: Boolean,
    ): List<ComicBubble> {
        val usable = blocks.filter { isUsable(it) }
        if (usable.isEmpty()) return emptyList()
        val clusters = mergeClusters(usable)
        val ordered = sortReadingOrder(clusters, rightToLeft)
        return ordered.mapIndexed { index, cluster ->
            ComicBubble(
                id = index + 1,
                sourceText = joinClusterText(cluster, rightToLeft),
                boundsPx = clusterBounds(cluster),
                originalLineHeightPx = medianLineHeight(cluster),
            )
        }
    }

    fun isUsable(block: ComicOcrBlock): Boolean {
        val text = block.text.trim()
        if (text.isEmpty()) return false
        if (text.none { it.isLetterOrDigit() }) return false
        if (block.bounds.width < MIN_BOX_PX || block.bounds.height < MIN_BOX_PX) return false
        if (block.bounds.width * block.bounds.height < MIN_AREA_PX) return false
        return true
    }

    private fun mergeClusters(blocks: List<ComicOcrBlock>): List<List<ComicOcrBlock>> {
        val parent = IntArray(blocks.size) { it }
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
        for (i in blocks.indices) {
            for (j in i + 1 until blocks.size) {
                if (sameBubble(blocks[i].bounds, blocks[j].bounds)) union(i, j)
            }
        }
        return blocks.indices.groupBy { find(it) }.values.map { indices -> indices.map { blocks[it] } }
    }

    internal fun sameBubble(a: ComicRect, b: ComicRect): Boolean {
        val line = maxOf(a.height, b.height).coerceAtLeast(1)
        val verticalGap = gap(a.top, a.bottom, b.top, b.bottom)
        val horizontalGap = gap(a.left, a.right, b.left, b.right)
        val horizontalOverlap = overlap(a.left, a.right, b.left, b.right)
        val verticalOverlap = overlap(a.top, a.bottom, b.top, b.bottom)
        val minWidth = minOf(a.width, b.width).coerceAtLeast(1)
        val minHeight = minOf(a.height, b.height).coerceAtLeast(1)
        val stacked = verticalGap <= (line * 0.75f).toInt().coerceAtLeast(6) &&
            (horizontalOverlap.toFloat() / minWidth >= 0.25f || horizontalGap <= (line * 0.55f).toInt())
        val sideBySide = horizontalGap <= (maxOf(a.width, b.width) * 0.45f).toInt().coerceAtLeast(8) &&
            verticalOverlap.toFloat() / minHeight >= 0.35f &&
            verticalGap <= (line * 0.35f).toInt()
        val verticalColumns = a.height > a.width * 1.25f && b.height > b.width * 1.25f &&
            horizontalGap <= (maxOf(a.width, b.width) * 0.85f).toInt().coerceAtLeast(8) &&
            verticalOverlap.toFloat() / minHeight >= 0.30f
        return stacked || sideBySide || verticalColumns
    }

    private fun sortReadingOrder(
        clusters: List<List<ComicOcrBlock>>,
        rightToLeft: Boolean,
    ): List<List<ComicOcrBlock>> {
        val withBounds = clusters.map { it to clusterBounds(it) }.sortedBy { it.second.top }
        val bands = mutableListOf<MutableList<Pair<List<ComicOcrBlock>, ComicRect>>>()
        for (item in withBounds) {
            val band = bands.lastOrNull()
            if (band == null) {
                bands += mutableListOf(item)
                continue
            }
            val bandBottom = band.maxOf { it.second.bottom }
            val bandTop = band.minOf { it.second.top }
            val bandHeight = (bandBottom - bandTop).coerceAtLeast(1)
            val overlapsBand = item.second.top < bandBottom - (bandHeight * 0.35f).toInt()
            if (overlapsBand) band += item else bands += mutableListOf(item)
        }
        return bands.flatMap { band ->
            val sorted = if (rightToLeft) {
                band.sortedByDescending { it.second.right }
            } else {
                band.sortedBy { it.second.left }
            }
            sorted.map { it.first }
        }
    }

    private fun joinClusterText(cluster: List<ComicOcrBlock>, rightToLeft: Boolean): String {
        val vertical = cluster.count { it.bounds.height > it.bounds.width * 1.25f } * 2 >= cluster.size
        val ordered = if (vertical) {
            cluster.sortedWith(compareByDescending<ComicOcrBlock> { it.bounds.right }.thenBy { it.bounds.top })
        } else if (rightToLeft) {
            cluster.sortedWith(compareBy<ComicOcrBlock> { it.bounds.top }.thenByDescending { it.bounds.right })
        } else {
            cluster.sortedWith(compareBy<ComicOcrBlock> { it.bounds.top }.thenBy { it.bounds.left })
        }
        return ordered.fold("") { acc, block ->
            val next = block.text.trim()
            if (acc.isEmpty()) next else if (needsSpace(acc, next)) "$acc $next" else acc + next
        }
    }

    private fun needsSpace(left: String, right: String): Boolean {
        val a = left.lastOrNull() ?: return false
        val b = right.firstOrNull() ?: return false
        return !isCjk(a) && !isCjk(b)
    }

    private fun isCjk(ch: Char): Boolean {
        val block = Character.UnicodeBlock.of(ch)
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
            block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A ||
            block == Character.UnicodeBlock.HIRAGANA ||
            block == Character.UnicodeBlock.KATAKANA ||
            block == Character.UnicodeBlock.HANGUL_SYLLABLES ||
            block == Character.UnicodeBlock.HANGUL_JAMO ||
            block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
    }

    private fun clusterBounds(cluster: List<ComicOcrBlock>): ComicRect =
        cluster.map { it.bounds }.reduce { acc, rect -> acc.union(rect) }

    private fun medianLineHeight(cluster: List<ComicOcrBlock>): Int {
        val heights = cluster.map { it.bounds.height.coerceAtLeast(1) }.sorted()
        return heights[heights.size / 2]
    }

    private fun gap(a0: Int, a1: Int, b0: Int, b1: Int): Int {
        return when {
            a1 < b0 -> b0 - a1
            b1 < a0 -> a0 - b1
            else -> 0
        }
    }

    private fun overlap(a0: Int, a1: Int, b0: Int, b1: Int): Int =
        (minOf(a1, b1) - maxOf(a0, b0)).coerceAtLeast(0)
}
