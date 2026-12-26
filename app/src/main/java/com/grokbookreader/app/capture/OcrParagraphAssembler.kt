package com.grokbookreader.app.capture

import com.grokbookreader.app.translation.TextChunker

data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val height: Int get() = (bottom - top).coerceAtLeast(1)
    val centerY: Int get() = (top + bottom) / 2
}

object OcrParagraphAssembler {
    fun assemble(
        lines: List<OcrLine>,
        imageWidth: Int,
        imageHeight: Int,
        cropTopPx: Int,
        cropBottomPx: Int,
    ): String {
        val usable = lines.mapNotNull { line ->
            val text = line.text.trim()
            if (text.isBlank()) return@mapNotNull null
            if (BookChromeFilter.isChromeLine(text)) return@mapNotNull null
            if (line.bottom <= cropTopPx || line.top >= imageHeight - cropBottomPx) return@mapNotNull null
            if (imageWidth > 0 && (line.right - line.left) < imageWidth * 0.08 && text.length < 4) {
                return@mapNotNull null
            }
            line.copy(text = text)
        }.sortedWith(compareBy<OcrLine> { it.top }.thenBy { it.left })

        if (usable.isEmpty()) return ""

        val paragraphs = mutableListOf<MutableList<OcrLine>>()
        for (line in usable) {
            val current = paragraphs.lastOrNull()
            val previous = current?.lastOrNull()
            val startNew = previous == null ||
                line.top - previous.bottom > previous.height * 0.85 ||
                kotlin.math.abs(line.left - previous.left) > imageWidth * 0.18 && line.top - previous.bottom > previous.height * 0.35
            if (startNew) {
                paragraphs += mutableListOf(line)
            } else {
                current!!.add(line)
            }
        }

        val text = paragraphs.joinToString("\n\n") { paragraph ->
            paragraph.joinToString(" ") { it.text }
        }
        return BookChromeFilter.filterExtractedText(TextChunker.normalize(text))
    }
}
