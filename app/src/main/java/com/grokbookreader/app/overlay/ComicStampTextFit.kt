package com.grokbookreader.app.overlay

import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStampLayout

/**
 * v84: one owner for the text layout drawn inside a stamp.
 *
 * Every [StaticLayout] is built on its own [TextPaint] copy, so a layout always draws with the
 * size it was measured with. (In v83 all layouts shared one mutable paint; later measurements and
 * word-width checks changed its text size, so cached layouts were drawn at a different size than
 * the one that was checked, which produced huge overlapping lines clipped at the box edges.)
 *
 * The chosen size is the largest size in [7sp, fontCapPx] whose layout fits the inner box in both
 * height and width, verified on the exact layout object that is returned for drawing.
 */
object ComicStampTextFit {
    data class Fit(
        val layout: StaticLayout,
        val sizePx: Float,
        val inset: Int,
        /** Horizontal offset that centers a narrowed (orphan-balanced) layout inside the inner box. */
        val offsetX: Float,
        val innerHeight: Int,
    )

    private data class Key(val text: String, val width: Int, val sizeBits: Int, val color: Int)

    private val cache = object : LinkedHashMap<Key, StaticLayout>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, StaticLayout>?): Boolean =
            size > MAX_CACHE
    }

    private val baseTypeface: Typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)

    fun newPaint(sizePx: Float, color: Int): TextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = baseTypeface
        textSize = sizePx
        this.color = ComicStampLayout.opaque(color)
    }

    fun buildLayout(text: String, width: Int, sizePx: Float, color: Int): StaticLayout {
        val safeWidth = width.coerceAtLeast(1)
        val key = Key(text, safeWidth, sizePx.toRawBits(), ComicStampLayout.opaque(color))
        synchronized(cache) { cache[key] }?.let { return it }
        val built = StaticLayout.Builder.obtain(text, 0, text.length, newPaint(sizePx, color), safeWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setIncludePad(false)
            .setLineSpacing(0f, ComicStampLayout.LINE_SPACING.coerceAtLeast(1f))
            .build()
        synchronized(cache) { cache[key] = built }
        return built
    }

    /** True when [layout] fits [width] x [height] and no line is drawn wider than [width]. */
    fun layoutFits(layout: StaticLayout, width: Int, height: Int): Boolean {
        if (layout.width != width) return false
        if (layout.height > height) return false
        for (i in 0 until layout.lineCount) {
            if (layout.getLineWidth(i) > width + 0.5f) return false
            if (layout.getEllipsisCount(i) > 0) return false
        }
        return true
    }

    fun hasMidWordBreak(text: String, width: Int, sizePx: Float): Boolean {
        if (width <= 0) return false
        val paint = newPaint(sizePx, 0xFF000000.toInt())
        for (word in text.trim().split(Regex("\\s+"))) {
            if (word.length <= 1) continue
            if (paint.measureText(word) > width + 0.5f) return true
        }
        return false
    }

    fun fit(text: String, box: ComicRect, originalLineHeightPx: Int, density: Float, color: Int): Fit {
        val clean = text.trim().ifBlank { " " }
        val minSize = ComicStampLayout.READABLE_MIN_FONT_SP * density
        val line = originalLineHeightPx.takeIf { it > 0 }?.toFloat() ?: box.height.toFloat().coerceAtLeast(1f)
        val maxSize = ComicStampLayout.fontCapPx(line, density).coerceAtLeast(minSize)

        fun candidate(size: Float, widthOverride: Int? = null): Triple<StaticLayout, Int, Int> {
            val inset = ComicStampLayout.insetPx(size)
            val w = widthOverride ?: (box.width - inset * 2).coerceAtLeast(1)
            return Triple(buildLayout(clean, w, size, color), inset, w)
        }
        fun fitsAt(size: Float, allowMidWord: Boolean): Boolean {
            val (layout, inset, w) = candidate(size)
            val h = (box.height - inset * 2).coerceAtLeast(1)
            if (!layoutFits(layout, w, h)) return false
            return allowMidWord || !hasMidWordBreak(clean, w, size)
        }

        // Balanced line breaking is not strictly monotonic (a slightly smaller size can wrap a
        // line wider than the box), so scan down from the cap in small steps and take the first
        // size that fits, then refine upward within the last step.
        var chosen: Float? = null
        val steps = 48
        for (allowMidWord in listOf(false, true)) {
            for (i in steps downTo 0) {
                val size = minSize + (maxSize - minSize) * i / steps
                if (!fitsAt(size, allowMidWord)) continue
                var best = size
                val next = minSize + (maxSize - minSize) * (i + 1) / steps
                var lo = size
                var hi = minOf(next, maxSize)
                if (i < steps) {
                    repeat(6) {
                        val mid = (lo + hi) / 2f
                        if (fitsAt(mid, allowMidWord)) { lo = mid; best = mid } else hi = mid
                    }
                }
                chosen = best
                break
            }
            if (chosen != null) break
        }
        var size = chosen ?: minSize
        var (layout, inset, width) = candidate(size)
        val innerHeight = (box.height - inset * 2).coerceAtLeast(1)
        // Safety net: never draw a layout that does not fit, whatever the search decided.
        while (!layoutFits(layout, width, innerHeight) && size > minSize) {
            size = (size * 0.95f).coerceAtLeast(minSize)
            val next = candidate(size)
            layout = next.first; inset = next.second; width = next.third
        }
        val safeInnerHeight = (box.height - inset * 2).coerceAtLeast(1)

        var offsetX = 0f
        if (hasOrphanLastLine(layout, clean)) {
            for (scale in floatArrayOf(0.92f, 0.85f)) {
                val narrowW = (width * scale).toInt().coerceAtLeast(1)
                if (hasMidWordBreak(clean, narrowW, size)) break
                val narrowed = buildLayout(clean, narrowW, size, color)
                if (narrowed.lineCount <= layout.lineCount &&
                    layoutFits(narrowed, narrowW, safeInnerHeight) &&
                    !hasOrphanLastLine(narrowed, clean)
                ) {
                    layout = narrowed
                    offsetX = (width - narrowW) / 2f
                    break
                }
            }
        }
        return Fit(layout, size, inset, offsetX, safeInnerHeight)
    }

    private fun hasOrphanLastLine(layout: StaticLayout, text: String): Boolean {
        if (layout.lineCount < 2) return false
        val start = layout.getLineStart(layout.lineCount - 1).coerceIn(0, text.length)
        val end = layout.getLineEnd(layout.lineCount - 1).coerceIn(start, text.length)
        val lastLine = text.substring(start, end).trim()
        if (lastLine.isEmpty()) return false
        return lastLine.none { it.isWhitespace() } && lastLine.length <= 12
    }

    private const val MAX_CACHE = 128
}
