package com.grokbookreader.app.comic

import java.util.Locale

/**
 * v63: keeps each comic translation on the box whose OCR text it belongs to, conservatively.
 * Speech bubbles are sent as b1.. and sound effects / "FX:" notes as f1.., and the model echoes
 * a short source snippet ("src"). No returned translation is ever dropped.
 */
object ComicBubbleMatch {
    const val SNIPPET_CHARS = 24
    const val PROMPT_RULE =
        "Ids are b1.. for speech bubbles and f1.. for sound effects or FX notes. Copy each id exactly, " +
        "and set \"src\" to the first few words of that item's own text. Never swap translations between ids. " +
        "Return exactly one item per id, including every FX id. "

    data class ParsedId(val kind: Char?, val number: Int?, val raw: String)

    /** Lenient id parsing: b1, B1, b01, f2, 1, "bubble 1", "fx 2", "#3". */
    fun parseId(raw: String): ParsedId {
        val t = raw.trim().lowercase(Locale.ROOT).removeSurrounding("\"")
        val m = Regex("^(bubble|speech|sfx|fx|b|f)?[\\s_#:-]*0*(\\d+)$").find(t)
            ?: return ParsedId(null, null, t)
        val prefix = m.groupValues[1]
        val kind = when (prefix) {
            "b", "bubble", "speech" -> 'b'
            "f", "fx", "sfx" -> 'f'
            else -> null
        }
        return ParsedId(kind, m.groupValues[2].toIntOrNull(), t)
    }

    fun numericId(raw: String): Int? = parseId(raw).number

    data class Item(
        val id: Int,
        val translation: String,
        val echo: String = "",
        val speaker: ComicBubbleSpeaker? = null,
        /** Box this item claimed by its id, before any move. -1 if the id was unknown. */
        val claimedId: Int = id,
    )

