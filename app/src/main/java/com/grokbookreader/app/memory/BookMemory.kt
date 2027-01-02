package com.grokbookreader.app.memory

import com.grokbookreader.app.util.LanguageCatalog
import org.json.JSONArray
import org.json.JSONObject

data class GlossaryEntry(
    val sourceTerm: String,
    val targetTerm: String,
    val note: String = "",
    val userEdited: Boolean = false,
    val seenCount: Int = 1,
    val firstSeenPage: Int = 0,
    val lastSeenPage: Int = 0,
    val updatedAtMs: Long = 0L,
    val pronunciation: String = "",
    val pronunciationUserEdited: Boolean = false,
    /** v85: "" | "auto-fixed" (a copied source term was translated by the repair call) | "needs-translation". */
    val copyRepair: String = "",
)

data class CharacterNote(
    val name: String,
    val targetName: String,
    val addressStyle: String,
    val userEdited: Boolean = false,
    val updatedAtMs: Long = 0L,
    /** v54: short visual description, e.g. "spiky blond hair, orange jacket". */
    val appearance: String = "",
    val pronunciation: String = "",
    val pronunciationUserEdited: Boolean = false,
    /** v68: nicknames that literally appear in the source text. Never an address style. */
    val aliases: List<String> = emptyList(),
)

data class BookProfile(
    val id: String,
    val title: String,
    val glossary: List<GlossaryEntry> = emptyList(),
    val charactersAndAddress: List<CharacterNote> = emptyList(),
    val toneAndStyle: String = "",
    val rollingSummary: String = "",
    val pagesProcessed: Int = 0,
    val updatedAtMs: Long = 0L,
    val toneLocked: Boolean = false,
    val summaryLocked: Boolean = false,
    val customTranslationRule: String = "",
    val userGlossaryRevision: Long = 0L,
    val relationships: List<RelationshipEntry> = emptyList(),
    /** v71: previously cleaned / conflicting bad target names for this book, used by sanitizer and name guard. */
    val deniedNames: List<String> = emptyList(),
) {
    val hasMemory: Boolean
        get() = glossary.isNotEmpty() ||
            charactersAndAddress.isNotEmpty() ||
            relationships.isNotEmpty() ||
            toneAndStyle.isNotBlank() ||
            rollingSummary.isNotBlank() ||
            customTranslationRule.isNotBlank()

    fun cleared(nowMs: Long = System.currentTimeMillis()): BookProfile = copy(
        glossary = emptyList(),
        charactersAndAddress = emptyList(),
        relationships = emptyList(),
        toneAndStyle = "",
        rollingSummary = "",
        pagesProcessed = 0,
        updatedAtMs = nowMs,
        toneLocked = false,
        summaryLocked = false,
        customTranslationRule = "",
        userGlossaryRevision = userGlossaryRevision,
        deniedNames = emptyList(),
    )
}

data class BookMemorySnapshot(
    val profiles: List<BookProfile> = emptyList(),
    val activeBookProfileId: String? = null,
    /** v55: version of the one-time relationship forms cleanup already applied. */
    val relationshipFormsVersion: Int = 0,
    /** v68: one-time character target-name and address-style cleanup already applied. */
    val characterNameVersion: Int = 0,
) {
    fun activeProfile(): BookProfile? =
        activeBookProfileId?.let { id -> profiles.firstOrNull { it.id == id } }
}

data class BookMemoryUpdate(
    val glossaryUpdates: List<GlossaryEntry> = emptyList(),
    val characterUpdates: List<CharacterNote> = emptyList(),
    val toneAndStyle: String = "",
    val rollingSummary: String = "",
    val relationshipUpdates: List<RelationshipEntry> = emptyList(),
    val appearanceUpdates: List<CharacterNote> = emptyList(),
)

object BookMemoryLimits {
    const val MAX_GLOSSARY = 100
    const val DEFAULT_MAX_GLOSSARY = 100
    const val MAX_CHARACTERS = 25
    const val MAX_APPEARANCE_CHARS = 80
    const val MAX_PRONUNCIATION_CHARS = 128
    const val MAX_PROMPT_CHARS = 5000
    const val DEFAULT_TITLE = "Book 1"
    const val GRACE_WINDOW_PAGES = 15
    const val SCORE_HALF_LIFE_PAGES = 30.0
}

object BookMemoryJson {
    fun encode(snapshot: BookMemorySnapshot): String {
        val root = JSONObject()
        if (snapshot.activeBookProfileId == null) {
            root.put("activeBookProfileId", JSONObject.NULL)
        } else {
            root.put("activeBookProfileId", snapshot.activeBookProfileId)
        }
        val profiles = JSONArray()
        snapshot.profiles.forEach { profiles.put(encodeProfile(it)) }
        root.put("profiles", profiles)
        root.put("relationshipFormsVersion", snapshot.relationshipFormsVersion)
        root.put("characterNameVersion", snapshot.characterNameVersion)
        return root.toString()
    }

