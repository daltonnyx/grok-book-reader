package com.grokbookreader.app.comic

object ComicBubbleGrouper {
    private const val MIN_BOX_PX = 8
    private const val MIN_AREA_PX = 64
    private const val MAX_THICKNESS_RATIO = 2.6f
    const val MAX_UNION_AREA_RATIO = 1.9f

    fun group(
        blocks: List<ComicOcrBlock>,
        rightToLeft: Boolean,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)? = null,
    ): List<ComicBubble> {
        val usable = blocks.filter { isUsable(it) }
        if (usable.isEmpty()) return emptyList()
        val clusters = mergeClusters(usable, hasBoundaryBetween)
        val ordered = sortReadingOrder(clusters, rightToLeft)
        return ordered.mapIndexed { index, cluster ->
            ComicBubble(
                id = index + 1,
                sourceText = joinClusterText(cluster, rightToLeft),
                boundsPx = clusterBounds(cluster),
                originalLineHeightPx = medianGlyphThickness(cluster),
                angleDegrees = representativeAngle(cluster),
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

    private fun mergeClusters(
        blocks: List<ComicOcrBlock>,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)?,
    ): List<List<ComicOcrBlock>> {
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
                if (!sameBubble(blocks[i], blocks[j])) continue
                // Only check the adjacent candidate pair (i, j) itself; scanning non-adjacent
                // cluster pairs would shoot rays through intermediate text lines inside the
                // same bubble and shatter 3+ line bubbles.
                if (hasBoundaryBetween != null && hasBoundaryBetween(blocks[i].bounds, blocks[j].bounds)) {
                    continue
                }
                union(i, j)
            }
        }
        return blocks.indices.groupBy { find(it) }.values.map { indices -> indices.map { blocks[it] } }
    }

    internal fun sameBubble(a: ComicRect, b: ComicRect): Boolean =
        sameBubble(
            ComicOcrBlock(text = "line", bounds = a),
            ComicOcrBlock(text = "line", bounds = b),
        )

    internal fun sameBubble(a: ComicOcrBlock, b: ComicOcrBlock): Boolean {
        val angleA = ComicTextOrientation.resolvedAngle(a)
        val angleB = ComicTextOrientation.resolvedAngle(b)
        val uprightA = kotlin.math.abs(angleA) < ComicTextOrientation.UPRIGHT_MAX_DEGREES
        val uprightB = kotlin.math.abs(angleB) < ComicTextOrientation.UPRIGHT_MAX_DEGREES
        if (uprightA != uprightB) return false
        if (ComicTextOrientation.angleDiff(angleA, angleB) > ComicTextOrientation.MERGE_ANGLE_LIMIT) return false
        val rotatedA = ComicTextOrientation.isRotatedLatinBanner(a.text, a.bounds, a.angleDegrees) ||
            ComicTextOrientation.isNearVertical(angleA)
        val rotatedB = ComicTextOrientation.isRotatedLatinBanner(b.text, b.bounds, b.angleDegrees) ||
            ComicTextOrientation.isNearVertical(angleB)
        if (rotatedA != rotatedB) return false
        // v63: never merge a sound effect / FX note with speech text, even when they touch.
        // v69: translator notes never join a speech bubble.
        if (ComicStampGeometry.isTranslatorNote(a.text) || ComicStampGeometry.isTranslatorNote(b.text)) return false
        val fxA = ComicBubbleMatch.isFx(a.text, a.bounds)
        val fxB = ComicBubbleMatch.isFx(b.text, b.bounds)
        if (fxA != fxB) return false

        val thicknessA = ComicTextOrientation.glyphThicknessPx(a)
        val thicknessB = ComicTextOrientation.glyphThicknessPx(b)
        if (maxOf(thicknessA, thicknessB) > minOf(thicknessA, thicknessB) * MAX_THICKNESS_RATIO) return false

        val line = maxOf(thicknessA, thicknessB).coerceAtLeast(1)
        val verticalGap = gap(a.bounds.top, a.bounds.bottom, b.bounds.top, b.bounds.bottom)
        val horizontalGap = gap(a.bounds.left, a.bounds.right, b.bounds.left, b.bounds.right)
        val horizontalOverlap = overlap(a.bounds.left, a.bounds.right, b.bounds.left, b.bounds.right)
        val verticalOverlap = overlap(a.bounds.top, a.bounds.bottom, b.bounds.top, b.bounds.bottom)
        val minWidth = minOf(a.bounds.width, b.bounds.width).coerceAtLeast(1)
        val minHeight = minOf(a.bounds.height, b.bounds.height).coerceAtLeast(1)
        val stacked = verticalGap <= (line * 0.75f).toInt().coerceAtLeast(6) &&
            (horizontalOverlap.toFloat() / minWidth >= 0.25f || horizontalGap <= (line * 0.55f).toInt())
        // Side-by-side fragments of one horizontal line only sit a small gap apart (roughly a
        // word space), scaled to glyph thickness. The old maxWidth * 0.45 threshold glued
        // neighbouring bubbles and narration boxes together.
        val sideBySide = horizontalGap > 0 &&
            horizontalGap <= (line * 1.15f).toInt().coerceAtLeast(6) &&
            verticalOverlap.toFloat() / minHeight >= 0.55f
        val verticalColumns = ComicTextOrientation.isCjkVerticalColumn(a) &&
            ComicTextOrientation.isCjkVerticalColumn(b) &&
            horizontalGap <= (maxOf(a.bounds.width, b.bounds.width) * 0.85f).toInt().coerceAtLeast(8) &&
            verticalOverlap.toFloat() / minHeight >= 0.30f
        if (!(stacked || sideBySide || verticalColumns)) return false
        // v64: never join blocks separated by a large gap (more than ~1.5x the line height).
        val lineGap = (line * 1.5f).toInt().coerceAtLeast(8)
        if (verticalGap > lineGap || horizontalGap > lineGap && !verticalColumns) return false
        if (verticalColumns && horizontalGap > (line * 1.5f).toInt().coerceAtLeast(8) &&
            horizontalGap > (maxOf(a.bounds.width, b.bounds.width) * 0.85f).toInt()
        ) return false
        // v64: area-ratio guard. Lines of one bubble stack into a box close to the sum of their areas;
        // a far or much wider stray line (margin watermark) makes the union much larger than the parts.
        val union = a.bounds.union(b.bounds)
        val parts = (a.bounds.area + b.bounds.area).coerceAtLeast(1)
        if (union.area.toFloat() / parts.toFloat() > MAX_UNION_AREA_RATIO) return false
        return true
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
        val vertical = cluster.count { ComicTextOrientation.isCjkVerticalColumn(it) } * 2 >= cluster.size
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
        return !ComicTextOrientation.isCjk(a) && !ComicTextOrientation.isCjk(b)
    }

    private fun clusterBounds(cluster: List<ComicOcrBlock>): ComicRect =
        cluster.map { it.bounds }.reduce { acc, rect -> acc.union(rect) }

    private fun medianGlyphThickness(cluster: List<ComicOcrBlock>): Int {
        val heights = cluster.map { ComicTextOrientation.glyphThicknessPx(it) }.sorted()
        return heights[heights.size / 2]
    }

    private fun representativeAngle(cluster: List<ComicOcrBlock>): Float {
        val angles = cluster.map { ComicTextOrientation.resolvedAngle(it) }.sorted()
        return angles[angles.size / 2]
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
