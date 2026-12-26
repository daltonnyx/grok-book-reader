package com.grokbookreader.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Science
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
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.playback.ReaderEngine

@Composable
fun AppNav(
    permissions: PermissionStatus,
    overlayRunning: Boolean,
    apiKey: String,
    settings: AppSettings,
    voices: List<VoiceInfo>,
    liveModels: List<String>,
    settingsStatus: String?,
    engine: ReaderEngine,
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
                    selected = route == "settings",
                    onClick = { navController.navigate("settings") { launchSingleTop = true } },
                    icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                    label = { Text("Settings") },
                )
                NavigationBarItem(
                    selected = route == "test",
                    onClick = { navController.navigate("test") { launchSingleTop = true } },
                    icon = { Icon(Icons.Default.Science, contentDescription = "Quick Test") },
                    label = { Text("Quick Test") },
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
                    hasApiKey = apiKey.isNotBlank(),
                    onOpenOverlaySettings = onOpenOverlaySettings,
                    onOpenAccessibilitySettings = onOpenAccessibilitySettings,
                    onRequestCapture = onRequestCapture,
                    onRequestNotifications = onRequestNotifications,
                    onToggleOverlay = onToggleOverlay,
                )
            }
            composable("settings") {
                SettingsScreen(
                    apiKey = apiKey,
                    settings = settings,
                    voices = voices,
                    liveModels = liveModels,
                    status = settingsStatus,
                    onApiKeyChange = onApiKeyChange,
                    onSettingsChange = onSettingsChange,
                    onTestConnection = onTestConnection,
                    onPreviewVoice = onPreviewVoice,
                    onRefreshVoices = onRefreshVoices,
                )
            }
            composable("test") {
                QuickTestScreen(engine)
            }
        }
    }
}
