package com.grokbookreader.app.usage

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

interface UsageStatsPersistence {
    fun read(): String?
    fun write(json: String)
}

class InMemoryUsageStatsPersistence(
    initial: String? = null,
) : UsageStatsPersistence {
    private var stored: String? = initial

    override fun read(): String? = stored

    override fun write(json: String) {
        stored = json
    }
}

class SharedPreferencesUsageStatsPersistence(context: Context) : UsageStatsPersistence {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(KEY_SNAPSHOT, null)

    override fun write(json: String) {
        prefs.edit().putString(KEY_SNAPSHOT, json).apply()
    }

    companion object {
        private const val PREFS = "grok_usage_stats"
        private const val KEY_SNAPSHOT = "snapshot_json"
    }
}

class UsageStatsRepository(
    private val persistence: UsageStatsPersistence,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val _snapshot = MutableStateFlow(UsageStatsJson.decode(persistence.read()))
    val snapshot: StateFlow<UsageStatsSnapshot> = _snapshot.asStateFlow()

    fun current(): UsageStatsSnapshot = _snapshot.value

    @Synchronized
    fun recordTranslation(
        bookProfileId: String?,
        bookTitle: String?,
        model: String,
        usage: TokenUsage,
    ) {
        updateBook(bookProfileId, bookTitle) { current ->
            current.copy(
                translationInputTokens = current.translationInputTokens + usage.inputTokens,
                translationCachedTokens = current.translationCachedTokens + usage.cachedTokens,
                translationOutputTokens = current.translationOutputTokens + usage.outputTokens,
                translationCostUsd = current.translationCostUsd + XaiPricing.llmCostUsd(
                    model = model,
                    inputTokens = usage.inputTokens,
                    cachedTokens = usage.cachedTokens,
                    outputTokens = usage.outputTokens,
                ),
            )
        }
    }

    @Synchronized
    fun recordMemory(
        bookProfileId: String?,
        bookTitle: String?,
        model: String,
        usage: TokenUsage,
    ) {
        updateBook(bookProfileId, bookTitle) { current ->
            current.copy(
                memoryInputTokens = current.memoryInputTokens + usage.inputTokens,
                memoryCachedTokens = current.memoryCachedTokens + usage.cachedTokens,
                memoryOutputTokens = current.memoryOutputTokens + usage.outputTokens,
                memoryCostUsd = current.memoryCostUsd + XaiPricing.llmCostUsd(
                    model = model,
                    inputTokens = usage.inputTokens,
                    cachedTokens = usage.cachedTokens,
                    outputTokens = usage.outputTokens,
                ),
            )
        }
    }

    @Synchronized
    fun recordTts(bookProfileId: String?, bookTitle: String?, characters: Int) {
        val count = characters.coerceAtLeast(0)
        if (count == 0) return
        updateBook(bookProfileId, bookTitle) { current ->
            current.copy(
                ttsCharacters = current.ttsCharacters + count,
                ttsCostUsd = current.ttsCostUsd + XaiPricing.ttsCostUsd(count.toLong()),
            )
        }
    }

    @Synchronized
    fun recordPageRead(bookProfileId: String?, bookTitle: String?) {
        updateBook(bookProfileId, bookTitle) { current ->
            current.copy(pagesRead = current.pagesRead + 1)
        }
    }

    @Synchronized
    fun resetBook(bookProfileId: String) {
        val remaining = _snapshot.value.books.filterNot { it.bookProfileId == bookProfileId }
        publish(UsageStatsSnapshot(remaining))
    }

    @Synchronized
    fun resetAll() {
        publish(UsageStatsSnapshot())
    }

    private fun updateBook(
        bookProfileId: String?,
        bookTitle: String?,
        transform: (BookUsageStats) -> BookUsageStats,
    ) {
        val id = bookProfileId?.trim().orEmpty().ifBlank { UsageStatsIds.UNASSIGNED }
        val title = resolvedTitle(id, bookTitle)
        val books = _snapshot.value.books.toMutableList()
        val index = books.indexOfFirst { it.bookProfileId == id }
        val current = if (index >= 0) {
            books[index]
        } else {
            BookUsageStats(bookProfileId = id, bookTitle = title)
        }
        val next = transform(current).copy(
            bookProfileId = id,
            bookTitle = title,
            updatedAtMs = clock(),
        )
        if (index >= 0) {
            books[index] = next
        } else {
            books += next
        }
        publish(UsageStatsSnapshot(books))
    }

    private fun resolvedTitle(id: String, bookTitle: String?): String {
        if (id == UsageStatsIds.UNASSIGNED) return UsageStatsIds.UNASSIGNED_TITLE
        return bookTitle?.trim().orEmpty().ifBlank { id }
    }

    private fun publish(snapshot: UsageStatsSnapshot) {
        persistence.write(UsageStatsJson.encode(snapshot))
        _snapshot.value = snapshot
    }
}
