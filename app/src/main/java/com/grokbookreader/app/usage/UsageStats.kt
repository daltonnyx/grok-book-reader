package com.grokbookreader.app.usage

import org.json.JSONArray
import org.json.JSONObject

object UsageStatsIds {
    const val UNASSIGNED = "__unassigned__"
    const val UNASSIGNED_TITLE = "No Book (Memory Off)"
}

data class BookUsageStats(
    val bookProfileId: String,
    val bookTitle: String,
    val translationInputTokens: Long = 0,
    val translationCachedTokens: Long = 0,
    val translationOutputTokens: Long = 0,
    val translationCostUsd: Double = 0.0,
    val memoryInputTokens: Long = 0,
    val memoryCachedTokens: Long = 0,
    val memoryOutputTokens: Long = 0,
    val memoryCostUsd: Double = 0.0,
    val ttsCharacters: Long = 0,
    val ttsCostUsd: Double = 0.0,
    val pagesRead: Int = 0,
    val updatedAtMs: Long = 0L,
) {
    val translationTokens: Long
        get() = translationInputTokens + translationCachedTokens + translationOutputTokens

    val memoryTokens: Long
        get() = memoryInputTokens + memoryCachedTokens + memoryOutputTokens

    val llmTokens: Long
        get() = translationTokens + memoryTokens

    val totalCostUsd: Double
        get() = translationCostUsd + memoryCostUsd + ttsCostUsd

    val isEmpty: Boolean
        get() = pagesRead == 0 &&
            llmTokens == 0L &&
            ttsCharacters == 0L &&
            totalCostUsd == 0.0
}

data class UsageStatsSnapshot(
    val books: List<BookUsageStats> = emptyList(),
) {
    fun grandTotal(): BookUsageStats = books.fold(
        BookUsageStats(bookProfileId = "__total__", bookTitle = "All books"),
    ) { total, book ->
        total.copy(
            translationInputTokens = total.translationInputTokens + book.translationInputTokens,
            translationCachedTokens = total.translationCachedTokens + book.translationCachedTokens,
            translationOutputTokens = total.translationOutputTokens + book.translationOutputTokens,
            translationCostUsd = total.translationCostUsd + book.translationCostUsd,
            memoryInputTokens = total.memoryInputTokens + book.memoryInputTokens,
            memoryCachedTokens = total.memoryCachedTokens + book.memoryCachedTokens,
            memoryOutputTokens = total.memoryOutputTokens + book.memoryOutputTokens,
            memoryCostUsd = total.memoryCostUsd + book.memoryCostUsd,
            ttsCharacters = total.ttsCharacters + book.ttsCharacters,
            ttsCostUsd = total.ttsCostUsd + book.ttsCostUsd,
            pagesRead = total.pagesRead + book.pagesRead,
            updatedAtMs = maxOf(total.updatedAtMs, book.updatedAtMs),
        )
    }

    fun sortedForDisplay(): List<BookUsageStats> =
        books.sortedWith(
            compareByDescending<BookUsageStats> { it.updatedAtMs }
                .thenByDescending { it.totalCostUsd }
                .thenBy { it.bookTitle.lowercase() },
        )
}

object UsageStatsJson {
    fun encode(snapshot: UsageStatsSnapshot): String {
        val books = JSONArray()
        snapshot.books.forEach { books.put(encodeBook(it)) }
        return JSONObject().put("books", books).toString()
    }

    fun decode(raw: String?): UsageStatsSnapshot {
        if (raw.isNullOrBlank()) return UsageStatsSnapshot()
        return runCatching {
            val root = JSONObject(raw)
            val array = root.optJSONArray("books") ?: JSONArray()
            val books = buildList {
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    decodeBook(item)?.let { add(it) }
                }
            }
            UsageStatsSnapshot(books)
        }.getOrDefault(UsageStatsSnapshot())
    }

    private fun encodeBook(book: BookUsageStats): JSONObject = JSONObject()
        .put("bookProfileId", book.bookProfileId)
        .put("bookTitle", book.bookTitle)
        .put("translationInputTokens", book.translationInputTokens)
        .put("translationCachedTokens", book.translationCachedTokens)
        .put("translationOutputTokens", book.translationOutputTokens)
        .put("translationCostUsd", book.translationCostUsd)
        .put("memoryInputTokens", book.memoryInputTokens)
        .put("memoryCachedTokens", book.memoryCachedTokens)
        .put("memoryOutputTokens", book.memoryOutputTokens)
        .put("memoryCostUsd", book.memoryCostUsd)
        .put("ttsCharacters", book.ttsCharacters)
        .put("ttsCostUsd", book.ttsCostUsd)
        .put("pagesRead", book.pagesRead)
        .put("updatedAtMs", book.updatedAtMs)

    private fun decodeBook(json: JSONObject): BookUsageStats? {
        val id = json.optString("bookProfileId").trim()
        if (id.isBlank()) return null
        val title = json.optString("bookTitle").trim().ifBlank {
            if (id == UsageStatsIds.UNASSIGNED) UsageStatsIds.UNASSIGNED_TITLE else id
        }
        return BookUsageStats(
            bookProfileId = id,
            bookTitle = title,
            translationInputTokens = json.optLong("translationInputTokens", 0L).coerceAtLeast(0L),
            translationCachedTokens = json.optLong("translationCachedTokens", 0L).coerceAtLeast(0L),
            translationOutputTokens = json.optLong("translationOutputTokens", 0L).coerceAtLeast(0L),
            translationCostUsd = json.optDouble("translationCostUsd", 0.0).coerceAtLeast(0.0),
            memoryInputTokens = json.optLong("memoryInputTokens", 0L).coerceAtLeast(0L),
            memoryCachedTokens = json.optLong("memoryCachedTokens", 0L).coerceAtLeast(0L),
            memoryOutputTokens = json.optLong("memoryOutputTokens", 0L).coerceAtLeast(0L),
            memoryCostUsd = json.optDouble("memoryCostUsd", 0.0).coerceAtLeast(0.0),
            ttsCharacters = json.optLong("ttsCharacters", 0L).coerceAtLeast(0L),
            ttsCostUsd = json.optDouble("ttsCostUsd", 0.0).coerceAtLeast(0.0),
            pagesRead = json.optInt("pagesRead", 0).coerceAtLeast(0),
            updatedAtMs = json.optLong("updatedAtMs", 0L),
        )
    }
}
