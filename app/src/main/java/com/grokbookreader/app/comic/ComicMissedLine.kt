package com.grokbookreader.app.comic

/**
 * v88: a Vision extra can be a line OCR missed inside an existing speech bubble,
 * for example a larger emphasis line at the bottom of the bubble.
 * Such an extra sits in the same white region, just beyond the OCR union, and must be
 * appended to that bubble instead of being dropped for not overlapping an OCR box.
 */
object ComicMissedLine {
    data class Attachment(
        val bubbleId: Int,
        val extra: ComicVisionExtra,
        val bounds: ComicRect,
    )

    fun attachments(
        extras: List<Pair<ComicVisionExtra, ComicRect>>,
        bubbles: List<ComicBubble>,
        regions: ComicWhiteRegions?,
    ): List<Attachment> {
        if (regions == null || extras.isEmpty() || bubbles.isEmpty()) return emptyList()
        val out = mutableListOf<Attachment>()
        for ((extra, bounds) in extras) {
            if (extra.translation.isBlank()) continue
            val host = bubbles.firstOrNull { bubble -> continues(bubble, bounds, regions) } ?: continue
            out += Attachment(host.id, extra, bounds)
        }
        return out
    }

    fun continues(bubble: ComicBubble, extra: ComicRect, regions: ComicWhiteRegions): Boolean {
        if (regions.relation(bubble.boundsPx, extra) != ComicWhiteRegions.Relation.SAME) return false
        val line = bubble.originalLineHeightPx.takeIf { it > 0 } ?: bubble.boundsPx.height.coerceAtLeast(1)
        val vGap = gap(bubble.boundsPx.top, bubble.boundsPx.bottom, extra.top, extra.bottom)
        val hOverlap = overlap(bubble.boundsPx.left, bubble.boundsPx.right, extra.left, extra.right)
        val minW = minOf(bubble.boundsPx.width, extra.width).coerceAtLeast(1)
        if (hOverlap.toFloat() / minW < 0.35f) return false
        val stackedBelow = extra.top >= bubble.boundsPx.bottom - line / 3
        val stackedAbove = extra.bottom <= bubble.boundsPx.top + line / 3
        if (!stackedBelow && !stackedAbove) return false
        return vGap <= (line * 1.8f).toInt().coerceAtLeast(8)
    }

    fun appendTranslation(existing: String, addition: String): String {
        val base = existing.trim()
        val add = addition.trim()
        if (add.isEmpty()) return base
        if (base.isEmpty()) return add
        val normBase = ComicBubbleMatch.normalize(base)
        val normAdd = ComicBubbleMatch.normalize(add)
        if (normAdd.isNotEmpty() && normBase.contains(normAdd)) return base
        return "$base $add"
    }

    private fun gap(a0: Int, a1: Int, b0: Int, b1: Int): Int =
        when {
            a1 < b0 -> b0 - a1
            b1 < a0 -> a0 - b1
            else -> 0
        }

    private fun overlap(a0: Int, a1: Int, b0: Int, b1: Int): Int =
        (minOf(a1, b1) - maxOf(a0, b0)).coerceAtLeast(0)
}