    fun decode(raw: String?): BookMemorySnapshot? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val active = if (root.isNull("activeBookProfileId")) {
                null
            } else {
                root.optString("activeBookProfileId").ifBlank { null }
            }
            val profilesJson = root.optJSONArray("profiles") ?: JSONArray()
            val profiles = buildList {
                for (index in 0 until profilesJson.length()) {
                    val item = profilesJson.optJSONObject(index) ?: continue
                    decodeProfile(item)?.let { add(it) }
                }
            }
            val safeActive = active?.takeIf { id -> profiles.any { it.id == id } }
            val formsVersion = root.optInt("relationshipFormsVersion", 0)
            BookMemorySnapshot(profiles = profiles, activeBookProfileId = safeActive, relationshipFormsVersion = formsVersion, characterNameVersion = root.optInt("characterNameVersion", 0))
        }.getOrNull()
    }

    fun parseUpdate(raw: String): BookMemoryUpdate? {
        val cleaned = stripFence(raw)
        if (cleaned.isBlank()) return null
        return runCatching {
            val root = JSONObject(cleaned)
            BookMemoryUpdate(
                glossaryUpdates = readGlossary(root.optJSONArray("glossaryUpdates")),
                characterUpdates = readCharacters(root.optJSONArray("characterUpdates")),
                toneAndStyle = root.optString("toneAndStyle").trim(),
                rollingSummary = root.optString("rollingSummary").trim(),
                relationshipUpdates = readRelationships(root.optJSONArray("relationshipUpdates"), extraction = true),
                appearanceUpdates = readAppearances(root.optJSONArray("appearanceUpdates")),
            )
        }.getOrNull()
    }

    private fun encodeProfile(profile: BookProfile): JSONObject {
        val glossary = JSONArray()
        profile.glossary.forEach { entry ->
            glossary.put(
                JSONObject()
                    .put("sourceTerm", entry.sourceTerm)
                    .put("targetTerm", entry.targetTerm)
                    .put("note", entry.note)
                    .put("userEdited", entry.userEdited)
                    .put("seenCount", entry.seenCount.coerceAtLeast(1))
                    .put("firstSeenPage", entry.firstSeenPage.coerceAtLeast(0))
                    .put("lastSeenPage", entry.lastSeenPage.coerceAtLeast(0))
                    .put("updatedAtMs", entry.updatedAtMs.coerceAtLeast(0L))
                    .put("pronunciation", entry.pronunciation)
                    .put("pronunciationUserEdited", entry.pronunciationUserEdited)
                    .put("copyRepair", entry.copyRepair),
            )
        }
        val characters = JSONArray()
        profile.charactersAndAddress.forEach { note ->
            characters.put(
                JSONObject()
                    .put("name", note.name)
                    .put("targetName", note.targetName)
                    .put("addressStyle", note.addressStyle)
                    .put("userEdited", note.userEdited)
                    .put("updatedAtMs", note.updatedAtMs.coerceAtLeast(0L))
                    .put("appearance", note.appearance)
                .put("pronunciation", note.pronunciation)
                .put("pronunciationUserEdited", note.pronunciationUserEdited)
                    .put("aliases", JSONArray(note.aliases)),
            )
        }
        val relationships = JSONArray()
        profile.relationships.forEach { rel ->
            relationships.put(
                JSONObject()
                    .put("from", rel.from)
                    .put("to", rel.to)
                    .put("relation", rel.relation)
                    .put("ageOrStatus", rel.ageOrStatus)
                    .put("fromSelf", rel.fromSelf)
                    .put("fromCallsTo", rel.fromCallsTo)
                    .put("userEdited", rel.userEdited)
                    .put("seenCount", rel.seenCount.coerceAtLeast(1))
                    .put("updatedAtMs", rel.updatedAtMs.coerceAtLeast(0L))
                    .put("since", rel.since)
                    .put("selfCandidates", JSONObject().also { o -> rel.selfCandidates.forEach { (k, v) -> o.put(k, v) } })
                    .put("callsCandidates", JSONObject().also { o -> rel.callsCandidates.forEach { (k, v) -> o.put(k, v) } })
                    .put("formsConfirmed", rel.formsConfirmed)
                    .put("evidence", rel.evidence),
            )
        }
        return JSONObject()
            .put("id", profile.id)
            .put("title", profile.title)
            .put("glossary", glossary)
            .put("charactersAndAddress", characters)
            .put("relationships", relationships)
            .put("toneAndStyle", profile.toneAndStyle)
            .put("rollingSummary", profile.rollingSummary)
            .put("pagesProcessed", profile.pagesProcessed)
            .put("updatedAtMs", profile.updatedAtMs)
            .put("toneLocked", profile.toneLocked)
            .put("summaryLocked", profile.summaryLocked)
            .put("customTranslationRule", profile.customTranslationRule)
            .put("userGlossaryRevision", profile.userGlossaryRevision.coerceAtLeast(0L))
            .put("deniedNames", JSONArray(profile.deniedNames))
    }

    private fun decodeProfile(json: JSONObject): BookProfile? {
        val id = json.optString("id").trim()
        val title = json.optString("title").trim()
        if (id.isBlank() || title.isBlank()) return null
        return BookProfile(
            id = id,
            title = title,
            glossary = readGlossary(json.optJSONArray("glossary")),
            charactersAndAddress = readCharacters(json.optJSONArray("charactersAndAddress")),
            relationships = readRelationships(json.optJSONArray("relationships")),
            toneAndStyle = json.optString("toneAndStyle"),
            rollingSummary = json.optString("rollingSummary"),
            pagesProcessed = json.optInt("pagesProcessed", 0).coerceAtLeast(0),
            updatedAtMs = json.optLong("updatedAtMs", 0L),
            toneLocked = json.optBoolean("toneLocked", false),
            summaryLocked = json.optBoolean("summaryLocked", false),
            customTranslationRule = json.optString("customTranslationRule").trim(),
            userGlossaryRevision = json.optLong("userGlossaryRevision", 0L).coerceAtLeast(0L),
            deniedNames = buildList { val a = json.optJSONArray("deniedNames"); if (a != null) for (i in 0 until a.length()) a.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) } },
        )
    }

    private fun readGlossary(array: JSONArray?): List<GlossaryEntry> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val source = item.optString("sourceTerm").trim()
                val target = item.optString("targetTerm").trim()
                if (source.isBlank() || target.isBlank()) continue
                add(
                    GlossaryEntry(
                        sourceTerm = source,
                        targetTerm = target,
                        note = item.optString("note").trim(),
                        userEdited = item.optBoolean("userEdited", false),
                        seenCount = item.optInt("seenCount", 1).coerceAtLeast(1),
                        firstSeenPage = item.optInt("firstSeenPage", 0).coerceAtLeast(0),
                        lastSeenPage = item.optInt("lastSeenPage", 0).coerceAtLeast(0),
                        updatedAtMs = item.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
                        pronunciation = pronunciationOf(item),
                        pronunciationUserEdited = item.optBoolean("pronunciationUserEdited", false),
                        copyRepair = item.optString("copyRepair").trim(),
                    ),
                )
            }
        }
    }

    private fun pronunciationOf(item: JSONObject): String {
        val value = item.opt("pronunciation") as? String ?: return ""
        val cleaned = value.trim()
        return if (cleaned.length <= BookMemoryLimits.MAX_PRONUNCIATION_CHARS) cleaned else ""
    }

    private fun readCharacters(array: JSONArray?): List<CharacterNote> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val name = item.optString("name").trim()
                if (name.isBlank()) continue
                add(
                    CharacterNote(
                        name = name,
                        targetName = item.optString("targetName").trim().ifBlank { name },
                        addressStyle = item.optString("addressStyle").trim(),
                        userEdited = item.optBoolean("userEdited", false),
                        updatedAtMs = item.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
                        appearance = item.optString("appearance").trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS),
                        pronunciation = pronunciationOf(item),
                        pronunciationUserEdited = item.optBoolean("pronunciationUserEdited", false),
                        aliases = item.optJSONArray("aliases")?.let { arr ->
                            buildList { for (i in 0 until arr.length()) arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) } }
                        }.orEmpty(),
                    ),
                )
            }
        }
    }

    private fun readCandidates(obj: JSONObject?): Map<String, Int> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, Int>()
        obj.keys().forEach { k ->
            val key = RelationshipRules.norm(k)
            val v = obj.optInt(k, 0)
            if (key.isNotEmpty() && v > 0) out[key] = v
        }
        return out
    }

    private fun readDirect(item: JSONObject): Boolean {
        if (!item.has("direct") || item.isNull("direct")) return false
        val v = item.opt("direct")
        return v == true || (v is String && v.trim().equals("true", ignoreCase = true))
    }

    private fun readRelationships(array: JSONArray?, extraction: Boolean = false): List<RelationshipEntry> {
        if (array == null) return emptyList()
        val out = LinkedHashMap<String, RelationshipEntry>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val from = item.optString("from").trim()
            val to = item.optString("to").trim()
            if (from.isBlank() || to.isBlank()) continue
            val rel = RelationshipEntry(
                from = from,
                to = to,
                relation = item.optString("relation").trim(),
                ageOrStatus = item.optString("ageOrStatus").trim(),
                fromSelf = item.optString("fromSelf").trim(),
                fromCallsTo = item.optString("fromCallsTo").trim(),
                userEdited = item.optBoolean("userEdited", false),
                seenCount = item.optInt("seenCount", 1).coerceAtLeast(1),
                updatedAtMs = item.optLong("updatedAtMs", 0L).coerceAtLeast(0L),
                since = item.optString("since").trim(),
                selfCandidates = readCandidates(item.optJSONObject("selfCandidates")),
                callsCandidates = readCandidates(item.optJSONObject("callsCandidates")),
                formsConfirmed = item.optBoolean("formsConfirmed", false),
                evidence = item.optString("evidence").trim().take(160),
                direct = extraction && readDirect(item),
            )
            val old = out[rel.key()]
            if (old == null || (!old.userEdited && rel.userEdited)) out[rel.key()] = rel
        }
        return out.values.toList()
    }

    private fun readAppearances(array: JSONArray?): List<CharacterNote> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                val name = item.optString("name").trim()
                val appearance = item.optString("appearance").trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS)
                if (name.isBlank() || appearance.isBlank()) continue
                add(CharacterNote(name = name, targetName = name, addressStyle = "", appearance = appearance))
            }
        }
    }

    private fun stripFence(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```").substringAfter('\n', text.removePrefix("```"))
            if (text.endsWith("```")) text = text.removeSuffix("```")
        }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) text.substring(start, end + 1) else text.trim()
    }
}

