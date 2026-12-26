package com.grokbookreader.app.capture

data class TextNode(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val packageName: String? = null,
    val className: String? = null,
    val viewId: String? = null,
    val clickable: Boolean = false,
    val visible: Boolean = true,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerY: Int get() = (top + bottom) / 2
}

data class CapturedPage(
    val text: String,
    val source: CaptureSource,
)

enum class CaptureSource {
    ACCESSIBILITY,
    OCR,
    MANUAL,
}
