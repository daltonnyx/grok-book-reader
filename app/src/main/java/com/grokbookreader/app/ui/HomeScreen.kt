package com.grokbookreader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

data class PermissionStatus(
    val overlay: Boolean,
    val accessibility: Boolean,
    val capture: Boolean,
    val notifications: Boolean,
)

@Composable
fun HomeScreen(
    permissions: PermissionStatus,
    overlayRunning: Boolean,
    authConfigured: Boolean,
    authStatusLabel: String,
    onOpenOverlaySettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestCapture: () -> Unit,
    onRequestNotifications: () -> Unit,
    onToggleOverlay: () -> Unit,
    onOpenAuthSettings: () -> Unit,
    onOpenBookMemory: () -> Unit,
    onOpenQuickTest: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Grok Book Reader", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Read English books in Vietnamese over Kindle, Play Books, Moon+ Reader, Libby, PDFs, and browsers. Grok translates each page and reads it aloud.",
            style = MaterialTheme.typography.bodyLarge,
        )
        if (!authConfigured) {
            Card(Modifier.fillMaxWidth()) {
                Text(
                    "Sign in with Grok OAuth or add an API key in Settings before reading.",
                    modifier = Modifier.padding(16.dp),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Text("Setup checklist", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        PermissionRow(
            title = "Grok authentication",
            detail = authStatusLabel,
            granted = authConfigured,
            actionLabel = "Open settings",
            onAction = onOpenAuthSettings,
        )
        PermissionRow(
            title = "Display over other apps",
            detail = "Shows the compact floating reader bar.",
            granted = permissions.overlay,
            actionLabel = "Open settings",
            onAction = onOpenOverlaySettings,
        )
        PermissionRow(
            title = "Accessibility Service",
            detail = "Reads text from book apps and turns pages in auto-next mode.",
            granted = permissions.accessibility,
            actionLabel = "Open settings",
            onAction = onOpenAccessibilitySettings,
        )
        PermissionRow(
            title = "Screen Capture",
            detail = "Needed for Kindle and other apps that hide book text. Android asks each session.",
            granted = permissions.capture,
            actionLabel = "Grant capture",
            onAction = onRequestCapture,
        )
        PermissionRow(
            title = "Notifications",
            detail = "Keeps playback controls available while you read.",
            granted = permissions.notifications,
            actionLabel = "Allow",
            onAction = onRequestNotifications,
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onToggleOverlay,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            enabled = permissions.overlay,
        ) {
            Text(if (overlayRunning) "Stop Floating Reader" else "Start Floating Reader")
        }
        OutlinedButton(
            onClick = onOpenBookMemory,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Book Memory")
        }
        OutlinedButton(
            onClick = onOpenQuickTest,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Quick Test")
        }
        Text(
            "Open a book, then tap Read on the slim floating bar. The Book icon switches the active book profile. The transcript stays hidden until you tap the Transcript icon. Minimize tucks the bar into a tiny edge pill.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun PermissionRow(
    title: String,
    detail: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (granted) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(
                    if (granted) "Granted" else "Needed",
                    color = if (granted) Color(0xFF2E7D32) else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            Text(detail, style = MaterialTheme.typography.bodyMedium)
            if (!granted) {
                if (actionLabel == "Allow") {
                    FilledTonalButton(onClick = onAction) { Text(actionLabel) }
                } else {
                    OutlinedButton(onClick = onAction) { Text(actionLabel) }
                }
            }
        }
    }
}
