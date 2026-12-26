package com.grokbookreader.app.overlay

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.playback.ReaderEngine
import com.grokbookreader.app.playback.ReaderPhase

@Composable
fun FloatingReaderOverlay(
    engine: ReaderEngine,
    showOriginal: Boolean,
    customRegionActive: Boolean,
    onDrag: (Float, Float) -> Unit,
    onReadPage: () -> Unit,
    onSelectRegion: () -> Unit,
    onClose: () -> Unit,
) {
    val state by engine.state.collectAsStateWithLifecycle()
    val playing = state.phase == ReaderPhase.PLAYING
    val paused = state.phase == ReaderPhase.PAUSED

    Column(
        modifier = Modifier
            .widthIn(max = 380.dp)
            .padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = Color(0xE612232E),
            shadowElevation = 10.dp,
        ) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                onDrag(dragAmount.x, dragAmount.y)
                            }
                        },
                ) {
                    Icon(
                        imageVector = Icons.Default.MenuBook,
                        contentDescription = "Drag",
                        tint = Color(0xFFE0A100),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Grok Reader",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close overlay", tint = Color.White)
                    }
                }
                Text(
                    text = state.status,
                    color = Color(0xFFD5E4EA),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilledTonalButton(onClick = onReadPage) {
                        Text("Read Page")
                    }
                    IconButton(onClick = { engine.pauseOrResume() }) {
                        Icon(
                            imageVector = if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (playing) "Pause" else "Play",
                            tint = Color.White,
                        )
                    }
                    IconButton(onClick = { engine.stop() }) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop", tint = Color.White)
                    }
                    IconButton(onClick = { engine.toggleCard() }) {
                        Icon(Icons.Default.Subtitles, contentDescription = "Toggle translation", tint = Color.White)
                    }
                    IconButton(onClick = onSelectRegion) {
                        Icon(
                            imageVector = Icons.Default.Crop,
                            contentDescription = "Region",
                            tint = if (customRegionActive) Color(0xFFE0A100) else Color.White,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = null, tint = Color(0xFFE0A100))
                    Spacer(Modifier.width(6.dp))
                    Text("Auto-next", color = Color.White, modifier = Modifier.weight(1f), fontSize = 13.sp)
                    Switch(
                        checked = state.autoNext,
                        onCheckedChange = { engine.setAutoNext(it) },
                    )
                }
            }
        }

        if (state.showCard && (state.translatedText.isNotBlank() || state.originalText.isNotBlank())) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xCC12232E),
                shadowElevation = 8.dp,
            ) {
                Column(
                    modifier = Modifier
                        .padding(14.dp)
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text("Translation", color = Color(0xFFE0A100), fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = state.translatedText.ifBlank { "Translation will appear here." },
                        color = Color.White,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                    )
                    if (showOriginal && state.originalText.isNotBlank()) {
                        Spacer(Modifier.height(12.dp))
                        Text("Original", color = Color(0xFFE0A100), fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = state.originalText,
                            color = Color(0xFFD5E4EA),
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                        )
                    }
                }
            }
        }
    }
}
