package com.grokbookreader.app.overlay

/**
 * Snapshot of the foreground app window as tracked from accessibility window-state events.
 */
data class ForegroundWindow(
    val packageName: String?,
    val activityClassName: String?,
)

/** The reader app + viewer Activity a Comic or Reading session is locked onto. */
data class ReaderLock(
    val targetPackage: String?,
    val targetActivity: String?,
)

enum class ReaderContextDecision {
    /** Foreground is still the locked reader app/activity: auto-translation may run. */
    IN_CONTEXT,

    /** User left the reader app or the viewer activity: auto-pause and clear stamps. */
    OUT_OF_CONTEXT,

    /** Transient/system/own window or nothing locked yet: leave state unchanged. */
    IGNORE,
}

/** A node from the target app's accessibility tree, used by the UI-chrome heuristic. */
data class UiTreeNode(
    val className: String?,
    val text: String,
    val clickable: Boolean,
    val visible: Boolean = true,
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
)

/**
 * Pure decision logic that keeps automatic translation on the active comic / manga / book screen.
 *
 * Layer 1: foreground package + screen off.
 * Layer 2: reader Activity lock + single-activity UI-chrome heuristic.
 * Layer 3: between-chapter / interstitial / UI-only text detection.
 */
object ReaderScreenGuard {

    const val MIN_LIST_CLICKABLE_SHORT_LABELS = 6
    const val MIN_DENSE_CLICKABLE_SHORT_LABELS = 10
    const val MIN_NAV_CLICKABLE_SHORT_LABELS = 4

    // ---------------------------------------------------------------- foreground tracking

    fun isIgnoredPackage(pkg: String?, ownPackage: String): Boolean {
        if (pkg.isNullOrBlank()) return true
        if (pkg == ownPackage) return true
        if (pkg == "com.android.systemui") return true
        if (pkg == "android") return true
        return isImePackage(pkg)
    }

