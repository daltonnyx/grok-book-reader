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
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)? = null,
        regions: ComicWhiteRegions? = null,
    ): List<ComicBubble> {
        val usable = blocks.filter { isUsable(it) }
        if (usable.isEmpty()) return emptyList()
        whiteRegions = regions
        try {
        val joined = joinRowFragments(usable, rightToLeft, hasLongPanelBorder, hasBoundaryBetween)
        val clusters = mergeRowAlignedGroups(
            mergeThinLatinFragments(
                absorbEdgeFragments(mergeClusters(joined, hasBoundaryBetween), hasBoundaryBetween),
            ),
            hasLongPanelBorder,
            hasBoundaryBetween,
        )
        val ordered = sortReadingOrder(clusters, rightToLeft)
        return ordered.mapIndexed { index, cluster ->
            ComicBubble(
                id = index + 1,
                sourceText = joinClusterText(cluster, rightToLeft),
                boundsPx = clusterBounds(cluster),
                originalLineHeightPx = medianGlyphThickness(cluster),
                angleDegrees = representativeAngle(cluster),
                lineBoxesPx = cluster.map { it.bounds },
            )
        }
        } finally {
            whiteRegions = null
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
                if (regionsForbid(blocks[i].bounds, blocks[j].bounds)) continue
                if (!sameWhiteRegion(blocks[i].bounds, blocks[j].bounds) &&
                    hasBoundaryBetween != null && hasBoundaryBetween(blocks[i].bounds, blocks[j].bounds)
                ) {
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
        val upperBlock = if (a.bounds.top <= b.bounds.top) a else b
        val lowerBlock = if (a.bounds.top <= b.bounds.top) b else a
        val hyphenContinuation = upperBlock.text.trimEnd().endsWith("-") &&
            lowerBlock.text.trimStart().firstOrNull()?.isLetter() == true
        val maxStackGap = when {
            hyphenContinuation -> (line * 1.25f).toInt().coerceAtLeast(8)
            horizontalOverlap.toFloat() / minWidth >= 0.40f -> (line * 0.90f).toInt().coerceAtLeast(6)
            else -> (line * 0.75f).toInt().coerceAtLeast(6)
        }
        val stacked = verticalGap <= maxStackGap &&
            (horizontalOverlap.toFloat() / minWidth >= 0.25f || horizontalGap <= (line * 0.55f).toInt())
        // Side-by-side fragments of one horizontal line only sit a small gap apart (roughly a
        // word space), scaled to glyph thickness. The old maxWidth * 0.45 threshold glued
        // neighbouring bubbles and narration boxes together.
        val sideBySide = horizontalGap >= 0 &&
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
        if (regionsForbid(a.bounds, b.bounds)) return false
        if (bothNonWhite(a.bounds, b.bounds)) {
            val strict = (line * 0.7f).toInt().coerceAtLeast(4)
            if (verticalGap > strict || horizontalGap > strict) return false
        }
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

    /**
     * v80: white-region test for the current [group] call. Null when the page pixels are unavailable
     * (unit tests that only pass boundary lambdas), which keeps the older distance rules.
     */
    private var whiteRegions: ComicWhiteRegions? = null

    private fun regionRelation(a: ComicRect, b: ComicRect): ComicWhiteRegions.Relation =
        whiteRegions?.relation(a, b) ?: ComicWhiteRegions.Relation.UNKNOWN

    /** Different white regions are never the same bubble. */
    private fun regionsForbid(a: ComicRect, b: ComicRect): Boolean =
        regionRelation(a, b) == ComicWhiteRegions.Relation.DIFFERENT

    private fun sameWhiteRegion(a: ComicRect, b: ComicRect): Boolean =
        regionRelation(a, b) == ComicWhiteRegions.Relation.SAME

    /** Neither box sits in a white bubble, so distance rules are stricter. */
    private fun bothNonWhite(a: ComicRect, b: ComicRect): Boolean =
        whiteRegions != null && whiteRegions!!.regionOf(a) < 0 && whiteRegions!!.regionOf(b) < 0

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
            when {
                acc.isEmpty() -> next
                isHyphenBreak(acc, next) -> acc.dropLast(1) + next
                needsSpace(acc, next) -> "$acc $next"
                else -> acc + next
            }
        }
    }

    private fun isHyphenBreak(left: String, right: String): Boolean {
        if (left.length < 2 || left.last() != '-') return false
        val before = left[left.length - 2]
        val after = right.firstOrNull() ?: return false
        return before.isLetter() && after.isLetter()
    }

    private fun needsSpace(left: String, right: String): Boolean {
        val a = left.lastOrNull() ?: return false
        val b = right.firstOrNull() ?: return false
        return !ComicTextOrientation.isCjk(a) && !ComicTextOrientation.isCjk(b)
    }


    /**
     * v77: clipped right-edge letters (L / , / S / S / !) can survive as a tall one-column Latin group
     * beside the real bubble when the bubble outline is treated as a dark boundary.
     * Merge such a thin group into the adjacent group it touches or nearly touches.
     */
    private fun mergeThinLatinFragments(clusters: List<List<ComicOcrBlock>>): List<List<ComicOcrBlock>> {
        if (clusters.size <= 1) return clusters
        val mutable = clusters.map { it.toMutableList() }.toMutableList()
        val absorbed = BooleanArray(mutable.size)
        for (i in mutable.indices) {
            if (absorbed[i]) continue
            val frag = mutable[i]
            if (!isThinLatinFragment(frag)) continue
            val fb = clusterBounds(frag)
            var bestHost = -1
            var bestGap = Int.MAX_VALUE
            for (j in mutable.indices) {
                if (i == j || absorbed[j]) continue
                val host = mutable[j]
                if (isThinLatinFragment(host)) continue
                if (host.any { ComicBubbleMatch.isFx(it.text, it.bounds) || ComicStampGeometry.isTranslatorNote(it.text) }) continue
                val hb = clusterBounds(host)
                if (hb.area <= fb.area) continue
                val line = medianGlyphThickness(host).coerceAtLeast(1)
                val hGap = gap(fb.left, fb.right, hb.left, hb.right)
                val vGap = gap(fb.top, fb.bottom, hb.top, hb.bottom)
                val beside = hGap <= line.coerceAtLeast(8) && vGap == 0
                val stacked = vGap <= line.coerceAtLeast(8) && hGap == 0
                if (!beside && !stacked) continue
                if (beside) {
                    val vOverlap = overlap(fb.top, fb.bottom, hb.top, hb.bottom)
                    val minH = minOf(fb.height, hb.height).coerceAtLeast(1)
                    if (vOverlap.toFloat() / minH < 0.50f) continue
                } else {
                    val hOverlap = overlap(fb.left, fb.right, hb.left, hb.right)
                    val minW = minOf(fb.width, hb.width).coerceAtLeast(1)
                    if (hOverlap.toFloat() / minW < 0.50f) continue
                }
                if (regionsForbid(fb, hb)) continue
                val gapPx = if (beside) hGap else vGap
                if (gapPx < bestGap) {
                    bestGap = gapPx
                    bestHost = j
                }
            }
            if (bestHost >= 0) {
                mutable[bestHost].addAll(frag)
                absorbed[i] = true
            }
        }
        return mutable.indices.filterNot { absorbed[it] }.map { mutable[it] }
    }

    /** Tall narrow Latin group whose lines are one or two characters, typical of clipped edge letters. */
    fun isThinLatinFragment(cluster: List<ComicOcrBlock>): Boolean {
        if (cluster.isEmpty()) return false
        val text = cluster.joinToString(" ") { it.text }
        if (ComicStampGeometry.isLatin(text).not() && text.any { it.isLetter() && it.code > 0x024F }) return false
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        if (letters.any { ComicTextOrientation.isCjk(it) }) return false
        val bounds = clusterBounds(cluster)
        val shortLines = cluster.all { it.text.trim().filter { ch -> !ch.isWhitespace() }.length <= 2 }
        val tallNarrow = bounds.height > bounds.width * 1.6f
        val line = medianGlyphThickness(cluster).coerceAtLeast(1)
        val narrow = bounds.width < (line * 1.8f).toInt().coerceAtLeast(12)
        return (shortLines && (tallNarrow || narrow)) || (tallNarrow && narrow && cluster.size >= 2)
    }

    fun isThinLatinFragment(bubble: ComicBubble): Boolean {
        val lines = bubble.lineBoxesPx.ifEmpty { listOf(bubble.boundsPx) }
        val blocks = lines.map { ComicOcrBlock(bubble.sourceText, it, bubble.angleDegrees) }
        // Source text is shared; judge by geometry and per-line length when line boxes exist.
        val tokens = bubble.sourceText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val shortSourceLines = tokens.isNotEmpty() && tokens.all { it.length <= 2 }
        val narrowLines = lines.isNotEmpty() && lines.all { it.width <= (it.height * 1.4f).coerceAtLeast(8f) }
        val bounds = bubble.boundsPx
        val tallNarrow = bounds.height > bounds.width * 1.6f
        val line = bubble.originalLineHeightPx.takeIf { it > 0 } ?: bounds.width
        val narrow = bounds.width < (line * 1.8f).coerceAtLeast(12f)
        val latin = lettersAreLatin(bubble.sourceText)
        if (!latin) return false
        return tallNarrow && (shortSourceLines || narrow || narrowLines)
    }

    private fun lettersAreLatin(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        return letters.none { ComicTextOrientation.isCjk(it) }
    }


    /** v78: join OCR pieces that sit on the same row, including clipped left-edge pieces several characters wide. */
    private fun joinRowFragments(
        blocks: List<ComicOcrBlock>,
        rightToLeft: Boolean,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)?,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)?,
    ): List<ComicOcrBlock> {
        val items = blocks.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            outer@ for (i in items.indices) {
                for (j in i + 1 until items.size) {
                    if (!sameRow(items[i], items[j], hasLongPanelBorder, hasBoundaryBetween)) continue
                    val left = if (items[i].bounds.left <= items[j].bounds.left) items[i] else items[j]
                    val right = if (left === items[i]) items[j] else items[i]
                    val text = if (rightToLeft) {
                        listOf(right.text.trim(), left.text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                    } else {
                        listOf(left.text.trim(), right.text.trim()).filter { it.isNotEmpty() }.joinToString(" ")
                    }
                    val merged = ComicOcrBlock(
                        text = text,
                        bounds = items[i].bounds.union(items[j].bounds),
                        angleDegrees = items[i].angleDegrees,
                    )
                    items[i] = merged
                    items.removeAt(j)
                    changed = true
                    break@outer
                }
            }
        }
        return items
    }

    private fun sameRow(
        a: ComicOcrBlock,
        b: ComicOcrBlock,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)?,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)?,
    ): Boolean {
        if (ComicBubbleMatch.isFx(a.text, a.bounds) != ComicBubbleMatch.isFx(b.text, b.bounds)) return false
        if (ComicStampGeometry.isTranslatorNote(a.text) || ComicStampGeometry.isTranslatorNote(b.text)) return false
        val ha = a.bounds.height.coerceAtLeast(1)
        val hb = b.bounds.height.coerceAtLeast(1)
        if (maxOf(ha, hb).toFloat() / minOf(ha, hb) > 1.6f) return false
        val vOverlap = overlap(a.bounds.top, a.bounds.bottom, b.bounds.top, b.bounds.bottom)
        if (vOverlap.toFloat() / minOf(ha, hb) < 0.60f) return false
        val hGap = gap(a.bounds.left, a.bounds.right, b.bounds.left, b.bounds.right)
        val line = maxOf(ha, hb)
        if (hGap > (line * 1.5f).toInt().coerceAtLeast(8)) return false
        // Side-by-side pieces only. Stacked lines are not row fragments.
        val hOverlap = overlap(a.bounds.left, a.bounds.right, b.bounds.left, b.bounds.right)
        if (hOverlap > minOf(a.bounds.width, b.bounds.width) * 0.5f) return false
        if (regionsForbid(a.bounds, b.bounds)) return false
        val sameWhite = sameWhiteRegion(a.bounds, b.bounds)
        if (!sameWhite && hasLongPanelBorder != null && hasLongPanelBorder(a.bounds, b.bounds)) return false
        if (bothNonWhite(a.bounds, b.bounds) && hGap > (line * 0.7f).toInt().coerceAtLeast(4)) return false
        val partial = minOf(a.bounds.width, b.bounds.width) < maxOf(a.bounds.width, b.bounds.width) * 0.75f
        if (!sameWhite && !partial && hasLongPanelBorder == null && hasBoundaryBetween != null && hasBoundaryBetween(a.bounds, b.bounds)) return false
        if (!sameWhite && !partial && hasLongPanelBorder != null && hasBoundaryBetween != null && hasBoundaryBetween(a.bounds, b.bounds)) {
            // A bubble outline between two full lines of similar width is a separate bubble.
            return false
        }
        return true
    }

    /** v78: merge a group whose lines row-align with an adjacent group, regardless of width. */
    private fun mergeRowAlignedGroups(
        clusters: List<List<ComicOcrBlock>>,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)?,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)?,
    ): List<List<ComicOcrBlock>> {
        if (clusters.size <= 1) return clusters
        val mutable = clusters.map { it.toMutableList() }.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            outer@ for (i in mutable.indices) {
                for (j in i + 1 until mutable.size) {
                    if (!groupsRowAligned(mutable[i], mutable[j], hasLongPanelBorder, hasBoundaryBetween)) continue
                    mutable[i].addAll(mutable[j])
                    mutable.removeAt(j)
                    changed = true
                    break@outer
                }
            }
        }
        return mutable
    }

    private fun groupsRowAligned(
        a: List<ComicOcrBlock>,
        b: List<ComicOcrBlock>,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)?,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)?,
    ): Boolean {
        if (a.any { ComicBubbleMatch.isFx(it.text, it.bounds) } != b.any { ComicBubbleMatch.isFx(it.text, it.bounds) }) return false
        val ab = clusterBounds(a)
        val bb = clusterBounds(b)
        val line = maxOf(medianGlyphThickness(a), medianGlyphThickness(b)).coerceAtLeast(1)
        val hGap = gap(ab.left, ab.right, bb.left, bb.right)
        if (hGap > (line * 1.5f).toInt().coerceAtLeast(8)) return false
        val vOverlap = overlap(ab.top, ab.bottom, bb.top, bb.bottom)
        if (vOverlap <= 0) return false
        fun alignedFraction(src: List<ComicOcrBlock>, dst: List<ComicOcrBlock>): Float {
            if (src.isEmpty()) return 0f
            var hit = 0
            for (s in src) {
                val ok = dst.any { d ->
                    val hs = s.bounds.height.coerceAtLeast(1)
                    val hd = d.bounds.height.coerceAtLeast(1)
                    if (maxOf(hs, hd).toFloat() / minOf(hs, hd) > 1.6f) return@any false
                    val ov = overlap(s.bounds.top, s.bounds.bottom, d.bounds.top, d.bounds.bottom)
                    ov.toFloat() / minOf(hs, hd) >= 0.50f
                }
                if (ok) hit++
            }
            return hit.toFloat() / src.size
        }
        val frac = maxOf(alignedFraction(a, b), alignedFraction(b, a))
        if (frac < 0.50f) return false
        if (regionsForbid(ab, bb)) return false
        val sameWhite = sameWhiteRegion(ab, bb)
        if (!sameWhite && hasLongPanelBorder != null && hasLongPanelBorder(ab, bb)) return false
        if (bothNonWhite(ab, bb) && hGap > (line * 0.7f).toInt().coerceAtLeast(4)) return false
        val partialSide = minOf(ab.width, bb.width) < maxOf(ab.width, bb.width) * 0.75f
        if (!sameWhite && !partialSide && hasBoundaryBetween != null && hasBoundaryBetween(ab, bb)) return false
        // Separate bubbles side by side are both wide and sit apart; clipped pieces overlap or nearly touch
        // the main lines and at least one side is a partial row.
        val smaller = if (ab.area <= bb.area) ab else bb
        val larger = if (ab.area <= bb.area) bb else ab
        val partial = smaller.width < larger.width * 0.75f
        val overlapX = overlap(ab.left, ab.right, bb.left, bb.right)
        if (!partial && overlapX <= 0 && hGap > (line * 0.6f).toInt()) return false
        return true
    }


    /**
     * v78: if a translated group is adjacent to an untranslated group in the same bubble,
     * stamp the union so the adjacent group is not left uncovered.
     * Returns expanded stamp bounds keyed by the translated bubble id, and ids that were absorbed.
     */
    fun expandTranslatedToAdjacent(
        bubbles: List<ComicBubble>,
        translatedIds: Set<Int>,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)? = null,
        regions: ComicWhiteRegions? = null,
    ): Pair<Map<Int, ComicRect>, Set<Int>> {
        whiteRegions = regions
        try {
        val bounds = bubbles.associate { it.id to it.boundsPx }.toMutableMap()
        val absorbed = mutableSetOf<Int>()
        for (t in bubbles) {
            if (t.id !in translatedIds) continue
            var box = bounds[t.id] ?: t.boundsPx
            for (o in bubbles) {
                if (o.id == t.id || o.id in translatedIds || o.id in absorbed) continue
                if (!adjacentSameBubble(box, o.boundsPx, t, o, hasLongPanelBorder)) continue
                val small = minOf(box.area, o.boundsPx.area).toFloat()
                val large = maxOf(box.area, o.boundsPx.area).coerceAtLeast(1).toFloat()
                if (small / large >= 0.40f) continue
                box = box.union(o.boundsPx)
                absorbed += o.id
            }
            bounds[t.id] = box
        }
        return bounds to absorbed
        } finally {
            whiteRegions = null
        }
    }

    private fun adjacentSameBubble(
        a: ComicRect,
        b: ComicRect,
        ba: ComicBubble,
        bb: ComicBubble,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)?,
    ): Boolean {
        val line = maxOf(ba.originalLineHeightPx, bb.originalLineHeightPx, 1)
        val hGap = gap(a.left, a.right, b.left, b.right)
        val vGap = gap(a.top, a.bottom, b.top, b.bottom)
        val vOverlap = overlap(a.top, a.bottom, b.top, b.bottom)
        val minH = minOf(a.height, b.height).coerceAtLeast(1)
        val rowAligned = vOverlap.toFloat() / minH >= 0.50f && hGap <= (line * 1.5f).toInt().coerceAtLeast(8)
        val touches = hGap <= (line * 1.5f).toInt().coerceAtLeast(8) && vGap <= (line * 1.5f).toInt().coerceAtLeast(8)
        if (!rowAligned && !touches) return false
        if (regionsForbid(a, b)) return false
        if (!sameWhiteRegion(a, b) && hasLongPanelBorder != null && hasLongPanelBorder(a, b)) return false
        if (bothNonWhite(a, b) && hGap > (line * 0.7f).toInt().coerceAtLeast(4) && vGap > (line * 0.7f).toInt().coerceAtLeast(4)) return false
        return true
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

    /**
     * v70: absorb tiny adjacent edge fragments (such as clipped letters along a bubble's right/left
     * edge that OCR split off) into their neighboring same-kind speech bubble when no dark border
     * separates them, so the stamp covers every letter of the bubble.
     */
    private fun absorbEdgeFragments(
        clusters: List<List<ComicOcrBlock>>,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)?,
    ): List<List<ComicOcrBlock>> {
        if (clusters.size <= 1) return clusters
        val mutable = clusters.map { it.toMutableList() }.toMutableList()
        val absorbed = BooleanArray(mutable.size)
        for (i in mutable.indices) {
            if (absorbed[i]) continue
            val frag = mutable[i]
            val fragText = frag.joinToString("") { it.text.trim() }.filter { !it.isWhitespace() }
            val allShort = frag.all { it.text.trim().length <= 4 }
            if (!(fragText.length <= 8 || (allShort && frag.size <= 8 && fragText.length <= 18))) continue
            if (frag.any { ComicBubbleMatch.isFx(it.text, it.bounds) || ComicStampGeometry.isTranslatorNote(it.text) }) continue
            val fb = clusterBounds(frag)
            var bestHost = -1
            var bestGap = Int.MAX_VALUE
            for (j in mutable.indices) {
                if (i == j || absorbed[j]) continue
                val host = mutable[j]
                if (host.any { ComicBubbleMatch.isFx(it.text, it.bounds) || ComicStampGeometry.isTranslatorNote(it.text) }) continue
                val hb = clusterBounds(host)
                if (hb.area <= fb.area) continue
                val line = medianGlyphThickness(host).coerceAtLeast(1)
                val hGap = gap(fb.left, fb.right, hb.left, hb.right)
                val maxGap = maxOf((line * 1.8f).toInt(), 18)
                if (hGap > maxGap) continue
                val vOverlap = overlap(fb.top, fb.bottom, hb.top, hb.bottom)
                val minH = minOf(fb.height, hb.height).coerceAtLeast(1)
                if (vOverlap.toFloat() / minH < 0.50f) continue
                val unionW = maxOf(fb.right, hb.right) - minOf(fb.left, hb.left)
                if (unionW > hb.width * 1.45f + line * 2) continue
                if (regionsForbid(fb, hb)) continue
                if (!sameWhiteRegion(fb, hb) && hasBoundaryBetween != null && hasBoundaryBetween(fb, hb)) continue
                if (bothNonWhite(fb, hb) && hGap > line.coerceAtLeast(6)) continue
                if (hGap < bestGap) {
                    bestGap = hGap
                    bestHost = j
                }
            }
            if (bestHost >= 0) {
                mutable[bestHost].addAll(frag)
                absorbed[i] = true
            }
        }
        return mutable.indices.filterNot { absorbed[it] }.map { mutable[it] }
    }

    private fun overlap(a0: Int, a1: Int, b0: Int, b1: Int): Int =
        (minOf(a1, b1) - maxOf(a0, b0)).coerceAtLeast(0)
}