object BookMemoryMerger {
    fun merge(
        profile: BookProfile,
        update: BookMemoryUpdate,
        nowMs: Long,
        maxGlossaryTerms: Int = BookMemoryLimits.DEFAULT_MAX_GLOSSARY,
        sourceText: String = "",
        maxRelationships: Int = RelationshipRules.DEFAULT_MAX_RELATIONSHIPS,
        targetLanguage: String = "vi",
        sourceLanguage: String = "en",
    ): BookProfile {
        val nextPage = profile.pagesProcessed + 1
        val glossary = mergeGlossary(
            existing = profile.glossary,
            updates = update.glossaryUpdates,
            maxGlossaryTerms = maxGlossaryTerms,
            nextPage = nextPage,
            sourceText = sourceText,
            characters = profile.charactersAndAddress + update.characterUpdates,
            sourceLanguage = sourceLanguage,
            targetLanguage = targetLanguage,
        )
        val characters = mergeAppearances(
            mergeCharacters(profile.charactersAndAddress, update.characterUpdates),
            update.appearanceUpdates,
        )
        val relationships = RelationshipRules.merge(
            existing = profile.relationships,
            updates = update.relationshipUpdates,
            characters = characters,
            maxRelationships = maxRelationships,
            nowMs = nowMs,
            page = nextPage,
        )
        val tone = when {
            profile.toneLocked -> profile.toneAndStyle
            update.toneAndStyle.isNotBlank() -> update.toneAndStyle.trim()
            else -> profile.toneAndStyle
        }
        val summary = when {
            profile.summaryLocked -> profile.rollingSummary
            update.rollingSummary.isNotBlank() -> update.rollingSummary.trim()
            else -> profile.rollingSummary
        }
        val mergedProfile = profile.copy(
            glossary = glossary,
            charactersAndAddress = characters,
            relationships = relationships,
            toneAndStyle = tone,
            rollingSummary = summary,
            pagesProcessed = profile.pagesProcessed + 1,
            updatedAtMs = nowMs,
        )
        // v68: proper target names, and no nicknames inside address style or relationships.
        return mergedProfile.copy(
            charactersAndAddress = mergedProfile.charactersAndAddress.map {
                CharacterNamePolicy.cleanCharacter(it, targetLanguage, sourceText)
            },
            relationships = mergedProfile.relationships.map {
                CharacterNamePolicy.cleanRelationship(it, sourceText)
            },
        ).let { CharacterNamePolicy.sanitizeProfile(it, targetLanguage).profile }
    }

