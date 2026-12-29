package com.grokbookreader.app.memory

import java.util.Locale

/**
 * v53: directed relationship between two characters, with the forms of address
 * [from] uses when speaking to [to], in the target language.
 */
data class RelationshipEntry(
    val from: String,
    val to: String,
    val relation: String = "",
    val ageOrStatus: String = "",
    val fromSelf: String = "",
    val fromCallsTo: String = "",
    val userEdited: Boolean = false,
    val seenCount: Int = 1,
    val updatedAtMs: Long = 0L,
    val since: String = "",
    /** v55: direct-dialogue sightings per self-term candidate. */
    val selfCandidates: Map<String, Int> = emptyMap(),
    /** v55: direct-dialogue sightings per "calls them" candidate. */
    val callsCandidates: Map<String, Int> = emptyMap(),
    /** v55: forms were seen at least twice in direct dialogue. */
    val formsConfirmed: Boolean = false,
    /** v55: short direct-address line supporting the forms. */
    val evidence: String = "",
    /** v55: extraction said the forms come from direct address (not persisted meaning for stored pairs). */
    val direct: Boolean = false,
) {
    fun key(): String = RelationshipRules.pairKey(from, to)

    fun selfConfirmed(): Boolean = userEdited || (fromSelf.isNotBlank() && (selfCandidates[RelationshipRules.norm(fromSelf)] ?: 0) >= RelationshipRules.CONFIRM_SIGHTINGS)
    fun callsConfirmed(): Boolean = userEdited || (fromCallsTo.isNotBlank() && (callsCandidates[RelationshipRules.norm(fromCallsTo)] ?: 0) >= RelationshipRules.CONFIRM_SIGHTINGS)

    /** Forms exist but are not confirmed (and not user-edited). */
    fun hasUnconfirmedForms(): Boolean =
        !userEdited && ((fromSelf.isNotBlank() && !selfConfirmed()) || (fromCallsTo.isNotBlank() && !callsConfirmed()))
}

object RelationshipRules {
    const val DEFAULT_MAX_RELATIONSHIPS = 60
    const val MAX_RELATIONSHIPS = 60

    /** Share of the book-memory prompt cap that relationships may use. */
    const val PROMPT_SHARE = 0.25

    /** Direct-dialogue sightings needed before a form is used in prompts. */
    const val CONFIRM_SIGHTINGS = 2

    const val PROMPT_RULE =
        "Follow the listed forms of address exactly for these pairs; keep them consistent; " +
            "if a pair isn't listed, infer from relation/age and stay consistent with the previous page."

    private val genericSpeakers = setOf(
        "i", "me", "you", "he", "she", "they", "we", "him", "her", "them", "it",
        "man", "woman", "boy", "girl", "kid", "child", "guy", "lady", "old man", "old woman",
        "narrator", "speaker", "unknown", "someone", "somebody", "voice", "crowd", "everyone",
        "father", "mother", "brother", "sister", "teacher", "student", "master", "friend",
        "the man", "the woman", "the boy", "the girl", "a man", "a woman", "person", "stranger",
        "tôi", "anh", "chị", "em", "cậu", "hắn", "nó", "ông", "bà", "người đàn ông", "cô gái", "chàng trai",
        "彼", "彼女", "男", "女", "少年", "少女", "ナレーター", "他", "她", "男人", "女人",
    )

    fun norm(value: String): String = value.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    fun pairKey(from: String, to: String): String = norm(from) + "\u0000" + norm(to)

    fun isGenericSpeaker(name: String): Boolean {
        val n = norm(name)
        return n.isEmpty() || n in genericSpeakers || n.none { it.isLetter() }
    }

    /** Canonical character name if [name] matches a known character's name or target name. */
    fun resolveCharacter(name: String, characters: List<CharacterNote>): String? {
        val n = norm(name)
        if (n.isEmpty()) return null
        characters.firstOrNull { norm(it.name) == n }?.let { return it.name }
        characters.firstOrNull { norm(it.targetName) == n }?.let { return it.name }
        return null
    }

    /** All spellings (name and target name) that identify [canonical]. */
    fun spellings(canonical: String, characters: List<CharacterNote>): List<String> {
        val note = characters.firstOrNull { norm(it.name) == norm(canonical) }
        return listOfNotNull(canonical, note?.name, note?.targetName?.takeIf { it.isNotBlank() })
            .map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { norm(it) }
    }

    fun present(text: String, canonical: String, characters: List<CharacterNote>): Boolean =
        text.isNotBlank() && spellings(canonical, characters).any { GlossaryTermMatcher.appearsIn(text, it) }

