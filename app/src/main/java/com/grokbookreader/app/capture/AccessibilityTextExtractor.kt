package com.grokbookreader.app.capture

import com.grokbookreader.app.translation.TextChunker

object AccessibilityTextExtractor {
    private val systemPackages = setOf(
        "com.android.systemui",
        "com.android.systemui.overlay",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
    )

    private val tinyLabels = setOf(
        "back", "menu", "more", "close", "search", "home", "ok", "cancel",
        "next", "previous", "settings", "share", "done", "save",
    )

    fun extract(
        nodes: List<TextNode>,
        screenWidth: Int,
        screenHeight: Int,
        ownPackage: String,
        statusBarPx: Int,
        navBarPx: Int,
        region: PixelRect? = null,
    ): String {
        val usable = nodes.mapNotNull { node ->
            val text = node.text.trim()
            if (!node.visible || text.isBlank()) return@mapNotNull null
            if (node.packageName == ownPackage) return@mapNotNull null
            if (node.packageName != null && node.packageName in systemPackages) return@mapNotNull null
            if (region != null) {
                if (!ReadingRegion.nodeInside(node, region)) return@mapNotNull null
            } else if (node.bottom <= statusBarPx || node.top >= screenHeight - navBarPx) {
                return@mapNotNull null
            }
            if (BookChromeFilter.isChromeLine(text)) return@mapNotNull null
            if (node.height in 1..10 && text.length < 24) return@mapNotNull null
            if (node.clickable && text.length <= 18 && text.lowercase() in tinyLabels) return@mapNotNull null
            if (text.length <= 2 && node.clickable) return@mapNotNull null
            if (screenWidth > 0 && node.width < screenWidth * 0.04 && text.length < 8) return@mapNotNull null
            node.copy(text = text)
        }.sortedWith(compareBy<TextNode> { it.top }.thenBy { it.left })

        if (usable.isEmpty()) return ""

        val paragraphs = mutableListOf<String>()
        val line = StringBuilder()
        var last: TextNode? = null

        fun flushLine() {
            val value = line.toString().trim()
            if (value.isNotEmpty()) paragraphs += value
            line.clear()
        }

        for (node in usable) {
            val previous = last
            if (previous == null) {
                line.append(node.text)
                last = node
                continue
            }
            val sameLine = kotlin.math.abs(node.centerY - previous.centerY) <= (previous.height.coerceAtLeast(node.height) * 0.6)
            val gap = node.top - previous.bottom
            val paragraphBreak = gap > previous.height.coerceAtLeast(18) * 0.9
            when {
                sameLine -> {
                    if (line.isNotEmpty()) line.append(' ')
                    line.append(node.text)
                }
                paragraphBreak -> {
                    flushLine()
                    line.append(node.text)
                }
                else -> {
                    if (line.isNotEmpty()) line.append(' ')
                    line.append(node.text)
                }
            }
            last = node
        }
        flushLine()
        return BookChromeFilter.filterExtractedText(TextChunker.normalize(paragraphs.joinToString("\n\n")))
    }
}
