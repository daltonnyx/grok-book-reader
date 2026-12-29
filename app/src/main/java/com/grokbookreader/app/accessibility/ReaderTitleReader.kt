package com.grokbookreader.app.accessibility

import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.grokbookreader.app.memory.BookTitleNormalizer
import com.grokbookreader.app.memory.TitleCandidate

/** Reads the visible title of the reader app from window titles, window-state events and toolbars. */
object ReaderTitleReader {
    @Volatile
    private var lastEventPackage: String? = null

    @Volatile
    private var lastEventTexts: List<String> = emptyList()

    fun noteWindowStateEvent(packageName: String?, texts: List<CharSequence?>) {
        if (packageName.isNullOrBlank()) return
        lastEventPackage = packageName
        lastEventTexts = texts.mapNotNull { it?.toString()?.trim() }.filter { it.isNotBlank() }
    }

    fun readTitle(service: ReaderAccessibilityService?, targetPackage: String?, original: Boolean = false): String? {
        if (service == null) return null
        val candidates = mutableListOf<TitleCandidate>()
        val screenHeight = service.resources.displayMetrics.heightPixels
        val topBand = (screenHeight * 0.18f).toInt()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            runCatching {
                service.windows?.forEach { window ->
                    if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@forEach
                    val root = window.root ?: return@forEach
                    val pkg = root.packageName?.toString()
                    if (pkg == service.packageName) return@forEach
                    if (!targetPackage.isNullOrBlank() && pkg != targetPackage) return@forEach
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        window.title?.toString()?.let { candidates += TitleCandidate(it, 2) }
                    }
                    collectToolbarTitles(root, candidates, topBand, 0, intArrayOf(0))
                }
            }
        }
        if (lastEventPackage != null && (targetPackage.isNullOrBlank() || lastEventPackage == targetPackage)) {
            lastEventTexts.forEach { candidates += TitleCandidate(it, 1) }
        }
        return if (original) BookTitleNormalizer.pickOriginalTitle(candidates) else BookTitleNormalizer.pickTitle(candidates)
    }

    private fun collectToolbarTitles(
        node: AccessibilityNodeInfo,
        out: MutableList<TitleCandidate>,
        topBand: Int,
        depth: Int,
        visited: IntArray,
    ) {
        if (depth > 30 || visited[0] > 800) return
        visited[0]++
        val cls = node.className?.toString().orEmpty()
        val id = node.viewIdResourceName.orEmpty().lowercase()
        val isToolbar = cls.contains("Toolbar") || cls.contains("ActionBar")
        if (isToolbar) {
            // Toolbar title is usually its first non-clickable text child.
            val text = node.text?.toString()?.trim().orEmpty()
            if (text.isNotBlank()) out += TitleCandidate(text, 3)
            collectToolbarChildren(node, out, 0)
        } else if ((id.endsWith("/title") || id.contains("toolbar_title") || id.contains("action_bar_title")) &&
            !node.isClickable
        ) {
            val bounds = android.graphics.Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.top <= topBand) {
                node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { out += TitleCandidate(it, 3) }
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectToolbarTitles(child, out, topBand, depth + 1, visited)
        }
    }

    private fun collectToolbarChildren(node: AccessibilityNodeInfo, out: MutableList<TitleCandidate>, depth: Int) {
        if (depth > 4) return
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val cls = child.className?.toString().orEmpty()
            val text = child.text?.toString()?.trim().orEmpty()
            if (text.isNotBlank() && cls.contains("TextView") && !child.isClickable) {
                out += TitleCandidate(text, 3)
            }
            collectToolbarChildren(child, out, depth + 1)
        }
    }
}
