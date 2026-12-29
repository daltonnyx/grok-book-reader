package com.grokbookreader.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.grokbookreader.app.auth.DeviceLoginState
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.errors.ErrorLogRepository
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.playback.ReaderEngine
import com.grokbookreader.app.usage.UsageStatsRepository

@Composable
fun AppNav(
    permissions: PermissionStatus,
    overlayRunning: Boolean,
    apiKey: String,
    settings: AppSettings,
    voices: List<VoiceInfo>,
    liveModels: List<String>,
    settingsStatus: String?,
    authConfigured: Boolean,
    authStatusLabel: String,
    oauthSignedIn: Boolean,
    oauthLoginState: DeviceLoginState,
    engine: ReaderEngine,
    bookMemoryRepository: BookMemoryRepository,
    usageStatsRepository: UsageStatsRepository,
    errorLogRepository: ErrorLogRepository,
    bookPageStore: BookPageStore,
    savedPagesLabel: String,
    onClearSavedAudio: () -> Unit,
    onClearAllSavedPages: () -> Unit,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestCapture: () -> Unit,
    onRequestNotifications: () -> Unit,
    onToggleOverlay: () -> Unit,
    onApiKeyChange: (String) -> Unit,
    onSettingsChange: ((AppSettings) -> AppSettings) -> Unit,
    onTestConnection: () -> Unit,
    onPreviewVoice: () -> Unit,
    onRefreshVoices: () -> Unit,
    onStartOAuthLogin: () -> Unit,
    onCancelOAuthLogin: () -> Unit,
    onSignOutOAuth: () -> Unit,
    onCheckOAuthNow: () -> Unit,
    onSelectRegion: () -> Unit,
    onResetRegion: () -> Unit,
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "home"

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = route == "home",
                    onClick = { navController.navigate("home") { launchSingleTop = true } },
                    icon = { Icon(Icons.Default.Home, contentDescription = "Home") },
                    label = { Text("Home") },
                )
                NavigationBarItem(
                    selected = route == "books",
                    onClick = { navController.navigate("books") { launchSingleTop = true } },
                    icon = { Icon(Icons.Default.MenuBook, contentDescription = "Book Memory") },
                    label = { Text("Books") },
                )
                NavigationBarItem(
                    selected = route == "stats",
                    onClick = { navController.navigate("stats") { launchSingleTop = true } },
                    icon = { Icon(Icons.Default.BarChart, contentDescription = "Stats") },
                    label = { Text("Stats") },
                )
                NavigationBarItem(
                    selected = route == "settings",
                    onClick = { navController.navigate("settings") { launchSingleTop = true } },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") },
                )
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = Modifier.padding(padding),
        ) {
            composable("home") {
                HomeScreen(
                    permissions = permissions,
                    overlayRunning = overlayRunning,
                    authConfigured = authConfigured,
                    authStatusLabel = authStatusLabel,
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onRequestCapture = onRequestCapture,
                    onRequestNotifications = onRequestNotifications,
                    onToggleOverlay = onToggleOverlay,
                    onOpenAuthSettings = { navController.navigate("settings") { launchSingleTop = true } },
                    onOpenBookMemory = { navController.navigate("books") { launchSingleTop = true } },
                    onOpenQuickTest = { navController.navigate("test") { launchSingleTop = true } },
                )
            }
            composable("books") {
                BookMemoryScreen(
                    repository = bookMemoryRepository,
                    store = bookPageStore,
                    glossaryCap = settings.maxGlossaryTerms,
                    targetLanguage = settings.targetLanguage,
                    onRewrite = { profile, glossary, characters, instruction ->
                        engine.rewriteSelected(profile, glossary, characters, instruction)
                    },
                )
            }
            composable("stats") {
                StatsScreen(usageStatsRepository, bookMemoryRepository, errorLogRepository)
            }
            composable("settings") {
                SettingsScreen(
                    apiKey = apiKey,
                    settings = settings,
                    voices = voices,
                    liveModels = liveModels,
                    status = settingsStatus,
                    oauthSignedIn = oauthSignedIn,
                    oauthLoginState = oauthLoginState,
                    onApiKeyChange = onApiKeyChange,
                    onSettingsChange = onSettingsChange,
                    onTestConnection = onTestConnection,
                    onPreviewVoice = onPreviewVoice,
                    onRefreshVoices = onRefreshVoices,
                    onStartOAuthLogin = onStartOAuthLogin,
                    onCancelOAuthLogin = onCancelOAuthLogin,
                    onSignOutOAuth = onSignOutOAuth,
                    onCheckOAuthNow = onCheckOAuthNow,
                    onSelectRegion = onSelectRegion,
                    onResetRegion = onResetRegion,
                    savedPagesLabel = savedPagesLabel,
                    onClearSavedAudio = onClearSavedAudio,
                    onClearAllSavedPages = onClearAllSavedPages,
                )
            }
            composable("test") {
                QuickTestScreen(engine)
            }
        }
    }
}
