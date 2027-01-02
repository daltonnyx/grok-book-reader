package com.grokbookreader.app.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.KeyguardManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.grokbookreader.app.GrokBookReaderApp
import com.grokbookreader.app.MainActivity
import com.grokbookreader.app.R
import com.grokbookreader.app.accessibility.ReaderAccessibilityService
import com.grokbookreader.app.capture.CaptureSource
import com.grokbookreader.app.capture.CapturedPage
import com.grokbookreader.app.capture.ReadingRegion
import com.grokbookreader.app.capture.PixelRect
import com.grokbookreader.app.capture.ScreenCaptureManager
import com.grokbookreader.app.capture.ScreenCapturePermissionActivity
import com.grokbookreader.app.comic.ComicAutoTurnFilter
import com.grokbookreader.app.comic.ComicBitmapSampler
import com.grokbookreader.app.comic.ComicBoundaryDetector
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicPageTiming
import com.grokbookreader.app.comic.ComicBubbleGrouper
import com.grokbookreader.app.comic.ComicPageContext
import com.grokbookreader.app.comic.ComicStamp
import com.grokbookreader.app.comic.ComicSpeakers
import com.grokbookreader.app.comic.ComicStampCache
import com.grokbookreader.app.comic.ComicStampCacheKey
import com.grokbookreader.app.comic.ComicVisionExtraMapper
import com.grokbookreader.app.comic.ComicVisionImage
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.CaptureMode
import com.grokbookreader.app.data.ReaderMode
import com.grokbookreader.app.data.PageTurnGesture
import com.grokbookreader.app.playback.ForwardFlipPlan
import com.grokbookreader.app.playback.ForwardTurnTiming
import com.grokbookreader.app.playback.ManualPageTurnDetector
import com.grokbookreader.app.playback.PageSpeakResult
import com.grokbookreader.app.translation.UnspeakableBlockDetector
import com.grokbookreader.app.playback.PrefetchReturn
import com.grokbookreader.app.playback.PrefetchTrigger
import com.grokbookreader.app.playback.PrefetchedPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import com.grokbookreader.app.playback.ReaderEngine
import com.grokbookreader.app.playback.isPageCancellation
import com.grokbookreader.app.playback.ReaderPhase
import com.grokbookreader.app.translation.TextChunker
import com.grokbookreader.app.ui.theme.GrokBookReaderTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OverlayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var engine: ReaderEngine
    private lateinit var captureManager: ScreenCaptureManager
    private var overlayView: ComposeView? = null
    private var overlayOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var regionView: ComposeView? = null
    private var regionOwner: OverlayLifecycleOwner? = null
    private var stampView: ComicStampOverlayView? = null
    private var stampWindowManager: WindowManager? = null
    private var stampUsesAccessibilityOverlay = false
    private var stampTouchWindows: ComicStampTouchWindows? = null
    private val comicTurns = com.grokbookreader.app.playback.PageTurnCoordinator(scope)
    private val comicJob: Job? get() = comicTurns.job
    private var comicDebounceJob: Job? = null
    private val comicGeneration: Int get() = comicTurns.generation
    private val comicPeeking = MutableStateFlow(false)
    private var readJob: Job? = null
    private var prefetchJob: Job? = null
    private var monitorJob: Job? = null
    private var syncTurnJob: Job? = null
    private var prefetchedPage: PrefetchedPage? = null
    private var prefetchTriggered = false
    private var prefetchTurnedPage = false
    private var prefetchReturnedToPage = false
    private var prefetchGeneration = 0
    private var deferredForwardTiming = ForwardTurnTiming.NONE
    private var deferredForwardFired = false
    private var deferredForwardGesture: PageTurnGesture? = null
    private var deferredForwardGeneration = 0
    private var deferredForwardReady: CompletableDeferred<Unit>? = null
    private var pendingFlipPage: PrefetchedPage? = null
    private var pendingFlipPlan: ForwardFlipPlan = ForwardFlipPlan.NONE
    private var autoLoop = false
    private var watchJob: Job? = null
    private var watchDebounceJob: Job? = null
    private var watchGeneration = 0
    private var watchCaptureInFlight = false
    private var readingPackage: String? = null
    private var watchStartedAtMs = 0L
    private var comicSessionActive = false
    private var comicTargetPackage: String? = null
    private var lastComicStampMutationMs = 0L
    private var lastComicPageFingerprint = ""
    private var lastComicPageText = ""
    private var lastComicStamps: List<ComicStamp> = emptyList()
    private var lastComicAutoFixPronouns: Boolean = false
    private var lastComicContext = ""
    private val translationPaused = MutableStateFlow(false)

    // v44: reader-screen gating
    private var comicTargetActivity: String? = null
    private var readingTargetActivity: String? = null
    private val autoPausedForContextState = MutableStateFlow(false)
    private var autoPausedForContext: Boolean
        get() = autoPausedForContextState.value
        set(value) {
            autoPausedForContextState.value = value
        }
    private var screenOff = false
    private var screenReceiverRegistered = false
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenTurnedOff()
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> onScreenTurnedOn()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val app = application as GrokBookReaderApp
        engine = app.readerEngine
        captureManager = ScreenCaptureManager(this)
        captureManager.onProjectionStopped = {
            engine.setCaptureReady(false)
        }
        scope.launch {
            app.settingsRepository.settings.collect { settings ->
                stampView?.setBackgroundOpacity(settings.comicBubbleOpacity)
                stampView?.setDebugOverlay(settings.debugOverlay)
                stampView?.setTapToPeekEnabled(settings.tapBubbleToPeek)
                syncStampTouchWindows()
            }
        }
        engine.setAutoNext(app.settingsRepository.current().autoTurnPage)
        engine.onPlaybackFinished = { onCurrentPageFinished() }
        setupBookChangeDetection(app)
        engine.onPlaybackChunkStarted = { index, _, durationMs -> onPlaybackChunkStarted(index, durationMs) }
        engine.onPlaybackChunkProgress = { index, positionMs, _ -> onPlaybackChunkProgress(index, positionMs) }
        engine.onPlaybackChunkFinished = { index, _ -> onPlaybackChunkFinished(index) }
        engine.onPlaybackFailed = { clearDeferredForwardTurn(completeWaiters = true) }
        engine.onSessionInterrupted = {
            cancelPrefetch()
            cancelManualPageWatch(resetEngine = false)
        }
        ReaderAccessibilityService.onPageChangeSignal = { eventPackage, scrollOrWindowChange ->
            onManualPageChangeSignal(eventPackage, scrollOrWindowChange)
        }
        ReaderAccessibilityService.onForegroundWindowChanged = { window ->
            scope.launch { onForegroundWindowChanged(window) }
        }
        registerScreenStateReceiver()
        createChannels()
        startAsForeground(includeProjection = pendingProjection != null)
        pendingProjection?.let { (code, data) ->
            runCatching { captureManager.start(code, data) }
            pendingProjection = null
            engine.setCaptureReady(captureManager.isReady)
        }
        showOverlay()
        engine.setOverlayRunning(true)
        loadComicContextForActiveBook()
        engine.refreshVoices()
        if (pendingRegionSelector) {
            pendingRegionSelector = false
            showRegionSelector()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SET_PROJECTION -> {
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val data = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (data != null) {
                    startAsForeground(includeProjection = true)
                    runCatching { captureManager.start(code, data) }
                        .onFailure { engine.fail(it.message ?: "Could not start screen capture.") }
                    engine.setCaptureReady(captureManager.isReady)
                }
            }
            ACTION_PLAY_PAUSE -> engine.pauseOrResume()
            ACTION_STOP_PLAYBACK -> {
                cancelPrefetch()
                engine.stop()
            }
            ACTION_READ_PAGE -> readPage()
            ACTION_SELECT_REGION -> showRegionSelector()
        }
        updateNotification()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        engine.onPageTranslated = null
        bookChangePromptTimeoutJob?.cancel()
        bookChangeBannerJob?.cancel()
        renameTitleRefreshJob?.cancel()
        readJob?.cancel()
        cancelPrefetch()
        cancelManualPageWatch(resetEngine = false)
        ReaderAccessibilityService.onPageChangeSignal = null
        ReaderAccessibilityService.onForegroundWindowChanged = null
        unregisterScreenStateReceiver()
        autoLoop = false
        engine.onPlaybackFinished = null
        engine.onPlaybackChunkStarted = null
        engine.onPlaybackChunkProgress = null
        engine.onPlaybackChunkFinished = null
        engine.onPlaybackFailed = null
        engine.onSessionInterrupted = null
        engine.stop()
        engine.setOverlayRunning(false)
        hideRegionSelector()
        clearComicOverlay()
        hideOverlay()
        captureManager.stopProjection()
        engine.setCaptureReady(false)
        scope.cancel()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun showOverlay() {
        if (overlayView != null) return
        val owner = OverlayLifecycleOwner().also { it.onCreate() }
        overlayOwner = owner
        val metrics = resources.displayMetrics
        val initialWidth = OverlayChrome.initialBarWidthPx(metrics.widthPixels, metrics.density, comicMode())
        measuredOverlayWidth = 0
        // Explicit width bypasses ViewRootImpl's 320dp trial measurement for WRAP_CONTENT windows,
        // which Compose does not report as too small, so the last buttons would be clipped.
        val params = WindowManager.LayoutParams(
            initialWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = OverlayChrome.clampBarPosition(
                x = 24,
                viewWidth = initialWidth,
                screenWidth = metrics.widthPixels,
                marginPx = (OverlayChrome.BAR_SCREEN_MARGIN_DP * metrics.density).toInt(),
            )
            y = 180
        }
        layoutParams = params
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                val app = application as GrokBookReaderApp
                val settings by app.settingsRepository.settings.collectAsStateWithLifecycle()
                val bookMemory by app.bookMemoryRepository.snapshot.collectAsStateWithLifecycle()
                val peeking by comicPeeking.collectAsStateWithLifecycle()
                val manualPaused by translationPaused.collectAsStateWithLifecycle()
                val autoPaused by autoPausedForContextState.collectAsStateWithLifecycle()
                val promptForUi by bookChangePromptState.collectAsStateWithLifecycle()
                val bannerForUi by bookChangeBannerState.collectAsStateWithLifecycle()
                val renameContextForUi by detectedRenameContext.collectAsStateWithLifecycle()
                val paused = ReaderResumePolicy.effectivelyPaused(manualPaused, autoPaused)
                GrokBookReaderTheme {
                    FloatingReaderOverlay(
                        engine = engine,
                        showOriginal = settings.showOriginalText,
                        customRegionActive = settings.useCustomRegion,
                        bookMemory = bookMemory,
                        comicMode = settings.readerMode == ReaderMode.COMIC_OVERLAY,
                        comicPeeking = peeking,
                        translationPaused = paused,
                        onToggleComicMode = { toggleComicMode() },
                        onPeekOriginal = { toggleComicPeek() },
                        onToggleTranslationPause = { toggleTranslationPause() },
                        onReadingPlayPause = { toggleReadingPlayback() },
                        onBarSizeChanged = { scheduleOverlayWindowRefresh() },
                        onContentWidthChanged = { width ->
                            if (width > 0) {
                                measuredOverlayWidth = width
                                val m = resources.displayMetrics
                                val target = width.coerceAtMost(
                                    OverlayChrome.maxOverlayWidthPx(
                                        m.widthPixels,
                                        (OverlayChrome.BAR_SCREEN_MARGIN_DP * m.density).toInt(),
                                    ),
                                )
                                if (layoutParams?.width != target) scheduleOverlayWindowRefresh()
                            }
                        },
                        bookChangePrompt = promptForUi,
                        bookChangeBanner = bannerForUi,
                        onBookChangeSwitch = { id -> resolveBookChangePrompt(switchTo = id) },
                        onBookChangeNewBook = { resolveBookChangePrompt(newBook = true) },
                        onBookChangeKeep = { resolveBookChangePrompt(keep = true) },
                        onBookChangeUndo = { undoBookChangeAutoSwitch() },
                        detectedBookTitle = renameContextForUi?.second,
                        detectedBookPackage = renameContextForUi?.first,
                        onBookSwitcherVisibilityChanged = { visible -> setBookSwitcherVisible(visible) },
                        onRenameToDetectedTitle = { suggestion -> renameActiveBookToDetected(suggestion) },
                        onSelectBookProfile = { id ->
                            switchActiveBook(id)
                            if (bookChangeController?.promptShowing == true) {
                                resolveBookChangePrompt(switchTo = id, alreadySwitched = true)
                            }
                        },
                        onCreateBookProfile = {
                            switchActiveBook(null, create = true)
                            if (bookChangeController?.promptShowing == true) {
                                val created = app.bookMemoryRepository.activeProfile()?.id
                                if (created != null) resolveBookChangePrompt(switchTo = created, alreadySwitched = true)
                            }
                        },
                        onDrag = { dx, dy -> moveOverlay(dx, dy) },
                        onReadPage = { readPage() },
                        onRetranslatePage = { retranslateCurrentPage() },
                        debugEnabled = settings.debugOverlay,
                        onSelectRegion = { showRegionSelector() },
                        onMinimizedChanged = { minimized ->
                            overlayView?.post {
                                overlayView?.post {
                                    if (minimized) snapOverlayToEdge() else clampOverlay()
                                }
                            }
                        },
                        onClose = { dismissReader() },
                    )
                }
            }
        }
        view.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left) != (oldRight - oldLeft)) scheduleOverlayWindowRefresh()
        }
        // Guarantee a window update after the first attachment and first composition.
        view.addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: android.view.View) {
                scheduleOverlayWindowRefresh()
            }
            override fun onViewDetachedFromWindow(v: android.view.View) = Unit
        })
        var skippedInitialDraw = false
        view.viewTreeObserver.addOnPreDrawListener {
            val desired = measuredOverlayWidth
            val current = layoutParams
            if (overlayView === view && view.isAttachedToWindow && desired > 0 && current != null) {
                val m = resources.displayMetrics
                val target = desired.coerceAtMost(
                    OverlayChrome.maxOverlayWidthPx(
                        m.widthPixels,
                        (OverlayChrome.BAR_SCREEN_MARGIN_DP * m.density).toInt(),
                    ),
                )
                if (current.width != target) {
                    refreshOverlayWindow(view)
                    // Do not show a stale first frame with a clipped Close button.
                    if (!skippedInitialDraw) {
                        skippedInitialDraw = true
                        return@addOnPreDrawListener false
                    }
                }
            }
            true
        }
        overlayView = view
        windowManager.addView(view, params)
        scheduleOverlayWindowRefresh()
    }

    private var overlayRefreshPending = false
    private var measuredOverlayWidth = 0

    private fun scheduleOverlayWindowRefresh() {
        val view = overlayView ?: return
        if (overlayRefreshPending) return
        overlayRefreshPending = true
        // Use the main queue so the first refresh cannot be lost before the view is attached.
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.post {
            handler.post {
                overlayRefreshPending = false
                if (overlayView === view && view.isAttachedToWindow) refreshOverlayWindow(view)
            }
        }
    }

    private fun refreshOverlayWindow(view: android.view.View) {
        val params = layoutParams ?: return
        val metrics = resources.displayMetrics
        val margin = (OverlayChrome.BAR_SCREEN_MARGIN_DP * metrics.density).toInt()
        val maxWidth = OverlayChrome.maxOverlayWidthPx(metrics.widthPixels, margin)
        val width = if (measuredOverlayWidth > 0) {
            measuredOverlayWidth.coerceAtMost(maxWidth)
        } else {
            params.width.takeIf { it > 0 }?.coerceAtMost(maxWidth)
                ?: OverlayChrome.initialBarWidthPx(metrics.widthPixels, metrics.density, comicMode())
        }
        params.width = width
        params.height = WindowManager.LayoutParams.WRAP_CONTENT
        params.x = OverlayChrome.clampBarPosition(params.x, width, metrics.widthPixels, margin)
        val (_, y) = OverlayChrome.clampPosition(
            x = params.x,
            y = params.y,
            viewWidth = width,
            viewHeight = view.height.coerceAtLeast(1),
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
        )
        params.y = y
        view.requestLayout()
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleOverlayWindowRefresh()
    }

    private fun hideOverlay() {
        overlayView?.let { runCatching { windowManager.removeView(it) } }
        overlayView = null
        overlayOwner?.onDestroy()
        overlayOwner = null
    }

    fun showRegionSelector() {
        if (regionView != null) return
        setOverlayHiddenForCapture(true)
        val app = application as GrokBookReaderApp
        val settings = app.settingsRepository.current()
        val initial = if (settings.useCustomRegion) {
            settings.readingRegion()
        } else {
            ReadingRegion.DEFAULT_INSET
        }
        val owner = OverlayLifecycleOwner().also { it.onCreate() }
        regionOwner = owner
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                GrokBookReaderTheme {
                    RegionSelectorOverlay(
                        initial = initial,
                        onSave = { region ->
                            app.settingsRepository.update { it.withRegion(region, enabled = true) }
                            hideRegionSelector()
                        },
                        onReset = {
                            app.settingsRepository.update { it.resetReadingRegion() }
                            hideRegionSelector()
                        },
                        onCancel = { hideRegionSelector() },
                    )
                }
            }
        }
        regionView = view
        windowManager.addView(view, params)
    }

    private fun hideRegionSelector() {
        regionView?.let { runCatching { windowManager.removeView(it) } }
        regionView = null
        regionOwner?.onDestroy()
        regionOwner = null
        setOverlayHiddenForCapture(false)
    }

    private fun moveOverlay(dx: Float, dy: Float) {
        val params = layoutParams ?: return
        val view = overlayView ?: return
        params.x += dx.toInt()
        params.y += dy.toInt()
        clampOverlay()
    }

    private fun clampOverlay() {
        val params = layoutParams ?: return
        val view = overlayView ?: return
        val metrics = resources.displayMetrics
        val width = params.width.takeIf { it > 0 } ?: view.width.coerceAtLeast(1)
        val (_, y) = OverlayChrome.clampPosition(
            x = params.x,
            y = params.y,
            viewWidth = width,
            viewHeight = view.height.coerceAtLeast(1),
            screenWidth = metrics.widthPixels,
            screenHeight = metrics.heightPixels,
        )
        params.x = OverlayChrome.clampBarPosition(
            x = params.x,
            viewWidth = width,
            screenWidth = metrics.widthPixels,
            marginPx = (OverlayChrome.BAR_SCREEN_MARGIN_DP * metrics.density).toInt(),
        )
        params.y = y
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun snapOverlayToEdge() {
        val params = layoutParams ?: return
        val view = overlayView ?: return
        val metrics = resources.displayMetrics
        params.x = OverlayChrome.snapToNearestEdge(
            x = params.x,
            viewWidth = view.width.coerceAtLeast(1),
            screenWidth = metrics.widthPixels,
            edgeInsetPx = (4 * metrics.density).toInt(),
        )
        clampOverlay()
    }

    private fun setOverlayHiddenForCapture(hidden: Boolean) {
        overlayView?.alpha = if (hidden) 0f else 1f
        overlayView?.visibility = if (hidden) android.view.View.INVISIBLE else android.view.View.VISIBLE
        stampView?.visibility = if (hidden) android.view.View.INVISIBLE else android.view.View.VISIBLE
    }

    fun dismissReader() {
        readJob?.cancel()
        readJob = null
        cancelPrefetch()
        cancelManualPageWatch(resetEngine = false)
        autoLoop = false
        hideRegionSelector()
        clearComicOverlay()
        translationPaused.value = false
        engine.setShowCard(false)
        engine.stop()
        stopSelf()
    }

    private var retranslationWaiters: List<Job> = emptyList()

    /** v81: long-press Translate or Read. Restart the current page without using any cached translation. */
    fun retranslateCurrentPage() {
        val previous = (listOfNotNull(readJob, prefetchJob, monitorJob, syncTurnJob, comicJob, watchJob, watchDebounceJob) +
            retranslationWaiters).filter { !it.isCompleted }.distinct()
        retranslationWaiters = previous
        translationPaused.value = false
        relockToCurrentForeground(comic = comicMode())
        autoPausedForContext = false
        clearStuckScreenOff()
        readJob?.cancel()
        readJob = null
        cancelPrefetch()
        cancelManualPageWatch(resetEngine = false)
        android.widget.Toast.makeText(this, "Retranslating…", android.widget.Toast.LENGTH_SHORT).show()
        if (comicMode()) {
            beginComicSession()
            lastComicPageFingerprint = ""
            lastComicPageText = ""
            lastComicStamps = emptyList()
            startComicTranslate(force = true, fromAutoTurn = false, retranslate = true, previousJobs = previous)
            engine.markRetranslating()
            return
        }
        engine.stopSpeechForRetranslation()
        autoLoop = engine.state.value.autoNext
        val request = com.grokbookreader.app.playback.RetranslateRequest()
        readJob = scope.launch(request) {
            previous.distinct().forEach { it.join() }
            engine.markRetranslating()
            // Always recapture this page; do not play a prefetched next page.
            readCurrentPage(continuation = false)
        }
        engine.markRetranslating()
    }

    fun readPage() {
        engine.clearRetranslationStatus()
        if (translationPaused.value) {
            translationPaused.value = false
        }
        // Explicit tap: re-lock onto whatever app/activity is in front so the user can start
        // reading in a different app without restarting the overlay.
        relockToCurrentForeground(comic = comicMode())
        autoPausedForContext = false
        clearStuckScreenOff()
        if (comicMode()) {
            beginComicSession()
            startComicTranslate(force = true, fromAutoTurn = false)
            return
        }
        if (readJob?.isActive == true) return
        val watching = engine.isWatchingForNextPage()
        cancelPrefetch()
        cancelManualPageWatch(resetEngine = false)
        autoLoop = engine.state.value.autoNext
        readJob = scope.launch {
            if (watching) {
                readWatchedPage()
            } else {
                readCurrentPage(continuation = false)
            }
        }
    }

    private suspend fun readCurrentPage(continuation: Boolean = false) {
        val app = application as GrokBookReaderApp
        val settings = app.settingsRepository.current()
        engine.markCapturing()
        val page = capturePage(settings.captureMode)
        if (page == null || page.text.isBlank()) {
            engine.fail("Could not read text from this screen. Try OCR mode or grant the missing permission.")
            autoLoop = false
            return
        }
        if (readingPackage.isNullOrBlank()) {
            readingPackage = ReaderAccessibilityService.instance?.foregroundPackage() ?: readingPackage
        }
        if (continuation && ReaderScreenGuard.isReadingUiOrInterstitialText(page.text)) {
            // Auto-next landed on a chapter transition / menu / UI-only screen: do not speak it.
            autoLoop = false
            engine.clearComicStatus("Skipped — no book text on this screen")
            engine.noteSceneChapterTransition()
            maybeStartManualPageWatch()
            updateNotification()
            return
        }
        speakCapturedPage(page.text, continuation)
        updateNotification()
    }

    private suspend fun speakCapturedPage(initialText: String, continuation: Boolean) {
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        var text = initialText
        var cont = continuation
        var hops = 0
        while (true) {
            val result = engine.translateAndSpeak(
                original = text,
                rememberPage = true,
                continuation = cont,
            )
            when (result) {
                PageSpeakResult.SPOKEN -> {
                    if (engine.consumeEndOfBookFlush()) {
                        autoLoop = false
                    } else {
                        startPrefetchMonitor()
                    }
                    return
                }
                PageSpeakResult.FAILED -> {
                    autoLoop = false
                    return
                }
                PageSpeakResult.WAITING_FOR_NEXT_PAGE -> {
                    startManualPageWatch()
                    return
                }
                PageSpeakResult.HELD_FOR_MORE_PAGES -> {
                    hops++
                    val service = ReaderAccessibilityService.instance
                    if (!autoLoop || !engine.state.value.autoNext || service == null ||
                        hops >= UnspeakableBlockDetector.MAX_UNSPEAKABLE_SPAN_PAGES
                    ) {
                        flushHeldUnspeakable()
                        return
                    }
                    engine.markCapturingUnspeakable()
                    val turned = service.turnPage(settings.pageTurnGesture)
                    if (!turned) {
                        flushHeldUnspeakable()
                        return
                    }
                    delay(settings.pageTurnDelayMs)
                    val next = capturePage(settings.captureMode, silent = true)
                    if (next == null || next.text.isBlank() || engine.isSameAsLastPage(next.text)) {
                        flushHeldUnspeakable()
                        return
                    }
                    text = next.text
                    cont = true
                }
            }
        }
    }

    private suspend fun flushHeldUnspeakable() {
        val flushed = engine.flushPendingUnspeakableNow()
        if (flushed != PageSpeakResult.SPOKEN) {
            autoLoop = false
        } else if (engine.state.value.autoNext) {
            startPrefetchMonitor()
        }
    }

    private suspend fun capturePage(mode: CaptureMode, silent: Boolean = false): CapturedPage? {
        val accessibilityText = if (mode != CaptureMode.OCR_ONLY) {
            ReaderAccessibilityService.instance?.extractVisibleText().orEmpty()
        } else {
            ""
        }
        val accessibilityOk = accessibilityText.isNotBlank() && !TextChunker.isInsufficientBody(accessibilityText)
        if (mode == CaptureMode.ACCESSIBILITY_ONLY) {
            return if (accessibilityText.isBlank()) null else CapturedPage(accessibilityText, CaptureSource.ACCESSIBILITY)
        }
        if (mode == CaptureMode.AUTO && accessibilityOk) {
            return CapturedPage(accessibilityText, CaptureSource.ACCESSIBILITY)
        }
        val ocrText = captureWithOcr(silent = silent)
        if (!ocrText.isNullOrBlank()) {
            return CapturedPage(ocrText, CaptureSource.OCR)
        }
        if (accessibilityText.isNotBlank()) {
            return CapturedPage(accessibilityText, CaptureSource.ACCESSIBILITY)
        }
        return null
    }

    private suspend fun captureWithOcr(silent: Boolean = false): String? {
        if (!captureManager.isReady) {
            if (!silent) {
                startActivity(ScreenCapturePermissionActivity.intent(this))
                engine.fail("Grant Screen Capture, then tap Read again.")
            }
            return null
        }
        val density = resources.displayMetrics.density
        val status = (resources.getIdentifier("status_bar_height", "dimen", "android")
            .takeIf { it > 0 }
            ?.let { resources.getDimensionPixelSize(it) }
            ?: (24 * density).toInt())
        val nav = (resources.getIdentifier("navigation_bar_height", "dimen", "android")
            .takeIf { it > 0 }
            ?.let { resources.getDimensionPixelSize(it) }
            ?: (48 * density).toInt())
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        val region = if (settings.useCustomRegion) settings.readingRegion() else null
        setOverlayHiddenForCapture(true)
        delay(280)
        return try {
            withContext(Dispatchers.Default) {
                captureManager.captureAndRecognize(status, nav, region)
            }
        } catch (error: Exception) {
            if (!silent) {
                engine.fail(error.message ?: "OCR capture failed.")
            }
            null
        } finally {
            setOverlayHiddenForCapture(false)
        }
    }

    private fun startPrefetchMonitor() {
        monitorJob?.cancel()
        prefetchTriggered = false
        prefetchTurnedPage = false
        prefetchReturnedToPage = false
        prefetchedPage = null
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        if (!autoLoop || !engine.state.value.autoNext || !settings.prefetchNextPage) return
        monitorJob = scope.launch {
            while (true) {
                val phase = engine.state.value.phase
                val playing = phase == ReaderPhase.PLAYING
                if (PrefetchTrigger.shouldStart(
                        autoNext = autoLoop && engine.state.value.autoNext,
                        prefetchEnabled = settings.prefetchNextPage,
                        alreadyTriggered = prefetchTriggered,
                        remainingMs = engine.remainingPlaybackMs(),
                        leadSeconds = settings.earlyTurnLeadSeconds,
                        playing = playing,
                    )
                ) {
                    prefetchTriggered = true
                    startPrefetch()
                    break
                }
                if (phase == ReaderPhase.IDLE || phase == ReaderPhase.ERROR) break
                delay(250)
            }
        }
    }

    private suspend fun prefetchThroughUnspeakable(
        service: ReaderAccessibilityService,
        settings: AppSettings,
        firstRaw: String,
        generation: Int,
    ): PrefetchedPage? {
        engine.markCapturingUnspeakable()
        var session = engine.carryOverSnapshot()
        var prepared = engine.previewContinuation(session, firstRaw)
        var hops = 0
        while (
            prepared.needsMorePages &&
            hops < UnspeakableBlockDetector.MAX_UNSPEAKABLE_SPAN_PAGES &&
            generation == prefetchGeneration
        ) {
            hops++
            val turned = service.turnPage(settings.pageTurnGesture)
            if (!turned) break
            prefetchTurnedPage = true
            delay(settings.pageTurnDelayMs)
            if (generation != prefetchGeneration) return null
            val next = capturePage(settings.captureMode, silent = true)
            val previousRaw = prepared.session.lastRawCapturedPage
            if (next == null || next.text.isBlank() ||
                pageOverlapIsIdentical(previousRaw, next.text)
            ) {
                break
            }
            session = prepared.session
            prepared = engine.previewContinuation(session, next.text)
        }
        if (prepared.needsMorePages || prepared.waitForNextPage) {
            val flushed = prepared.session.flushPendingUnspeakable()
            prepared = flushed.copy(
                session = flushed.session.copy(lastRawCapturedPage = prepared.session.lastRawCapturedPage),
            )
        }
        return engine.prefetchPrepared(prepared, returnedToPreviousPage = false)
    }

    private fun pageOverlapIsIdentical(previous: String, next: String): Boolean =
        previous.isNotBlank() &&
            com.grokbookreader.app.capture.PageOverlapDeduper.analyze(previous, next).identical

    private fun startPrefetch() {
        if (bookChangeHold.value) return
        if (prefetchJob?.isActive == true) return
        if (screenOff) return
        val generation = prefetchGeneration
        prefetchJob = scope.launch {
            val app = application as GrokBookReaderApp
            val settings = app.settingsRepository.current()
            val service = ReaderAccessibilityService.instance
            if (service == null) {
                autoLoop = false
                return@launch
            }
            deferredForwardReady?.await()
            syncTurnJob?.join()
            if (generation != prefetchGeneration) return@launch
            val turned = service.turnPage(settings.pageTurnGesture)
            if (!turned) return@launch
            prefetchTurnedPage = true
            delay(settings.pageTurnDelayMs)
            if (generation != prefetchGeneration) return@launch
            val page = capturePage(settings.captureMode, silent = true)
            if (page == null || page.text.isBlank()) return@launch
            if (ReaderScreenGuard.isReadingUiOrInterstitialText(page.text)) {
                engine.noteSceneChapterTransition()
                return@launch
            }
            val identical = engine.isSameAsLastPage(page.text)
            val preview = engine.previewContinuation(engine.carryOverSnapshot(), page.text)
            val capturingCode = engine.hasPendingUnspeakableBlock() || preview.needsMorePages || preview.waitForNextPage
            prefetchReturnedToPage = false
            if (!capturingCode && PrefetchReturn.shouldReturnToPreviousPage(settings.returnToPageAfterPrefetch, identical)) {
                val returned = service.turnPageBack(settings.pageTurnGesture)
                prefetchReturnedToPage = PrefetchReturn.returnedToPreviousPage(
                    returnEnabled = settings.returnToPageAfterPrefetch,
                    nextPageIdentical = identical,
                    returnGestureSucceeded = returned,
                )
            }
            if (generation != prefetchGeneration) return@launch
            val prepared = runCatching {
                if (capturingCode) {
                    prefetchThroughUnspeakable(service, settings, page.text, generation)
                } else {
                    engine.prefetchPage(page.text, returnedToPreviousPage = prefetchReturnedToPage)
                }
            }.getOrNull()
            if (generation != prefetchGeneration) return@launch
            prefetchedPage = prepared
            if (prefetchedPage == null && identical && !engine.hasPendingEndOfBookFlush()) {
                autoLoop = false
            }
        }
    }

    private fun onCurrentPageFinished() {
        monitorJob?.cancel()
        if (!TranslationPausePolicy.allowsPageTurnContinue(translationPaused.value)) return
        if (bookChangeHold.value) {
            bookChangeDeferredReadingContinue = true
            return
        }
        if (engine.hasPendingEndOfBookFlush()) {
            readJob = scope.launch {
                prefetchJob?.join()
                engine.flushCarryOver()
                autoLoop = false
                updateNotification()
            }
            return
        }
        if (!autoLoop || !engine.state.value.autoNext) {
            maybeStartManualPageWatch()
            return
        }
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        if (settings.prefetchNextPage && prefetchTriggered) {
            val generation = prefetchGeneration
            readJob = scope.launch {
                prefetchJob?.join()
                if (generation != prefetchGeneration) return@launch
                if (engine.hasPendingEndOfBookFlush()) {
                    engine.flushCarryOver()
                    autoLoop = false
                    updateNotification()
                    return@launch
                }
                val ready = prefetchedPage
                prefetchedPage = null
                if (ready != null) {
                    prefetchTriggered = false
                    prefetchTurnedPage = false
                    armForwardFlip(ready, settings.pageTurnGesture, generation)
                    engine.playPrefetched(ready)
                    prefetchReturnedToPage = false
                    startPrefetchMonitor()
                    updateNotification()
                    return@launch
                }
                if (!autoLoop || generation != prefetchGeneration) return@launch
                if (prefetchReturnedToPage) {
                    val service = ReaderAccessibilityService.instance
                    prefetchReturnedToPage = false
                    prefetchTurnedPage = false
                    prefetchTriggered = false
                    if (service != null) {
                        service.turnPage(settings.pageTurnGesture)
                        delay(settings.pageTurnDelayMs)
                    }
                    if (generation != prefetchGeneration) return@launch
                    readCurrentPage(continuation = true)
                } else if (prefetchTurnedPage) {
                    prefetchTurnedPage = false
                    prefetchTriggered = false
                    readCurrentPage(continuation = true)
                } else {
                    maybeAutoNext()
                }
            }
            return
        }
        maybeAutoNext()
    }

    private fun maybeStartManualPageWatch() {
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        val autoNext = engine.state.value.autoNext || settings.autoTurnPage
        if (!ManualPageTurnDetector.shouldWatch(autoNext, settings.detectManualPageTurn)) return
        if (engine.lastRawCapturedPage().isBlank()) return
        startManualPageWatch()
    }

    private fun startManualPageWatch() {
        cancelManualPageWatch(resetEngine = false)
        val generation = ++watchGeneration
        watchStartedAtMs = System.currentTimeMillis()
        engine.beginWatchingForNextPage()
        updateNotification()
        watchJob = scope.launch {
            inspectManualPageTurn(generation)
            while (generation == watchGeneration && engine.isWatchingForNextPage()) {
                if (System.currentTimeMillis() - watchStartedAtMs >= ManualPageTurnDetector.IDLE_TIMEOUT_MS) {
                    cancelManualPageWatch(resetEngine = true)
                    updateNotification()
                    break
                }
                val settings = (application as GrokBookReaderApp).settingsRepository.current()
                val autoNext = engine.state.value.autoNext || settings.autoTurnPage
                if (!ManualPageTurnDetector.shouldWatch(autoNext, settings.detectManualPageTurn)) {
                    cancelManualPageWatch(resetEngine = true, clearCarryOver = false)
                    updateNotification()
                    break
                }
                delay(ManualPageTurnDetector.POLL_INTERVAL_MS)
                inspectManualPageTurn(generation)
            }
        }
    }

    private fun onManualPageChangeSignal(eventPackage: String?, scrollOrWindowChange: Boolean = false) {
        scheduleBookChangeContextCheck()
        if (comicMode()) {
            onComicContentChanged(eventPackage, scrollOrWindowChange)
            return
        }
        if (!TranslationPausePolicy.allowsPageTurnContinue(translationPaused.value)) return
        if (screenOff) return
        if (!engine.isWatchingForNextPage()) return
        if (eventPackage == packageName) return
        val generation = watchGeneration
        watchDebounceJob?.cancel()
        watchDebounceJob = scope.launch {
            delay(ManualPageTurnDetector.EVENT_DEBOUNCE_MS)
            inspectManualPageTurn(generation)
        }
    }

    private suspend fun inspectManualPageTurn(generation: Int) {
        if (!TranslationPausePolicy.allowsPageTurnContinue(translationPaused.value)) return
        if (bookChangeHold.value) return
        if (screenOff) return
        if (autoPausedForContext && autoBlockedByContext(comic = false)) return
        if (autoPausedForContext) autoPausedForContext = false
        if (generation != watchGeneration || !engine.isWatchingForNextPage()) return
        if (watchCaptureInFlight || readJob?.isActive == true) return
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        val autoNext = engine.state.value.autoNext || settings.autoTurnPage
        if (!ManualPageTurnDetector.shouldWatch(autoNext, settings.detectManualPageTurn)) {
            cancelManualPageWatch(resetEngine = true, clearCarryOver = false)
            return
        }
        val accessibility = ReaderAccessibilityService.instance
        val currentPackage = accessibility?.foregroundPackage()
        if (accessibility != null &&
            !ManualPageTurnDetector.foregroundMatches(readingPackage, currentPackage, packageName)
        ) {
            return
        }
        if (autoBlockedByContext(comic = false)) return
        watchCaptureInFlight = true
        val page = try {
            capturePage(settings.captureMode, silent = true)
        } finally {
            watchCaptureInFlight = false
        }
        if (generation != watchGeneration || !engine.isWatchingForNextPage()) return
        if (page == null || page.text.isBlank()) return
        if (!ManualPageTurnDetector.isMeaningfullyDifferentPage(engine.lastRawCapturedPage(), page.text)) return
        if (autoBlockedByContext(comic = false)) return
        if (ReaderScreenGuard.isReadingUiOrInterstitialText(page.text)) {
            // Chapter list, menu, comments, or chapter-transition screen: keep watching for a real page.
            engine.noteSceneChapterTransition()
            return
        }
        if (readingPackage.isNullOrBlank()) readingPackage = currentPackage
        val nextText = page.text
        readJob = scope.launch {
            engine.markCapturing()
            val result = engine.translateAndSpeak(
                original = nextText,
                rememberPage = true,
                continuation = true,
            )
            when (result) {
                PageSpeakResult.WAITING_FOR_NEXT_PAGE -> startManualPageWatch()
                PageSpeakResult.SPOKEN -> {
                    if (engine.consumeEndOfBookFlush()) autoLoop = false
                }
                PageSpeakResult.HELD_FOR_MORE_PAGES -> flushHeldUnspeakable()
                PageSpeakResult.FAILED -> autoLoop = false
            }
            updateNotification()
        }
        cancelManualPageWatch(resetEngine = false)
    }

    private suspend fun readWatchedPage() {
        val app = application as GrokBookReaderApp
        val settings = app.settingsRepository.current()
        engine.markCapturing()
        val page = capturePage(settings.captureMode)
        if (page == null || page.text.isBlank()) {
            engine.fail("Could not read text from this screen. Try OCR mode or grant the missing permission.")
            autoLoop = false
            return
        }
        val changed = ManualPageTurnDetector.isMeaningfullyDifferentPage(
            engine.lastRawCapturedPage(),
            page.text,
        )
        readingPackage = ReaderAccessibilityService.instance?.foregroundPackage() ?: readingPackage
        if (!changed && engine.hasPendingUnspeakableBlock()) {
            val flushed = engine.flushPendingUnspeakableNow()
            if (flushed != PageSpeakResult.SPOKEN) autoLoop = false
        } else {
            speakCapturedPage(page.text, continuation = changed)
        }
        updateNotification()
    }

    private fun cancelManualPageWatch(resetEngine: Boolean, clearCarryOver: Boolean = true) {
        watchGeneration++
        watchJob?.cancel()
        watchJob = null
        watchDebounceJob?.cancel()
        watchDebounceJob = null
        watchCaptureInFlight = false
        if (resetEngine && engine.isWatchingForNextPage()) {
            engine.stopWatchingForNextPage(clearCarryOver = clearCarryOver)
        }
    }

    private fun maybeAutoNext() {
        if (!TranslationPausePolicy.allowsPageTurnContinue(translationPaused.value)) return
        if (bookChangeHold.value) {
            bookChangeDeferredReadingContinue = true
            return
        }
        if (screenOff) return
        if (!autoLoop || !engine.state.value.autoNext) return
        val service = ReaderAccessibilityService.instance
        if (service == null) {
            engine.fail("Auto-next needs the Accessibility Service.")
            autoLoop = false
            return
        }
        readJob = scope.launch {
            engine.markCapturing()
            val settings = (application as GrokBookReaderApp).settingsRepository.current()
            val turned = service.turnPage(settings.pageTurnGesture)
            if (!turned) {
                engine.fail("Could not turn the page.")
                autoLoop = false
                return@launch
            }
            delay(settings.pageTurnDelayMs)
            if (screenOff) return@launch
            readCurrentPage(continuation = true)
        }
    }

    private fun armForwardFlip(page: PrefetchedPage, gesture: PageTurnGesture, generation: Int) {
        clearDeferredForwardTurn(completeWaiters = true)
        pendingFlipPage = page
        deferredForwardGesture = gesture
        deferredForwardGeneration = generation
        deferredForwardFired = false
        if (!page.returnedToPreviousPage) {
            pendingFlipPlan = ForwardFlipPlan.NONE
            deferredForwardReady = null
            return
        }
        deferredForwardReady = CompletableDeferred()
        pendingFlipPlan = PrefetchReturn.computeForwardFlipPlan(
            returnedToPreviousPage = page.returnedToPreviousPage,
            hasCarriedOverSentence = page.hasCarriedOverSentence,
            carryOverSplitRatio = page.carryOverSplitRatio,
            chunk0DurationMs = 0L,
        )
    }

    private fun onPlaybackChunkStarted(index: Int, durationMs: Long) {
        if (index != 0 || pendingFlipPage == null) return
        if (deferredForwardGeneration != prefetchGeneration || deferredForwardFired) return
        val page = pendingFlipPage ?: return
        pendingFlipPlan = PrefetchReturn.computeForwardFlipPlan(
            returnedToPreviousPage = page.returnedToPreviousPage,
            hasCarriedOverSentence = page.hasCarriedOverSentence,
            carryOverSplitRatio = page.carryOverSplitRatio,
            chunk0DurationMs = durationMs,
        )
        if (pendingFlipPlan == ForwardFlipPlan.IMMEDIATE) {
            fireForwardFlip()
        } else if (pendingFlipPlan == ForwardFlipPlan.NONE) {
            completeForwardFlipWait()
        }
    }

    private fun onPlaybackChunkProgress(index: Int, positionMs: Long) {
        val plan = pendingFlipPlan
        if (index != 0 || deferredForwardFired) return
        if (deferredForwardGeneration != prefetchGeneration) return
        if (plan is ForwardFlipPlan.AT_POSITION_MS && positionMs >= plan.targetMs) {
            fireForwardFlip()
        }
    }

    private fun onPlaybackChunkFinished(index: Int) {
        if (index != 0 || deferredForwardFired) return
        if (deferredForwardGeneration != prefetchGeneration) return
        when (pendingFlipPlan) {
            ForwardFlipPlan.ON_CHUNK_END,
            is ForwardFlipPlan.AT_POSITION_MS,
            -> fireForwardFlip()
            ForwardFlipPlan.IMMEDIATE -> fireForwardFlip()
            ForwardFlipPlan.NONE -> Unit
        }
    }

    private fun fireForwardFlip() {
        if (deferredForwardFired) return
        val gesture = deferredForwardGesture ?: return
        val generation = deferredForwardGeneration
        deferredForwardFired = true
        pendingFlipPlan = ForwardFlipPlan.NONE
        turnForwardWithPlayback(gesture, generation)
        completeForwardFlipWait()
    }

    private fun completeForwardFlipWait() {
        deferredForwardReady?.complete(Unit)
        deferredForwardReady = null
    }

    private fun turnForwardWithPlayback(gesture: PageTurnGesture, generation: Int) {
        syncTurnJob?.cancel()
        syncTurnJob = scope.launch {
            if (generation != prefetchGeneration) return@launch
            if (!autoLoop || !engine.state.value.autoNext) return@launch
            ReaderAccessibilityService.instance?.turnPage(gesture)
        }
    }

    private fun clearDeferredForwardTurn(completeWaiters: Boolean) {
        deferredForwardTiming = ForwardTurnTiming.NONE
        deferredForwardFired = false
        deferredForwardGesture = null
        deferredForwardGeneration = prefetchGeneration
        pendingFlipPage = null
        pendingFlipPlan = ForwardFlipPlan.NONE
        if (completeWaiters) {
            deferredForwardReady?.complete(Unit)
        }
        deferredForwardReady = null
    }

    private fun cancelPrefetch() {
        prefetchGeneration++
        monitorJob?.cancel()
        monitorJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        syncTurnJob?.cancel()
        syncTurnJob = null
        clearDeferredForwardTurn(completeWaiters = true)
        prefetchedPage = null
        prefetchTriggered = false
        prefetchTurnedPage = false
        prefetchReturnedToPage = false
    }

    private fun comicMode(): Boolean =
        (application as GrokBookReaderApp).settingsRepository.current().readerMode == ReaderMode.COMIC_OVERLAY

    private fun toggleComicMode() {
        val app = application as GrokBookReaderApp
        val next = if (comicMode()) ReaderMode.AUDIO else ReaderMode.COMIC_OVERLAY
        app.settingsRepository.update { it.copy(readerMode = next) }
        cancelComicWork()
        comicPeeking.value = false
        if (next == ReaderMode.COMIC_OVERLAY) {
            warmApiConnection()
            cancelPrefetch()
            cancelManualPageWatch(resetEngine = false)
            readJob?.cancel()
            readJob = null
            autoLoop = false
            engine.stop()
            engine.clearComicStatus("Comic overlay")
            loadComicContextForActiveBook()
        } else {
            clearComicOverlay()
            engine.clearComicStatus()
        }
        scheduleOverlayWindowRefresh()
    }

    private fun toggleComicPeek() {
        if (!comicMode()) return
        val peeking = !comicPeeking.value
        comicPeeking.value = peeking
        stampView?.setStampsVisible(!peeking)
            syncStampTouchWindows()
        noteComicStampMutation()
    }

    /** v65: pre-open the TLS connection to api.x.ai so the next comic page reuses it. No token cost. */
    private fun warmApiConnection() {
        val app = application as GrokBookReaderApp
        scope.launch(Dispatchers.IO) { runCatching { app.grokApiClient.warmConnection() } }
    }

    private fun beginComicSession() {
        warmApiConnection()
        // v68: load the comic OCR model before the first page.
        scope.launch(Dispatchers.Default) {
            runCatching {
                captureManager.warmComicRecognizer((application as GrokBookReaderApp).settingsRepository.current().resolvedComicOcrScript())
            }
        }
        comicSessionActive = true
        val foreground = ReaderAccessibilityService.instance?.foregroundPackage()
        if (!ComicAutoTurnFilter.isIgnoredPackage(foreground, packageName)) {
            comicTargetPackage = foreground
        }
    }

    // ------------------------------------------------------------------ v44 reader-screen gating

    private fun registerScreenStateReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(screenStateReceiver, filter)
            }
            screenReceiverRegistered = true
        }
        screenOff = !isScreenInteractive()
    }

    private fun unregisterScreenStateReceiver() {
        if (!screenReceiverRegistered) return
        runCatching { unregisterReceiver(screenStateReceiver) }
        screenReceiverRegistered = false
    }

    private fun isScreenInteractive(): Boolean {
        val power = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return true
        return power.isInteractive
    }

    private fun isKeyguardLocked(): Boolean {
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return keyguard.isKeyguardLocked
    }

    private fun currentForegroundWindow(): ForegroundWindow =
        ReaderAccessibilityService.instance?.foregroundWindow() ?: ForegroundWindow(null, null)

    private fun activeReaderLock(comic: Boolean = comicMode()): ReaderLock? {
        return if (comic) {
            if (!comicSessionActive) null else comicTargetPackage?.let { ReaderLock(it, comicTargetActivity) }
        } else {
            readingPackage?.let { ReaderLock(it, readingTargetActivity) }
        }
    }

    /** Locks target package + viewer Activity to the current non-ignored foreground window. */
    private fun relockToCurrentForeground(comic: Boolean) {
        val lock = ReaderScreenGuard.lockFrom(currentForegroundWindow(), packageName) ?: return
        if (comic) {
            comicTargetPackage = lock.targetPackage
            comicTargetActivity = lock.targetActivity
        } else {
            readingPackage = lock.targetPackage
            readingTargetActivity = lock.targetActivity
        }
    }

    /** Re-check right before automatic work: is the foreground still the locked reader screen? */
    private fun autoBlockedByContext(comic: Boolean = comicMode()): Boolean {
        if (screenOff) return true
        val lock = activeReaderLock(comic) ?: return autoPausedForContext
        return when (ReaderScreenGuard.decide(lock, currentForegroundWindow(), packageName, screenOff)) {
            ReaderContextDecision.OUT_OF_CONTEXT -> true
            ReaderContextDecision.IN_CONTEXT -> false
            ReaderContextDecision.IGNORE -> autoPausedForContext
        }
    }

    private fun onForegroundWindowChanged(window: ForegroundWindow) {
        scheduleBookChangeContextCheck()
        val lock = activeReaderLock() ?: return
        when (ReaderScreenGuard.decide(lock, window, packageName, screenOff)) {
            ReaderContextDecision.OUT_OF_CONTEXT -> enterContextAutoPause(window)
            ReaderContextDecision.IN_CONTEXT -> leaveContextAutoPause()
            ReaderContextDecision.IGNORE -> Unit
        }
    }

    private fun cancelComicWork() {
        comicDebounceJob?.cancel()
        comicDebounceJob = null
        val wasActive = comicTurns.isActive
        comicTurns.cancel()
        if (wasActive) setOverlayHiddenForCapture(false)
    }

    private fun hideComicStamps() {
        comicPeeking.value = false
        stampView?.clearStamps()
        syncStampTouchWindows()
        stampView?.setStampsVisible(true)
    }

    private fun enterContextAutoPause(window: ForegroundWindow?) {
        val wasPaused = autoPausedForContext
        autoPausedForContext = true
        if (comicMode()) {
            cancelComicWork()
            hideComicStamps()
            if (!translationPaused.value && comicSessionActive) {
                engine.clearComicStatus(
                    if (screenOff) "Paused — screen off" else "Paused — outside the comic reader",
                )
            }
            return
        }
        watchDebounceJob?.cancel()
        watchDebounceJob = null
        if (!wasPaused) {
            // Stop an automatic capture/translation that started before the user left.
            // Already-playing speech is left alone; only new automatic OCR is gated.
            if (engine.state.value.phase == ReaderPhase.CAPTURING ||
                engine.state.value.phase == ReaderPhase.TRANSLATING
            ) {
                readJob?.cancel()
                readJob = null
            }
        }
    }

    private fun leaveContextAutoPause() {
        if (screenOff) return
        if (!autoPausedForContext) return
        autoPausedForContext = false
        if (translationPaused.value) return
        if (comicMode()) {
            val settings = (application as GrokBookReaderApp).settingsRepository.current()
            lastComicStampMutationMs = 0L
            if (ReaderResumePolicy.shouldRetranslateComicOnReturn(
                    comicSessionActive = comicSessionActive,
                    autoTranslateEnabled = settings.comicAutoTranslateOnPageTurn,
                    userPaused = translationPaused.value,
                    stampsVisible = stampView?.hasStamps() == true,
                )
            ) {
                comicDebounceJob?.cancel()
                comicDebounceJob = scope.launch {
                    delay(600)
                    if (!autoPausedForContext && !screenOff && !translationPaused.value && comicSessionActive) {
                        startComicTranslate(force = true, fromAutoTurn = true)
                    }
                }
            } else if (comicSessionActive) {
                engine.clearComicStatus(
                    if (stampView?.hasStamps() == true) "Stamped ${lastComicStamps.size} bubbles" else "Comic overlay",
                )
            }
            return
        }
        if (engine.isWatchingForNextPage()) {
            val generation = watchGeneration
            watchDebounceJob?.cancel()
            watchDebounceJob = scope.launch {
                delay(ManualPageTurnDetector.EVENT_DEBOUNCE_MS)
                inspectManualPageTurn(generation)
            }
        }
    }

    private fun onScreenTurnedOff() {
        screenOff = true
        autoPausedForContext = true
        if (comicMode()) {
            cancelComicWork()
            hideComicStamps()
            if (comicSessionActive && !translationPaused.value) engine.clearComicStatus("Paused — screen off")
        } else {
            watchDebounceJob?.cancel()
            watchDebounceJob = null
            monitorJob?.cancel()
            if (engine.state.value.phase == ReaderPhase.CAPTURING ||
                engine.state.value.phase == ReaderPhase.TRANSLATING
            ) {
                readJob?.cancel()
                readJob = null
            }
            prefetchJob?.cancel()
        }
    }

    private fun onScreenTurnedOn() {
        if (!isScreenInteractive()) return
        screenOff = false
        if (isKeyguardLocked()) return
        val lock = activeReaderLock() ?: run {
            autoPausedForContext = false
            return
        }
        when (ReaderScreenGuard.decide(lock, currentForegroundWindow(), packageName, screenOff = false)) {
            ReaderContextDecision.OUT_OF_CONTEXT -> enterContextAutoPause(null)
            else -> leaveContextAutoPause()
        }
    }

    /** Comic auto-turn: library / chapter list / menu inside a single-activity reader app. */
    private fun comicScreenLooksLikeLibrary(): Boolean {
        val service = ReaderAccessibilityService.instance ?: return false
        val nodes = runCatching { service.collectUiTree(comicTargetPackage) }.getOrDefault(emptyList())
        return ReaderScreenGuard.isComicLibraryOrMenuScreen(nodes)
    }

    private fun noteComicStampMutation() {
        lastComicStampMutationMs = System.currentTimeMillis()
    }

    private fun onComicContentChanged(eventPackage: String?, scrollOrWindowChange: Boolean) {
        if (!comicSessionActive) return
        if (screenOff) return
        if (autoPausedForContext) {
            // Content events from the locked reader can arrive before a window-state event.
            val lock = activeReaderLock(comic = true)
            if (lock != null && eventPackage == lock.targetPackage &&
                ReaderScreenGuard.decide(lock, currentForegroundWindow(), packageName) == ReaderContextDecision.IN_CONTEXT
            ) {
                leaveContextAutoPause()
                if (stampView?.hasStamps() != true && comicDebounceJob?.isActive != true && !translationPaused.value) {
                    // Returning via a content/scroll event: make sure the reopened page is translated.
                    val settingsNow = (application as GrokBookReaderApp).settingsRepository.current()
                    if (settingsNow.comicAutoTranslateOnPageTurn) {
                        comicDebounceJob?.cancel()
                        comicDebounceJob = scope.launch {
                            delay(800)
                            if (!autoPausedForContext && !screenOff && !translationPaused.value && comicSessionActive) {
                                startComicTranslate(force = true, fromAutoTurn = true)
                            }
                        }
                    }
                }
            } else {
                return
            }
        }
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        val decision = ComicAutoTurnFilter.decide(
            sessionActive = comicSessionActive,
            eventPackage = eventPackage,
            ownPackage = packageName,
            targetPackage = comicTargetPackage,
            scrollOrWindowChange = scrollOrWindowChange,
            captureInFlight = comicJob?.isActive == true,
            replaceInFlight = true,
            debouncePending = comicTurns.isSettling,
            userScroll = ReaderAccessibilityService.lastPageSignalWasScroll,
            nowMs = System.currentTimeMillis(),
            lastStampMutationMs = lastComicStampMutationMs,
            autoTranslateEnabled = settings.comicAutoTranslateOnPageTurn,
            paused = translationPaused.value,
        )
        if (decision.ignore) return
        // Stop the previous page now, including its HTTP request, before waiting for the screen to settle.
        comicDebounceJob?.cancel()
        comicDebounceJob = null
        comicTurns.interrupt {
            setOverlayHiddenForCapture(false)
            if (decision.clearStampsImmediately) {
                comicPeeking.value = false
                stampView?.clearStamps()
        syncStampTouchWindows()
                stampView?.setStampsVisible(true)
            }
            engine.cancelPageSpeech()
        }
        if (!decision.scheduleRetranslate) return
        startComicTranslate(force = true, fromAutoTurn = true, debounce = true)
    }

    private fun toggleTranslationPause() {
        // v45: while auto-paused (reader app closed / left) the toggle shows Play, so tapping it resumes.
        when (ReaderResumePolicy.pauseToggleAction(translationPaused.value, autoPausedForContext)) {
            ReaderResumePolicy.PauseToggleAction.RESUME -> resumeFromUserTap()
            ReaderResumePolicy.PauseToggleAction.PAUSE -> pauseTranslation()
        }
    }

    /** If the screen is interactive again but SCREEN_ON was missed, do not keep treating it as off. */
    private fun clearStuckScreenOff() {
        if (screenOff && isScreenInteractive() && !isKeyguardLocked()) screenOff = false
    }

    /**
     * User tapped Play/Resume (pause toggle) while manually or automatically paused:
     * clear both pauses, re-lock onto the current foreground app/activity, keep the session active,
     * and translate/read the current page right away so page-turn tracking continues.
     */
    private fun resumeFromUserTap() {
        translationPaused.value = false
        autoPausedForContext = false
        clearStuckScreenOff()
        relockToCurrentForeground(comic = comicMode())
        lastComicStampMutationMs = 0L
        if (comicMode()) {
            comicSessionActive = true
            if (comicTargetPackage.isNullOrBlank()) beginComicSession()
            startComicTranslate(force = true, fromAutoTurn = false)
            return
        }
        if (engine.isPlaybackPaused()) {
            engine.resume()
            maybeStartManualPageWatch()
            return
        }
        if (readJob?.isActive == true) return
        val watching = engine.isWatchingForNextPage()
        cancelPrefetch()
        cancelManualPageWatch(resetEngine = false)
        autoLoop = engine.state.value.autoNext
        readJob = scope.launch {
            if (watching) readWatchedPage() else readCurrentPage(continuation = false)
        }
    }

    /** Reading Mode: the single play/pause control for both speech and page-turn tracking. */
    private fun toggleReadingPlayback() {
        if (comicMode()) {
            toggleTranslationPause()
            return
        }
        val phase = engine.state.value.phase
        val action = OverlayChrome.readingPlaybackAction(
            phase = phase,
            manualPaused = translationPaused.value,
            autoPausedForContext = autoPausedForContext,
        )
        if (action == OverlayChrome.ReadingPlaybackAction.PAUSE) {
            pauseTranslation()
            updateNotification()
            return
        }

        translationPaused.value = false
        autoPausedForContext = false
        clearStuckScreenOff()
        relockToCurrentForeground(comic = false)
        lastComicStampMutationMs = 0L
        autoLoop = engine.state.value.autoNext

        if (engine.isPlaybackPaused() || phase == ReaderPhase.PLAYING) {
            // Resume speech without changing its phase to "watching"; finishing playback
            // starts the manual page watcher or turns to the next page automatically.
            if (engine.isPlaybackPaused()) engine.resume()
            if (prefetchedPage == null && prefetchJob?.isActive != true && monitorJob?.isActive != true) {
                startPrefetchMonitor()
            }
            updateNotification()
            return
        }

        // An interrupted job must not prevent an explicit Play tap from reading again.
        if (readJob?.isActive == true) {
            readJob?.cancel()
            readJob = null
        }
        val watching = engine.isWatchingForNextPage()
        cancelPrefetch()
        cancelManualPageWatch(resetEngine = false)
        readJob = scope.launch {
            if (watching) readWatchedPage() else readCurrentPage(continuation = false)
        }
        updateNotification()
    }

    private fun pauseTranslation() {
        translationPaused.value = true
        if (comicMode()) {
            cancelComicWork()
            setOverlayHiddenForCapture(false)
            engine.markTranslationPaused()
            return
        }
        if (engine.state.value.phase == ReaderPhase.PLAYING) {
            engine.pause()
        }
        readJob?.cancel()
        readJob = null
        cancelPrefetch()
        syncTurnJob?.cancel()
        syncTurnJob = null
        cancelManualPageWatch(resetEngine = false)
        engine.markTranslationPaused()
    }

    private fun resumeTranslation() {
        translationPaused.value = false
        autoPausedForContext = false
        clearStuckScreenOff()
        relockToCurrentForeground(comic = comicMode())
        lastComicStampMutationMs = 0L
        if (comicMode()) {
            comicSessionActive = true
            if (TranslationPausePolicy.resumeShouldTranslateComic(
                    comicMode = true,
                    hasStamps = stampView?.hasStamps() == true,
                )
            ) {
                startComicTranslate(force = true, fromAutoTurn = false)
            } else {
                engine.clearComicStatus("Stamped ${lastComicStamps.size} bubbles")
            }
            return
        }
        if (TranslationPausePolicy.resumeShouldResumePlayback(
                comicMode = false,
                playbackPaused = engine.isPlaybackPaused(),
            )
        ) {
            engine.resume()
            return
        }
        val settings = (application as GrokBookReaderApp).settingsRepository.current()
        val autoNext = engine.state.value.autoNext || settings.autoTurnPage
        if (TranslationPausePolicy.resumeShouldRestorePageWatch(
                comicMode = false,
                playbackPaused = false,
                watchEnabled = ManualPageTurnDetector.shouldWatch(autoNext, settings.detectManualPageTurn),
            )
        ) {
            maybeStartManualPageWatch()
        } else {
            engine.clearComicStatus("Ready")
        }
    }

    private fun startComicTranslate(
        force: Boolean,
        fromAutoTurn: Boolean = false,
        debounce: Boolean = false,
        retranslate: Boolean = false,
        previousJobs: List<Job> = emptyList(),
    ) {
        if (translationPaused.value) return
        if (fromAutoTurn && bookChangeHold.value) return
        if (screenOff) return
        if (fromAutoTurn && autoBlockedByContext(comic = true)) return
        if (!force && comicJob?.isActive == true) return
        comicDebounceJob?.cancel()
        comicDebounceJob = null
        if (comicTurns.isActive) setOverlayHiddenForCapture(false)
        comicTurns.start(debounce = debounce) { generation ->
            if (debounce) {
                val latest = (application as GrokBookReaderApp).settingsRepository.current()
                if (autoBlockedByContext(comic = true) ||
                    !comicSessionActive ||
                    translationPaused.value ||
                    screenOff ||
                    bookChangeHold.value ||
                    latest.readerMode != ReaderMode.COMIC_OVERLAY ||
                    !latest.comicAutoTranslateOnPageTurn
                ) {
                    return@start
                }
            }
            if (retranslate) {
                previousJobs.distinct().forEach { it.join() }
            }
            translateComicPage(generation, fromAutoTurn = fromAutoTurn, retranslate = retranslate)
        }
    }

    private suspend fun translateComicPage(generation: Int, fromAutoTurn: Boolean = false, retranslate: Boolean = false) {
        val timing = ComicPageTiming()
        val app = application as GrokBookReaderApp
        val settings = app.settingsRepository.current()
        if (settings.readerMode != ReaderMode.COMIC_OVERLAY) return
        if (!captureManager.isReady) {
            if (!fromAutoTurn) {
                startActivity(ScreenCapturePermissionActivity.intent(this))
                engine.fail("Grant Screen Capture, then tap Translate again.")
            } else {
                engine.setCaptureReady(false)
                engine.clearComicStatus("Grant Screen Capture, then tap Translate.")
            }
            return
        }
        cancelPrefetch()
        cancelManualPageWatch(resetEngine = false)
        engine.markComicCapturing()
        comicPeeking.value = false
        val stampsWereVisible = stampView?.hasStamps() == true
        if (!fromAutoTurn || !stampsWereVisible) {
            stampView?.clearStamps()
        syncStampTouchWindows()
        }
        ensureStampOverlay()
        setOverlayHiddenForCapture(true)
        delay(120)
        if (generation != comicGeneration) {
            setOverlayHiddenForCapture(false)
            return
        }
        val bitmap = try {
            withContext(Dispatchers.Default) { captureManager.captureScreenBitmap() }.also { timing.markCaptureEnd() }
        } catch (error: Exception) {
            if (generation == comicGeneration) {
                setOverlayHiddenForCapture(false)
                if (!error.isPageCancellation()) {
                    engine.fail(error.message ?: "Comic capture failed.")
                }
            }
            if (error is kotlinx.coroutines.CancellationException) throw error
            return
        }
        var visionJobRef: kotlinx.coroutines.Deferred<String>? = null
        try {
            val crop = if (settings.useCustomRegion) {
                settings.readingRegion().toPixelRect(bitmap.width, bitmap.height)
            } else {
                PixelRect(0, 0, bitmap.width, bitmap.height)
            }
            // v68: encode the Vision JPEG while OCR runs; the request still waits for OCR because
            // the prompt lists the OCR bubbles and their ids.
            val visionStarted = android.os.SystemClock.elapsedRealtime()
            val visionJob = if (!settings.comicUseVisionContext) null else scope.async(Dispatchers.Default) {
                val visionBitmap = if (crop.left == 0 && crop.top == 0 &&
                    crop.right == bitmap.width && crop.bottom == bitmap.height
                ) {
                    bitmap
                } else {
                    android.graphics.Bitmap.createBitmap(
                        bitmap,
                        crop.left,
                        crop.top,
                        crop.width.coerceAtLeast(1),
                        crop.height.coerceAtLeast(1),
                    )
                }
                try {
                    ComicVisionImage.toDataUri(visionBitmap)
                } finally {
                    if (visionBitmap !== bitmap) visionBitmap.recycle()
                }
            }
            // v83: build ONE coarse luminance/ARGB grid per page in parallel with OCR, shared by
            // art-frame detection, white regions, boundary checks, and bubble color sampling.
            val gridJob = scope.async(Dispatchers.Default) {
                val t0 = android.os.SystemClock.elapsedRealtime()
                val grid = com.grokbookreader.app.comic.ComicPageGrid.fromBitmap(bitmap)
                val art = grid?.artArea() ?: ComicPageArt.ArtArea(
                    com.grokbookreader.app.comic.ComicRect(0, 0, bitmap.width.coerceAtLeast(1), bitmap.height.coerceAtLeast(1)),
                    false,
                )
                timing.artDetectMs = android.os.SystemClock.elapsedRealtime() - t0
                grid to art
            }
            val blocks = try {
                captureManager.recognizeComicBlocks(
                    bitmap = bitmap,
                    crop = crop,
                    script = settings.resolvedComicOcrScript(),
                )
            } catch (error: Throwable) {
                visionJob?.cancel()
                gridJob.cancel()
                throw error
            }
            visionJobRef = visionJob
            timing.ocrDetail = captureManager.lastComicOcrDetail
            val (pageGrid, detectedArt) = gridJob.await()
            val artArea = ComicPageArt.validate(detectedArt, blocks, bitmap.width, bitmap.height)
            artArea.rejection?.let { reason ->
                val message = "Rejected art frame " + artArea.bounds + ": " + reason
                timing.artFrameDetail = message
                android.util.Log.w("ComicTiming", message)
            }
            timing.markOcrEnd()
            val tGroup0 = android.os.SystemClock.elapsedRealtime()
            var pageRegions: com.grokbookreader.app.comic.ComicWhiteRegions? = null
            val boundaryChecker = pageGrid?.let { ComicBoundaryDetector.checker(it) }
                ?: ComicBoundaryDetector.checker(bitmap)
            val longPanelChecker = pageGrid?.let { ComicBoundaryDetector.longPanelChecker(it) }
                ?: ComicBoundaryDetector.longPanelChecker(bitmap)
            // v87: remember OCR lines that never become part of a stamp, with the reason, for debug + Error Log.
            val droppedLines = mutableListOf<Pair<com.grokbookreader.app.comic.ComicRect, String>>()
            val bubbles = withContext(Dispatchers.Default) {
                val artKept = ComicPageArt.filter(blocks, artArea, bitmap.width, bitmap.height)
                blocks.filter { it !in artKept }.forEach { droppedLines += it.bounds to "dropped: credit/margin" }
                val pageBlocks = artKept.filterNot { com.grokbookreader.app.comic.ComicStampGeometry.isTranslatorNote(it.text) }
                artKept.filter { com.grokbookreader.app.comic.ComicStampGeometry.isTranslatorNote(it.text) }
                    .forEach { droppedLines += it.bounds to "dropped: translator note" }
                pageBlocks.filterNot { com.grokbookreader.app.comic.ComicBubbleGrouper.isUsable(it) }
                    .forEach { droppedLines += it.bounds to "dropped: empty/too small" }
                val tRegion0 = android.os.SystemClock.elapsedRealtime()
                pageRegions = if (pageGrid != null) {
                    com.grokbookreader.app.comic.ComicWhiteRegions.fromGrid(pageGrid, pageBlocks.map { it.bounds })
                } else {
                    com.grokbookreader.app.comic.ComicWhiteRegions.fromBitmap(bitmap, pageBlocks.map { it.bounds })
                }
                timing.regionMs = android.os.SystemClock.elapsedRealtime() - tRegion0
                ComicBubbleGrouper.group(
                    pageBlocks,
                    settings.comicReadsRightToLeft(),
                    hasBoundaryBetween = boundaryChecker,
                    hasLongPanelBorder = longPanelChecker,
                    regions = pageRegions,
                )
            }
            timing.groupMs = android.os.SystemClock.elapsedRealtime() - tGroup0
            stampView?.setDebugArtFrame(artArea)
            stampView?.setDebugDropped(droppedLines.toList())
            if (droppedLines.isNotEmpty()) {
                app.errorLogRepository.record(
                    source = com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION,
                    message = "Comic OCR lines dropped (" + droppedLines.size + "): " +
                        droppedLines.joinToString("; ") { it.second },
                    endpoint = "comic dropped lines",
                )
            }
            if (settings.debugOverlay) {
                stampView?.setDebugOverlay(
                    true,
                    bubbles.flatMap { it.lineBoxesPx },
                    bubbles.map { it.boundsPx },
                    bubbles.filter { com.grokbookreader.app.comic.ComicStampGeometry.isOneColumnLatinFragment(it.sourceText, it.boundsPx, it.lineBoxesPx) }.map { it.boundsPx },
                )
            }
            val stampDensity = resources.displayMetrics.density
            if (generation != comicGeneration) return
            com.grokbookreader.app.playback.ensurePageActive()
            setOverlayHiddenForCapture(false)
            noteComicStampMutation()
            if (fromAutoTurn && autoBlockedByContext(comic = true)) {
                hideComicStamps()
                return
            }
            if (fromAutoTurn && comicScreenLooksLikeLibrary()) {
                hideComicStamps()
                engine.clearComicStatus("Skipped — library or menu screen")
                return
            }
            if (bubbles.isEmpty() && !settings.comicUseVisionContext) {
                if (fromAutoTurn) {
                    hideComicStamps()
                    engine.clearComicStatus("Skipped — no comic text on this screen")
                } else {
                    engine.fail("No comic text was found on this page.")
                }
                return
            }
            if (fromAutoTurn && !settings.comicUseVisionContext &&
                ReaderScreenGuard.isComicOcrUiTokensOnly(bubbles.map { it.sourceText })
            ) {
                hideComicStamps()
                engine.clearComicStatus("Skipped — no comic text on this screen")
                return
            }
            val pageText = bubbles.joinToString("\n") { it.sourceText }
            val pageFingerprint = ComicAutoTurnFilter.pageFingerprint(bubbles)
            if (fromAutoTurn &&
                bubbles.isNotEmpty() &&
                lastComicStamps.isNotEmpty() &&
                lastComicAutoFixPronouns == settings.autoFixPronouns &&
                ComicAutoTurnFilter.isSamePage(
                    previousFingerprint = lastComicPageFingerprint,
                    nextFingerprint = pageFingerprint,
                    previousText = lastComicPageText,
                    nextText = pageText,
                )
            ) {
                showComicStamps(lastComicStamps)
                engine.finishComic(
                    original = lastComicPageText,
                    translated = lastComicStamps.joinToString("\n") { it.translatedText },
                    status = "Stamped ${lastComicStamps.size} bubbles",
                )
                return
            }
            if (fromAutoTurn && stampsWereVisible) {
                stampView?.clearStamps()
        syncStampTouchWindows()
                stampView?.setDebugArtFrame(artArea)
            }
            if (lastComicContext.isBlank()) loadComicContextForActiveBook()
            val profile = app.bookMemoryRepository.activeProfile()
            val cacheKey = ComicStampCacheKey(
                bookId = profile?.id ?: "none",
                ocrFingerprint = ComicStampCache.fingerprint(bubbles, settings.autoFixPronouns, settings.autoFixNames),
                targetLanguage = settings.targetLanguage,
                userGlossaryRevision = profile?.userGlossaryRevision ?: 0L,
            )
            if (retranslate) {
                if (generation != comicGeneration) return
                app.comicStampCache.invalidate(cacheKey)
                engine.invalidateBookTranslationCache(listOf(pageText), settings.targetLanguage)
                lastComicPageFingerprint = ""
                lastComicPageText = ""
                lastComicStamps = emptyList()
                engine.markRetranslating()
            }
            val cached = if (bubbles.isEmpty() || retranslate) null else app.comicStampCache.get(cacheKey)
            if (cached != null) {
                engine.showCachedGlossaryDebug(pageText)
            }
            if (cached != null) {
                rememberComicPage(pageFingerprint, pageText, cached, settings.autoFixPronouns)
                rememberComicContext(pageText, cached, cacheKey.bookId)
                showComicStamps(cached)
                timing.cached = true
                timing.markStamp()
                timing.publish()
                engine.finishComic(
                    original = bubbles.joinToString("\n") { it.sourceText },
                    translated = cached.joinToString("\n") { it.translatedText },
                    status = "Stamped ${cached.size} bubbles (cached)",
                )
                return
            }
            val tVisWait = android.os.SystemClock.elapsedRealtime()
            val visionUri = if (visionJob == null) {
                null
            } else {
                try {
                    visionJob.await()
                } finally {
                    timing.visionWaitMs = android.os.SystemClock.elapsedRealtime() - tVisWait
                    timing.visionEncodeMs = android.os.SystemClock.elapsedRealtime() - visionStarted
                }
            }
            if (generation != comicGeneration) return
            com.grokbookreader.app.playback.ensurePageActive()
            engine.markComicTranslating()
            // v68: "(streamed)" is set only when the stream actually delivered deltas.
            val partialStamps = java.util.concurrent.ConcurrentHashMap<Int, ComicStamp>()
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            val streamDone = java.util.concurrent.atomic.AtomicBoolean(false)
            val translation = engine.translateComicBubbles(
                bubbles = bubbles,
                imageDataUri = visionUri,
                previousContext = lastComicContext.ifBlank { null },
                recentCastPages = app.comicStampCache.getRecentCast(cacheKey.bookId),
                timing = timing,
                autoFixPronouns = settings.autoFixPronouns,
                onProgress = { done ->
                    if (generation == comicGeneration) {
                        mainHandler.post {
                            if (generation == comicGeneration && !streamDone.get()) {
                                engine.markComicTranslating("Stamping " + done + "/" + bubbles.size + "…")
                            }
                        }
                    }
                },
                onPartial = { partial ->
                    // v83: streaming early stamps and final pass share one buildStamp path.
                    if (generation == comicGeneration && !streamDone.get()) {
                        var added = false
                        partial.forEach { (id, text) ->
                            val bubble = bubbles.firstOrNull { it.id == id } ?: return@forEach
                            if (partialStamps.containsKey(id)) return@forEach
                            val stamp = com.grokbookreader.app.comic.ComicStampGeometry.buildStamp(
                                id = bubble.id,
                                sourceText = bubble.sourceText,
                                translatedText = text,
                                ocrBounds = bubble.boundsPx,
                                originalLineHeightPx = bubble.originalLineHeightPx,
                                angleDegrees = bubble.angleDegrees,
                                bitmap = bitmap,
                                neighborBounds = bubbles.filter { it.id != bubble.id }.map { it.boundsPx },
                                density = stampDensity,
                                grid = pageGrid,
                                regionBounds = pageRegions?.boundsOf(bubble.boundsPx),
                                lineBoxes = bubble.lineBoxesPx,
                            ) ?: return@forEach
                            partialStamps[id] = stamp
                            added = true
                        }
                        if (added) {
                            val snapshot = partialStamps.values.sortedBy { it.id }
                            mainHandler.post {
                                if (generation == comicGeneration && !streamDone.get()) {
                                    showComicStamps(snapshot)
                                    timing.markStamp()
                                }
                            }
                        }
                    }
                },
            )
            streamDone.set(true)
            if (generation != comicGeneration) return
            if (translation.nonComicScreen) {
                hideComicStamps()
                engine.clearComicStatus(
                    if (fromAutoTurn) "Skipped — not a comic page" else "This screen doesn't look like a comic page",
                )
                return
            }
            if (fromAutoTurn && autoBlockedByContext(comic = true)) {
                hideComicStamps()
                return
            }
            // Rescue any untranslated OCR bubble from a matching Vision extra before building stamps.
            val mergedTranslations = translation.translations.toMutableMap()
            translation.extraBubbles.forEach { extra ->
                val text = extra.translation.trim()
                if (text.isEmpty()) return@forEach
                if (com.grokbookreader.app.comic.ComicStampGeometry.isTranslatorNote(extra.source) ||
                    com.grokbookreader.app.comic.ComicStampGeometry.isTranslatorNote(text)
                ) return@forEach
                val bounds = ComicVisionExtraMapper.toFullBitmap(
                    ComicVisionExtraMapper.toCropPixels(extra.boxNorm, crop.width, crop.height),
                    crop.left,
                    crop.top,
                )
                val host = bubbles.firstOrNull { b ->
                    b.boundsPx.intersectionArea(bounds) > 0 ||
                        b.boundsPx.containsPoint(bounds.centerX, bounds.centerY) ||
                        bounds.containsPoint(b.boundsPx.centerX, b.boundsPx.centerY)
                } ?: return@forEach
                if (mergedTranslations[host.id].isNullOrBlank()) {
                    mergedTranslations[host.id] = text
                }
            }
            // v88: Vision extras that continue the same white bubble (a line OCR missed) are appended.
            val continuationBounds = mutableMapOf<Int, com.grokbookreader.app.comic.ComicRect>()
            val consumedExtras = mutableSetOf<com.grokbookreader.app.comic.ComicVisionExtra>()
            run {
                val mapped = translation.extraBubbles.map { extra ->
                    extra to ComicVisionExtraMapper.toFullBitmap(
                        ComicVisionExtraMapper.toCropPixels(extra.boxNorm, crop.width, crop.height),
                        crop.left,
                        crop.top,
                    )
                }
                val attached = com.grokbookreader.app.comic.ComicMissedLine.attachments(mapped, bubbles, pageRegions)
                attached.forEach { item ->
                    val before = mergedTranslations[item.bubbleId].orEmpty()
                    val after = com.grokbookreader.app.comic.ComicMissedLine.appendTranslation(before, item.extra.translation)
                    if (after != before.trim()) {
                        mergedTranslations[item.bubbleId] = after
                        val base = continuationBounds[item.bubbleId] ?: bubbles.first { it.id == item.bubbleId }.boundsPx
                        continuationBounds[item.bubbleId] = base.union(item.bounds)
                        consumedExtras += item.extra
                        app.errorLogRepository.record(
                            source = com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION,
                            message = "Comic missed line appended to bubble " + item.bubbleId + ": " + item.extra.translation.take(60),
                            endpoint = "comic missed line",
                        )
                    } else {
                        consumedExtras += item.extra
                    }
                }
            }
            val translatedIds = mergedTranslations.filterValues { it.trim().isNotEmpty() }.keys
            val (expandedBounds, absorbedIds) = com.grokbookreader.app.comic.ComicBubbleGrouper.expandTranslatedToAdjacent(
                bubbles,
                translatedIds,
                longPanelChecker,
                pageRegions,
            )
            val stamps = bubbles.mapNotNull { bubble ->
                if (bubble.id in absorbedIds && bubble.id !in translatedIds) return@mapNotNull null
                val translated = mergedTranslations[bubble.id]?.trim().orEmpty()
                val baseBounds = expandedBounds[bubble.id] ?: bubble.boundsPx
                val stampBounds = continuationBounds[bubble.id]?.union(baseBounds) ?: baseBounds
                val neighbors = bubbles.filter { it.id != bubble.id && it.id !in absorbedIds }.map { it.boundsPx }
                com.grokbookreader.app.comic.ComicStampGeometry.buildStamp(
                    id = bubble.id,
                    sourceText = bubble.sourceText,
                    translatedText = translated,
                    ocrBounds = stampBounds,
                    originalLineHeightPx = bubble.originalLineHeightPx,
                    angleDegrees = bubble.angleDegrees,
                    bitmap = bitmap,
                    neighborBounds = neighbors,
                    density = stampDensity,
                    grid = pageGrid,
                    regionBounds = pageRegions?.boundsOf(bubble.boundsPx),
                    lineBoxes = bubble.lineBoxesPx,
                    speaker = translation.speakers[bubble.id]?.speaker.orEmpty(),
                    listener = translation.speakers[bubble.id]?.listener.orEmpty(),
                    speakerConfidence = translation.speakers[bubble.id]?.confidence,
                )
            }.toMutableList()
            var nextId = (bubbles.maxOfOrNull { it.id } ?: 0) + 1
            ComicVisionExtraMapper.acceptedExtras(
                extras = translation.extraBubbles,
                cropLeft = crop.left,
                cropTop = crop.top,
                cropWidth = crop.width,
                cropHeight = crop.height,
                existingBubbles = bubbles.map { it.boundsPx },
            ).filter { (extra, bounds) ->
                extra !in consumedExtras &&
                !com.grokbookreader.app.comic.ComicStampGeometry.isTranslatorNote(extra.source) &&
                    !com.grokbookreader.app.comic.ComicStampGeometry.isTranslatorNote(extra.translation) &&
                    !ComicPageArt.isNonTranslatable(
                        com.grokbookreader.app.comic.ComicOcrBlock(extra.source, bounds),
                        artArea,
                        bitmap.width,
                        bitmap.height,
                    ) && !(ComicPageArt.isStrongCredit(extra.source) && ComicPageArt.isMarginText(extra.source)) &&
                    (blocks.isEmpty() || blocks.any { block -> bounds.intersectionArea(block.bounds) > 0 }) &&
                    bubbles.none { b ->
                        b.boundsPx.intersectionArea(bounds) > 0 ||
                            b.boundsPx.containsPoint(bounds.centerX, bounds.centerY) ||
                            bounds.containsPoint(b.boundsPx.centerX, b.boundsPx.centerY)
                    }
            }.forEach { (extra, bounds) ->
                val stamp = com.grokbookreader.app.comic.ComicStampGeometry.buildStamp(
                    id = nextId++,
                    sourceText = extra.source.ifBlank { extra.translation },
                    translatedText = extra.translation,
                    ocrBounds = bounds,
                    originalLineHeightPx = ComicVisionExtraMapper.estimateLineHeightPx(bounds, extra.source),
                    angleDegrees = 0f,
                    bitmap = bitmap,
                    neighborBounds = stamps.map { it.boundsPx },
                    density = stampDensity,
                    grid = pageGrid,
                    isExtra = true,
                    speaker = extra.speaker,
                    listener = extra.listener,
                    speakerConfidence = extra.speakerConfidence,
                )
                if (stamp != null) stamps += stamp
            }
            // v87: a bubble without a stamp must not vanish silently; show why in debug and log it.
            run {
                val unstamped = mutableListOf<Pair<com.grokbookreader.app.comic.ComicRect, String>>()
                bubbles.forEach { bubble ->
                    if (stamps.any { it.id == bubble.id }) return@forEach
                    if (bubble.id in absorbedIds) return@forEach
                    val t = mergedTranslations[bubble.id]
                    val reason = when {
                        t == null -> "no translation returned"
                        t.isBlank() -> "empty translation"
                        com.grokbookreader.app.comic.ComicStampGeometry.isTranslatorNote(bubble.sourceText) -> "translator note"
                        com.grokbookreader.app.comic.ComicStampGeometry.isOneColumnLatinFragment(bubble.sourceText, bubble.boundsPx, bubble.lineBoxesPx) -> "one-column fragment"
                        else -> "not stamped"
                    }
                    unstamped += bubble.boundsPx to ("skipped: " + reason + " '" + bubble.sourceText.take(30) + "'")
                }
                if (unstamped.isNotEmpty()) {
                    app.errorLogRepository.record(
                        source = com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION,
                        message = "Comic bubbles not stamped (" + unstamped.size + "): " + unstamped.joinToString("; ") { it.second },
                        endpoint = "comic unstamped",
                    )
                }
                stampView?.setDebugDropped(droppedLines + unstamped)
            }
            if (stamps.isEmpty()) {
                if (fromAutoTurn) {
                    hideComicStamps()
                    engine.clearComicStatus("Skipped — no comic text on this screen")
                    return
                }
                engine.fail(
                    if (bubbles.isEmpty()) {
                        "No comic text was found on this page."
                    } else {
                        "Grok did not return comic bubble translations."
                    },
                )
                return
            }
            if (generation != comicGeneration) return
            com.grokbookreader.app.playback.ensurePageActive()
            if (bubbles.isNotEmpty()) {
                app.comicStampCache.put(cacheKey, stamps)
            }
            val rememberedText = listOf(pageText, stamps.filter { stamp -> bubbles.none { it.id == stamp.id } }.joinToString("\n") { it.sourceText })
                .filter { it.isNotBlank() }
                .joinToString("\n")
            rememberComicPage(pageFingerprint, rememberedText.ifBlank { pageText }, stamps, settings.autoFixPronouns)
            rememberComicContext(rememberedText.ifBlank { pageText }, stamps, cacheKey.bookId)
            app.comicStampCache.addRecentCastPage(
                cacheKey.bookId,
                stamps.flatMap { stamp ->
                    if (com.grokbookreader.app.comic.ComicSpeakers.decentConfidence(stamp.speakerConfidence)) {
                        listOf(stamp.speaker, stamp.listener)
                    } else {
                        emptyList()
                    }
                },
            )
            showComicStamps(stamps)
            timing.markStamp()
            timing.publish()
            engine.finishComic(
                original = rememberedText.ifBlank { pageText },
                translated = stamps.joinToString("\n") { it.translatedText },
                status = "Stamped ${stamps.size} bubbles",
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (generation == comicGeneration) {
                if (fromAutoTurn && error.message == "Grok did not return comic bubble translations.") {
                    hideComicStamps()
                    engine.clearComicStatus("Skipped — no comic text on this screen")
                } else {
                    engine.fail(error.message ?: "Comic translation failed.")
                }
            }
        } finally {
            // v68: the parallel Vision encode reads this bitmap; let it finish before recycling.
            visionJobRef?.let { job ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { runCatching { job.join() } }
            }
            com.grokbookreader.app.capture.OcrBitmapLifetime.recycle(bitmap)
            // A cancelled page must not reveal the overlay while the next page is being captured.
            if (generation == comicGeneration) setOverlayHiddenForCapture(false)
        }
    }

    fun onAccessibilityAvailabilityChanged() {
        scope.launch { refreshStampOverlayHost() }
    }

    private fun refreshStampOverlayHost() {
        if (stampView == null) return
        val wantAccessibility = ReaderAccessibilityService.instance != null
        if (wantAccessibility == stampUsesAccessibilityOverlay) return
        val stamps = lastComicStamps
        val peeking = comicPeeking.value
        detachStampOverlay()
        ensureStampOverlay()
        if (stamps.isNotEmpty()) {
            stampView?.setStamps(stamps)
            stampView?.setStampsVisible(!peeking)
            syncStampTouchWindows()
            stampView?.visibility = android.view.View.VISIBLE
        }
    }

    private fun ensureStampOverlay() {
        if (stampView != null) return
        val accessibility = ReaderAccessibilityService.instance
        if (accessibility != null) {
            val attached = attachStampOverlay(
                hostContext = accessibility,
                hostWindowManager = accessibility.getSystemService(WINDOW_SERVICE) as WindowManager,
                type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                accessibility = true,
            )
            if (attached) return
        }
        attachStampOverlay(
            hostContext = this,
            hostWindowManager = windowManager,
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            accessibility = false,
        )
    }

    private fun attachStampOverlay(
        hostContext: Context,
        hostWindowManager: WindowManager,
        type: Int,
        accessibility: Boolean,
    ): Boolean {
        val view = ComicStampOverlayView(hostContext)
        view.alpha = 1.0f
        view.setBackgroundOpacity(
            (application as GrokBookReaderApp).settingsRepository.current().comicBubbleOpacity,
        )
        view.setDebugOverlay((application as GrokBookReaderApp).settingsRepository.current().debugOverlay)
        view.setTapToPeekEnabled((application as GrokBookReaderApp).settingsRepository.current().tapBubbleToPeek)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            alpha = 1.0f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
        return try {
            hostWindowManager.addView(view, params)
            stampView = view
            stampWindowManager = hostWindowManager
            stampUsesAccessibilityOverlay = accessibility
            stampTouchWindows = ComicStampTouchWindows(hostContext, hostWindowManager, type) { id ->
                stampView?.togglePeek(id)
            }
            syncStampTouchWindows()
            true
        } catch (_: Exception) {
            false
        }
    }

    /** v84: place one small touch window over each visible stamp when tap-to-peek is on. */
    private fun syncStampTouchWindows() {
        val windows = stampTouchWindows ?: return
        val view = stampView
        if (view == null) {
            windows.clear()
            return
        }
        windows.sync(view.stampScreenRects())
    }

    private fun detachStampOverlay() {
        val view = stampView ?: return
        val host = stampWindowManager ?: windowManager
        runCatching { host.removeView(view) }
        stampTouchWindows?.clear()
        stampTouchWindows = null
        stampView = null
        stampWindowManager = null
        stampUsesAccessibilityOverlay = false
    }

    private fun showComicStamps(stamps: List<ComicStamp>) {
        ensureStampOverlay()
        stampView?.setStamps(stamps)
        stampView?.setStampsVisible(!comicPeeking.value)
        stampView?.visibility = android.view.View.VISIBLE
        syncStampTouchWindows()
        noteComicStampMutation()
    }

    private fun rememberComicPage(fingerprint: String, pageText: String, stamps: List<ComicStamp>, autoFixPronouns: Boolean) {
        lastComicAutoFixPronouns = autoFixPronouns
        lastComicPageFingerprint = fingerprint
        lastComicPageText = pageText
        lastComicStamps = stamps
    }

    private fun rememberComicContext(source: String, stamps: List<ComicStamp>, bookId: String) {
        // Save to the book this page was translated for, even if the active book changed meanwhile.
        val app = application as GrokBookReaderApp
        val context = ComicPageContext.format(
            source = source,
            translated = stamps.joinToString("\n") { run {
                val speaker = com.grokbookreader.app.comic.ComicConsistency.reliableSpeaker(it.speaker, it.speakerConfidence)
                val listener = if (speaker == com.grokbookreader.app.comic.ComicSpeakers.UNKNOWN) "" else it.listener
                ComicSpeakers.annotateContextLine(speaker, listener, it.translatedText)
            } },
        )
        app.comicStampCache.setLastContext(bookId, context)

        if (activeComicBookId(app) == bookId) lastComicContext = context
    }

    private fun activeComicBookId(app: GrokBookReaderApp): String =
        app.bookMemoryRepository.activeProfile()?.id ?: "none"

    /** Restores the active book's saved rolling comic context from disk (survives app restarts). */
    private fun loadComicContextForActiveBook() {
        val app = application as GrokBookReaderApp
        lastComicContext = app.comicStampCache.getLastContext(activeComicBookId(app))
    }

    private fun clearComicOverlay() {
        cancelComicWork()
        comicPeeking.value = false
        comicSessionActive = false
        comicTargetPackage = null
        comicTargetActivity = null
        autoPausedForContext = false
        lastComicStampMutationMs = 0L
        lastComicPageFingerprint = ""
        lastComicPageText = ""
        lastComicStamps = emptyList()
        lastComicContext = ""
        detachStampOverlay()
    }

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_OVERLAY,
                getString(R.string.overlay_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PLAYBACK,
                getString(R.string.playback_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    private fun startAsForeground(includeProjection: Boolean) {
        val types = when {
            includeProjection && Build.VERSION.SDK_INT >= 34 ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            includeProjection && Build.VERSION.SDK_INT >= 29 ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            Build.VERSION.SDK_INT >= 34 ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            Build.VERSION.SDK_INT >= 29 ->
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            else -> 0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), types)
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val playPause = serviceAction(ACTION_PLAY_PAUSE, 1)
        val stopPlayback = serviceAction(ACTION_STOP_PLAYBACK, 2)
        val stopAll = serviceAction(ACTION_STOP, 3)
        val playing = engine.state.value.phase.name == "PLAYING"
        return NotificationCompat.Builder(this, CHANNEL_PLAYBACK)
            .setSmallIcon(R.drawable.ic_stat_reader)
            .setContentTitle(getString(R.string.playback_notification_title))
            .setContentText(engine.state.value.status)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play",
                playPause,
            )
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPlayback)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Hide", stopAll)
            .build()
    }

    private fun serviceAction(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, OverlayService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val BOOK_CHANGE_PROMPT_TIMEOUT_MS = 15_000L
        private const val BOOK_CHANGE_BANNER_MS = 6_000L
        const val ACTION_STOP = "com.grokbookreader.app.STOP"
        const val ACTION_SET_PROJECTION = "com.grokbookreader.app.SET_PROJECTION"
        const val ACTION_PLAY_PAUSE = "com.grokbookreader.app.PLAY_PAUSE"
        const val ACTION_STOP_PLAYBACK = "com.grokbookreader.app.STOP_PLAYBACK"
        const val ACTION_READ_PAGE = "com.grokbookreader.app.READ_PAGE"
        const val ACTION_SELECT_REGION = "com.grokbookreader.app.SELECT_REGION"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_OVERLAY = "overlay"
        private const val CHANNEL_PLAYBACK = "playback"
        private const val NOTIFICATION_ID = 42

        @Volatile
        var instance: OverlayService? = null
            private set

        @Volatile
        private var pendingProjection: Pair<Int, Intent>? = null

        @Volatile
        private var pendingRegionSelector = false

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }

        fun deliverProjection(context: Context, resultCode: Int, data: Intent) {
            pendingProjection = resultCode to data
            val intent = Intent(context, OverlayService::class.java)
                .setAction(ACTION_SET_PROJECTION)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            if (instance != null) {
                context.startService(intent)
            } else {
                start(context)
                context.startService(intent)
            }
        }

        fun isRunning(): Boolean = instance != null

        fun requestRegionSelector(context: Context) {
            val running = instance
            if (running != null) {
                running.showRegionSelector()
                return
            }
            pendingRegionSelector = true
            start(context)
        }
    }

    // ------------------------------------------------------------------ v48 book change detection

    private var bookChangeController: BookChangeController? = null
    private val bookChangePromptState = MutableStateFlow<com.grokbookreader.app.memory.BookChangePrompt?>(null)
    private val bookChangeBannerState = MutableStateFlow<com.grokbookreader.app.memory.BookChangeBanner?>(null)
    /** Separate from manual and context auto-pause: blocks automatic translation while the prompt is showing. */
    private val bookChangeHold = MutableStateFlow(false)
    private var bookChangeDeferredReadingContinue = false
    private var bookChangePromptTimeoutJob: Job? = null
    private var bookChangeBannerJob: Job? = null
    private var bookChangeContextJob: Job? = null
    private var bookChangeProgrammaticActiveId: String? = null
    private var bookChangeProgrammaticSwitch = false
    private var lastBookChangePackage: String? = null
    private var lastBookChangeTitle: String? = null

    // v52: rename the active book to the detected title.
    private val detectedBookTitles = com.grokbookreader.app.memory.DetectedBookTitles()
    private val detectedRenameContext = MutableStateFlow<Pair<String?, com.grokbookreader.app.memory.DetectedBookTitle?>?>(null)
    private var renameTitleRefreshJob: Job? = null

    private fun refreshDetectedRenameTitle() {
        val lock = activeReaderLock()
        val pkg = lock?.targetPackage ?: ReaderAccessibilityService.instance?.foregroundWindow()?.packageName
            ?.takeIf { !ReaderScreenGuard.isIgnoredPackage(it, packageName) }
        val title = if (pkg.isNullOrBlank()) null else runCatching {
            com.grokbookreader.app.accessibility.ReaderTitleReader.readTitle(
                ReaderAccessibilityService.instance, pkg, original = true,
            )
        }.getOrNull()
        val detected = if (pkg.isNullOrBlank()) null else detectedBookTitles.observe(pkg, title)
        val next = pkg to detected
        if (detectedRenameContext.value != next) {
            detectedRenameContext.value = next
            scheduleOverlayWindowRefresh()
        }
    }

    private fun setBookSwitcherVisible(visible: Boolean) {
        renameTitleRefreshJob?.cancel()
        renameTitleRefreshJob = null
        if (!visible) return
        refreshDetectedRenameTitle()
        renameTitleRefreshJob = scope.launch {
            while (true) {
                delay(1_000)
                refreshDetectedRenameTitle()
            }
        }
    }

    private fun renameActiveBookToDetected(suggestion: com.grokbookreader.app.memory.BookRenameSuggestion) {
        refreshDetectedRenameTitle()
        val context = detectedRenameContext.value
        bookChangeController?.renameActiveToDetected(suggestion, context?.second, context?.first)
        overlayView?.post { clampOverlay() }
    }

    private fun setupBookChangeDetection(app: GrokBookReaderApp) {
        val controller = BookChangeController(app.bookMemoryRepository, app.bookAppMappingStore)
        bookChangeController = controller
        scope.launch {
            controller.prompt.collect { prompt ->
                bookChangePromptState.value = prompt
                bookChangeHold.value = prompt != null
                if (prompt == null && bookChangeDeferredReadingContinue) resumeAfterBookChangePrompt()
                scheduleOverlayWindowRefresh()
                bookChangePromptTimeoutJob?.cancel()
                if (prompt != null) {
                    bookChangePromptTimeoutJob = scope.launch {
                        delay(BOOK_CHANGE_PROMPT_TIMEOUT_MS)
                        controller.onPromptTimeout(prompt.id)
                        if (!controller.promptShowing) resumeAfterBookChangePrompt()
                    }
                }
            }
        }
        scope.launch {
            controller.banner.collect { banner ->
                bookChangeBannerState.value = banner
                scheduleOverlayWindowRefresh()
                bookChangeBannerJob?.cancel()
                if (banner != null) {
                    bookChangeBannerJob = scope.launch {
                        delay(BOOK_CHANGE_BANNER_MS)
                        if (controller.currentBanner()?.id == banner.id) controller.dismissBanner()
                    }
                }
            }
        }
        scope.launch {
            var lastActive = app.bookMemoryRepository.current().activeBookProfileId
            var lastProfiles = app.bookMemoryRepository.current().profiles.map { it.id }.toSet()
            app.bookMemoryRepository.snapshot.collect { snapshot ->
                val ids = snapshot.profiles.map { it.id }.toSet()
                if (ids != lastProfiles) {
                    lastProfiles = ids
                    controller.onProfilesChanged()
                }
                if (snapshot.activeBookProfileId != lastActive) {
                    lastActive = snapshot.activeBookProfileId
                    val programmatic = bookChangeProgrammaticSwitch &&
                        snapshot.activeBookProfileId == bookChangeProgrammaticActiveId
                    bookChangeProgrammaticSwitch = false
                    if (!programmatic) {
                        val (pkg, title) = currentReaderAppAndTitle()
                        controller.onActiveBookChanged(pkg, title, recordMapping = true)
                    }
                }
            }
        }
        engine.onPageTranslated = { source, translated ->
            scope.launch { onBookChangePageTranslated(source, translated) }
        }
    }

    private fun currentReaderAppAndTitle(): Pair<String?, String?> {
        val accessibility = ReaderAccessibilityService.instance
        val lock = activeReaderLock()
        val pkg = lock?.targetPackage
            ?: accessibility?.foregroundWindow()?.packageName?.takeIf { !ReaderScreenGuard.isIgnoredPackage(it, packageName) }
        val title = if (pkg != null) {
            com.grokbookreader.app.accessibility.ReaderTitleReader.readTitle(accessibility, pkg, original = true)
                ?.also { detectedBookTitles.observe(pkg, it) }
                ?.let { com.grokbookreader.app.memory.BookTitleNormalizer.clean(it) }
        } else {
            com.grokbookreader.app.accessibility.ReaderTitleReader.readTitle(accessibility, pkg)
        }
        if (pkg != null) lastBookChangePackage = pkg
        if (title != null) lastBookChangeTitle = title
        return (pkg ?: lastBookChangePackage) to (title ?: lastBookChangeTitle.takeIf { pkg == null || pkg == lastBookChangePackage })
    }

    private fun scheduleBookChangeContextCheck() {
        if (bookChangeContextJob?.isActive == true) return
        bookChangeContextJob = scope.launch {
            delay(700)
            checkBookChangeContext()
        }
    }

    private fun checkBookChangeContext() {
        val controller = bookChangeController ?: return
        val app = application as GrokBookReaderApp
        val settings = app.settingsRepository.current()
        if (!settings.detectBookChanges) return
        if (screenOff) return
        if (activeReaderLock() == null && !comicMode()) {
            // Reading mode before the first page: nothing is linked yet.
            if (app.bookMemoryRepository.activeProfile() == null) return
        }
        val foreground = ReaderAccessibilityService.instance?.foregroundWindow()?.packageName
        if (ReaderScreenGuard.isIgnoredPackage(foreground, packageName)) return
        val (pkg, title) = currentReaderAppAndTitle()
        val autoId = controller.onReaderContext(
            packageName = pkg,
            visibleTitle = title,
            detectionEnabled = settings.detectBookChanges,
            autoSwitchEnabled = settings.autoSwitchRememberedBooks,
        )
        if (autoId != null) performBookChangeAutoSwitch(autoId, pkg, title)
    }

    private fun onBookChangePageTranslated(source: String, translated: String) {
        val controller = bookChangeController ?: return
        val app = application as GrokBookReaderApp
        val settings = app.settingsRepository.current()
        checkBookChangeContext()
        if (!settings.detectBookChanges || controller.promptShowing) return
        val (pkg, title) = currentReaderAppAndTitle()
        controller.onTranslatedPage(source, translated, pkg, title, settings.detectBookChanges)
    }

    /** Existing book-switch path: active profile, reading buffers, rolling comic context. */
    private fun switchActiveBook(id: String?, create: Boolean = false, newTitle: String? = null) {
        val app = application as GrokBookReaderApp
        if (create) {
            app.bookMemoryRepository.createAndActivate(newTitle)
        } else {
            app.bookMemoryRepository.setActive(id)
        }
        engine.clearReadingBuffers()
        lastComicContext = ""
        loadComicContextForActiveBook()
        overlayView?.post { clampOverlay() }
    }

    private fun performBookChangeAutoSwitch(bookId: String, pkg: String?, title: String?) {
        val controller = bookChangeController ?: return
        val app = application as GrokBookReaderApp
        val previous = app.bookMemoryRepository.activeProfile()?.id
        if (previous == bookId) return
            switchActiveBook(bookId)
            bookChangeProgrammaticSwitch = true
            bookChangeProgrammaticActiveId = bookId
            controller.noteAutoSwitchTarget(bookId)
            controller.onActiveBookChanged(pkg, title, recordMapping = false)
        controller.showAutoSwitchBanner(bookId, previous, pkg, title)
    }

    private fun resolveBookChangePrompt(
        switchTo: String? = null,
        newBook: Boolean = false,
        keep: Boolean = false,
        alreadySwitched: Boolean = false,
    ) {
        val controller = bookChangeController ?: return
        val prompt = controller.currentPrompt() ?: return
        val app = application as GrokBookReaderApp
        val pkg = prompt.packageName ?: lastBookChangePackage
        val title = prompt.detectedTitle ?: lastBookChangeTitle
            when {
                keep -> controller.onKeepCurrent()
                newBook -> {
                    switchActiveBook(null, create = true, newTitle = prompt.detectedTitle)
                    val created = app.bookMemoryRepository.activeProfile()?.id
                    if (created != null) {
                        bookChangeProgrammaticSwitch = true
                        bookChangeProgrammaticActiveId = created
                        controller.noteAutoSwitchTarget(created)
                        controller.onPromptNewBook(created, pkg, title)
                    }
                }
                switchTo != null -> {
                    if (!alreadySwitched) switchActiveBook(switchTo)
                    bookChangeProgrammaticSwitch = true
                    bookChangeProgrammaticActiveId = switchTo
                    controller.noteAutoSwitchTarget(switchTo)
                    controller.onPromptSwitched(switchTo, pkg, title)
                }
            }
        if (keep) {
            // Remember nothing permanently; suppression is session-only.
        } else if (switchTo != null || newBook) {
            // The page that triggered the prompt belongs to the chosen book; translate it again there.
            if (comicMode() && comicSessionActive) startComicTranslate(force = true, fromAutoTurn = false)
        }
        bookChangePromptTimeoutJob?.cancel()
        resumeAfterBookChangePrompt()
    }

    private fun undoBookChangeAutoSwitch() {
        val controller = bookChangeController ?: return
        val banner = controller.currentBanner() ?: return
        if (banner.isRename) {
            controller.undoRename(banner)
            bookChangeBannerJob?.cancel()
            refreshDetectedRenameTitle()
            overlayView?.post { clampOverlay() }
            return
        }
            switchActiveBook(banner.previousBookId)
            bookChangeProgrammaticSwitch = true
            bookChangeProgrammaticActiveId = banner.previousBookId
            controller.noteAutoSwitchTarget(banner.previousBookId ?: "")
            controller.onUndoAutoSwitch(banner)
        bookChangeBannerJob?.cancel()
    }

    private fun resumeAfterBookChangePrompt() {
        bookChangeHold.value = false
        if (bookChangeDeferredReadingContinue && !comicMode()) {
            bookChangeDeferredReadingContinue = false
            if (!translationPaused.value && !screenOff) onCurrentPageFinished()
        } else if (comicMode() && comicSessionActive && !translationPaused.value && !screenOff &&
            (application as GrokBookReaderApp).settingsRepository.current().comicAutoTranslateOnPageTurn
        ) {
            // Pages turned while the prompt was showing were not translated; catch up on the current page.
            startComicTranslate(force = true, fromAutoTurn = true)
        } else {
            bookChangeDeferredReadingContinue = false
        }
    }

}