    fun isImePackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("inputmethod") ||
            p.contains("honeyboard") ||
            p.contains("swiftkey") ||
            p.endsWith(".ime") ||
            p.contains(".ime.")
    }

    /** Dialogs, popups, toasts, plain view containers and IME windows are not Activities. */
    fun isTransientWindowClass(className: String?): Boolean {
        if (className.isNullOrBlank()) return true
        val c = className.trim()
        val simple = c.substringAfterLast('.')
        if (c.startsWith("android.widget.")) return true
        if (c.startsWith("android.view.")) return true
        if (c.startsWith("android.inputmethodservice.")) return true
        val transientTokens = listOf(
            "Dialog", "PopupWindow", "Toast", "BottomSheet", "PopupMenu", "DropDown", "SoftInputWindow",
        )
        if (transientTokens.any { simple.contains(it, ignoreCase = true) }) return true
        if (simple.endsWith("Layout")) return true
        if (simple in setOf("View", "ViewGroup", "DecorView", "ComposeView", "AndroidComposeView")) return true
        return false
    }

    /**
     * Folds a TYPE_WINDOW_STATE_CHANGED event into the tracked foreground window.
     * Returns the previous snapshot unchanged for ignored packages and transient windows.
     */
    fun trackWindowState(
        previous: ForegroundWindow,
        eventPackage: String?,
        eventClassName: String?,
        ownPackage: String,
    ): ForegroundWindow {
        if (isIgnoredPackage(eventPackage, ownPackage)) return previous
        if (isTransientWindowClass(eventClassName)) {
            // A popup/dialog inside the same app keeps the activity; from another app it still
            // tells us the foreground package changed (e.g. a launcher folder popup).
            return if (eventPackage != previous.packageName) {
                ForegroundWindow(eventPackage, null)
            } else {
                previous
            }
        }
        return ForegroundWindow(eventPackage, eventClassName?.trim())
    }

    // ---------------------------------------------------------------- lock decisions

    fun lockFrom(foreground: ForegroundWindow, ownPackage: String): ReaderLock? {
        val pkg = foreground.packageName
        if (isIgnoredPackage(pkg, ownPackage)) return null
        val activity = foreground.activityClassName?.takeUnless { isTransientWindowClass(it) }
        return ReaderLock(pkg, activity)
    }

    fun decide(
        lock: ReaderLock?,
        foreground: ForegroundWindow,
        ownPackage: String,
        screenOff: Boolean = false,
    ): ReaderContextDecision {
        if (lock == null || lock.targetPackage.isNullOrBlank()) return ReaderContextDecision.IGNORE
        if (screenOff) return ReaderContextDecision.OUT_OF_CONTEXT
        val pkg = foreground.packageName ?: return ReaderContextDecision.IGNORE
        if (isIgnoredPackage(pkg, ownPackage)) return ReaderContextDecision.IGNORE
        if (pkg != lock.targetPackage) return ReaderContextDecision.OUT_OF_CONTEXT
        val target = lock.targetActivity
        val current = foreground.activityClassName
        if (!target.isNullOrBlank() && !current.isNullOrBlank() &&
            !isTransientWindowClass(current) && current != target
        ) {
            return ReaderContextDecision.OUT_OF_CONTEXT
        }
        return ReaderContextDecision.IN_CONTEXT
    }

    /** True when automatic work must not run right now. */
    fun blocksAuto(
        lock: ReaderLock?,
        foreground: ForegroundWindow,
        ownPackage: String,
        screenOff: Boolean,
    ): Boolean = decide(lock, foreground, ownPackage, screenOff) == ReaderContextDecision.OUT_OF_CONTEXT

    /**
     * Auto-pause is tracked separately from the user's manual pause: returning to the reader only
     * clears the automatic pause, never a manual one.
     */
    fun autoTranslationAllowed(userPaused: Boolean, autoPausedForContext: Boolean, screenOff: Boolean): Boolean =
        !userPaused && !autoPausedForContext && !screenOff

    // ---------------------------------------------------------------- UI-chrome heuristic

    private fun simpleName(className: String?): String = className?.substringAfterLast('.').orEmpty()

    fun isListContainerClass(className: String?): Boolean {
        val s = simpleName(className)
        return s.contains("RecyclerView") || s.contains("ListView") || s.contains("GridView") ||
            s.contains("LazyColumn") || s.contains("LazyVerticalGrid")
    }

    fun isNavigationChromeClass(className: String?): Boolean {
        val s = simpleName(className)
        return s.contains("TabLayout") || s.contains("BottomNavigation") || s.contains("NavigationBar") ||
            s.contains("NavigationRail") || s.contains("TabRow")
    }

    fun wordCount(text: String): Int =
        text.split(Regex("[^\\p{L}\\p{N}']+")).count { it.isNotBlank() }

    fun isShortLabel(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return wordCount(t) <= 4 && t.length <= 40
    }

    private fun isLongBodyText(text: String): Boolean {
        val t = text.trim()
        return wordCount(t) >= 8 || t.length >= 60
    }

    /**
     * Comic / manga: a library, chapter list, or menu screen shows a dense list/navigation UI with
     * many short clickable labels. A comic viewer is mostly one canvas with few clickable nodes.
     */
    fun isComicLibraryOrMenuScreen(nodes: List<UiTreeNode>): Boolean {
        val visible = nodes.filter { it.visible }
        if (visible.isEmpty()) return false
        if (visible.any { isLongBodyText(it.text) }) return false
        val shortClickable = visible.count { it.clickable && isShortLabel(it.text) }
        val hasList = visible.any { isListContainerClass(it.className) }
        val hasNav = visible.any { isNavigationChromeClass(it.className) }
        if (hasList && shortClickable >= MIN_LIST_CLICKABLE_SHORT_LABELS) return true
        if (hasNav && hasList && shortClickable >= MIN_NAV_CLICKABLE_SHORT_LABELS) return true
        if (shortClickable >= MIN_DENSE_CLICKABLE_SHORT_LABELS) return true
        return false
    }

    // ---------------------------------------------------------------- interstitial / UI text

    private val pageCounter = Regex(
        "^(page|p\\.?|ch\\.?|chapter|ep\\.?|episode)?\\s*#?\\d{1,4}(\\s*(/|of|-)\\s*\\d{1,5})?$",
        RegexOption.IGNORE_CASE,
    )
    private val chapterToken = Regex("^(ch\\.?|chapter|ep\\.?|episode|vol\\.?|volume)\\s*\\d+(\\.\\d+)?$", RegexOption.IGNORE_CASE)

    private val interstitialPhrases = setOf(
        "next chapter", "previous chapter", "prev chapter", "next episode", "previous episode",
        "end of chapter", "end of the chapter", "chapter end", "comments", "comment", "reply", "replies",
        "rate this", "rating", "rate", "advertisement", "ad", "sponsored", "loading", "loading...",
        "library", "bookmarks", "history", "browse", "more", "settings", "home", "back", "menu",
        "share", "download", "downloads", "updates", "search", "continue reading", "start reading",
        "read now", "next", "previous", "prev", "skip", "close", "retry", "tap to retry",
        "chương sau", "chương trước", "bình luận", "hết chương",
        "次の話", "前の話", "コメント", "다음화", "이전화", "下一章", "上一章", "评论",
    )

    fun isUiOrNavigationToken(raw: String): Boolean {
        val t = raw.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return true
        val lower = t.lowercase().trimEnd('.', '!', ':', '>', '›', '»', '→').trim()
        if (lower in interstitialPhrases) return true
        if (pageCounter.matches(t)) return true
        if (chapterToken.matches(t)) return true
        if (t.none { it.isLetterOrDigit() }) return true
        return false
    }

    private fun lines(text: String): List<String> =
        text.replace("\r\n", "\n").split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    private fun isProseLine(line: String): Boolean {
        if (isUiOrNavigationToken(line)) return false
        val words = wordCount(line)
        if (words >= 7) return true
        if (line.length >= 48 && words >= 5) return true
        val endsSentence = line.trimEnd('"', '”', '’', '\'', ')', '」', '』').lastOrNull()
            ?.let { it == '.' || it == '!' || it == '?' || it == '。' || it == '！' || it == '？' || it == '…' } == true
        return endsSentence && words >= 4
    }

    /**
     * Reading Mode: the captured page has no meaningful prose, only short UI / navigation labels,
     * chapter-transition buttons, or page counters.
     */
    fun isReadingUiOrInterstitialText(text: String): Boolean {
        val ls = lines(text)
        if (ls.isEmpty()) return true
        if (ls.any { isProseLine(it) }) return false
        val totalWords = ls.sumOf { wordCount(it) }
        if (ls.all { isUiOrNavigationToken(it) }) return true
        val shortLines = ls.count { wordCount(it) <= 3 || isUiOrNavigationToken(it) }
        if (ls.size >= 3 && shortLines >= ls.size * 0.7 && totalWords <= 30) return true
        if (totalWords <= 4 && ls.none { it.any { ch -> ch == '.' || ch == '!' || ch == '?' } }) return true
        return false
    }

    /**
     * Comic Mode without Vision: OCR found only 1-2 tiny isolated UI/navigation tokens
     * (page numbers like "12/34", "Ch. 42", "Next chapter").
     */
    fun isComicOcrUiTokensOnly(bubbleTexts: List<String>): Boolean {
        val texts = bubbleTexts.map { it.trim() }.filter { it.isNotEmpty() }
        if (texts.isEmpty()) return true
        if (texts.size > 2) return false
        return texts.all { isUiOrNavigationToken(it) }
    }
}

