package com.grokbookreader.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.cache.SavedBookPage
import com.grokbookreader.app.playback.SavedPagePlayer

@Composable
fun SavedPagesSection(
    bookId: String,
    store: BookPageStore,
    refreshTick: Int,
    onChanged: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val player = remember { SavedPagePlayer(context) }
    var playingPageId by remember { mutableStateOf<String?>(null) }
    var paused by remember { mutableStateOf(false) }
    var expandedPageId by remember { mutableStateOf<String?>(null) }
    var showOriginal by remember { mutableStateOf(false) }
    var confirmClearAudio by remember { mutableStateOf(false) }
    var confirmClearPages by remember { mutableStateOf(false) }
    val pages = remember(bookId, refreshTick) { store.listPages(bookId) }
    val summary = remember(bookId, refreshTick) { store.getStorageSummary(bookId) }

    DisposableEffect(bookId) {
        player.onFinished = {
            playingPageId = null
            paused = false
        }
        onDispose { player.stop() }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "saved-header") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(summary.label(), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirmClearAudio = true }) { Text("Clear audio") }
                    OutlinedButton(onClick = { confirmClearPages = true }) { Text("Clear saved pages") }
                }
                HorizontalDivider()
            }
        }
        if (pages.isEmpty()) {
            item(key = "saved-empty") {
                Text("No saved pages for this book yet.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        items(pages, key = { it.pageId }) { page ->
            SavedPageCard(
                page = page,
                expanded = expandedPageId == page.pageId,
                showOriginal = showOriginal,
                playing = playingPageId == page.pageId && player.isPlaying,
                paused = playingPageId == page.pageId && paused,
                audioReady = store.audioFiles(bookId, page).let { files ->
                    files.isNotEmpty() && files.all { it.isFile }
                },
                onToggle = {
                    expandedPageId = if (expandedPageId == page.pageId) null else page.pageId
                },
                onToggleOriginal = { showOriginal = !showOriginal },
                onPlayPause = {
                    val files = store.audioFiles(bookId, page)
                    when {
                        playingPageId == page.pageId && player.isPlaying -> {
                            player.pause()
                            paused = true
                        }
                        playingPageId == page.pageId && paused -> {
                            player.resume()
                            paused = false
                        }
                        else -> {
                            player.play(files)
                            playingPageId = page.pageId
                            paused = false
                        }
                    }
                },
                onStop = {
                    player.stop()
                    playingPageId = null
                    paused = false
                },
                onDelete = {
                    if (playingPageId == page.pageId) {
                        player.stop()
                        playingPageId = null
                        paused = false
                    }
                    store.deletePage(bookId, page.pageId)
                    onChanged()
                },
            )
        }
    }

    if (confirmClearAudio) {
        AlertDialog(
            onDismissRequest = { confirmClearAudio = false },
            title = { Text("Clear audio for this book?") },
            text = { Text("Saved translations stay available. Speech files are removed.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        player.stop()
                        playingPageId = null
                        store.clearBookAudio(bookId)
                        confirmClearAudio = false
                        onChanged()
                    },
                ) { Text("Clear audio") }
            },
            dismissButton = { TextButton(onClick = { confirmClearAudio = false }) { Text("Cancel") } },
        )
    }
    if (confirmClearPages) {
        AlertDialog(
            onDismissRequest = { confirmClearPages = false },
            title = { Text("Clear saved pages for this book?") },
            text = { Text("This deletes the saved translations and audio for this book.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        player.stop()
                        playingPageId = null
                        store.clearBookPages(bookId)
                        confirmClearPages = false
                        onChanged()
                    },
                ) { Text("Clear pages") }
            },
            dismissButton = { TextButton(onClick = { confirmClearPages = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun SavedPageCard(
    page: SavedBookPage,
    expanded: Boolean,
    showOriginal: Boolean,
    playing: Boolean,
    paused: Boolean,
    audioReady: Boolean,
    onToggle: () -> Unit,
    onToggleOriginal: () -> Unit,
    onPlayPause: () -> Unit,
    onStop: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Page ${page.pageNumber}", fontWeight = FontWeight.SemiBold)
            Text(
                text = page.translatedText.replace('\n', ' ').take(140),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
            )
            Text(
                text = if (audioReady) {
                    "Audio ready · ${BookPageStore.formatBytes(page.totalAudioBytes)}"
                } else {
                    "Translation only"
                },
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall,
            )
            if (expanded) {
                HorizontalDivider()
                Text(page.translatedText)
                TextButton(onClick = onToggleOriginal) {
                    Text(if (showOriginal) "Hide original text" else "Show original text")
                }
                if (showOriginal) {
                    Text(page.sourceText, style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPlayPause, enabled = audioReady || playing || paused) {
                        Text(
                            when {
                                playing -> "Pause"
                                paused -> "Resume"
                                else -> "Play"
                            },
                        )
                    }
                    OutlinedButton(onClick = onStop) { Text("Stop") }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                }
            }
        }
    }
}
