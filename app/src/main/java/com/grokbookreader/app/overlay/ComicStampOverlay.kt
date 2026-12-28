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
import kotlin.math.max

class ComicStampOverlayView(context: Context) : View(context) {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var stamps: List<ComicStamp> = emptyList()
    private var stampsVisible: Boolean = true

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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!stampsVisible) return
        val density = resources.displayMetrics.density
        val padding = (6f * density).toInt().coerceAtLeast(4)
        val radius = 10f * density
        stamps.forEach { stamp ->
            val box = ComicStampLayout.expandForText(
                bounds = stamp.boundsPx,
                sourceText = stamp.sourceText,
                translatedText = stamp.translatedText,
                screenWidth = width.coerceAtLeast(1),
                screenHeight = height.coerceAtLeast(1),
                paddingPx = padding,
            )
            fillPaint.color = stamp.backgroundColor
            canvas.drawRoundRect(
                RectF(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat()),
                radius,
                radius,
                fillPaint,
            )
            val inset = (4f * density).toInt().coerceAtLeast(2)
            val textWidth = (box.width - inset * 2).coerceAtLeast(1)
            val textHeight = (box.height - inset * 2).coerceAtLeast(1)
            val layout = fitText(stamp.translatedText, textWidth, textHeight, stamp.textColor, density)
            canvas.save()
            canvas.translate((box.left + inset).toFloat(), (box.top + inset).toFloat())
            val dy = ((textHeight - layout.height) / 2f).coerceAtLeast(0f)
            canvas.translate(0f, dy)
            layout.draw(canvas)
            canvas.restore()
        }
    }

    private fun fitText(
        text: String,
        width: Int,
        height: Int,
        color: Int,
        density: Float,
    ): StaticLayout {
        var low = 8f * density
        var high = 22f * density
        var best = buildLayout(text, width, low, color)
        repeat(8) {
            val mid = (low + high) / 2f
            val layout = buildLayout(text, width, mid, color)
            if (layout.height <= height) {
                best = layout
                low = mid
            } else {
                high = mid
            }
        }
        if (best.height > height) {
            best = buildLayout(text, width, max(7f * density, low), color)
        }
        return best
    }

    private fun buildLayout(text: String, width: Int, sizePx: Float, color: Int): StaticLayout {
        textPaint.color = color
        textPaint.textSize = sizePx
        return StaticLayout.Builder.obtain(text, 0, text.length, textPaint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .setLineSpacing(0f, 1f)
            .build()
    }
}