    /**
     * Pairs whose both characters are on the current page, plus pairs involving a previous-page
     * speaker where the other character is on the current or previous page.
     */
    fun selectForPage(
        profile: BookProfile?,
        pageText: String,
        previousContext: String?,
    ): List<RelationshipEntry> {
        if (profile == null || profile.relationships.isEmpty()) return emptyList()
        val chars = profile.charactersAndAddress
        val prev = previousContext.orEmpty()
        val selected = profile.relationships.filter { rel ->
            val fromNow = present(pageText, rel.from, chars)
            val toNow = present(pageText, rel.to, chars)
            if (fromNow && toNow) return@filter true
            val fromPrev = present(prev, rel.from, chars)
            val toPrev = present(prev, rel.to, chars)
            (fromPrev && (toNow || toPrev)) || (toPrev && (fromNow || fromPrev))
        }
        return prioritize(selected)
    }

    fun prioritize(entries: List<RelationshipEntry>): List<RelationshipEntry> =
        entries.mapIndexed { i, e -> i to e }
            .sortedWith(
                compareByDescending<Pair<Int, RelationshipEntry>> { it.second.userEdited }
                    .thenByDescending { it.second.seenCount }
                    .thenByDescending { it.second.updatedAtMs }
                    .thenByDescending { it.first },
            ).map { it.second }

    fun alphabetical(entries: List<RelationshipEntry>): List<RelationshipEntry> =
        entries.sortedWith(compareBy({ norm(it.from) }, { norm(it.to) }))

    fun formatLine(rel: RelationshipEntry, targetLanguage: String = ""): String = buildString {
        append(rel.from.trim()).append("→").append(rel.to.trim()).append(": ")
        val facts = listOf(rel.relation.trim(), rel.ageOrStatus.trim()).filter { it.isNotEmpty() }
        append(facts.joinToString(", ").ifBlank { "related" })
        val blocked = targetLanguage.isNotBlank() && AddressFormCheck.blocksPrompt(rel, targetLanguage)
        val showSelf = rel.fromSelf.isNotBlank() && rel.selfConfirmed() && !blocked
        val showCalls = rel.fromCallsTo.isNotBlank() && rel.callsConfirmed() && !blocked
        if (showSelf) append("; self \"").append(rel.fromSelf.trim()).append("\"")
        if (showCalls) append(if (showSelf) ", calls \"" else "; calls \"").append(rel.fromCallsTo.trim()).append("\"")
        if (!showSelf && !showCalls) append("; infer forms from relation/age")
        if (rel.since.isNotBlank()) append(" (").append(rel.since.trim()).append(")")
    }

    /** Compact block, trimmed line by line to [maxChars]. Empty when nothing fits. */
    fun formatBlock(entries: List<RelationshipEntry>, maxChars: Int, targetLanguage: String = ""): String {
        if (entries.isEmpty() || maxChars <= 0) return ""
        val head = "Relationships and forms of address (speaker→listener):\n"
        val tail = PROMPT_RULE + "\n"
        if (head.length + tail.length >= maxChars) return ""
        val sb = StringBuilder(head)
        var any = false
        for (rel in entries) {
            val line = "- " + formatLine(rel, targetLanguage) + "\n"
            if (sb.length + line.length + tail.length > maxChars) continue
            sb.append(line)
            any = true
        }
        if (!any) return ""
        sb.append(tail)
        return sb.toString()
    }

    private fun bump(map: Map<String, Int>, form: String): Map<String, Int> {
        if (form.isBlank()) return map
        val key = norm(form)
        val out = LinkedHashMap<String, Int>()
        map.forEach { (k, v) -> out[norm(k)] = v }
        out[key] = (out[key] ?: 0) + 1
        return out
    }

    private fun count(map: Map<String, Int>, form: String): Int =
        if (form.isBlank()) 0 else map[norm(form)] ?: 0

    /** Candidate with the most sightings, preferring [preferred] on ties. */
    private fun best(map: Map<String, Int>, preferred: String): Pair<String, Int>? {
        if (map.isEmpty()) return null
        val top = map.maxOf { it.value }
        val pref = norm(preferred)
        if (preferred.isNotBlank() && (map[pref] ?: 0) == top) return preferred to top
        val key = map.entries.first { it.value == top }.key
        return key to top
    }

