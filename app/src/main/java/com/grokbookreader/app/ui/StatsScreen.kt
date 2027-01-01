package com.grokbookreader.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.errors.ErrorLogEntry
import com.grokbookreader.app.errors.ErrorLogFilter
import com.grokbookreader.app.errors.ErrorLogRepository
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.usage.BookUsageStats
import com.grokbookreader.app.usage.UsageStatsIds
import com.grokbookreader.app.usage.UsageStatsRepository
import java.util.Locale

private enum class StatsPane { USAGE, ERRORS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    usageStatsRepository: UsageStatsRepository,
    bookMemoryRepository: BookMemoryRepository,
    errorLogRepository: ErrorLogRepository,
) {
    val logs by errorLogRepository.entries.collectAsStateWithLifecycle()
    var pane by remember { mutableStateOf(StatsPane.USAGE) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Stats", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(
                selected = pane == StatsPane.USAGE,
                onClick = { pane = StatsPane.USAGE },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                label = { Text("Usage", maxLines = 1) },
            )
            SegmentedButton(
                selected = pane == StatsPane.ERRORS,
                onClick = { pane = StatsPane.ERRORS },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                label = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Error Logs", maxLines = 1)
                        if (logs.isNotEmpty()) {
                            Badge { Text(logs.size.toString()) }
                        }
                    }
                },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (pane == StatsPane.USAGE) {
                UsagePane(usageStatsRepository, bookMemoryRepository)
            } else {
                ErrorLogsPane(errorLogRepository, logs)
            }
        }
    }
}

