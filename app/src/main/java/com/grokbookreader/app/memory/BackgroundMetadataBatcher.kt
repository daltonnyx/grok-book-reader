package com.grokbookreader.app.memory

import com.grokbookreader.app.util.LanguageCatalog
import java.util.Locale

/** v73: unified low-priority, source-only background metadata & book-memory batcher for comic and book/novel modes. */
data class BackgroundPageEntry(
    val bookId: String,
    val sourceText: String,
    val isComic: Boolean,
)

data class BackgroundBatch(
    val bookId: String,
    val pages: List<BackgroundPageEntry>,
) {
    fun combinedSource(maxChars: Int = BackgroundMetadataBatcher.MAX_BATCH_SOURCE_CHARS): String {
        val joined = pages.mapIndexed { idx, p ->
            "[Page " + (idx + 1) + "]\n" + p.sourceText.trim()
        }.joinToString("\n\n")
        return if (joined.length <= maxChars) joined else joined.takeLast(maxChars)
    }
}

class BackgroundMetadataBatcher(
    private val batchSize: () -> Int = { DEFAULT_BATCH_SIZE },
) {
    private val pending = LinkedHashMap<String, MutableList<BackgroundPageEntry>>()

    @Synchronized
    fun enqueue(entry: BackgroundPageEntry): BackgroundBatch? {
        val clean = entry.sourceText.trim()
        if (clean.isEmpty() || entry.bookId.isBlank()) return null
        val list = pending.getOrPut(entry.bookId) { mutableListOf() }
        list += entry.copy(sourceText = clean)
        val target = batchSize().coerceIn(1, 10)
        if (list.size >= target) {
            pending.remove(entry.bookId)
            return BackgroundBatch(entry.bookId, list.toList())
        }
        return null
    }

    /** Flushes any queued pages for [bookId] (e.g. on chapter/book change or app idle). */
    @Synchronized
    fun flush(bookId: String? = null): List<BackgroundBatch> {
        if (bookId != null) {
            val list = pending.remove(bookId) ?: return emptyList()
            return if (list.isEmpty()) emptyList() else listOf(BackgroundBatch(bookId, list.toList()))
        }
        val out = pending.entries.mapNotNull { (id, list) ->
            if (list.isEmpty()) null else BackgroundBatch(id, list.toList())
        }
        pending.clear()
        return out
    }

    @Synchronized
    fun pendingCount(bookId: String): Int = pending[bookId]?.size ?: 0

    companion object {
        const val DEFAULT_BATCH_SIZE = 3
        const val MAX_BATCH_SOURCE_CHARS = 3600

        fun buildSystemPrompt(sourceLanguage: String, targetLanguage: String): String {
            val src = LanguageCatalog.languageName(sourceLanguage)
            val tgt = LanguageCatalog.languageName(targetLanguage)
            return "You maintain compact book metadata for translating $src to $tgt. " +
                "Return strict JSON only with keys: " +
                "\"ops\" (character/relationship graph ops: add_node, add_alias, set_target_name, set_edge, merge_nodes, set_appearance), " +
                "\"scene\" ({\"setting\":\"few words\",\"mood\":\"tense|playful|romantic|formal|sad|calm|action\",\"formality\":\"formal|neutral|casual|intimate|hostile\",\"shift\":false}), " +
                "\"glossaryUpdates\" ([{\"sourceTerm\":\"...\",\"targetTerm\":\"...\"}]), " +
                "targetTerm must be the translation or rendering in the TARGET language, written as a native reader of that language would see it. Translate titles, honorifics, ranks, factions, and places; render personal names according to the target-language convention (for example Sino-Vietnamese for Chinese names translated into Vietnamese). Never copy the source term into targetTerm unchanged unless the target language genuinely keeps that term unchanged. " +
                "\"rollingSummary\" (2-3 concise sentences). " +
                CharacterGraphOps.opsPromptInstruction() + " " +
                "Use ONLY the provided source text; never invent nicknames; omit unchanged fields."
        }

        /** Compact source-only user prompt: only the active subgraph + newly read source pages (never full memory or translations). */
        fun buildUserPrompt(
            batch: BackgroundBatch,
            graph: CharacterGraph,
            sourceLanguage: String,
            targetLanguage: String,
        ): String {
            val combined = batch.combinedSource()
            val subgraph = CharacterGraphPrompt.selectSubgraph(graph, combined, maxRecentCast = 4)
            val subText = CharacterGraphPrompt.formatSubgraph(subgraph, includeAppearance = false)
            return buildString {
                append("Source: ").append(LanguageCatalog.languageName(sourceLanguage))
                append(" -> Target: ").append(LanguageCatalog.languageName(targetLanguage)).append("\n")
                if (subText.isNotBlank()) {
                    append("\nCurrent subgraph:\n").append(subText).append("\n")
                }
                append("\nNew source pages (").append(batch.pages.size).append("):\n")
                append(combined)
            }
        }
    }
}