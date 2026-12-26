package com.grokbookreader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.usage.BookUsageStats
import com.grokbookreader.app.usage.UsageStatsIds
import com.grokbookreader.app.usage.UsageStatsRepository
import java.util.Locale

@Composable
fun StatsScreen(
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
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Stats", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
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

private fun formatUsd(value: Double): String = "$" + String.format(Locale.US, "%.4f", value)

private fun formatCount(value: Long): String = String.format(Locale.US, "%,d", value)