    fun mergeGlossary(
        existing: List<GlossaryEntry>,
        updates: List<GlossaryEntry>,
        maxGlossaryTerms: Int = BookMemoryLimits.DEFAULT_MAX_GLOSSARY,
        nextPage: Int = 0,
        sourceText: String = "",
        characters: List<CharacterNote> = emptyList(),
        sourceLanguage: String = "en",
        targetLanguage: String = "vi",
    ): List<GlossaryEntry> {
        val page = nextPage.coerceAtLeast(0)
        val bumpedThisPage = mutableSetOf<String>()
        val merged = existing.map { entry ->
            if (sourceText.isNotBlank() && GlossaryTermMatcher.appearsIn(sourceText, entry.sourceTerm)) {
                bumpedThisPage += entry.sourceTerm.lowercase()
                entry.copy(
                    seenCount = entry.seenCount.coerceAtLeast(1) + 1,
                    lastSeenPage = page,
                )
            } else {
                entry
            }
        }.toMutableList()
        updates.forEach { incoming ->
            val source = incoming.sourceTerm.trim()
            val target = incoming.targetTerm.trim()
            if (source.isBlank() || target.isBlank()) return@forEach
            // v85: a model update that copies the source term across different languages is not a translation.
            val copied = GlossaryCopyGuard.rejectsIncoming(source, target, characters, sourceLanguage, targetLanguage, incoming.pronunciation)
            val index = merged.indexOfFirst { it.sourceTerm.equals(source, ignoreCase = true) }
            if (copied) {
                // Keep whatever is stored (user-edited entries always win); never add or overwrite with a copy.
                return@forEach
            }
            if (index < 0) {
                merged += GlossaryEntry(
                    sourceTerm = source,
                    targetTerm = target,
                    note = incoming.note.trim(),
                    userEdited = false,
                    seenCount = 1,
                    firstSeenPage = page,
                    lastSeenPage = page,
                    pronunciation = incoming.pronunciation.trim().take(BookMemoryLimits.MAX_PRONUNCIATION_CHARS),
                )
            } else {
                val current = merged[index]
                val key = current.sourceTerm.lowercase()
                val seenCount = if (key in bumpedThisPage) {
                    current.seenCount.coerceAtLeast(1)
                } else {
                    current.seenCount.coerceAtLeast(1) + 1
                }
                bumpedThisPage += key
                val refreshed = current.copy(
                    seenCount = seenCount,
                    lastSeenPage = page,
                )
                merged[index] = if (current.userEdited) {
                    if (!current.pronunciationUserEdited && current.pronunciation.isBlank()) {
                        refreshed.copy(pronunciation = incoming.pronunciation.trim().take(BookMemoryLimits.MAX_PRONUNCIATION_CHARS))
                    } else {
                        refreshed
                    }
                } else {
                    val suggested = incoming.pronunciation.trim().take(BookMemoryLimits.MAX_PRONUNCIATION_CHARS)
                    val retained = if (current.targetTerm.equals(target, ignoreCase = true)) current.pronunciation else ""
                    refreshed.copy(
                        targetTerm = target,
                        note = incoming.note.trim().ifBlank { current.note },
                        pronunciation = if (current.pronunciationUserEdited) current.pronunciation else suggested.ifBlank { retained },
                        copyRepair = if (current.targetTerm.equals(target, ignoreCase = true)) current.copyRepair else "",
                    )
                }
            }
        }
        return capGlossary(merged, maxGlossaryTerms, currentPage = page)
    }

    /** v54: applies appearance notes to known characters (by name or target name). Never changes user-edited characters. */
    fun mergeAppearances(existing: List<CharacterNote>, updates: List<CharacterNote>): List<CharacterNote> {
        if (updates.isEmpty()) return existing
        val merged = existing.toMutableList()
        updates.forEach { incoming ->
            val appearance = incoming.appearance.trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS)
            if (appearance.isBlank()) return@forEach
            val canonical = RelationshipRules.resolveCharacter(incoming.name, merged) ?: return@forEach
            val index = merged.indexOfFirst { it.name == canonical }
            val current = merged[index]
            if (current.userEdited) return@forEach
            merged[index] = current.copy(appearance = appearance)
        }
        return merged
    }

    fun mergeCharacters(existing: List<CharacterNote>, updates: List<CharacterNote>): List<CharacterNote> {
        val merged = existing.toMutableList()
        updates.forEach { incoming ->
            val name = incoming.name.trim()
            if (name.isBlank()) return@forEach
            val index = merged.indexOfFirst { it.name.equals(name, ignoreCase = true) }
            if (index < 0) {
                merged += CharacterNote(
                    name = name,
                    targetName = incoming.targetName.trim().ifBlank { name },
                    addressStyle = incoming.addressStyle.trim(),
                    userEdited = false,
                    appearance = incoming.appearance.trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS),
                    pronunciation = incoming.pronunciation.trim().take(BookMemoryLimits.MAX_PRONUNCIATION_CHARS),
                )
            } else {
                val current = merged[index]
                val suggested = incoming.pronunciation.trim().take(BookMemoryLimits.MAX_PRONUNCIATION_CHARS)
                val nextName = incoming.targetName.trim().ifBlank { current.targetName }
                val retained = if (current.targetName.equals(nextName, ignoreCase = true)) current.pronunciation else ""
                merged[index] = if (current.userEdited) {
                    if (!current.pronunciationUserEdited && current.pronunciation.isBlank()) {
                        current.copy(pronunciation = suggested)
                    } else {
                        current
                    }
                } else {
                    current.copy(
                        pronunciation = if (current.pronunciationUserEdited) current.pronunciation else suggested.ifBlank { retained },
                        targetName = incoming.targetName.trim().ifBlank { current.targetName },
                        addressStyle = incoming.addressStyle.trim().ifBlank { current.addressStyle },
                        appearance = incoming.appearance.trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS)
                            .ifBlank { current.appearance },
                    )
                }
            }
        }
        return capCharacters(merged)
    }

    fun enforceCaps(
        profile: BookProfile,
        maxGlossaryTerms: Int = BookMemoryLimits.DEFAULT_MAX_GLOSSARY,
        maxRelationships: Int = RelationshipRules.DEFAULT_MAX_RELATIONSHIPS,
    ): BookProfile = profile.copy(
        glossary = capGlossary(profile.glossary, maxGlossaryTerms, currentPage = profile.pagesProcessed),
        charactersAndAddress = capCharacters(profile.charactersAndAddress),
        relationships = RelationshipRules.cap(profile.relationships, maxRelationships),
    )

    fun capGlossary(
        entries: List<GlossaryEntry>,
        maxGlossaryTerms: Int = BookMemoryLimits.DEFAULT_MAX_GLOSSARY,
        currentPage: Int = 0,
    ): List<GlossaryEntry> {
        val cap = maxGlossaryTerms.coerceIn(1, BookMemoryLimits.MAX_GLOSSARY)
        if (entries.size <= cap) return entries
        val locked = entries.filter { it.userEdited }
        if (locked.size >= cap) return locked.take(cap)
        val room = cap - locked.size
        val page = maxOf(currentPage, entries.maxOfOrNull { it.lastSeenPage } ?: 0)
        val learned = entries.mapIndexedNotNull { index, entry ->
            if (entry.userEdited) null else RankedGlossaryTerm(index, entry)
        }
        val grace = learned.filter { inGraceWindow(it.entry, page) }
        val older = learned.filterNot { inGraceWindow(it.entry, page) }
        val rank = glossaryRank(page)
        val keptLearned = when {
            older.isNotEmpty() && grace.size <= room -> {
                grace + older.sortedWith(rank).take(room - grace.size)
            }
            else -> grace.sortedWith(rank).take(room)
        }
        val keptIndexes = keptLearned.map { it.index }.toSet()
        return entries.filterIndexed { index, entry -> entry.userEdited || index in keptIndexes }
    }

    fun glossaryScore(entry: GlossaryEntry, currentPage: Int): Double {
        val age = (currentPage - entry.lastSeenPage).coerceAtLeast(0)
        return entry.seenCount.coerceAtLeast(1).toDouble() /
            (1.0 + age.toDouble() / BookMemoryLimits.SCORE_HALF_LIFE_PAGES)
    }

    private fun inGraceWindow(entry: GlossaryEntry, currentPage: Int): Boolean {
        val age = (currentPage - entry.lastSeenPage).coerceAtLeast(0)
        return age <= BookMemoryLimits.GRACE_WINDOW_PAGES
    }

    private fun glossaryRank(currentPage: Int): Comparator<RankedGlossaryTerm> =
        Comparator { left, right ->
            val scoreOrder = glossaryScore(right.entry, currentPage).compareTo(glossaryScore(left.entry, currentPage))
            if (scoreOrder != 0) return@Comparator scoreOrder
            val recentOrder = right.entry.lastSeenPage.compareTo(left.entry.lastSeenPage)
            if (recentOrder != 0) return@Comparator recentOrder
            val seenOrder = right.entry.seenCount.compareTo(left.entry.seenCount)
            if (seenOrder != 0) return@Comparator seenOrder
            right.index.compareTo(left.index)
        }

    private data class RankedGlossaryTerm(
        val index: Int,
        val entry: GlossaryEntry,
    )

    private fun capCharacters(entries: List<CharacterNote>): List<CharacterNote> {
        if (entries.size <= BookMemoryLimits.MAX_CHARACTERS) return entries
        val locked = entries.filter { it.userEdited }
        val learned = entries.filterNot { it.userEdited }
        val room = (BookMemoryLimits.MAX_CHARACTERS - locked.size).coerceAtLeast(0)
        return (locked + learned.takeLast(room)).take(BookMemoryLimits.MAX_CHARACTERS)
    }
}

