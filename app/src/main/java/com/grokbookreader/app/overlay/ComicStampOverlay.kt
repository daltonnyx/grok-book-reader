package com.grokbookreader.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import com.grokbookreader.app.comic.ComicOrientedFrame
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.comic.ComicStamp
import com.grokbookreader.app.comic.ComicStampGeometry
import com.grokbookreader.app.comic.ComicStampLayout
import com.grokbookreader.app.comic.ComicStampPlan
import kotlin.math.roundToInt

/**
 * Full-screen, non-touchable overlay that draws comic translation stamps directly over the
 * original speech bubbles.
 *
 * v83: binary-searches the full [7sp, fontCapPx] range with real [StaticLayout] measurements
 * (balanced line breaks + orphan avoidance) and caches both [StaticLayout] instances and prepared
 * stamp plans so redraws do zero layout work on the main thread.
 */
class ComicStampOverlayView(context: Context) : View(context) {
    private var stamps: List<ComicStamp> = emptyList()
    private var stampsVisible: Boolean = true
    private var backgroundOpacity: Float = 0.96f
    private var debugEnabled: Boolean = false
    private var debugLineBoxes: List<ComicRect> = emptyList()
    private var debugGroupUnions: List<ComicRect> = emptyList()
    private var debugSkipped: List<ComicRect> = emptyList()
    private var debugArtFrame: ComicPageArt.ArtArea? = null

    private data class LayoutKey(val text: String, val width: Int, val sizeTenths: Int, val color: Int)
    private data class PreparedStamp(
        val stamp: ComicStamp,
        val frame: ComicOrientedFrame,
        val plan: ComicStampPlan,
        val layout: StaticLayout,
        val inset: Int,
        val textHeight: Int,
        val extraOffsetX: Float,
    )

    private val layoutCache = LinkedHashMap<LayoutKey, StaticLayout>(64, 0.75f, true)
    private var cachedPrepared: List<PreparedStamp> = emptyList()
    private var cacheOriginX: Int = Int.MIN_VALUE
    private var cacheOriginY: Int = Int.MIN_VALUE
    private var cacheWidth: Int = -1
    private var cacheHeight: Int = -1
    private var cacheDirty: Boolean = true

