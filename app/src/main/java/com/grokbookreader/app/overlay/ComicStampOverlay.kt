package com.grokbookreader.app.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import com.grokbookreader.app.comic.ComicStamp
import com.grokbookreader.app.comic.ComicStampLayout

class ComicStampOverlayView(context: Context) : View(context) {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        alpha = 255
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var stamps: List<ComicStamp> = emptyList()
    private var stampsVisible: Boolean = true
    private var backgroundOpacity: Float = 1.0f
    /** v75: debug overlay (Settings > Debug overlay, default off). */
    private var debugEnabled: Boolean = false
    private var debugLineBoxes: List<com.grokbookreader.app.comic.ComicRect> = emptyList()
    private var debugGroupUnions: List<com.grokbookreader.app.comic.ComicRect> = emptyList()
    private val debugStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val debugText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 26f
        isFakeBoldText = true
    }

    fun setDebugOverlay(
        enabled: Boolean,
        lineBoxes: List<com.grokbookreader.app.comic.ComicRect> = debugLineBoxes,
        groupUnions: List<com.grokbookreader.app.comic.ComicRect> = debugGroupUnions,
    ) {
        debugEnabled = enabled
        debugLineBoxes = lineBoxes
        debugGroupUnions = groupUnions
        invalidate()
    }
    private val screenLocation = IntArray(2)

    fun setStamps(next: List<ComicStamp>) {
        stamps = next
        invalidate()
    }

    fun clearStamps() {
        stamps = emptyList()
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

    private fun drawDebug(
        canvas: Canvas,
        boxes: List<com.grokbookreader.app.comic.ComicRect>,
        color: Int,
    ) {
        debugStroke.color = color
        boxes.forEach { b ->
            val v = ComicStampLayout.toViewCoords(b, screenLocation[0], screenLocation[1])
            canvas.drawRect(v.left.toFloat(), v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat(), debugStroke)
        }
    }

    private fun drawDebugOverlay(canvas: Canvas) {
        if (!debugEnabled) return
        getLocationOnScreen(screenLocation)
        drawDebug(canvas, debugLineBoxes, 0xFFFF9800.toInt()) // OCR lines: orange
        drawDebug(canvas, debugGroupUnions, 0xFF2196F3.toInt()) // group unions: blue
        stamps.forEach { stamp ->
            stamp.bubbleRegionPx?.let { drawDebug(canvas, listOf(it), 0xFF4CAF50.toInt()) } // region: green
            stamp.inscribedPx?.let { drawDebug(canvas, listOf(it), 0xFFE91E63.toInt()) } // inscribed: pink
            stamp.layoutRectPx?.let { drawDebug(canvas, listOf(it), 0xFFFFEB3B.toInt()) } // layout rect: yellow
            val anchor = stamp.boundsPx
            val v = ComicStampLayout.toViewCoords(anchor, screenLocation[0], screenLocation[1])
            val label = stamp.placementPath.ifBlank { "legacy" }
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
        val padH = (ComicStampLayout.COVER_PAD_H_DP * density).toInt().coerceAtLeast(8)
        val padV = (ComicStampLayout.COVER_PAD_V_DP * density).toInt().coerceAtLeast(6)
        val radius = 10f * density
        getLocationOnScreen(screenLocation)

        val prepared = stamps.map { stamp ->
            val viewBounds = ComicStampLayout.toViewCoords(
                stamp.boundsPx,
                screenLocation[0],
                screenLocation[1],
            )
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
                // v70: upright stamp boxes are already padded and bounded by ComicStampGeometry.
                padHPx = if (frame.upright) 0 else padH,
                padVPx = if (frame.upright) 0 else padV,
                density = density,
            )
            Triple(stamp, frame, plan)
        }.toMutableList()

        val uprightIndices = prepared.indices.filter { prepared[it].second.upright }
        if (uprightIndices.size > 1) {
            // v70: resolve overlaps by trimming margins and shrinking font, never by nudging onto art.
            val resolved = com.grokbookreader.app.comic.ComicStampGeometry.resolveOverlapsWithoutMoving(
                plans = uprightIndices.map { prepared[it].third },
                texts = uprightIndices.map { prepared[it].first.translatedText },
                density = density,
                gapPx = (2f * density).toInt().coerceAtLeast(2),
            )
            uprightIndices.forEachIndexed { resolvedIndex, originalIndex ->
                val (stamp, frame, _) = prepared[originalIndex]
                prepared[originalIndex] = Triple(stamp, frame, resolved[resolvedIndex])
            }
        }

        prepared.forEach { (stamp, frame, plan) ->
            fillPaint.color = ComicStampLayout.withBackgroundOpacity(stamp.backgroundColor, backgroundOpacity)
            fillPaint.alpha = ComicStampLayout.backgroundAlpha(backgroundOpacity)
            if (frame.upright) {
                drawStamp(canvas, plan, stamp, radius, density, offsetX = 0f, offsetY = 0f)
            } else {
                canvas.save()
                canvas.translate(frame.centerX, frame.centerY)
                canvas.rotate(frame.renderAngle)
                drawStamp(
                    canvas = canvas,
                    plan = plan,
                    stamp = stamp,
                    radius = radius,
                    density = density,
                    offsetX = -plan.box.width / 2f,
                    offsetY = -plan.box.height / 2f,
                )
                canvas.restore()
            }
        }
        drawDebugOverlay(canvas)
    }

    private fun drawStamp(
        canvas: Canvas,
        plan: com.grokbookreader.app.comic.ComicStampPlan,
        stamp: ComicStamp,
        radius: Float,
        density: Float,
        offsetX: Float,
        offsetY: Float,
    ) {
        val box = plan.box
        val left = if (offsetX == 0f && offsetY == 0f) box.left.toFloat() else offsetX
        val top = if (offsetX == 0f && offsetY == 0f) box.top.toFloat() else offsetY
        val right = left + box.width
        val bottom = top + box.height
        canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, fillPaint)

        val minSizePx = ComicStampLayout.ABSOLUTE_MIN_FONT_SP * density
        var sizePx = plan.fontSizePx
        var inset = (sizePx * 0.28f).toInt().coerceAtLeast(2)
        var textWidth = (box.width - inset * 2).coerceAtLeast(1)
        var textHeight = (box.height - inset * 2).coerceAtLeast(1)
        var layout = buildLayout(stamp.translatedText, textWidth, sizePx, stamp.textColor)
        val fitsAtCurrent = layout.height <= textHeight && !hasMidWordBreak(stamp.translatedText, textWidth, sizePx)

        if (!fitsAtCurrent && sizePx > minSizePx) {
            var low = minSizePx
            var high = sizePx
            var bestInset = (minSizePx * 0.28f).toInt().coerceAtLeast(2)
            var bestTextWidth = (box.width - bestInset * 2).coerceAtLeast(1)
            var bestTextHeight = (box.height - bestInset * 2).coerceAtLeast(1)
            var bestLayout = buildLayout(stamp.translatedText, bestTextWidth, minSizePx, stamp.textColor)
            val fitsAtMin = bestLayout.height <= bestTextHeight && !hasMidWordBreak(stamp.translatedText, bestTextWidth, minSizePx)
            if (fitsAtMin || bestLayout.height <= bestTextHeight) {
                repeat(8) {
                    val mid = (low + high) / 2f
                    val midInset = (mid * 0.28f).toInt().coerceAtLeast(2)
                    val midTextWidth = (box.width - midInset * 2).coerceAtLeast(1)
                    val midTextHeight = (box.height - midInset * 2).coerceAtLeast(1)
                    val midLayout = buildLayout(stamp.translatedText, midTextWidth, mid, stamp.textColor)
                    val midOk = midLayout.height <= midTextHeight &&
                        (!fitsAtMin || !hasMidWordBreak(stamp.translatedText, midTextWidth, mid))
                    if (midOk) {
                        low = mid
                        bestInset = midInset
                        bestTextHeight = midTextHeight
                        bestLayout = midLayout
                    } else {
                        high = mid
                    }
                }
            }
            inset = bestInset
            textHeight = bestTextHeight
            layout = bestLayout
        }

        // v72: hard clip to the stamp box so text can never overflow onto gutters or neighboring panels.
        canvas.save()
        canvas.clipRect(left, top, right, bottom)
        canvas.translate(left + inset, top + inset)
        val dy = ((textHeight - layout.height) / 2f).coerceAtLeast(0f)
        canvas.translate(0f, dy)
        layout.draw(canvas)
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
        textPaint.color = ComicStampLayout.opaque(color)
        textPaint.textSize = sizePx
        return StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(0f, ComicStampLayout.LINE_SPACING)
            .build()
    }
}
