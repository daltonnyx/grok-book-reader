package com.grokbookreader.app.comic

import java.util.Locale

/**
 * v62: keeps each comic translation on the box whose OCR text it belongs to.
 * Speech bubbles are sent as b1.. and sound effects / "FX:" notes as f1.., and the model echoes
 * a short source snippet. Results are matched by id only, then checked against the echoed source.
 */
object ComicBubbleMatch {
    const val SNIPPET_CHARS = 24
    const val PROMPT_RULE =
        "Ids are b1.. for speech bubbles and f1.. for sound effects or FX notes. Copy each id exactly, " +
        "and set \"src\" to the first few words of that item's own text. Never swap translations between ids. "

    /** Numeric part of b3 / f2 / 3, or null. */
    fun numericId(raw: String): Int? {
        val t = raw.trim().lowercase(Locale.ROOT)
        val digits = t.removePrefix("b").removePrefix("f")
        return digits.toIntOrNull()
    }

    /** Resolves a returned label to the local bubble id. Prefixed labels use the separate ranges. */
    fun resolveLabel(raw: String, bubbles: List<ComicBubble>): Int? {
        val t = raw.trim().lowercase(Locale.ROOT).removeSurrounding("\"")
        val labels = labels(bubbles)
        labels.entries.firstOrNull { it.value == t }?.let { return it.key }
        if (t.all { it.isDigit() }) {
            val n = t.toIntOrNull() ?: return null
            return bubbles.firstOrNull { it.id == n }?.id
        }
        return null
    }

    data class Item(
        val id: Int,
        val translation: String,
        val echo: String = "",
        val speaker: ComicBubbleSpeaker? = null,
    )

    data class Outcome(
        val translations: Map<Int, String>,
        val speakers: Map<Int, ComicBubbleSpeaker>,
        val notes: List<String>,
    )

    fun isFx(text: String, bounds: ComicRect? = null): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (Regex("""^(FX|SFX)\b[:\s]*""", RegexOption.IGNORE_CASE).containsMatchIn(t)) return true
        val letters = t.filter { it.isLetter() }
        if (letters.isEmpty() || letters.length > 6) return false
        val katakana = letters.all { Character.UnicodeBlock.of(it) == Character.UnicodeBlock.KATAKANA }
        if (katakana) return true
        val cjk = letters.all { ComicTextOrientation.isCjk(it) }
        val vertical = bounds != null && bounds.height > bounds.width * 1.6f
        return cjk && vertical
    }

    /** Label sent to the model: b1.. for speech, f1.. for FX, numbered separately in reading order. */
    fun labels(bubbles: List<ComicBubble>): Map<Int, String> {
        var b = 0
        var f = 0
        val out = LinkedHashMap<Int, String>()
        bubbles.forEach { bubble ->
            out[bubble.id] = if (isFx(bubble.sourceText, bubble.boundsPx)) "f" + (++f) else "b" + (++b)
        }
        return out
    }

    fun normalize(text: String): String =
        text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /** Similarity of an echoed snippet to an OCR text, 0..1. Snippets may be prefixes. */
    fun similarity(echo: String, ocr: String): Double {
        val e = normalize(echo)
        val o = normalize(ocr)
        if (e.isEmpty() || o.isEmpty()) return 0.0
        if (e == o) return 1.0
        if (o.startsWith(e) || e.startsWith(o)) {
            // A snippet is a prefix of its own text; length difference alone must not lower the score.
            // Very short prefixes ("what") stay weak so "WHAT?!" is not confused with "WHAT'S...".
            val shorter = minOf(e.length, o.length)
            return if (shorter >= 8) 0.95 else 0.5 + 0.05 * shorter
        }
        val dist = levenshtein(e, o.take(maxOf(e.length, 1) + 4))
        return (1.0 - dist.toDouble() / maxOf(e.length, o.length)).coerceIn(0.0, 1.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            for (j in prev.indices) prev[j] = cur[j]
        }
        return prev[b.length]
    }

    /**
     * Places returned items on boxes. [items] are already resolved to local ids by label.
     * Items with an echo that fits another box clearly better are moved there.
     * Never maps by position. Boxes without an item stay untranslated.
     */
    fun reconcile(bubbles: List<ComicBubble>, items: List<Item>): Outcome {
        val notes = mutableListOf<String>()
        val byId = bubbles.associateBy { it.id }
        val label = labels(bubbles)
        val placed = LinkedHashMap<Int, Item>()

        fun fxOf(id: Int) = byId[id]?.let { isFx(it.sourceText) } ?: false

        // Decide target for each item.
        val decided = items.mapNotNull { item ->
            if (item.translation.isBlank()) return@mapNotNull null
            val claimed = byId[item.id]
            if (item.echo.isBlank() || claimed == null) {
                if (claimed == null) {
                    notes += "dropped item with unknown id " + item.id
                    return@mapNotNull null
                }
                return@mapNotNull item to item.id
            }
            val own = similarity(item.echo, claimed.sourceText)
            val best = bubbles.maxByOrNull { similarity(item.echo, it.sourceText) }!!
            val bestScore = similarity(item.echo, best.sourceText)
            if (best.id != claimed.id && bestScore >= 0.75 && bestScore - own >= 0.25) {
                notes += "moved translation from " + label[claimed.id] + " to " + label[best.id] +
                    " (echo \"" + item.echo.take(SNIPPET_CHARS) + "\")"
                item to best.id
            } else {
                item to claimed.id
            }
        }

        // Resolve collisions: the item whose echo fits the box best keeps it; others go to their best free box.
        decided.groupBy { it.second }.forEach { (target, group) ->
            if (group.size == 1) {
                placed[target] = group[0].first
                return@forEach
            }
            val ranked = group.sortedByDescending { similarity(it.first.echo, byId[target]?.sourceText.orEmpty()) }
            placed[target] = ranked[0].first
            ranked.drop(1).forEach { (item, _) ->
                val free = bubbles.filter { it.id !in placed.keys && decided.none { d -> d.second == it.id } }
                    .maxByOrNull { similarity(item.echo, it.sourceText) }
                if (free != null && item.echo.isNotBlank() && similarity(item.echo, free.sourceText) >= 0.75) {
                    placed[free.id] = item
                    notes += "moved duplicate-id translation to " + label[free.id]
                } else {
                    notes += "dropped duplicate translation for " + label[target]
                }
            }
        }

        val missing = bubbles.filter { it.id !in placed.keys }
        if (missing.isNotEmpty() && items.isNotEmpty()) {
            notes += "no translation for " + missing.joinToString(", ") { label[it.id].orEmpty() } + "; original text kept"
        }
        return Outcome(
            translations = placed.mapValues { it.value.translation },
            speakers = placed.mapNotNull { (id, item) -> item.speaker?.let { id to it } }.toMap(),
            notes = notes,
        )
    }
}
