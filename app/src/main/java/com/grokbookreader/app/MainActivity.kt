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
import com.grokbookreader.app.capture.ScreenCapturePermissionActivity
import com.grokbookreader.app.overlay.OverlayService
import com.grokbookreader.app.ui.AppNav
import com.grokbookreader.app.ui.PermissionStatus
import com.grokbookreader.app.ui.theme.GrokBookReaderTheme
import com.grokbookreader.app.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* status is refreshed on resume */ }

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
                var apiKey by remember { mutableStateOf(app.settingsRepository.apiKeyStore.getApiKey()) }
                var permissions by remember { mutableStateOf(readPermissions()) }
                var settingsStatus by remember { mutableStateOf<String?>(null) }
                var liveModels by remember { mutableStateOf(emptyList<String>()) }
                var voices by remember { mutableStateOf(app.readerEngine.voices) }

                LifecycleResumeEffect(Unit) {
                    permissions = readPermissions()
                    voices = app.readerEngine.voices
                    onPauseOrDispose { }
                }

                AppNav(
                    permissions = permissions.copy(capture = readerState.captureReady || permissions.capture),
                    overlayRunning = readerState.overlayRunning || OverlayService.isRunning(),
                    apiKey = apiKey,
                    settings = settings,
                    voices = voices,
                    liveModels = liveModels,
                    settingsStatus = settingsStatus,
                    engine = app.readerEngine,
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
                        app.settingsRepository.apiKeyStore.setApiKey(value)
                    },
                    onSettingsChange = { transform ->
                        app.settingsRepository.update(transform)
                        app.readerEngine.setAutoNext(app.settingsRepository.current().autoTurnPage)
                    },
                    onTestConnection = {
                        lifecycleScope.launch {
                            settingsStatus = "Testing connection…"
                            settingsStatus = runCatching { app.readerEngine.testConnection() }
                                .getOrElse { it.message ?: "Connection failed." }
                            liveModels = withContext(Dispatchers.IO) {
                                runCatching {
                                    app.grokApiClient.listModels(app.settingsRepository.apiKeyStore.getApiKey())
                                }.getOrDefault(emptyList())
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
                                val key = app.settingsRepository.apiKeyStore.getApiKey()
                                if (key.isBlank()) {
                                    com.grokbookreader.app.data.VoiceInfo.FALLBACK
                                } else {
                                    runCatching { app.grokApiClient.listVoices(key) }
                                        .getOrDefault(com.grokbookreader.app.data.VoiceInfo.FALLBACK)
                                }
                            }
                        }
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