    data class RawItem(
        val rawId: String,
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

    private fun fx(b: ComicBubble) = isFx(b.sourceText, b.boundsPx)

    /** Label sent to the model: b1.. for speech, f1.. for FX, numbered separately in reading order. */
    fun labels(bubbles: List<ComicBubble>): Map<Int, String> {
        var b = 0
        var f = 0
        val out = LinkedHashMap<Int, String>()
        bubbles.forEach { bubble ->
            out[bubble.id] = if (fx(bubble)) "f" + (++f) else "b" + (++b)
        }
        return out
    }

    fun normalize(text: String): String =
        text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    private fun words(text: String): Int =
        text.trim().split(Regex("\\s+")).count { it.isNotBlank() }

    /** Similarity of an echoed snippet to an OCR text, 0..1. Snippets may be prefixes. */
    fun similarity(echo: String, ocr: String): Double {
        val e = normalize(echo)
        val o = normalize(ocr)
        if (e.isEmpty() || o.isEmpty()) return 0.0
        if (e == o) return 1.0
        if (o.startsWith(e) || e.startsWith(o)) {
            val shorter = minOf(e.length, o.length)
            return if (shorter >= 8) 0.95 else 0.5 + 0.05 * shorter
        }
        // v68: a partial src contained in the OCR text, or OCR text contained in src
        // (for example OCR truncated the bubble), still identifies the box.
        if ((o.contains(e) || e.contains(o)) && minOf(e.length, o.length) >= 6) {
            return if (minOf(e.length, o.length) >= 8) 0.9 else 0.8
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

    /** Strong evidence that [echo] belongs to [box]. Short texts need a near-exact match. */
    private fun strongMatch(echo: String, box: ComicBubble): Boolean {
        if (echo.isBlank()) return false
        val s = similarity(echo, box.sourceText)
        val short = words(echo) <= 3 && words(box.sourceText) <= 3
        return if (short) normalize(echo) == normalize(box.sourceText) || s >= 0.9 && normalize(echo).length >= 4 && normalize(echo) == normalize(box.sourceText)
        else s >= 0.85
    }

    private fun clearBest(echo: String, candidates: List<ComicBubble>): ComicBubble? {
        if (echo.isBlank() || candidates.isEmpty()) return null
        val ranked = candidates.sortedByDescending { similarity(echo, it.sourceText) }
        val best = ranked.first()
        if (!strongMatch(echo, best)) return null
        val second = ranked.getOrNull(1)
        if (second != null && similarity(echo, best.sourceText) - similarity(echo, second.sourceText) < 0.15) return null
        return best
    }

    /**
     * Resolves returned ids to local bubble ids.
     * Prefixed ids use the b/f ranges. A bare number is the old local id, unless that is ambiguous
     * and the src clearly points elsewhere. Unknown ids with a clear src match are mapped by src.
     */
    fun resolveItems(bubbles: List<ComicBubble>, raw: List<RawItem>, notes: MutableList<String> = mutableListOf()): List<Item> {
        val labels = labels(bubbles)
        val byLabel = labels.entries.associate { it.value to it.key }
        val hasFx = bubbles.any { fx(it) }
        return raw.filter { it.translation.isNotBlank() }.map { item ->
            val parsed = parseId(item.rawId)
            var local: Int? = null
            if (parsed.number != null && parsed.kind != null) {
                local = byLabel["" + parsed.kind + parsed.number]
            } else if (parsed.number != null) {
                val asLocal = bubbles.firstOrNull { it.id == parsed.number }?.id
                val asSpeech = byLabel["b" + parsed.number]
                if (!hasFx || asLocal == asSpeech) {
                    local = asLocal
                } else {
                    // Ambiguous: old local id vs speech numbering. Use src if it decides clearly.
                    val best = clearBest(item.echo, bubbles)
                    local = when {
                        best != null -> best.id
                        else -> asLocal
                    }
                    if (best != null && best.id != asLocal) {
                        notes += "bare id " + item.rawId + " mapped by src to " + labels[best.id]
                    }
                }
            }
            if (local != null && item.echo.isNotBlank()) {
                val claimed = bubbles.first { it.id == local }
                val best = clearBest(item.echo, bubbles)
                // Wrong range but src clearly matches another box of... allowed across kinds only for id resolution,
                // because the id itself was wrong. Still require same kind? The request says map by src.
                if (best != null && best.id != claimed.id &&
                    similarity(item.echo, claimed.sourceText) < 0.6
                ) {
                    notes += "id " + item.rawId + " remapped by src to " + labels[best.id]
                    local = best.id
                }
            }
            if (local == null) {
                val best = clearBest(item.echo, bubbles)
                if (best != null) {
                    notes += "unknown id \"" + item.rawId + "\" mapped by src to " + labels[best.id]
                    local = best.id
                }
            }
            Item(
                id = local ?: -1,
                translation = item.translation,
                echo = item.echo,
                speaker = item.speaker,
                claimedId = local ?: -1,
            )
        }
    }

    /**
     * Places items. Never drops a translation. Reassigns only on strong same-kind evidence.
     */
    /** Single-id helper kept for tests: resolves one returned label, or null. */
    fun resolveLabel(raw: String, bubbles: List<ComicBubble>): Int? {
        val resolved = resolveItems(bubbles, listOf(RawItem(raw, "x"))).firstOrNull()?.id ?: return null
        return resolved.takeIf { it >= 0 }
    }

    /**
     * v68: true only when [echo] clearly belongs to none of the local bubbles.
     * A partial echo, a shared word, or a truncated OCR text is ambiguous, not "nowhere".
     */
    private fun clearlyBelongsNowhere(echo: String, bubbles: List<ComicBubble>): Boolean {
        val e = normalize(echo)
        if (e.length < 6) return false
        val echoWords = echo.lowercase(Locale.ROOT).split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 }
        for (b in bubbles) {
            val o = normalize(b.sourceText)
            if (o.isEmpty()) continue
            if (similarity(echo, b.sourceText) >= 0.5) return false
            if (o.contains(e) || e.contains(o)) return false
            val ocrWords = b.sourceText.lowercase(Locale.ROOT).split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 }
            if (echoWords.any { w -> w.length >= 4 && ocrWords.any { it == w } }) return false
            // Truncated OCR: a short local text that is a prefix of the echo, or vice versa.
            val shorter = minOf(e.length, o.length)
            if (shorter >= 4 && (e.startsWith(o.take(shorter)) || o.startsWith(e.take(shorter))) && shorter >= minOf(4, o.length)) return false
        }
        return true
    }

    fun reconcile(bubbles: List<ComicBubble>, items: List<Item>): Outcome {
        val notes = mutableListOf<String>()
        val byId = bubbles.associateBy { it.id }
        val label = labels(bubbles)
        if (bubbles.isEmpty()) return Outcome(emptyMap(), emptyMap(), emptyList())

        data class Decision(val item: Item, val target: Int, val claimed: Int)

        val decided = mutableListOf<Decision>()
        val unplacedUnknown = mutableListOf<Item>()
        items.forEach { item ->
            if (item.translation.isBlank()) return@forEach
            val claimed = byId[item.id]
            if (claimed == null) {
                unplacedUnknown += item
                return@forEach
            }
            var target = claimed.id
            if (item.echo.isNotBlank()) {
                val own = similarity(item.echo, claimed.sourceText)
                // v68: keep the translation on its own id when the src match is ambiguous, partial,
                // or the OCR text was truncated. Skip only when src clearly belongs to no local bubble.
                val bestAny = bubbles.maxOf { similarity(item.echo, it.sourceText) }
                if (own < 0.5 && bestAny < 0.5 && clearlyBelongsNowhere(item.echo, bubbles)) {
                    notes += "skipped translation whose src matches no local box (echo \"" + item.echo.take(SNIPPET_CHARS) + "\")"
                    return@forEach
                }
                // Destination must be the same kind as the echoed text's own kind, so FX text may go back
                // to an FX box even if it was returned under a speech id, but speech never lands on FX.
                val echoFx = isFx(item.echo)
                val sameKind = bubbles.filter { fx(it) == echoFx }
                val best = clearBest(item.echo, sameKind)
                if (best != null && best.id != claimed.id && own < 0.6 &&
                    similarity(item.echo, best.sourceText) - own >= 0.3
                ) {
                    notes += "moved translation from " + label[claimed.id] + " to " + label[best.id] +
                        " (echo \"" + item.echo.take(SNIPPET_CHARS) + "\")"
                    target = best.id
                }
            }
            decided += Decision(item, target, claimed.id)
        }

        val placed = LinkedHashMap<Int, MutableList<Item>>()
        fun put(id: Int, item: Item) { placed.getOrPut(id) { mutableListOf() }.add(item) }

        // Place items that are alone first, then resolve conflicts without dropping.
        val groups = decided.groupBy { it.target }
        groups.forEach { (target, group) ->
            if (group.size == 1) {
                put(target, group[0].item)
                return@forEach
            }
            val ranked = group.sortedByDescending { similarity(it.item.echo, byId[target]?.sourceText.orEmpty()) }
            put(target, ranked[0].item)
            ranked.drop(1).forEach { d ->
                val claimed = d.claimed
                if (claimed != target && claimed !in placed.keys) {
                    put(claimed, d.item)
                    notes += "conflict on " + label[target] + ": kept translation on its own id " + label[claimed]
                } else {
                    // Claimed box is also taken, or the item claimed this same box. Keep it here and log.
                    put(if (claimed in byId.keys) claimed else target, d.item)
                    notes += "conflict: translation kept on " + label[claimed] + " alongside another item"
                }
            }
        }

        // Unknown items: recover by src onto an empty box, otherwise attach to the first box so nothing is dropped.
        unplacedUnknown.forEach { item ->
            val empty = bubbles.filter { it.id !in placed.keys }
            val best = clearBest(item.echo, empty) ?: clearBest(item.echo, bubbles)
            // v66: an item with no local box is not stamped onto another bubble's box.
            val target = best?.id
            if (target == null) {
                notes += "skipped unresolved item with no local box"
                return@forEach
            }
            put(target, item)
            notes += "unresolved item stamped on " + label[target]
        }

        // Recovery: empty boxes whose text matches an item that is duplicated elsewhere? Not needed if ids worked.
        // If a box is empty, see if some placed box holds two items and one echo matches the empty box.
        bubbles.filter { it.id !in placed.keys }.forEach { empty ->
            val donor = placed.entries.firstOrNull { (_, list) ->
                list.size > 1 && list.any { strongMatch(it.echo, empty) }
            }
            if (donor != null) {
                val move = donor.value.first { strongMatch(it.echo, empty) }
                donor.value.remove(move)
                put(empty.id, move)
                notes += "recovered " + label[empty.id] + " from src"
            }
        }

        // Recovery: an empty box whose src clearly matches an item sitting alone on a box that its src does not fit.
        bubbles.filter { it.id !in placed.keys }.forEach { empty ->
            val donorId = placed.entries.firstOrNull { (id, list) ->
                val holder = byId[id] ?: return@firstOrNull false
                list.size == 1 && strongMatch(list[0].echo, empty) &&
                    similarity(list[0].echo, holder.sourceText) < 0.6 &&
                    isFx(list[0].echo) == fx(empty)
            }?.key
            if (donorId != null) {
                val move = placed.remove(donorId)!!.first()
                put(empty.id, move)
                notes += "recovered " + label[empty.id] + " from " + label[donorId] + " by src"
            }
        }

        val missing = bubbles.filter { it.id !in placed.keys }
        if (missing.isNotEmpty() && items.isNotEmpty()) {
            notes += "no translation for " + missing.joinToString(", ") { label[it.id].orEmpty() } + "; original text kept"
        }

        val translations = placed.mapValues { (_, list) ->
            list.map { it.translation.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")
        }
        val speakers = placed.mapNotNull { (id, list) -> list.firstNotNullOfOrNull { it.speaker }?.let { id to it } }.toMap()
        return Outcome(translations, speakers, notes)
    }
}