object GlossaryTermMatcher {
    class PreparedPage internal constructor(
        internal val normalized: String,
        alternate: String?,
    ) {
        internal val variants: List<PreparedVariant> =
            if (alternate == null) listOf(PreparedVariant(normalized))
            else listOf(PreparedVariant(normalized), PreparedVariant(alternate))
    }

    internal class PreparedVariant(val text: String) {
        val words: List<String> = tokenize(text)
        val compact: String by lazy { text.filterNot { it.isWhitespace() } }
    }

    private const val DASHES = "-‐‑‒–—―−﹣－"
    private val lineEndHyphen = Regex("""(?<=[\p{L}\p{M}])[-‐‑‒–—―−﹣－\u00AD][^\S\r\n]*(?:\r\n|\r|\n|\u2028|\u2029)\s*(?=[\p{L}])""")
    private val recentPages = object : LinkedHashMap<String, PreparedPage>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PreparedPage>?): Boolean = size > 4
    }

    fun prepare(sourceText: String): PreparedPage {
        synchronized(recentPages) {
            recentPages[sourceText]?.let { return it }
        }
        val base = baseNormalize(sourceText)
        val hasBreak = lineEndHyphen.containsMatchIn(base)
        val joined = unify(if (hasBreak) lineEndHyphen.replace(base, "") else base)
        val page = PreparedPage(joined, if (hasBreak) unify(lineEndHyphen.replace(base, " ")) else null)
        synchronized(recentPages) { recentPages[sourceText] = page }
        return page
    }

    fun appearsIn(sourceText: String, term: String): Boolean {
        if (term.isBlank() || sourceText.isEmpty()) return false
        return appearsIn(prepare(sourceText), term)
    }

    /**
     * v86: stricter matching for character-name detection. Fuzzy OCR tolerance never changes the
     * first letter, is off for short forms (< 7 letters, e.g. given-name forms like "Xinghe"),
     * and matching stays on whole-word boundaries.
     */
    fun nameAppearsIn(sourceText: String, term: String): Boolean {
        if (term.isBlank() || sourceText.isEmpty()) return false
        return appearsIn(prepare(sourceText), term, strictName = true)
    }

    fun appearsIn(page: PreparedPage, term: String): Boolean = appearsIn(page, term, strictName = false)

    fun appearsIn(page: PreparedPage, term: String, strictName: Boolean): Boolean {
        val needle = normalize(term)
        if (needle.isEmpty()) return false
        if (usesSubstringMatch(needle)) {
            val compactNeedle = needle.filterNot { it.isWhitespace() }
            return compactNeedle.isNotEmpty() && page.variants.any { it.compact.contains(compactNeedle) }
        }
        val termWords = tokenize(needle)
        if (termWords.isEmpty()) {
            return page.variants.any { it.text.contains(needle) }
        }
        val fuzzy = needle.count { it.isLetter() } >= (if (strictName) 7 else 6) &&
            !com.grokbookreader.app.comic.ComicConsistency.isGenericTitle(needle)
        for (variant in page.variants) {
            val words = variant.words
            val last = termWords.lastIndex
            for (start in 0..words.size - termWords.size) {
                var matched = true
                for (j in termWords.indices) {
                    val ok = wordMatches(termWords[j], words[start + j], j == last, fuzzy, strictName)
                    if (!ok) {
                        matched = false
                        break
                    }
                }
                if (matched) return true
            }
        }
        // Comic bubble grouping already joins line-end hyphenation, including compounds
        // such as "SPIRIT-\nSTONE". Match that exact joined word to a multi-word term.
        if (termWords.size > 1 && needle.count { it.isLetter() } >= 6 &&
            termWords.all { it.length >= 3 }) {
            val combined = termWords.joinToString("")
            if (!strictName && page.variants.any { v -> v.words.any { wordMatches(combined, it, final = true, fuzzy = false) } }) {
                return true
            }
        }
        return false
    }

    internal fun normalize(text: String): String {
        val base = baseNormalize(text)
        return unify(lineEndHyphen.replace(base, ""))
    }

    private fun baseNormalize(text: String): String {
        val nfkc = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC)
            .lowercase(java.util.Locale.ROOT)
        val out = StringBuilder(nfkc.length)
        for (ch in nfkc) {
            when (ch) {
                '‘', '’', '‚', '‛', '′', 'ʼ', 'ʻ', '´', '\u0060' -> out.append('\'')
                '“', '”', '„', '‟', '″', '«', '»' -> out.append('"')
                '\u200B', '\uFEFF' -> Unit
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    private fun unify(text: String): String {
        val out = StringBuilder(text.length)
        var pendingSpace = false
        for (ch in text) {
            if (ch == '\u00AD') continue
            if (ch.isWhitespace() || Character.isSpaceChar(ch) || DASHES.indexOf(ch) >= 0) {
                if (out.isNotEmpty()) pendingSpace = true
            } else {
                if (pendingSpace) out.append(' ')
                pendingSpace = false
                out.append(ch)
            }
        }
        return out.toString()
    }

    private fun isWordChar(ch: Char): Boolean {
        if (Character.isLetterOrDigit(ch) || Character.isSurrogate(ch)) return true
        return when (Character.getType(ch).toByte()) {
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
            else -> false
        }
    }

    private fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            if (!isWordChar(text[i])) {
                i++
                continue
            }
            val start = i
            i++
            while (i < text.length) {
                if (isWordChar(text[i])) {
                    i++
                } else if (text[i] == '\'' && i + 1 < text.length && isWordChar(text[i + 1])) {
                    i++
                } else {
                    break
                }
            }
            out += text.substring(start, i)
        }
        return out
    }

    private fun wordMatches(term: String, page: String, final: Boolean, fuzzy: Boolean, strictName: Boolean = false): Boolean {
        if (term == page) return true
        if (fuzzy && similar(term, page) && (!strictName || term.first() == page.firstOrNull())) return true
        if (!final) return false
        for (suffix in SUFFIXES) {
            if (page.length > suffix.length && page.endsWith(suffix)) {
                val stem = page.substring(0, page.length - suffix.length)
                // The stem must start at the same word boundary as the original page word.
                if (stem == term) return true
                if (suffix == "es" && (stem + "e") == term) return true
                if (fuzzy && similar(term, stem) && (!strictName || term.first() == stem.firstOrNull())) return true
            }
        }
        return false
    }

    private val SUFFIXES = listOf("'s", "s", "es")

    /** One substitution, insertion or deletion. Common OCR pair rn/m counts as one edit. */
    private fun similar(term: String, page: String): Boolean {
        if (term.length < 4) return false
        if (kotlin.math.abs(term.length - page.length) > 1) return false
        // Numeric distinctions (levels, chapters) are meaningful, except OCR 0/O and 1/l.
        if (term.all { !it.isLetter() }) return false

        var prefix = 0
        val minLen = minOf(term.length, page.length)
        while (prefix < minLen && term[prefix] == page[prefix]) prefix++

        fun singleEdit(): Boolean {
            if (term.length == page.length) {
                if (prefix >= term.length) return true
                val a = term[prefix]
                val b = page[prefix]
                if (a.isDigit() && b.isDigit() && a != b) return false
                return term.regionMatches(prefix + 1, page, prefix + 1, term.length - prefix - 1)
            }
            val shorter = if (term.length < page.length) term else page
            val longer = if (term.length < page.length) page else term
            return shorter.regionMatches(prefix, longer, prefix + 1, shorter.length - prefix)
        }
        if (singleEdit()) return true
        return replaceRn(term) == replaceRn(page)
    }

    private fun replaceRn(s: String): String = s.replace("rn", "m")

    private fun usesSubstringMatch(term: String): Boolean {
        var index = 0
        while (index < term.length) {
            val codePoint = term.codePointAt(index)
            if (isNonSpacedScript(codePoint)) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    private fun isNonSpacedScript(codePoint: Int): Boolean =
        when (Character.UnicodeScript.of(codePoint)) {
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.HANGUL,
            Character.UnicodeScript.THAI,
            Character.UnicodeScript.LAO,
            Character.UnicodeScript.KHMER,
            Character.UnicodeScript.MYANMAR,
            -> true
            else -> false
        }
}

object BookMemoryPrompt {
    fun formatBookMemoryForPrompt(
        profile: BookProfile?,
        targetLanguage: String,
        maxPromptChars: Int = BookMemoryLimits.MAX_PROMPT_CHARS,
        relationships: List<RelationshipEntry> = emptyList(),
        sourceLanguage: String = "en",
    ): String {
        if (profile == null || !profile.hasMemory) return ""
        val targetName = LanguageCatalog.languageName(targetLanguage)
        val cap = maxPromptChars.coerceAtLeast(1)
        val relationshipBlock = RelationshipRules.formatBlock(
            relationships,
            (cap * RelationshipRules.PROMPT_SHARE).toInt(),
            targetLanguage,
        )
        // v85: copied untranslated entries are not shown as locked renderings.
        val glossary = prioritizeGlossary(profile.glossary).filterNot {
            GlossaryCopyGuard.isBlockedGlossaryCopy(it, profile.charactersAndAddress, sourceLanguage, targetLanguage)
        }
        val characters = prioritizeCharacters(profile.charactersAndAddress).filterNot {
            GlossaryCopyGuard.isBlockedCharacterCopy(it, sourceLanguage, targetLanguage)
        }
        val header = buildString {
            append("Book memory for consistent translation into ")
            append(targetName)
            append(". Follow these locked glossary terms, character names, forms of address, register, and tone strictly. ")
            append("Locked glossary translations always take precedence over general literary phrasing. ")
            append("Translate only the new page text.\n")
            if (profile.customTranslationRule.isNotBlank()) {
                append("Translation rule: ")
                append(profile.customTranslationRule.trim())
                append('\n')
            }
        }
        val userGlossary = glossary.filter { it.userEdited }
        val learnedGlossary = glossary.filterNot { it.userEdited }
        val userCharacters = characters.filter { it.userEdited }
        val learnedCharacters = characters.filterNot { it.userEdited }
        val required = buildString {
            append(header)
            appendGlossaryBlock(userGlossary)
            appendCharacterBlock(userCharacters)
        }
        val optional = buildString {
            appendGlossaryBlock(learnedGlossary, heading = userGlossary.isEmpty())
            appendCharacterBlock(learnedCharacters, heading = userCharacters.isEmpty())
            if (profile.toneAndStyle.isNotBlank()) {
                append("Tone and style: ")
                append(profile.toneAndStyle.trim())
                append('\n')
            }
            if (profile.rollingSummary.isNotBlank()) {
                append("Rolling summary: ")
                append(profile.rollingSummary.trim())
                append('\n')
            }
        }
        // Relationships are already bounded to their share; optional memory yields space to them.
        val combined = (required + relationshipBlock + optional).trim()
        if (combined.length <= cap) return combined
        val kept = (required + relationshipBlock).trim()
        if (kept.length >= cap) return kept.take(cap).trimEnd()
        val room = cap - (required + relationshipBlock).length
        return (required + relationshipBlock + optional.take(room)).trim().take(cap).trimEnd()
    }

    fun prioritizeGlossary(entries: List<GlossaryEntry>): List<GlossaryEntry> {
        return entries.mapIndexed { index, entry -> index to entry }
            .sortedWith(
                compareByDescending<Pair<Int, GlossaryEntry>> { it.second.userEdited }
                    .thenByDescending { if (it.second.userEdited) it.second.updatedAtMs else 0L }
                    .thenByDescending { it.second.seenCount }
                    .thenByDescending { it.second.lastSeenPage }
                    .thenByDescending { it.second.firstSeenPage }
                    .thenByDescending { it.second.updatedAtMs }
                    .thenByDescending { it.first },
            )
            .map { it.second }
    }

    fun alphabeticalGlossary(entries: List<GlossaryEntry>): List<GlossaryEntry> =
        entries.sortedWith(compareBy({ it.sourceTerm.lowercase() }, { it.sourceTerm }))

    fun alphabeticalCharacters(entries: List<CharacterNote>): List<CharacterNote> =
        entries.sortedWith(compareBy({ it.name.lowercase() }, { it.name }))

    fun prioritizeCharacters(entries: List<CharacterNote>): List<CharacterNote> {
        return entries.mapIndexed { index, note -> index to note }
            .sortedWith(
                compareByDescending<Pair<Int, CharacterNote>> { it.second.userEdited }
                    .thenByDescending { it.second.updatedAtMs }
                    .thenByDescending { it.first },
            )
            .map { it.second }
    }

    fun matchTermsForPage(
        profile: BookProfile?,
        pageText: String,
        sourceLanguage: String = "en",
        targetLanguage: String = "vi",
    ): PageTermMatches {
        if (profile == null || pageText.isBlank()) return PageTermMatches()
        val page = GlossaryTermMatcher.prepare(pageText)
        return PageTermMatches(
            // v85: copied (untranslated) non-user entries are never mandatory.
            glossary = prioritizeGlossary(profile.glossary).filter {
                GlossaryTermMatcher.appearsIn(page, it.sourceTerm) &&
                    !GlossaryCopyGuard.isBlockedGlossaryCopy(it, profile.charactersAndAddress, sourceLanguage, targetLanguage)
            },
            characters = prioritizeCharacters(profile.charactersAndAddress).filter { note ->
                CharacterNamePolicy.allSourceForms(note).any { form ->
                    GlossaryTermMatcher.appearsIn(page, form)
                } && !GlossaryCopyGuard.isBlockedCharacterCopy(note, sourceLanguage, targetLanguage)
            },
        )
    }

    /** v79: exactly the entries injected by [formatMandatoryGlossary]. */
    fun debugMandatoryGlossary(matches: PageTermMatches): List<String> =
        matches.glossary
            .filterNot { com.grokbookreader.app.comic.ComicConsistency.isGenericTitle(it.sourceTerm) }
            .map { it.sourceTerm + " → " + it.targetTerm } +
        matches.characters
            .filterNot { com.grokbookreader.app.comic.ComicConsistency.isGenericTitle(it.name) }
            .map { it.name + " → " + it.targetName }

    fun formatMandatoryGlossary(matchesIn: PageTermMatches): String {
        // v67: generic titles are not name aliases; do not force their glossary rendering.
        val matches = matchesIn.copy(
            glossary = matchesIn.glossary.filterNot { com.grokbookreader.app.comic.ComicConsistency.isGenericTitle(it.sourceTerm) },
            characters = matchesIn.characters.filterNot { com.grokbookreader.app.comic.ComicConsistency.isGenericTitle(it.name) },
        )
        if (matches.glossary.isEmpty() && matches.characters.isEmpty()) return ""
        return buildString {
            append("Mandatory glossary for this page (must use these exact translations):\n")
            matches.glossary.forEach { entry ->
                append("- ")
                append(entry.sourceTerm)
                append(" => ")
                append(entry.targetTerm)
                if (entry.note.isNotBlank()) {
                    append(" (")
                    append(entry.note)
                    append(')')
                }
                append('\n')
            }
            matches.characters.forEach { note ->
                append("- ")
                append(note.name)
                append(" => ")
                append(note.targetName)
                val given = CharacterNamePolicy.givenNameMapping(note)
                if (given != null && given.sourceForms.isNotEmpty()) {
                    append(" (short/given: ")
                    append(given.sourceForms.first())
                    append(" => ")
                    append(given.targetGivenName)
                    append(")")
                }
                if (note.addressStyle.isNotBlank()) {
                    append("; ")
                    append(CharacterNamePolicy.cleanAddressText(note.addressStyle).text)
                }
                if (note.aliases.isNotEmpty()) {
                    append("; aliases in source: ")
                    append(note.aliases.joinToString(", "))
                }
                append('\n')
            }
        }.trim()
    }

    private fun StringBuilder.appendGlossaryBlock(entries: List<GlossaryEntry>, heading: Boolean = true) {
        if (entries.isEmpty()) return
        if (heading) append("Glossary:\n")
        entries.forEach { entry ->
            append("- ")
            append(entry.sourceTerm)
            append(" => ")
            append(entry.targetTerm)
            if (entry.note.isNotBlank()) {
                append(" (")
                append(entry.note)
                append(')')
            }
            append('\n')
        }
    }

    private fun StringBuilder.appendCharacterBlock(entries: List<CharacterNote>, heading: Boolean = true) {
        if (entries.isEmpty()) return
        if (heading) append("Characters and address:\n")
        entries.forEach { note ->
            append("- ")
            append(note.name)
            append(" => ")
            append(note.targetName)
            if (note.addressStyle.isNotBlank()) {
                append("; ")
                append(CharacterNamePolicy.cleanAddressText(note.addressStyle).text)
            }
            if (note.aliases.isNotEmpty()) {
                append("; aliases in source: ")
                append(note.aliases.joinToString(", "))
            }
            if (note.appearance.isNotBlank()) {
                append("; looks: ")
                append(note.appearance.trim())
            }
            append('\n')
        }
    }

    fun buildExtractionPrompt(
        profile: BookProfile,
        sourceText: String,
        translatedText: String,
        sourceLanguage: String,
        targetLanguage: String,
        maxPromptChars: Int = BookMemoryLimits.MAX_PROMPT_CHARS,
    ): BookMemoryExtractionPrompt {
        val rule = profile.customTranslationRule.trim()
        val system = buildString {
            append(BookMemoryExtractorPrompt.systemPrompt(sourceLanguage, targetLanguage))
            if (rule.isNotBlank()) {
                append(" Follow this book translation rule for every new glossary term, character name, and form of address: ")
                append(rule)
            }
        }
        val user = buildString {
            append(
                BookMemoryExtractorPrompt.userPrompt(
                    profile = profile,
                    sourceText = sourceText,
                    translatedText = translatedText,
                    sourceLanguage = sourceLanguage,
                    targetLanguage = targetLanguage,
                    maxPromptChars = maxPromptChars,
                ),
            )
            if (rule.isNotBlank()) {
                append("\n\nBook translation rule:\n")
                append(rule)
            }
        }
        return BookMemoryExtractionPrompt(system = system, user = user)
    }
}

data class BookMemoryExtractionPrompt(
    val system: String,
    val user: String,
)

data class PageTermMatches(
    val glossary: List<GlossaryEntry> = emptyList(),
    val characters: List<CharacterNote> = emptyList(),
)

object BookMemoryExtractorPrompt {
    fun systemPrompt(sourceLanguage: String, targetLanguage: String): String {
        val sourceName = LanguageCatalog.languageName(sourceLanguage)
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return buildString {
            append("You maintain a compact book-memory profile for literary translation from ")
            append(sourceName)
            append(" into ")
            append(targetName)
            append(". Return ONLY a JSON object with keys glossaryUpdates, characterUpdates, relationshipUpdates, toneAndStyle, and rollingSummary. ")
            append("Include only new or refined entries. ")
            append("Add a glossary term or character ONLY when it is genuinely recurring, domain-specific, a proper noun, or ambiguous, and locking its translation is necessary for consistency across the book. ")
            append("Do NOT extract common everyday vocabulary, ordinary verbs or adjectives, or one-off words that appear only once and need no locked translation. ")
            append("If this page introduces no essential new terms, return empty glossaryUpdates and characterUpdates arrays. ")
            append("glossaryUpdates items use sourceTerm, targetTerm, and optional note for those essential recurring terms, proper nouns, idioms, and stable spellings that read well aloud. ")
            append("targetTerm must be the translation or rendering in the TARGET language, written as a native reader of that language would see it. Translate titles, honorifics, ranks, factions, and places; render personal names according to the target-language convention (for example Sino-Vietnamese for Chinese names translated into Vietnamese). Never copy the source term into targetTerm unchanged unless the target language genuinely keeps that term unchanged. ")
            append("characterUpdates items use name, targetName, and addressStyle only for recurring people, locked ")
            append(targetName)
            append(" names, and pronouns, honorifics, formality, or relationships in ")
            append(targetName)
            append(". ")
            append("When the dialogue, narration, or translation makes it clear, record each character's apparent or relative age or peer group in addressStyle, for example \"same-age peer of X\" or \"elder/teacher\". ")
            append("targetName must be the character's proper name in ")
            append(targetName)
            append(", not the source romanization. For Chinese names translated into Vietnamese, use Sino-Vietnamese: Ye Xinghe -> Diệp Tinh Hà, An Xueyun -> An Tuyết Vân. ")
            append("addressStyle and relationship text must contain only pronoun, register, age, and relationship hints. Never put names, nicknames, or pet names there. A nickname is allowed only if it literally appears in the source text, and then only in aliases. ")
            append("Do not invent an older, younger, or higher-status relationship without evidence; same-age classmates, friends, and rivals should be recorded as peers. ")
            append("relationshipUpdates is an array of directed pairs actually shown on this page, each with from and to (character names as in characterUpdates), relation (short, e.g. rivals, older brother, teacher, lovers), optional ageOrStatus (e.g. same age, from is older, from is subordinate), fromSelf = the word from uses for \"I/me\" when talking directly to to, and fromCallsTo = the word from uses for \"you\" when talking directly to to, both exactly as used in the ")
            append(targetName)
            append(" dialogue, plus evidence (the short direct-address line) and direct (true only when from speaks directly to to in that line), and optional since (brief note when the relationship or forms changed). ")
            append("Record forms of address ONLY from lines where from speaks directly to to: the second-person address and the self-reference used in that same exchange. Third-person references, gossip, narration, inner monologue, and lines spoken to someone else must not produce address forms; set direct to false and leave the forms empty. Counter-example: gossip about Raika saying \"chị ấy\" is a third-person reference, not how the speaker addresses Raika, so it is not recorded. ")
            append("Record both directions when both speak. Use only clearly named characters; skip unknown or generic speakers. ")
            append("When a pair's relationship or forms of address change in the story (for example strangers become friends, or a confession), return the new forms with a short since note instead of the old ones. ")
            append("Confirmed forms of address stay the default for each pair. A one-page register shift caused only by the scene's mood or situation (a brief argument, a formal moment, teasing) must not replace them; record a change only when it persists across pages or the story explicitly changes the relationship. ")
            append("characterUpdates items may also include appearance: a short visual description under 80 characters (hair, clothing, distinctive marks) that helps identify the character in comic panels. ")
            append("Add optional pronunciation to glossaryUpdates and characterUpdates only for foreign names kept untranslated: a short respelling using ")
            append(targetName)
            append(" spelling for text-to-speech. ")
            append("You may also return existing names on this page to supply a missing pronunciation, without changing locked terms. ")
            append("toneAndStyle is one or two concise sentences about genre, register, narrator voice, and translation style, and should change only if clearer. ")
            append("rollingSummary is three to five concise sentences of key context. ")
            append("Do not add markdown or commentary.")
        }
    }

    fun userPrompt(
        profile: BookProfile,
        sourceText: String,
        translatedText: String,
        sourceLanguage: String,
        targetLanguage: String,
        maxPromptChars: Int = BookMemoryLimits.MAX_PROMPT_CHARS,
    ): String {
        val sourceName = LanguageCatalog.languageName(sourceLanguage)
        val targetName = LanguageCatalog.languageName(targetLanguage)
        val memory = BookMemoryPrompt.formatBookMemoryForPrompt(
            profile,
            targetLanguage,
            maxPromptChars,
            sourceLanguage = sourceLanguage,
        ).ifBlank { "No book memory yet." }
        return buildString {
            append("Source language: ")
            append(sourceName)
            append("\nTarget language: ")
            append(targetName)
            append("\n\nCurrent book memory:\n")
            append(memory)
            if (profile.relationships.isNotEmpty()) {
                append("\nKnown relationships:\n")
                RelationshipRules.prioritize(profile.relationships).take(40).forEach {
                    append("- ").append(RelationshipRules.formatLine(it, targetLanguage)).append('\n')
                }
            }
            append("\n\nNew page source text (")
            append(sourceName)
            append(") — extract character names, aliases, glossary terms, and relationships strictly from this source text; never invent nicknames:\n")
            append(sourceText.trim())
            append("\n\nIf speakers' relative ages, peer status, or forms of address are clear from the source text, include them in characterUpdates.addressStyle.")
        }
    }
}
