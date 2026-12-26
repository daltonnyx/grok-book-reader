package com.grokbookreader.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grokbookreader.app.auth.DeviceLoginState

@Composable
fun OAuthSignInCard(
    state: DeviceLoginState,
    signedIn: Boolean,
    onStartLogin: () -> Unit,
    onCancel: () -> Unit,
    onSignOut: () -> Unit,
    onCheckNow: () -> Unit,
) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Grok OAuth", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            when (state) {
                DeviceLoginState.Idle, DeviceLoginState.Cancelled, DeviceLoginState.Success -> {
                    Text(
                        if (signedIn) {
                            "Signed in with Grok OAuth. Tokens refresh automatically."
                        } else {
                            "Sign in with your xAI account. No API key is required."
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!signedIn) {
                            Button(onClick = onStartLogin) { Text("Sign in with Grok") }
                        } else {
                            OutlinedButton(onClick = onSignOut) { Text("Sign Out") }
                            OutlinedButton(onClick = onStartLogin) { Text("Sign in again") }
                        }
                    }
                }
                DeviceLoginState.Requesting -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Text("Starting Grok sign-in…")
                    }
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                }
                is DeviceLoginState.Waiting -> {
                    Text("Enter this code on the xAI sign-in page:")
                    Text(
                        text = state.userCode,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { copyCode(context, state.userCode) }) {
                            Text("Copy Code")
                        }
                        Button(onClick = { openSignInPage(context, state.signInUrl) }) {
                            Text("Open Sign-In Page")
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator()
                        Text(state.status)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onCheckNow) { Text("Check Now") }
                        OutlinedButton(onClick = onCancel) { Text("Cancel") }
                    }
                }
                is DeviceLoginState.Error -> {
                    Text(state.message, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onStartLogin) { Text("Try again") }
                        if (signedIn) {
                            OutlinedButton(onClick = onSignOut) { Text("Sign Out") }
                        }
                    }
                }
            }
        }
    }
}

private fun copyCode(context: Context, code: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("Grok sign-in code", code))
}

private fun openSignInPage(context: Context, url: String) {
    val uri = Uri.parse(url)
    val launched = runCatching {
        CustomTabsIntent.Builder().build().launchUrl(context, uri)
        true
    }.getOrDefault(false)
    if (!launched) {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
