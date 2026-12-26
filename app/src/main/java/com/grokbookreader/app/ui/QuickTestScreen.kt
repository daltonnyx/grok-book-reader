package com.grokbookreader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.playback.ReaderEngine
import com.grokbookreader.app.playback.ReaderPhase

private const val SAMPLE = """It is a truth universally acknowledged, that a single man in possession of a good fortune, must be in want of a wife.

However little known the feelings or views of such a man may be on his first entering a neighbourhood, this truth is so well fixed in the minds of the surrounding families, that he is considered the rightful property of some one or other of their daughters."""

@Composable
fun QuickTestScreen(engine: ReaderEngine) {
    val state by engine.state.collectAsStateWithLifecycle()
    var input by remember { mutableStateOf(SAMPLE) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Quick Test", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Paste an English passage to try Grok translation and Grok TTS without leaving the app.")
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            modifier = Modifier
                .fillMaxWidth()
                .height(180.dp),
            label = { Text("Book passage") },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { engine.readManualText(input) }) {
                Text("Translate & Read")
            }
            OutlinedButton(onClick = { engine.pauseOrResume() }) {
                Text(if (state.phase == ReaderPhase.PLAYING) "Pause" else "Play")
            }
            OutlinedButton(onClick = { engine.stop() }) { Text("Stop") }
        }
        Text(state.status, color = MaterialTheme.colorScheme.primary)
        if (state.translatedText.isNotBlank()) {
            Text("Vietnamese / target translation", fontWeight = FontWeight.SemiBold)
            Text(state.translatedText)
        }
        if (!state.error.isNullOrBlank()) {
            Text(state.error ?: "", color = MaterialTheme.colorScheme.error)
        }
    }
}