@Composable
private fun UsagePane(
    usageStatsRepository: UsageStatsRepository,
    bookMemoryRepository: BookMemoryRepository,
) {
    val stats by usageStatsRepository.snapshot.collectAsStateWithLifecycle()
    val books by bookMemoryRepository.snapshot.collectAsStateWithLifecycle()
    val titles = books.profiles.associate { it.id to it.title }
    val total = stats.grandTotal()
    var confirmResetAll by remember { mutableStateOf(false) }
    var pendingResetId by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Latest comic page timing", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(com.grokbookreader.app.comic.ComicPageTiming.latest)
        Text(
            "Estimated API-equivalent cost from real xAI token and TTS character usage. OAuth subscription usage is shown with the same API price estimates.",
            style = MaterialTheme.typography.bodyMedium,
        )

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Grand total", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(formatUsd(total.totalCostUsd), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("${formatCount(total.pagesRead.toLong())} pages read")
                Text("${formatCount(total.llmTokens)} LLM tokens (input + cached + output)")
                Text("${formatCount(total.ttsCharacters)} TTS characters")
            }
        }

        OutlinedButton(
            onClick = { confirmResetAll = true },
            modifier = Modifier.fillMaxWidth(),
            enabled = stats.books.isNotEmpty(),
        ) {
            Text("Reset All Stats")
        }

        if (stats.books.isEmpty()) {
            Text("No usage recorded yet. Read a page to start tracking translation, Book Memory, and TTS cost.")
        }

        stats.sortedForDisplay().forEach { book ->
            val title = when {
                book.bookProfileId == UsageStatsIds.UNASSIGNED -> UsageStatsIds.UNASSIGNED_TITLE
                else -> titles[book.bookProfileId] ?: book.bookTitle
            }
            BookStatsCard(
                title = title,
                stats = book,
                onReset = { pendingResetId = book.bookProfileId },
            )
        }
    }

    if (confirmResetAll) {
        AlertDialog(
            onDismissRequest = { confirmResetAll = false },
            title = { Text("Reset all stats?") },
            text = { Text("This clears usage and cost totals for every book.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        usageStatsRepository.resetAll()
                        confirmResetAll = false
                    },
                ) { Text("Reset all") }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAll = false }) { Text("Cancel") }
            },
        )
    }

    val resetId = pendingResetId
    if (resetId != null) {
        val resetTitle = if (resetId == UsageStatsIds.UNASSIGNED) {
            UsageStatsIds.UNASSIGNED_TITLE
        } else {
            titles[resetId] ?: stats.books.firstOrNull { it.bookProfileId == resetId }?.bookTitle ?: resetId
        }
        AlertDialog(
            onDismissRequest = { pendingResetId = null },
            title = { Text("Reset stats for $resetTitle?") },
            text = { Text("This clears usage and cost totals for this book only.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        usageStatsRepository.resetBook(resetId)
                        pendingResetId = null
                    },
                ) { Text("Reset") }
            },
            dismissButton = {
                TextButton(onClick = { pendingResetId = null }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun BookStatsCard(
    title: String,
    stats: BookUsageStats,
    onReset: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold)
                    Text("${formatCount(stats.pagesRead.toLong())} pages · ${formatUsd(stats.totalCostUsd)}")
                }
                IconButton(onClick = onReset) {
                    Icon(Icons.Default.RestartAlt, contentDescription = "Reset stats for $title")
                }
            }
            Text(
                "Translation · ${formatCount(stats.translationTokens)} tokens · ${formatUsd(stats.translationCostUsd)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "Book Memory · ${formatCount(stats.memoryTokens)} tokens · ${formatUsd(stats.memoryCostUsd)}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "TTS · ${formatCount(stats.ttsCharacters)} chars · ${formatUsd(stats.ttsCostUsd)}",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun ErrorLogsPane(
    repository: ErrorLogRepository,
    logs: List<ErrorLogEntry>,
) {
    val context = LocalContext.current
    var filter by remember { mutableStateOf(ErrorLogFilter.ALL) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val visible = logs.filter { it.matches(filter) }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ErrorLogFilter.entries.forEach { item ->
                FilterChip(
                    selected = filter == item,
                    onClick = { filter = item },
                    label = { Text(item.label(), maxLines = 1) },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    copyText(context, repository.formatForClipboard())
                    Toast.makeText(context, "Copied error logs", Toast.LENGTH_SHORT).show()
                },
                enabled = logs.isNotEmpty(),
            ) { Text("Copy all") }
            OutlinedButton(onClick = { confirmClear = true }, enabled = logs.isNotEmpty()) { Text("Clear") }
        }
        if (visible.isEmpty()) {
            Text("No errors recorded yet.")
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible, key = { it.id }) { entry ->
                    ErrorLogCard(
                        entry = entry,
                        expanded = expandedId == entry.id,
                        onToggle = { expandedId = if (expandedId == entry.id) null else entry.id },
                        onCopy = {
                            copyText(context, repository.formatEntry(entry))
                            Toast.makeText(context, "Copied error", Toast.LENGTH_SHORT).show()
                        },
                    )
                }
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear error logs?") },
            text = { Text("This removes every saved error log from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    repository.clear()
                    confirmClear = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ErrorLogCard(
    entry: ErrorLogEntry,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.source.label(), fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                Text(entry.statusLabel(), fontWeight = FontWeight.SemiBold)
                Text(
                    ErrorLogRepository.formatTimestamp(entry.timestampMs),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(entry.message)
            TextButton(onClick = onToggle) { Text(if (expanded) "Hide details" else "Show details") }
            if (expanded) {
                if (entry.endpoint.isNotBlank()) Text(entry.endpoint, style = MaterialTheme.typography.bodySmall)
                if (entry.bookTitle.isNotBlank()) Text("Book: ${entry.bookTitle}", style = MaterialTheme.typography.bodySmall)
                SelectionContainer {
                    Text(
                        text = entry.rawBody.ifBlank { entry.message },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp)
                            .verticalScroll(rememberScrollState()),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                OutlinedButton(onClick = onCopy) { Text("Copy") }
            }
        }
    }
}

private fun ErrorLogFilter.label(): String = when (this) {
    ErrorLogFilter.ALL -> "All"
    ErrorLogFilter.TRANSLATION -> "Translation"
    ErrorLogFilter.TTS -> "TTS"
    ErrorLogFilter.BOOK_MEMORY -> "Book Memory"
    ErrorLogFilter.AUTH -> "Auth"
    ErrorLogFilter.OTHER -> "Other"
}

private fun com.grokbookreader.app.errors.ErrorLogSource.label(): String = when (this) {
    com.grokbookreader.app.errors.ErrorLogSource.TRANSLATION -> "Translation"
    com.grokbookreader.app.errors.ErrorLogSource.TTS -> "TTS"
    com.grokbookreader.app.errors.ErrorLogSource.BOOK_MEMORY -> "Book Memory"
    com.grokbookreader.app.errors.ErrorLogSource.GLOSSARY_REWRITE -> "Rewrite"
    com.grokbookreader.app.errors.ErrorLogSource.AUTH -> "Auth"
    com.grokbookreader.app.errors.ErrorLogSource.CAPTURE_PLAYBACK -> "Capture"
    com.grokbookreader.app.errors.ErrorLogSource.OTHER -> "Other"
}

private fun copyText(context: android.content.Context, text: String) {
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("Grok Book Reader error", text))
}

private fun formatUsd(value: Double): String = "$" + String.format(Locale.US, "%.4f", value)

private fun formatCount(value: Long): String = String.format(Locale.US, "%,d", value)