/** v45 helpers: live foreground reconciliation and resume decisions. */
object ReaderResumePolicy {
    /**
     * Reconciles the event-tracked foreground with the live active application window.
     * When the live window belongs to a different (non-ignored) app, the tracked snapshot is stale
     * (e.g. reopening from recents without a fresh window-state event) and the live package wins.
     * The Activity is unknown in that case, so it is left null (package-only comparison).
     */
    fun reconcileWithLive(tracked: ForegroundWindow, livePackage: String?, ownPackage: String): ForegroundWindow {
        if (ReaderScreenGuard.isIgnoredPackage(livePackage, ownPackage)) return tracked
        if (tracked.packageName == livePackage) return tracked
        return ForegroundWindow(livePackage, null)
    }

    fun effectivelyPaused(userPaused: Boolean, autoPausedForContext: Boolean): Boolean =
        userPaused || autoPausedForContext

    enum class PauseToggleAction { RESUME, PAUSE }

    /** Tapping the pause/resume toggle while effectively paused (manual OR auto) must resume. */
    fun pauseToggleAction(userPaused: Boolean, autoPausedForContext: Boolean): PauseToggleAction =
        if (effectivelyPaused(userPaused, autoPausedForContext)) PauseToggleAction.RESUME else PauseToggleAction.PAUSE

    /**
     * Whether returning to the reader should schedule a fresh comic translation:
     * session active, auto-translate on, not manually paused, and no stamps currently shown.
     */
    fun shouldRetranslateComicOnReturn(
        comicSessionActive: Boolean,
        autoTranslateEnabled: Boolean,
        userPaused: Boolean,
        stampsVisible: Boolean,
    ): Boolean = comicSessionActive && autoTranslateEnabled && !userPaused && !stampsVisible
}