    fun merge(
        existing: List<RelationshipEntry>,
        updates: List<RelationshipEntry>,
        characters: List<CharacterNote>,
        maxRelationships: Int = DEFAULT_MAX_RELATIONSHIPS,
        nowMs: Long,
        page: Int,
    ): List<RelationshipEntry> {
        val merged = existing.toMutableList()
        fun canonical(raw: String): String? {
            val name = raw.trim()
            resolveCharacter(name, characters)?.let { return it }
            // Clearly named but not yet in the cast: keep the name as written.
            return name.takeIf { !isGenericSpeaker(it) && it.length <= 60 }
        }
        updates.forEach { raw ->
            // v55: forms count only when the model marked direct address and quoted the line.
            val directOk = raw.direct && raw.evidence.isNotBlank()
            val incoming = if (directOk) raw else raw.copy(fromSelf = "", fromCallsTo = "")
            val from = canonical(incoming.from) ?: return@forEach
            val to = canonical(incoming.to) ?: return@forEach
            if (norm(from) == norm(to)) return@forEach
            val key = pairKey(from, to)
            val index = merged.indexOfFirst { it.key() == key }
            if (index < 0) {
                if (incoming.relation.isBlank() && incoming.fromSelf.isBlank() && incoming.fromCallsTo.isBlank() &&
                    incoming.ageOrStatus.isBlank()
                ) return@forEach
                val selfC = bump(emptyMap(), incoming.fromSelf)
                val callsC = bump(emptyMap(), incoming.fromCallsTo)
                merged += RelationshipEntry(
                    from = from,
                    to = to,
                    relation = incoming.relation.trim(),
                    ageOrStatus = incoming.ageOrStatus.trim(),
                    fromSelf = incoming.fromSelf.trim(),
                    fromCallsTo = incoming.fromCallsTo.trim(),
                    userEdited = false,
                    seenCount = 1,
                    updatedAtMs = nowMs,
                    since = incoming.since.trim(),
                    selfCandidates = selfC,
                    callsCandidates = callsC,
                    formsConfirmed = false,
                    evidence = if (directOk) incoming.evidence.trim().take(160) else "",
                )
                return@forEach
            }
            val current = merged[index]
            val bumped = current.copy(seenCount = current.seenCount.coerceAtLeast(1) + 1)
            if (current.userEdited) {
                merged[index] = bumped
                return@forEach
            }
            val selfC = bump(current.selfCandidates, incoming.fromSelf)
            val callsC = bump(current.callsCandidates, incoming.fromCallsTo)
            var newSelf = current.fromSelf
            var newCalls = current.fromCallsTo
            var switched = false
            fun pick(cur: String, cands: Map<String, Int>, incomingForm: String): String {
                val curCount = count(cands, cur)
                if (cands.isEmpty()) return cur
                if (cur.isBlank()) {
                    val b = best(cands, cur) ?: return cur
                    return if (b.second >= 1) incomingForm.trim().ifBlank { b.first } else cur
                }
                // Strongest candidate other than the current form.
                val others = cands.filterKeys { it != norm(cur) }
                val b = best(others, "") ?: return cur
                // A different form takes over only once it has been seen enough times and more often than the current one.
                if (b.second >= CONFIRM_SIGHTINGS && b.second >= curCount) {
                    switched = true
                    // Keep the stored spelling if the candidate key is the normalized form.
                    return if (norm(incomingForm) == b.first && incomingForm.isNotBlank()) incomingForm.trim() else b.first
                }
                return cur
            }
            newSelf = pick(current.fromSelf, selfC, incoming.fromSelf)
            newCalls = pick(current.fromCallsTo, callsC, incoming.fromCallsTo)
            fun confirmed(self: String, calls: String) =
                (self.isNotBlank() && count(selfC, self) >= CONFIRM_SIGHTINGS) ||
                    (calls.isNotBlank() && count(callsC, calls) >= CONFIRM_SIGHTINGS)
            fun changed(old: String, new: String) = new.isNotBlank() && norm(old) != norm(new)
            val relationChanged = changed(current.relation, incoming.relation)
            merged[index] = bumped.copy(
                relation = incoming.relation.trim().ifBlank { current.relation },
                ageOrStatus = incoming.ageOrStatus.trim().ifBlank { current.ageOrStatus },
                fromSelf = newSelf,
                fromCallsTo = newCalls,
                updatedAtMs = if (switched || relationChanged) nowMs else current.updatedAtMs,
                since = when {
                    incoming.since.isNotBlank() && directOk -> incoming.since.trim()
                    switched -> {
                        val oldForms = listOf(current.fromSelf, current.fromCallsTo).filter { it.isNotBlank() }.joinToString("/")
                        if (oldForms.isBlank()) current.since else "changed from $oldForms on page $page"
                    }
                    else -> current.since
                },
                selfCandidates = selfC,
                callsCandidates = callsC,
                formsConfirmed = confirmed(newSelf, newCalls),
                evidence = if (directOk) incoming.evidence.trim().take(160) else current.evidence,
            )
        }
        return cap(merged, maxRelationships)
    }

    /** Eviction priority: userEdited kept first, then higher seenCount, then newest. */
    fun cap(entries: List<RelationshipEntry>, maxRelationships: Int): List<RelationshipEntry> {
        val cap = maxRelationships.coerceIn(1, MAX_RELATIONSHIPS)
        if (entries.size <= cap) return entries
        val locked = entries.filter { it.userEdited }
        if (locked.size >= cap) return locked
        val room = cap - locked.size
        val kept = entries.mapIndexedNotNull { i, e -> if (e.userEdited) null else i to e }
            .sortedWith(
                compareByDescending<Pair<Int, RelationshipEntry>> { it.second.seenCount }
                    .thenByDescending { it.second.updatedAtMs }
                    .thenByDescending { it.first },
            ).take(room).map { it.first }.toSet()
        return entries.filterIndexed { i, e -> e.userEdited || i in kept }
    }
}
