package com.grokbookreader.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.grokbookreader.app.auth.DeviceLoginState
import com.grokbookreader.app.capture.ScreenCapturePermissionActivity
import com.grokbookreader.app.overlay.OverlayService
import com.grokbookreader.app.ui.AppNav
import com.grokbookreader.app.ui.PermissionStatus
import com.grokbookreader.app.ui.theme.GrokBookReaderTheme
import com.grokbookreader.app.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* status is refreshed on resume */ }

    private var oauthLoginJob: Job? = null

    override fun onResume() {
        super.onResume()
        (application as GrokBookReaderApp).oauthClient.requestImmediatePoll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as GrokBookReaderApp
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PermissionHelper.hasNotificationPermission(this)
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            GrokBookReaderTheme {
                val settings by app.settingsRepository.settings.collectAsStateWithLifecycle()
                val readerState by app.readerEngine.state.collectAsStateWithLifecycle()
                var apiKey by remember { mutableStateOf(app.settingsRepository.credentials.getApiKey()) }
                var permissions by remember { mutableStateOf(readPermissions()) }
                var settingsStatus by remember { mutableStateOf<String?>(null) }
                var liveModels by remember { mutableStateOf(emptyList<String>()) }
                var voices by remember { mutableStateOf(app.readerEngine.voices) }
                var oauthLoginState by remember { mutableStateOf<DeviceLoginState>(DeviceLoginState.Idle) }
                var oauthSignedIn by remember { mutableStateOf(app.oauthClient.hasRefreshableTokens()) }
                var authTick by remember { mutableStateOf(0) }

                LifecycleResumeEffect(authTick) {
                    permissions = readPermissions()
                    voices = app.readerEngine.voices
                    oauthSignedIn = app.oauthClient.hasRefreshableTokens()
                    if (oauthLoginState is DeviceLoginState.Waiting) {
                        app.oauthClient.requestImmediatePoll()
                    }
                    onPauseOrDispose { }
                }

                val authConfigured = remember(authTick, settings.authMode, apiKey, oauthSignedIn) {
                    app.authSession.isConfigured()
                }
                androidx.compose.runtime.LaunchedEffect(authTick, settings.authMode, oauthSignedIn, authConfigured) {
                    if (authConfigured) {
                        val loaded = withContext(Dispatchers.IO) {
                            try {
                                app.grokApiClient.listAllVoices(app.authSession.getValidAccessToken())
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                        }
                        if (loaded != null) voices = loaded
                    }
                }
                val authStatusLabel = remember(authTick, settings.authMode, apiKey, oauthSignedIn) {
                    app.authSession.statusLabel()
                }

                AppNav(
                    permissions = permissions.copy(capture = readerState.captureReady || permissions.capture),
                    overlayRunning = readerState.overlayRunning || OverlayService.isRunning(),
                    apiKey = apiKey,
                    settings = settings,
                    voices = voices,
                    liveModels = liveModels,
                    settingsStatus = settingsStatus,
                    authConfigured = authConfigured,
                    authStatusLabel = authStatusLabel,
                    oauthSignedIn = oauthSignedIn,
                    oauthLoginState = oauthLoginState,
                    engine = app.readerEngine,
                    bookMemoryRepository = app.bookMemoryRepository,
                    usageStatsRepository = app.usageStatsRepository,
                    errorLogRepository = app.errorLogRepository,
                    bookPageStore = app.bookPageStore,
                    savedPagesLabel = app.bookPageStore.getTotalStorageSummary().label(),
                    onClearSavedAudio = {
                        app.bookPageStore.clearAllAudio()
                        authTick++
                    },
                    onClearAllSavedPages = {
                        app.bookPageStore.clearAllStorage()
                        authTick++
                    },
                    onOpenOverlaySettings = {
                        startActivity(PermissionHelper.overlaySettingsIntent(this))
                    },
                    onOpenAccessibilitySettings = {
                        startActivity(PermissionHelper.accessibilitySettingsIntent())
                    },
                    onRequestCapture = {
                        OverlayService.start(this)
                        startActivity(ScreenCapturePermissionActivity.intent(this))
                    },
                    onRequestNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            startActivity(PermissionHelper.appNotificationSettingsIntent(this))
                        }
                    },
                    onToggleOverlay = {
                        if (OverlayService.isRunning()) {
                            OverlayService.stop(this)
                        } else if (PermissionHelper.canDrawOverlays(this)) {
                            OverlayService.start(this)
                        } else {
                            startActivity(PermissionHelper.overlaySettingsIntent(this))
                        }
                    },
                    onApiKeyChange = { value ->
                        apiKey = value
                        app.settingsRepository.credentials.setApiKey(value)
                        authTick++
                    },
                    onSettingsChange = { transform ->
                        app.settingsRepository.update(transform)
                        app.readerEngine.setAutoNext(app.settingsRepository.current().autoTurnPage)
                        app.bookMemoryRepository.enforceGlossaryCaps()
                        authTick++
                    },
                    onTestConnection = {
                        lifecycleScope.launch {
                            settingsStatus = "Testing connection…"
                            settingsStatus = runCatching { app.readerEngine.testConnection() }
                                .getOrElse { it.message ?: "Connection failed." }
                            liveModels = withContext(Dispatchers.IO) {
                                runCatching {
                                    app.grokApiClient.listModels(app.authSession.getValidAccessToken())
                                }.getOrElse { error ->
                                    val apiError = error as? com.grokbookreader.app.network.GrokApiException
                                    val authError = error as? com.grokbookreader.app.auth.XaiAuthException
                                    app.errorLogRepository.record(
                                        source = com.grokbookreader.app.errors.ErrorLogSource.AUTH,
                                        message = error.message ?: "Could not list Grok models.",
                                        endpoint = apiError?.endpoint ?: authError?.endpoint.orEmpty(),
                                        httpStatus = apiError?.statusCode ?: authError?.statusCode,
                                        rawBody = apiError?.rawBody?.ifBlank { error.toString() }
                                            ?: authError?.rawBody?.ifBlank { error.toString() }
                                            ?: error.toString(),
                                        bookTitle = app.bookMemoryRepository.activeProfile()?.title.orEmpty(),
                                    )
                                    emptyList()
                                }
                            }
                            app.readerEngine.refreshVoices()
                            voices = app.readerEngine.voices
                        }
                    },
                    onPreviewVoice = {
                        lifecycleScope.launch {
                            settingsStatus = runCatching { app.readerEngine.previewVoice() }
                                .getOrElse { it.message ?: "Preview failed." }
                        }
                    },
                    onRefreshVoices = {
                        lifecycleScope.launch {
                            app.readerEngine.refreshVoices()
                            voices = withContext(Dispatchers.IO) {
                                if (!app.authSession.isConfigured()) {
                                    com.grokbookreader.app.data.VoiceInfo.FALLBACK
                                } else {
                                    runCatching {
                                        app.grokApiClient.listAllVoices(app.authSession.getValidAccessToken())
                                    }.getOrDefault(com.grokbookreader.app.data.VoiceInfo.FALLBACK)
                                }
                            }
                        }
                    },
                    onStartOAuthLogin = {
                        oauthLoginJob?.cancel()
                        oauthLoginJob = lifecycleScope.launch {
                            oauthLoginState = DeviceLoginState.Requesting
                            try {
                                val challenge = withContext(Dispatchers.IO) {
                                    app.oauthClient.requestDeviceCode(app.authSession.clientId())
                                }
                                oauthLoginState = DeviceLoginState.Waiting(
                                    userCode = challenge.userCode,
                                    signInUrl = challenge.signInUrl,
                                    expiresInSeconds = challenge.expiresInSeconds,
                                )
                                withContext(Dispatchers.IO) {
                                    app.oauthClient.pollForTokens(
                                        clientId = app.authSession.clientId(),
                                        challenge = challenge,
                                        onStatus = { status ->
                                            runOnUiThread {
                                                val current = oauthLoginState
                                                if (current is DeviceLoginState.Waiting) {
                                                    oauthLoginState = current.copy(status = status)
                                                }
                                            }
                                        },
                                    )
                                }
                                oauthSignedIn = true
                                oauthLoginState = DeviceLoginState.Success
                                settingsStatus = "Signed in with Grok OAuth."
                                authTick++
                                app.readerEngine.refreshVoices()
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                oauthLoginState = DeviceLoginState.Cancelled
                                throw cancelled
                            } catch (error: Exception) {
                                val message = error.message ?: "Grok OAuth sign-in failed."
                                val auth = error as? com.grokbookreader.app.auth.XaiAuthException
                                app.errorLogRepository.record(
                                    source = com.grokbookreader.app.errors.ErrorLogSource.AUTH,
                                    message = message,
                                    endpoint = auth?.endpoint.orEmpty(),
                                    httpStatus = auth?.statusCode,
                                    rawBody = auth?.rawBody?.ifBlank { error.toString() } ?: error.toString(),
                                    bookTitle = app.bookMemoryRepository.activeProfile()?.title.orEmpty(),
                                )
                                oauthLoginState = DeviceLoginState.Error(message)
                            }
                        }
                    },
                    onCancelOAuthLogin = {
                        oauthLoginJob?.cancel()
                        oauthLoginJob = null
                        oauthLoginState = DeviceLoginState.Cancelled
                    },
                    onSignOutOAuth = {
                        oauthLoginJob?.cancel()
                        app.authSession.signOutOAuth()
                        oauthSignedIn = false
                        oauthLoginState = DeviceLoginState.Idle
                        settingsStatus = "Signed out of Grok OAuth."
                        authTick++
                    },
                    onCheckOAuthNow = {
                        app.oauthClient.requestImmediatePoll()
                    },
                    onSelectRegion = {
                        if (PermissionHelper.canDrawOverlays(this)) {
                            OverlayService.requestRegionSelector(this)
                            moveTaskToBack(true)
                        } else {
                            startActivity(PermissionHelper.overlaySettingsIntent(this))
                        }
                    },
                    onResetRegion = {
                        app.settingsRepository.update { it.resetReadingRegion() }
                    },
                )
            }
        }
    }

    private fun readPermissions(): PermissionStatus = PermissionStatus(
        overlay = PermissionHelper.canDrawOverlays(this),
        accessibility = PermissionHelper.isAccessibilityEnabled(this),
        capture = OverlayService.instance != null &&
            (application as GrokBookReaderApp).readerEngine.state.value.captureReady,
        notifications = PermissionHelper.hasNotificationPermission(this),
    )
}
