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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!stampsVisible) return
        val density = resources.displayMetrics.density
        val padH = (ComicStampLayout.COVER_PAD_H_DP * density).toInt().coerceAtLeast(8)
        val padV = (ComicStampLayout.COVER_PAD_V_DP * density).toInt().coerceAtLeast(6)
        val radius = 10f * density
        getLocationOnScreen(screenLocation)
        stamps.forEach { stamp ->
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
                padHPx = padH,
                padVPx = padV,
                density = density,
            )
            fillPaint.color = ComicStampLayout.withBackgroundOpacity(stamp.backgroundColor, backgroundOpacity)
            fillPaint.alpha = ComicStampLayout.backgroundAlpha(backgroundOpacity)
            if (frame.upright) {
                drawStamp(canvas, plan, stamp, radius, offsetX = 0f, offsetY = 0f)
            } else {
                canvas.save()
                canvas.translate(frame.centerX, frame.centerY)
                canvas.rotate(frame.renderAngle)
                drawStamp(
                    canvas = canvas,
                    plan = plan,
                    stamp = stamp,
                    radius = radius,
                    offsetX = -plan.box.width / 2f,
                    offsetY = -plan.box.height / 2f,
                )
                canvas.restore()
            }
        }
    }

    private fun drawStamp(
        canvas: Canvas,
        plan: com.grokbookreader.app.comic.ComicStampPlan,
        stamp: ComicStamp,
        radius: Float,
        offsetX: Float,
        offsetY: Float,
    ) {
        val box = plan.box
        val left = if (offsetX == 0f && offsetY == 0f) box.left.toFloat() else offsetX
        val top = if (offsetX == 0f && offsetY == 0f) box.top.toFloat() else offsetY
        val right = left + box.width
        val bottom = top + box.height
        canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, fillPaint)
        val inset = (plan.fontSizePx * 0.28f).toInt().coerceAtLeast(2)
        val textWidth = (box.width - inset * 2).coerceAtLeast(1)
        val textHeight = (box.height - inset * 2).coerceAtLeast(1)
        val layout = buildLayout(stamp.translatedText, textWidth, plan.fontSizePx, stamp.textColor)
        canvas.save()
        canvas.translate(left + inset, top + inset)
        val dy = ((textHeight - layout.height) / 2f).coerceAtLeast(0f)
        canvas.translate(0f, dy)
        layout.draw(canvas)
        canvas.restore()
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
