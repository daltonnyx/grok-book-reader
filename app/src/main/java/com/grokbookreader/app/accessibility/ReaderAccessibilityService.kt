package com.grokbookreader.app.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.grokbookreader.app.GrokBookReaderApp
import com.grokbookreader.app.capture.AccessibilityTextExtractor
import com.grokbookreader.app.capture.TextNode
import com.grokbookreader.app.data.PageTurnDirection
import com.grokbookreader.app.data.PageTurnGesture
import com.grokbookreader.app.overlay.ForegroundWindow
import com.grokbookreader.app.overlay.OverlayService
import com.grokbookreader.app.overlay.ReaderResumePolicy
import com.grokbookreader.app.overlay.ReaderScreenGuard
import com.grokbookreader.app.overlay.UiTreeNode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class ReaderAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        OverlayService.instance?.onAccessibilityAvailabilityChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val eventPackage = event?.packageName?.toString()
        if (eventPackage == packageName) return
        val eventType = event?.eventType ?: return
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            ReaderTitleReader.noteWindowStateEvent(eventPackage, event.text.orEmpty() + listOf(event.contentDescription))
            val updated = ReaderScreenGuard.trackWindowState(
                previous = trackedForeground,
                eventPackage = eventPackage,
                eventClassName = event.className?.toString(),
                ownPackage = packageName,
            )
            if (updated != trackedForeground) {
                trackedForeground = updated
                onForegroundWindowChanged?.invoke(updated)
            } else if (!ReaderScreenGuard.isIgnoredPackage(eventPackage, packageName)) {
                // Same window reported again; still let the overlay re-evaluate (e.g. after screen on).
                onForegroundWindowChanged?.invoke(updated)
            }
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            // Reopening an app from recents / launcher does not always deliver a fresh
            // TYPE_WINDOW_STATE_CHANGED; reconcile with the live active window instead.
            val live = liveForegroundPackage()
            val reconciled = ReaderResumePolicy.reconcileWithLive(trackedForeground, live, packageName)
            if (reconciled != trackedForeground) {
                trackedForeground = reconciled
                onForegroundWindowChanged?.invoke(reconciled)
            } else if (eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
                !ReaderScreenGuard.isIgnoredPackage(trackedForeground.packageName, packageName)
            ) {
                onForegroundWindowChanged?.invoke(trackedForeground)
            }
        }
        when (eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED,
            -> {
                val scrollOrWindowChange = eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
                    eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                lastPageSignalWasScroll = eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
                try {
                    onPageChangeSignal?.invoke(eventPackage, scrollOrWindowChange)
                } finally {
                    lastPageSignalWasScroll = false
                }
            }
        }
    }

    @Volatile
    private var trackedForeground = ForegroundWindow(null, null)

    /**
     * Latest foreground app + Activity tracked from window-state events. Falls back to the live
     * active window package when no event has been seen yet.
     */
    fun foregroundWindow(): ForegroundWindow {
        val live = liveForegroundPackage()
        val reconciled = ReaderResumePolicy.reconcileWithLive(trackedForeground, live, packageName)
        if (reconciled != trackedForeground) trackedForeground = reconciled
        if (!reconciled.packageName.isNullOrBlank()) return reconciled
        return ForegroundWindow(live, null)
    }

    /** Package of the live active/focused application window (never the event-tracked value). */
    fun liveForegroundPackage(): String? {
        val active = rootInActiveWindow?.packageName?.toString()
        if (!active.isNullOrBlank() && !ReaderScreenGuard.isIgnoredPackage(active, packageName)) return active
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            windows?.forEach { window ->
                if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@forEach
                val candidate = window.root?.packageName?.toString()
                if (!candidate.isNullOrBlank() && !ReaderScreenGuard.isIgnoredPackage(candidate, packageName) &&
                    (window.isActive || window.isFocused)
                ) {
                    return candidate
                }
            }
        }
        return active?.takeIf { !ReaderScreenGuard.isIgnoredPackage(it, packageName) }
    }

    fun foregroundActivity(): String? = foregroundWindow().activityClassName

    /**
     * Collects the accessibility tree of [targetPackage] (including container nodes without text)
     * for the library / menu screen heuristic.
     */
    fun collectUiTree(targetPackage: String?): List<UiTreeNode> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            windows?.forEach { window ->
                if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    val root = window.root ?: return@forEach
                    val pkg = root.packageName?.toString()
                    if (pkg == packageName) return@forEach
                    if (targetPackage.isNullOrBlank() || pkg == targetPackage) roots += root
                }
            }
        }
        if (roots.isEmpty()) {
            rootInActiveWindow?.let { root ->
                val pkg = root.packageName?.toString()
                if (pkg != packageName && (targetPackage.isNullOrBlank() || pkg == targetPackage)) roots += root
            }
        }
        val out = mutableListOf<UiTreeNode>()
        roots.forEach { collectUi(it, out, 0) }
        return out
    }

    private fun collectUi(node: AccessibilityNodeInfo, out: MutableList<UiTreeNode>, depth: Int) {
        if (depth > 40 || out.size > 1500) return
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val text = sequenceOf(node.text, node.contentDescription)
            .mapNotNull { it?.toString()?.trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        out += UiTreeNode(
            className = node.className?.toString(),
            text = text,
            clickable = node.isClickable,
            visible = node.isVisibleToUser,
            left = bounds.left,
            top = bounds.top,
            right = bounds.right,
            bottom = bounds.bottom,
        )
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectUi(child, out, depth + 1)
        }
    }

    fun foregroundPackage(): String? {
        val tracked = trackedForeground.packageName
        if (!tracked.isNullOrBlank()) return tracked
        val active = rootInActiveWindow?.packageName?.toString()
        if (!active.isNullOrBlank() && active != packageName) return active
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            windows?.forEach { window ->
                val candidate = window.root?.packageName?.toString()
                if (!candidate.isNullOrBlank() && candidate != packageName && (window.isActive || window.isFocused)) {
                    return candidate
                }
            }
        }
        return active?.takeIf { it != packageName }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        OverlayService.instance?.onAccessibilityAvailabilityChanged()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        OverlayService.instance?.onAccessibilityAvailabilityChanged()
        super.onDestroy()
    }

    fun extractVisibleText(): String {
        val metrics = resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val statusBar = statusBarHeight()
        val navBar = navigationBarHeight()
        val nodes = mutableListOf<TextNode>()

        val roots = mutableListOf<AccessibilityNodeInfo>()
        rootInActiveWindow?.let { roots += it }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            windows?.forEach { window ->
                if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    window.root?.let { roots += it }
                }
            }
        }

        val seen = HashSet<String>()
        roots.forEach { root ->
            collect(root, nodes, seen)
        }
        val settings = GrokBookReaderApp.instance.settingsRepository.current()
        val region = if (settings.useCustomRegion) {
            settings.readingRegion().toPixelRect(screenWidth, screenHeight)
        } else {
            null
        }
        return AccessibilityTextExtractor.extract(
            nodes = nodes,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            ownPackage = packageName,
            statusBarPx = statusBar,
            navBarPx = navBar,
            region = region,
        )
    }

    suspend fun swipeToNextPage(): Boolean = turnPage(
        GrokBookReaderApp.instance.settingsRepository.current().pageTurnGesture,
    )

    suspend fun turnPageBack(gesture: PageTurnGesture): Boolean =
        turnPage(gesture, PageTurnDirection.BACKWARD)

    suspend fun turnPage(
        gestureType: PageTurnGesture,
        direction: PageTurnDirection = PageTurnDirection.FORWARD,
    ): Boolean = suspendCancellableCoroutine { cont ->
        val metrics = resources.displayMetrics
        val spec = gestureType.spec(
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
            statusBarPx = statusBarHeight(),
            navBarPx = navigationBarHeight(),
            direction = direction,
        )
        val path = Path().apply {
            moveTo(spec.startX, spec.startY)
            lineTo(spec.endX, spec.endY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, spec.durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null,
        )
        if (!dispatched && cont.isActive) {
            cont.resume(false)
        }
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        out: MutableList<TextNode>,
        seen: MutableSet<String>,
    ) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val text = sequenceOf(node.text, node.contentDescription)
            .mapNotNull { it?.toString()?.trim() }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        if (text.isNotBlank()) {
            val key = "${bounds.flattenToString()}|$text"
            if (seen.add(key)) {
                out += TextNode(
                    text = text,
                    left = bounds.left,
                    top = bounds.top,
                    right = bounds.right,
                    bottom = bounds.bottom,
                    packageName = node.packageName?.toString(),
                    className = node.className?.toString(),
                    viewId = node.viewIdResourceName,
                    clickable = node.isClickable,
                    visible = node.isVisibleToUser,
                )
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, out, seen)
        }
    }

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else (24 * resources.displayMetrics.density).toInt()
    }

    private fun navigationBarHeight(): Int {
        val id = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else (48 * resources.displayMetrics.density).toInt()
    }

    companion object {
        @Volatile
        var instance: ReaderAccessibilityService? = null
            private set

        @Volatile
        var lastPageSignalWasScroll: Boolean = false
        var onPageChangeSignal: ((String?, Boolean) -> Unit)? = null

        @Volatile
        var onForegroundWindowChanged: ((ForegroundWindow) -> Unit)? = null

        fun isEnabled(): Boolean = instance != null
    }
}
