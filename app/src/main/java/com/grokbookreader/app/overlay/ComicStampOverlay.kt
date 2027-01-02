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
    private var debugDropped: List<Pair<ComicRect, String>> = emptyList()
    private var tapToPeekEnabled: Boolean = true
    private val peekedIds = HashSet<Int>()
    private data class PreparedStamp(
        val stamp: ComicStamp,
        val frame: ComicOrientedFrame,
        val plan: ComicStampPlan,
        val fit: ComicStampTextFit.Fit,
    )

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
    private val peekStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x99666666.toInt()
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

    /** v87: OCR lines that were filtered out or bubbles left without a stamp, with the reason. */
    fun setDebugDropped(items: List<Pair<ComicRect, String>>) {
        debugDropped = items
        invalidate()
    }

    fun setDebugArtFrame(art: ComicPageArt.ArtArea?) {
        debugArtFrame = art
        invalidate()
    }

    fun setTapToPeekEnabled(enabled: Boolean) {
        if (tapToPeekEnabled == enabled) return
        tapToPeekEnabled = enabled
        if (!enabled) peekedIds.clear()
        cacheDirty = true
        invalidate()
    }

    fun isTapToPeekEnabled(): Boolean = tapToPeekEnabled

    /** Screen-coordinate rectangles of the currently drawn stamps, with their ids. */
    fun stampScreenRects(): List<Pair<Int, ComicRect>> {
        if (!tapToPeekEnabled || !stampsVisible) return emptyList()
        return stamps.map { it.id to it.boundsPx }
    }

    fun togglePeek(id: Int) {
        if (!tapToPeekEnabled) return
        if (!peekedIds.add(id)) peekedIds.remove(id)
        invalidate()
    }

    fun setStamps(next: List<ComicStamp>) {
        // Streaming adds stamps for the same page; a different page replaces the bubbles.
        val samePage = next.isNotEmpty() && stamps.isNotEmpty() && next.any { n ->
            stamps.any { it.id == n.id && it.boundsPx == n.boundsPx }
        }
        if (!samePage) peekedIds.clear()
        stamps = next
        cacheDirty = true
        invalidate()
    }

    fun clearStamps() {
        stamps = emptyList()
        peekedIds.clear()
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
        debugDropped.forEach { (b, reason) ->
            val v = ComicStampLayout.toViewCoords(b, screenLocation[0], screenLocation[1])
            debugStroke.color = 0xFFE040FB.toInt() // dropped / unstamped: magenta
            canvas.drawRect(v.left.toFloat(), v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat(), debugStroke)
            debugText.color = 0xFFE040FB.toInt()
            canvas.drawText(reason, v.left.toFloat(), (v.bottom + 26).toFloat(), debugText)
        }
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
            PreparedStamp(
                stamp,
                frame,
                plan,
                ComicStampTextFit.fit(stamp.translatedText, plan.box, stamp.originalLineHeightPx, density, stamp.textColor),
            )
        }
        cacheOriginX = originX
        cacheOriginY = originY
        cacheWidth = width
        cacheHeight = height
        cacheDirty = false
        return cachedPrepared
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
            if (item.stamp.id in peekedIds) {
                drawPeekOutline(canvas, item, radius, density)
                return@forEach
            }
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
        drawWindowCoverageCheck(canvas)
    }

    /** v88: if this drawing view does not cover a stamp rect, outline the uncovered stamp in magenta. */
    private fun drawWindowCoverageCheck(canvas: Canvas) {
        if (!debugEnabled) return
        getLocationOnScreen(screenLocation)
        val viewRect = com.grokbookreader.app.comic.ComicRect(
            left = screenLocation[0],
            top = screenLocation[1],
            right = screenLocation[0] + width,
            bottom = screenLocation[1] + height,
        )
        stamps.forEach { stamp ->
            val b = stamp.boundsPx
            val covered = b.left >= viewRect.left && b.top >= viewRect.top &&
                b.right <= viewRect.right && b.bottom <= viewRect.bottom
            if (covered) return@forEach
            val v = ComicStampLayout.toViewCoords(b, screenLocation[0], screenLocation[1])
            debugStroke.color = 0xFFE040FB.toInt()
            canvas.drawRect(v.left.toFloat(), v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat(), debugStroke)
            debugText.color = 0xFFE040FB.toInt()
            canvas.drawText("window clips stamp", v.left.toFloat(), (v.top - 4).coerceAtLeast(24).toFloat(), debugText)
            android.util.Log.w(
                "ComicStampOverlay",
                "Drawing window " + viewRect + " does not cover stamp " + stamp.id + " " + b,
            )
        }
    }

    private fun drawPeekOutline(canvas: Canvas, item: PreparedStamp, radius: Float, density: Float) {
        val box = item.plan.box
        val left: Float
        val top: Float
        canvas.save()
        if (item.frame.upright) {
            left = box.left.toFloat()
            top = box.top.toFloat()
        } else {
            canvas.translate(item.frame.centerX, item.frame.centerY)
            canvas.rotate(item.frame.renderAngle)
            left = -box.width / 2f
            top = -box.height / 2f
        }
        canvas.drawRoundRect(RectF(left, top, left + box.width, top + box.height), radius, radius, peekStroke.apply {
            strokeWidth = 1.5f * density
        })
        canvas.restore()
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

        val fit = item.fit
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        val dy = ((fit.innerHeight - fit.layout.height) / 2f).coerceAtLeast(0f)
        canvas.translate(left + fit.inset + fit.offsetX, top + fit.inset + dy)
        fit.layout.draw(canvas)
        canvas.restore()
    }

    companion object {
        private const val TAP_MAX_MS = 200L
    }
}