    private val debugArtStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = 0xFFFF0000.toInt()
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }
    private val debugStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val debugText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 26f
        isFakeBoldText = true
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val screenLocation = IntArray(2)

    fun setDebugOverlay(
        enabled: Boolean,
        lineBoxes: List<ComicRect> = debugLineBoxes,
        groupUnions: List<ComicRect> = debugGroupUnions,
        skippedFragments: List<ComicRect> = debugSkipped,
    ) {
        debugEnabled = enabled
        debugLineBoxes = lineBoxes
        debugGroupUnions = groupUnions
        debugSkipped = skippedFragments
        invalidate()
    }

    fun setDebugArtFrame(art: ComicPageArt.ArtArea?) {
        debugArtFrame = art
        invalidate()
    }

    fun setStamps(next: List<ComicStamp>) {
        stamps = next
        cacheDirty = true
        invalidate()
    }

    fun clearStamps() {
        stamps = emptyList()
        debugArtFrame = null
        cachedPrepared = emptyList()
        cacheDirty = true
        invalidate()
    }

    fun setStampsVisible(visible: Boolean) {
        stampsVisible = visible
        invalidate()
    }

    fun hasStamps(): Boolean = stamps.isNotEmpty()

    fun setBackgroundOpacity(opacity: Float) {
        backgroundOpacity = opacity.coerceIn(0.30f, 1.0f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cacheDirty = true
    }

    private fun drawDebug(canvas: Canvas, boxes: List<ComicRect>, color: Int) {
        debugStroke.color = color
        boxes.forEach { b ->
            val v = ComicStampLayout.toViewCoords(b, screenLocation[0], screenLocation[1])
            canvas.drawRect(v.left.toFloat(), v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat(), debugStroke)
        }
    }

    private fun drawDebugOverlay(canvas: Canvas) {
        if (!debugEnabled) return
        getLocationOnScreen(screenLocation)
        debugArtFrame?.let { art ->
            if (art.detected || art.rejection != null) {
                val v = ComicStampLayout.toViewCoords(art.bounds, screenLocation[0], screenLocation[1])
                canvas.drawRect(v.left.toFloat(), v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat(), debugArtStroke)
                val label = if (art.rejection != null) "art frame REJECTED: " + art.rejection else "art frame"
                debugText.color = 0xFFFF0000.toInt()
                val x = (v.left + 8).coerceAtLeast(8).toFloat()
                val y = (v.top + 32).coerceAtLeast(32).toFloat()
                canvas.drawText(label, x, y, debugText)
            }
        }
        drawDebug(canvas, debugLineBoxes, 0xFFFF9800.toInt()) // OCR lines: orange
        drawDebug(canvas, debugGroupUnions, 0xFF2196F3.toInt()) // group unions: blue
        debugSkipped.forEach { b ->
            val v = ComicStampLayout.toViewCoords(b, screenLocation[0], screenLocation[1])
            debugText.color = 0xFFD50000.toInt()
            canvas.drawText("skipped", v.left.toFloat(), (v.top - 4).coerceAtLeast(24).toFloat(), debugText)
        }
        stamps.forEach { stamp ->
            stamp.bubbleRegionPx?.let { drawDebug(canvas, listOf(it), 0xFF4CAF50.toInt()) } // region: green
            stamp.layoutRectPx?.let { drawDebug(canvas, listOf(it), 0xFFFFEB3B.toInt()) } // layout rect: yellow
            val v = ComicStampLayout.toViewCoords(stamp.boundsPx, screenLocation[0], screenLocation[1])
            val label = stamp.placementPath.ifBlank { "box" }
            debugText.color = 0xFFD50000.toInt()
            canvas.drawText(label, v.left.toFloat(), (v.top - 4).coerceAtLeast(24).toFloat(), debugText)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!stampsVisible) {
            drawDebugOverlay(canvas)
            return
        }
        val density = resources.displayMetrics.density
        val radius = 10f * density
        getLocationOnScreen(screenLocation)
        val prepared = ensurePrepared(density, screenLocation[0], screenLocation[1])

        prepared.forEach { item ->
            fillPaint.color = ComicStampLayout.withBackgroundOpacity(item.stamp.backgroundColor, backgroundOpacity)
            fillPaint.alpha = ComicStampLayout.backgroundAlpha(backgroundOpacity)
            if (item.frame.upright) {
                drawPrepared(canvas, item, radius, offsetX = 0f, offsetY = 0f)
            } else {
                canvas.save()
                canvas.translate(item.frame.centerX, item.frame.centerY)
                canvas.rotate(item.frame.renderAngle)
                drawPrepared(
                    canvas = canvas,
                    item = item,
                    radius = radius,
                    offsetX = -item.plan.box.width / 2f,
                    offsetY = -item.plan.box.height / 2f,
                )
                canvas.restore()
            }
        }
        drawDebugOverlay(canvas)
    }

    private fun ensurePrepared(density: Float, originX: Int, originY: Int): List<PreparedStamp> {
        if (!cacheDirty &&
            cacheOriginX == originX &&
            cacheOriginY == originY &&
            cacheWidth == width &&
            cacheHeight == height
        ) {
            return cachedPrepared
        }
        val padH = (ComicStampLayout.COVER_PAD_H_DP * density).toInt().coerceAtLeast(8)
        val padV = (ComicStampLayout.COVER_PAD_V_DP * density).toInt().coerceAtLeast(6)
        val initial = stamps.map { stamp ->
            val viewBounds = ComicStampLayout.toViewCoords(stamp.boundsPx, originX, originY)
            val frame = ComicStampLayout.orientedFrame(
                bounds = viewBounds,
                angleDegrees = stamp.angleDegrees,
                originalLineHeightPx = stamp.originalLineHeightPx,
                sourceText = stamp.sourceText,
            )
            val plan = ComicStampLayout.plan(
                bounds = frame.localBounds,
                translatedText = stamp.translatedText,
                originalLineHeightPx = stamp.originalLineHeightPx,
                screenWidth = if (frame.upright) width.coerceAtLeast(1) else (frame.localBounds.width + padH * 4).coerceAtLeast(1),
                screenHeight = if (frame.upright) height.coerceAtLeast(1) else (frame.localBounds.height + padV * 4).coerceAtLeast(1),
                padHPx = if (frame.upright) 0 else padH,
                padVPx = if (frame.upright) 0 else padV,
                density = density,
            )
            Triple(stamp, frame, plan)
        }.toMutableList()

        val uprightIndices = initial.indices.filter { initial[it].second.upright }
        if (uprightIndices.size > 1) {
            val resolved = ComicStampGeometry.resolveOverlapsWithoutMoving(
                plans = uprightIndices.map { initial[it].third },
                texts = uprightIndices.map { initial[it].first.translatedText },
                density = density,
                gapPx = (2f * density).toInt().coerceAtLeast(2),
            )
            uprightIndices.forEachIndexed { resolvedIndex, originalIndex ->
                val (stamp, frame, _) = initial[originalIndex]
                initial[originalIndex] = Triple(stamp, frame, resolved[resolvedIndex])
            }
        }

        cachedPrepared = initial.map { (stamp, frame, plan) ->
            fitStaticLayout(stamp, frame, plan, density)
        }
        cacheOriginX = originX
        cacheOriginY = originY
        cacheWidth = width
        cacheHeight = height
        cacheDirty = false
        return cachedPrepared
    }

    /**
     * v83 font fill: binary-searches [7sp, fontCapPx] using real [StaticLayout] measurements so
     * the translation fills the stamp's inner box as much as possible without overflowing.
     */
    private fun fitStaticLayout(
        stamp: ComicStamp,
        frame: ComicOrientedFrame,
        plan: ComicStampPlan,
        density: Float,
    ): PreparedStamp {
        val box = plan.box
        val minSizePx = ComicStampLayout.READABLE_MIN_FONT_SP * density
        val line = stamp.originalLineHeightPx.takeIf { it > 0 }?.toFloat()
            ?: box.height.toFloat().coerceAtLeast(1f)
        val maxSizePx = ComicStampLayout.fontCapPx(line, density).coerceAtLeast(minSizePx)
        val text = stamp.translatedText.trim().ifBlank { " " }

        fun measuredFits(candidate: StaticLayout, widthLimit: Int, heightLimit: Int, size: Float, allowMidWord: Boolean): Boolean {
            if (candidate.height > heightLimit) return false
            if (!allowMidWord && hasMidWordBreak(text, widthLimit, size)) return false
            return true
        }

        fun search(allowMidWord: Boolean): Triple<Float, Int, StaticLayout>? {
            val minInset = ComicStampLayout.insetPx(minSizePx)
            val minW = (box.width - minInset * 2).coerceAtLeast(1)
            val minH = (box.height - minInset * 2).coerceAtLeast(1)
            var bestLayout = buildLayout(text, minW, minSizePx, stamp.textColor)
            if (!measuredFits(bestLayout, minW, minH, minSizePx, allowMidWord)) return null
            var low = minSizePx
            var high = maxSizePx
            var bestInset = minInset
            repeat(10) {
                val mid = (low + high) / 2f
                val midInset = ComicStampLayout.insetPx(mid)
                val midW = (box.width - midInset * 2).coerceAtLeast(1)
                val midH = (box.height - midInset * 2).coerceAtLeast(1)
                val midLayout = buildLayout(text, midW, mid, stamp.textColor)
                if (measuredFits(midLayout, midW, midH, mid, allowMidWord)) {
                    low = mid
                    bestInset = midInset
                    bestLayout = midLayout
                } else {
                    high = mid
                }
            }
            return Triple(low, bestInset, bestLayout)
        }

        val found = search(allowMidWord = false) ?: search(allowMidWord = true)
        var sizePx: Float
        var inset: Int
        var layout: StaticLayout
        if (found != null) {
            sizePx = found.first
            inset = found.second
            layout = found.third
        } else {
            sizePx = minSizePx
            inset = ComicStampLayout.insetPx(minSizePx)
            layout = buildLayout(text, (box.width - inset * 2).coerceAtLeast(1), minSizePx, stamp.textColor)
        }

        val fullTextWidth = (box.width - inset * 2).coerceAtLeast(1)
        val textHeight = (box.height - inset * 2).coerceAtLeast(1)
        var extraOffsetX = 0f

        // Avoid a single orphan word on the last line when narrowing slightly keeps the same line count.
        if (hasOrphanLastLine(layout, text)) {
            for (scale in floatArrayOf(0.90f, 0.82f)) {
                val narrowW = (fullTextWidth * scale).toInt().coerceAtLeast(1)
                if (hasMidWordBreak(text, narrowW, sizePx)) break
                val candidate = buildLayout(text, narrowW, sizePx, stamp.textColor)
                if (candidate.lineCount <= layout.lineCount &&
                    candidate.height <= textHeight &&
                    !hasOrphanLastLine(candidate, text)
                ) {
                    layout = candidate
                    extraOffsetX = (fullTextWidth - narrowW) / 2f
                    break
                }
            }
        }

        return PreparedStamp(stamp, frame, plan, layout, inset, textHeight, extraOffsetX)
    }

    private fun hasOrphanLastLine(layout: StaticLayout, text: String): Boolean {
        if (layout.lineCount < 2) return false
        val start = layout.getLineStart(layout.lineCount - 1).coerceIn(0, text.length)
        val end = layout.getLineEnd(layout.lineCount - 1).coerceIn(start, text.length)
        val lastLine = text.substring(start, end).trim()
        if (lastLine.isEmpty()) return false
        return lastLine.none { it.isWhitespace() } && lastLine.length <= 12
    }

    private fun drawPrepared(
        canvas: Canvas,
        item: PreparedStamp,
        radius: Float,
        offsetX: Float,
        offsetY: Float,
    ) {
        val box = item.plan.box
        val left = if (offsetX == 0f && offsetY == 0f) box.left.toFloat() else offsetX
        val top = if (offsetX == 0f && offsetY == 0f) box.top.toFloat() else offsetY
        val right = left + box.width
        val bottom = top + box.height
        canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, fillPaint)

        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        val dy = ((item.textHeight - item.layout.height) / 2f).coerceAtLeast(0f)
        canvas.translate(left + item.inset + item.extraOffsetX, top + item.inset + dy)
        item.layout.draw(canvas)
        canvas.restore()
    }

    private fun hasMidWordBreak(text: String, maxWidth: Int, sizePx: Float): Boolean {
        if (maxWidth <= 0) return false
        textPaint.textSize = sizePx
        for (word in text.trim().split(Regex("\\s+"))) {
            if (word.length <= 1) continue
            if (textPaint.measureText(word) > maxWidth + 0.5f) return true
        }
        return false
    }

    private fun buildLayout(text: String, width: Int, sizePx: Float, color: Int): StaticLayout {
        val opaqueColor = ComicStampLayout.opaque(color)
        val key = LayoutKey(text, width, (sizePx * 10f).roundToInt(), opaqueColor)
        layoutCache[key]?.let { return it }
        textPaint.color = opaqueColor
        textPaint.textSize = sizePx
        val built = StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
            .setIncludePad(false)
            .setLineSpacing(0f, ComicStampLayout.LINE_SPACING)
            .build()
        if (layoutCache.size >= MAX_LAYOUT_CACHE) {
            val oldest = layoutCache.entries.iterator().next().key
            layoutCache.remove(oldest)
        }
        layoutCache[key] = built
        return built
    }

    companion object {
        private const val MAX_LAYOUT_CACHE = 128
    }
}
