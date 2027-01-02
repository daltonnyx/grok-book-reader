package com.grokbookreader.app.comic

import kotlin.math.abs

/**
 * v83: single-pass comic bubble grouper.
 *
 * One Union-Find pass with one pairwise [shouldMerge] rule replaces the earlier five overlapping
 * passes (row join, cluster merge, edge absorption, thin Latin fragment merge, row-aligned merge):
 *  - Different white regions (from [ComicWhiteRegions]) never merge.
 *  - Same white region merges within bubble-scale geometry (including bubbles crossing a panel border).
 *  - Non-white text (narration / SFX on art) uses stricter distance rules and respects dark barriers.
 *  - Clipped left/right fragments and thin vertical Latin edge fragments merge into their host lines
 *    when row-aligned or overlapping vertically without crossing a long panel border.
 */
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

        val parent = IntArray(usable.size) { it }
        fun find(index: Int): Int {
            var cur = index
            while (parent[cur] != cur) {
                parent[cur] = parent[parent[cur]]
                cur = parent[cur]
            }
            return cur
        }
        fun union(a: Int, b: Int) {
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        val regionIds = if (regions != null) IntArray(usable.size) { regions.regionOf(usable[it].bounds) } else null
        val isNote = BooleanArray(usable.size) { ComicStampGeometry.isTranslatorNote(usable[it].text) }
        val isFx = BooleanArray(usable.size) { ComicBubbleMatch.isFx(usable[it].text, usable[it].bounds) }
        val thicknesses = IntArray(usable.size) { ComicTextOrientation.glyphThicknessPx(usable[it]) }
        // v87: lines inside one white bubble may be separated by a larger gap (emphasis lines), so allow more.
        val maxSpan = IntArray(usable.size) {
            val base = (thicknesses[it] * 2).coerceAtLeast(20)
            if ((regionIds?.get(it) ?: -1) >= 0) maxOf(base, (thicknesses[it] * 3).coerceAtLeast(20)) else base
        }

        for (i in usable.indices) {
            if (isNote[i]) continue
            val a = usable[i]
            val ab = a.bounds
            val ri = regionIds?.get(i) ?: -1
            for (j in i + 1 until usable.size) {
                if (isNote[j] || isFx[i] != isFx[j]) continue
                if (find(i) == find(j)) continue
                val rj = regionIds?.get(j) ?: -1
                if (ri >= 0 && rj >= 0 && ri != rj) continue
                val b = usable[j]
                val bb = b.bounds
                val limit = maxOf(maxSpan[i], maxSpan[j])
                if (gap(ab.top, ab.bottom, bb.top, bb.bottom) > limit ||
                    gap(ab.left, ab.right, bb.left, bb.right) > limit * 2
                ) continue
                if (shouldMerge(a, b, regions, hasBoundaryBetween, hasLongPanelBorder)) {
                    union(i, j)
                }
            }
        }

        val clusters = usable.indices.groupBy { find(it) }.values.map { indices ->
            indices.map { usable[it] }
        }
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
    }

    fun isUsable(block: ComicOcrBlock): Boolean {
        val text = block.text.trim()
        if (text.isEmpty()) return false
        if (text.none { it.isLetterOrDigit() }) return false
        if (block.bounds.width < MIN_BOX_PX || block.bounds.height < MIN_BOX_PX) return false
        if (block.bounds.width * block.bounds.height < MIN_AREA_PX) return false
        return true
    }

    internal fun sameBubble(a: ComicRect, b: ComicRect): Boolean =
        sameBubble(ComicOcrBlock("line", a), ComicOcrBlock("line", b))

    internal fun sameBubble(a: ComicOcrBlock, b: ComicOcrBlock): Boolean =
        shouldMerge(a, b, regions = null, hasBoundaryBetween = null, hasLongPanelBorder = null)

    /** Single pairwise merge rule for same-bubble grouping. */
    internal fun shouldMerge(
        a: ComicOcrBlock,
        b: ComicOcrBlock,
        regions: ComicWhiteRegions?,
        hasBoundaryBetween: ((ComicRect, ComicRect) -> Boolean)?,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)?,
    ): Boolean {
        // 1. Cheap incompatibility checks.
        if (ComicStampGeometry.isTranslatorNote(a.text) || ComicStampGeometry.isTranslatorNote(b.text)) return false
        if (ComicBubbleMatch.isFx(a.text, a.bounds) != ComicBubbleMatch.isFx(b.text, b.bounds)) return false

        val angleA = ComicTextOrientation.resolvedAngle(a)
        val angleB = ComicTextOrientation.resolvedAngle(b)
        val uprightA = abs(angleA) < ComicTextOrientation.UPRIGHT_MAX_DEGREES
        val uprightB = abs(angleB) < ComicTextOrientation.UPRIGHT_MAX_DEGREES
        if (uprightA != uprightB) return false
        if (ComicTextOrientation.angleDiff(angleA, angleB) > ComicTextOrientation.MERGE_ANGLE_LIMIT) return false
        val rotatedA = ComicTextOrientation.isRotatedLatinBanner(a.text, a.bounds, a.angleDegrees) ||
            ComicTextOrientation.isNearVertical(angleA)
        val rotatedB = ComicTextOrientation.isRotatedLatinBanner(b.text, b.bounds, b.angleDegrees) ||
            ComicTextOrientation.isNearVertical(angleB)
        if (rotatedA != rotatedB) return false

        // 2. White-region connectivity: different white regions are never the same bubble.
        val rel = regions?.relation(a.bounds, b.bounds) ?: ComicWhiteRegions.Relation.UNKNOWN
        if (rel == ComicWhiteRegions.Relation.DIFFERENT) return false
        val sameWhite = rel == ComicWhiteRegions.Relation.SAME
        val bothNonWhite = regions != null && regions.regionOf(a.bounds) < 0 && regions.regionOf(b.bounds) < 0

        val thicknessA = ComicTextOrientation.glyphThicknessPx(a)
        val thicknessB = ComicTextOrientation.glyphThicknessPx(b)
        val thinFragA = isThinLatinBlock(a, thicknessA)
        val thinFragB = isThinLatinBlock(b, thicknessB)
        val anyThinFrag = thinFragA || thinFragB
        if (!anyThinFrag && maxOf(thicknessA, thicknessB) > minOf(thicknessA, thicknessB) * MAX_THICKNESS_RATIO) {
            return false
        }

        val line = maxOf(thicknessA, thicknessB).coerceAtLeast(1)
        val vGap = gap(a.bounds.top, a.bounds.bottom, b.bounds.top, b.bounds.bottom)
        val hGap = gap(a.bounds.left, a.bounds.right, b.bounds.left, b.bounds.right)
        val hOverlap = overlap(a.bounds.left, a.bounds.right, b.bounds.left, b.bounds.right)
        val vOverlap = overlap(a.bounds.top, a.bounds.bottom, b.bounds.top, b.bounds.bottom)
        val minW = minOf(a.bounds.width, b.bounds.width).coerceAtLeast(1)
        val maxW = maxOf(a.bounds.width, b.bounds.width).coerceAtLeast(1)
        val minH = minOf(a.bounds.height, b.bounds.height).coerceAtLeast(1)
        val maxH = maxOf(a.bounds.height, b.bounds.height).coerceAtLeast(1)

        // 3. Unified geometry check: stacked lines, same-row pieces, vertical CJK columns, or thin Latin fragments.
        val upper = if (a.bounds.top <= b.bounds.top) a else b
        val lower = if (upper === a) b else a
        val hyphenBreak = upper.text.trimEnd().endsWith("-") &&
            lower.text.trimStart().firstOrNull()?.isLetter() == true
        val maxStackGap = when {
            // v87: same white bubble: a larger/bolder emphasis line may sit a bit farther from its neighbours.
            sameWhite -> (line * 1.6f).toInt().coerceAtLeast(8)
            hyphenBreak -> (line * 1.25f).toInt().coerceAtLeast(8)
            hOverlap.toFloat() / minW >= 0.40f -> (line * 0.90f).toInt().coerceAtLeast(6)
            else -> (line * 0.75f).toInt().coerceAtLeast(6)
        }
        val stacked = vGap <= maxStackGap &&
            (hOverlap.toFloat() / minW >= 0.25f || hGap <= (line * 0.55f).toInt())

        val partialSide = minW < maxW * 0.75f || minW <= line * 2
        val maxRowGap = if (partialSide || sameWhite) {
            (line * 1.5f).toInt().coerceAtLeast(8)
        } else {
            (line * 1.15f).toInt().coerceAtLeast(6)
        }
        val sameRow = maxH.toFloat() / minH <= 1.6f &&
            vOverlap.toFloat() / minH >= 0.55f &&
            hGap <= maxRowGap &&
            hOverlap <= minW * 0.5f

        val verticalColumns = ComicTextOrientation.isCjkVerticalColumn(a) &&
            ComicTextOrientation.isCjkVerticalColumn(b) &&
            hGap <= (maxW * 0.85f).toInt().coerceAtLeast(8) &&
            vOverlap.toFloat() / minH >= 0.30f

        val thinAdjacent = anyThinFrag &&
            ((vGap == 0 && hGap <= maxOf((line * 1.5f).toInt(), 18) && vOverlap.toFloat() / minH >= 0.25f) ||
                (hGap == 0 && vGap <= line.coerceAtLeast(8) && hOverlap.toFloat() / minW >= 0.50f))

        if (!(stacked || sameRow || verticalColumns || thinAdjacent)) return false

        val lineGap = (line * (if (sameWhite) 1.8f else 1.5f)).toInt().coerceAtLeast(8)
        if (!thinAdjacent) {
            if (vGap > lineGap || (hGap > lineGap && !verticalColumns)) return false
        }
        if (bothNonWhite) {
            val strict = (line * 0.7f).toInt().coerceAtLeast(4)
            if (vGap > strict || hGap > strict) return false
        }

        // Area-ratio guard: only skip for same-row partial pieces or thin edge fragments (never stacked lines).
        if (!(sameRow && partialSide) && !thinAdjacent && !(sameWhite && stacked)) {
            val union = a.bounds.union(b.bounds)
            val parts = (a.bounds.area + b.bounds.area).coerceAtLeast(1)
            if (union.area.toFloat() / parts.toFloat() > MAX_UNION_AREA_RATIO) return false
        }

        // 4. Barrier checks (skipped when white-region fill already proved continuous white interior).
        if (sameWhite) return true
        if (hasLongPanelBorder != null && hasLongPanelBorder(a.bounds, b.bounds)) return false
        val allowOutlineCrossing = (sameRow && partialSide) || thinAdjacent
        if (!allowOutlineCrossing && hasBoundaryBetween != null && hasBoundaryBetween(a.bounds, b.bounds)) {
            return false
        }
        return true
    }

    /**
     * Translation-to-group safety net: if a translated group is adjacent to a smaller untranslated
     * group in the same bubble, stamp their union so the fragment is not left uncovered.
     */
    fun expandTranslatedToAdjacent(
        bubbles: List<ComicBubble>,
        translatedIds: Set<Int>,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)? = null,
        regions: ComicWhiteRegions? = null,
    ): Pair<Map<Int, ComicRect>, Set<Int>> {
        val bounds = bubbles.associate { it.id to it.boundsPx }.toMutableMap()
        val absorbed = mutableSetOf<Int>()
        for (t in bubbles) {
            if (t.id !in translatedIds) continue
            var box = bounds[t.id] ?: t.boundsPx
            for (o in bubbles) {
                if (o.id == t.id || o.id in translatedIds || o.id in absorbed) continue
                if (!adjacentSameBubble(box, o.boundsPx, t, o, hasLongPanelBorder, regions)) continue
                val small = minOf(box.area, o.boundsPx.area).toFloat()
                val large = maxOf(box.area, o.boundsPx.area).coerceAtLeast(1).toFloat()
                if (small / large >= 0.40f) continue
                box = box.union(o.boundsPx)
                absorbed += o.id
            }
            bounds[t.id] = box
        }
        return bounds to absorbed
    }

    private fun adjacentSameBubble(
        a: ComicRect,
        b: ComicRect,
        ba: ComicBubble,
        bb: ComicBubble,
        hasLongPanelBorder: ((ComicRect, ComicRect) -> Boolean)?,
        regions: ComicWhiteRegions?,
    ): Boolean {
        val line = maxOf(ba.originalLineHeightPx, bb.originalLineHeightPx, 1)
        val hGap = gap(a.left, a.right, b.left, b.right)
        val vGap = gap(a.top, a.bottom, b.top, b.bottom)
        val vOverlap = overlap(a.top, a.bottom, b.top, b.bottom)
        val minH = minOf(a.height, b.height).coerceAtLeast(1)
        val maxGap = (line * 1.5f).toInt().coerceAtLeast(8)
        val rowAligned = vOverlap.toFloat() / minH >= 0.50f && hGap <= maxGap
        val touches = hGap <= maxGap && vGap <= maxGap
        if (!rowAligned && !touches) return false
        val rel = regions?.relation(a, b) ?: ComicWhiteRegions.Relation.UNKNOWN
        if (rel == ComicWhiteRegions.Relation.DIFFERENT) return false
        if (rel != ComicWhiteRegions.Relation.SAME && hasLongPanelBorder != null && hasLongPanelBorder(a, b)) {
            return false
        }
        val bothNonWhite = regions != null && regions.regionOf(a) < 0 && regions.regionOf(b) < 0
        if (bothNonWhite) {
            val strict = (line * 0.7f).toInt().coerceAtLeast(4)
            if (hGap > strict && vGap > strict) return false
        }
        return true
    }

    /** Tall narrow Latin group whose lines are 1-2 characters, typical of clipped edge letters. */
    fun isThinLatinFragment(bubble: ComicBubble): Boolean {
        if (!lettersAreLatin(bubble.sourceText)) return false
        val lines = bubble.lineBoxesPx.ifEmpty { listOf(bubble.boundsPx) }
        val tokens = bubble.sourceText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val shortTokens = tokens.isNotEmpty() && tokens.all { it.length <= 2 }
        val narrowLines = lines.isNotEmpty() && lines.all { it.width <= (it.height * 1.4f).coerceAtLeast(8f) }
        val bounds = bubble.boundsPx
        val tallNarrow = bounds.height > bounds.width * 1.6f
        val line = bubble.originalLineHeightPx.takeIf { it > 0 } ?: bounds.width
        val narrow = bounds.width < (line * 1.8f).coerceAtLeast(12f)
        return tallNarrow && (shortTokens || narrow || narrowLines)
    }

    private fun isThinLatinBlock(block: ComicOcrBlock, thickness: Int): Boolean {
        val compact = block.text.trim().filter { !it.isWhitespace() }
        if (compact.isEmpty() || !lettersAreLatin(compact)) return false
        val tallNarrow = block.bounds.height > block.bounds.width * 1.6f
        val narrow = block.bounds.width <= maxOf((thickness * 1.4f).toInt(), 14)
        return (compact.length <= 2 && narrow) || (tallNarrow && block.bounds.width <= maxOf((thickness * 1.8f).toInt(), 14))
    }

    private fun lettersAreLatin(text: String): Boolean {
        val letters = text.filter { it.isLetter() }
        return letters.isNotEmpty() && letters.none { ComicTextOrientation.isCjk(it) }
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

    /** Row-aware reading-order text join so same-row clipped fragments always appear in order. */
    private fun joinClusterText(cluster: List<ComicOcrBlock>, rightToLeft: Boolean): String {
        val vertical = cluster.count { ComicTextOrientation.isCjkVerticalColumn(it) } * 2 >= cluster.size
        val ordered = if (vertical) {
            cluster.sortedWith(compareByDescending<ComicOcrBlock> { it.bounds.right }.thenBy { it.bounds.top })
        } else {
            val byTop = cluster.sortedBy { it.bounds.top }
            val rows = mutableListOf<MutableList<ComicOcrBlock>>()
            for (block in byTop) {
                val row = rows.lastOrNull()
                if (row != null && sameTextRow(row, block)) {
                    row += block
                } else {
                    rows += mutableListOf(block)
                }
            }
            rows.flatMap { row ->
                if (rightToLeft) row.sortedByDescending { it.bounds.right }
                else row.sortedBy { it.bounds.left }
            }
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

    private fun sameTextRow(row: List<ComicOcrBlock>, block: ComicOcrBlock): Boolean {
        val ref = row.first().bounds
        val minH = minOf(ref.height, block.bounds.height).coerceAtLeast(1)
        val vOv = overlap(ref.top, ref.bottom, block.bounds.top, block.bounds.bottom)
        return vOv.toFloat() / minH >= 0.50f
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

    private fun gap(a0: Int, a1: Int, b0: Int, b1: Int): Int = when {
        a1 <= b0 -> b0 - a1
        b1 <= a0 -> a0 - b1
        else -> 0
    }

    private fun overlap(a0: Int, a1: Int, b0: Int, b1: Int): Int =
        (minOf(a1, b1) - maxOf(a0, b0)).coerceAtLeast(0)
}
