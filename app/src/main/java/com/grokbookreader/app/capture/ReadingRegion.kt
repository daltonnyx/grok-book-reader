package com.grokbookreader.app.capture

data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Int get() = width * height

    fun contains(x: Int, y: Int): Boolean =
        x in left until right && y in top until bottom

    fun intersection(other: PixelRect): PixelRect {
        val l = maxOf(left, other.left)
        val t = maxOf(top, other.top)
        val r = minOf(right, other.right)
        val b = minOf(bottom, other.bottom)
        return if (r > l && b > t) PixelRect(l, t, r, b) else PixelRect(0, 0, 0, 0)
    }
}

data class ReadingRegion(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)

    fun sanitized(): ReadingRegion {
        var l = left.coerceIn(0f, 1f)
        var t = top.coerceIn(0f, 1f)
        var r = right.coerceIn(0f, 1f)
        var b = bottom.coerceIn(0f, 1f)
        if (r < l) {
            val swap = l
            l = r
            r = swap
        }
        if (b < t) {
            val swap = t
            t = b
            b = swap
        }
        if (r - l < MIN_SIZE) {
            val mid = ((l + r) / 2f).coerceIn(MIN_SIZE / 2f, 1f - MIN_SIZE / 2f)
            l = (mid - MIN_SIZE / 2f).coerceAtLeast(0f)
            r = (l + MIN_SIZE).coerceAtMost(1f)
            l = (r - MIN_SIZE).coerceAtLeast(0f)
        }
        if (b - t < MIN_SIZE) {
            val mid = ((t + b) / 2f).coerceIn(MIN_SIZE / 2f, 1f - MIN_SIZE / 2f)
            t = (mid - MIN_SIZE / 2f).coerceAtLeast(0f)
            b = (t + MIN_SIZE).coerceAtMost(1f)
            t = (b - MIN_SIZE).coerceAtLeast(0f)
        }
        return ReadingRegion(l, t, r, b)
    }

    fun toPixelRect(screenWidth: Int, screenHeight: Int): PixelRect {
        val safe = sanitized()
        val width = screenWidth.coerceAtLeast(1)
        val height = screenHeight.coerceAtLeast(1)
        val leftPx = (safe.left * width).toInt().coerceIn(0, width - 1)
        val topPx = (safe.top * height).toInt().coerceIn(0, height - 1)
        val rightPx = (safe.right * width).toInt().coerceIn(leftPx + 1, width)
        val bottomPx = (safe.bottom * height).toInt().coerceIn(topPx + 1, height)
        return PixelRect(leftPx, topPx, rightPx, bottomPx)
    }

    fun summaryPercent(): String {
        val safe = sanitized()
        fun pct(value: Float) = "${(value * 100).toInt()}%"
        return "Left ${pct(safe.left)} · Top ${pct(safe.top)} · Right ${pct(safe.right)} · Bottom ${pct(safe.bottom)}"
    }

    companion object {
        const val MIN_SIZE = 0.15f
        val FULL = ReadingRegion()
        val DEFAULT_INSET = ReadingRegion(0.06f, 0.10f, 0.94f, 0.90f)

        fun nodeInside(node: TextNode, region: PixelRect): Boolean {
            val nodeRect = PixelRect(node.left, node.top, node.right, node.bottom)
            val centerX = (node.left + node.right) / 2
            val centerY = (node.top + node.bottom) / 2
            if (region.contains(centerX, centerY)) return true
            val overlap = region.intersection(nodeRect).area
            val nodeArea = nodeRect.area.coerceAtLeast(1)
            return overlap.toFloat() / nodeArea.toFloat() >= 0.5f
        }
    }
}
