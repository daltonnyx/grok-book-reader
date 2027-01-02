package com.grokbookreader.app.memory

import com.grokbookreader.app.comic.ComicConsistency
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class GraphAlias(
    val sourceForm: String,
    val targetForm: String,
    val page: Int = 0,
    val evidence: String = "",
    val pronunciation: String = "",
    val userEdited: Boolean = false,
)

data class CharacterNode(
    val id: String,
    val canonicalSourceName: String,
    val targetName: String,
    val aliases: List<GraphAlias> = emptyList(),
    val gender: String = "",
    val ageBand: String = "",
    val appearance: String = "",
    val notes: String = "",
    val pronunciation: String = "",
    val userEditedFields: Set<String> = emptySet(),
) {
    fun isUserEdited(field: String): Boolean = field in userEditedFields

    fun allSourceForms(): List<String> {
        val out = LinkedHashSet<String>()
        out += CharacterNamePolicy.spacingVariants(canonicalSourceName)
        aliases.forEach { a ->
            // v86: one-syllable / surname-only aliases never identify a character.
            if (a.sourceForm.trim().length >= 2 && !CharacterNamePolicy.isWeakAlias(a.sourceForm, canonicalSourceName)) {
                out += CharacterNamePolicy.spacingVariants(a.sourceForm)
            }
        }
        // Automatically include given-name variants for multi-word canonical names.
        val synthetic = CharacterNote(canonicalSourceName, targetName, "", aliases = aliases.map { it.sourceForm })
        CharacterNamePolicy.givenNameMapping(synthetic)?.sourceForms?.let { out += it }
        return out.distinctBy { it.lowercase(Locale.ROOT) }
    }

    /** Returns the authoritative target rendering for [sourceText] (alias/given form if only that form appeared, else full targetName). */
    fun expectedTargetForSource(sourceText: String): String {
        val fullHit = CharacterNamePolicy.spacingVariants(canonicalSourceName).any {
            GlossaryTermMatcher.nameAppearsIn(sourceText, it)
        }
        if (fullHit) return targetName.ifBlank { canonicalSourceName }
        for (alias in aliases) {
            if (CharacterNamePolicy.isWeakAlias(alias.sourceForm, canonicalSourceName)) continue
            if (alias.targetForm.isNotBlank() &&
                CharacterNamePolicy.spacingVariants(alias.sourceForm).any { GlossaryTermMatcher.nameAppearsIn(sourceText, it) }
            ) {
                return alias.targetForm
            }
        }
        val synthetic = CharacterNote(canonicalSourceName, targetName, "")
        val given = CharacterNamePolicy.givenNameMapping(synthetic)
        if (given != null && given.sourceForms.any { GlossaryTermMatcher.nameAppearsIn(sourceText, it) }) {
            return given.targetGivenName
        }
        return targetName.ifBlank { canonicalSourceName }
    }

    fun validTargetRenderings(): List<String> {
        val out = LinkedHashSet<String>()
        if (targetName.isNotBlank()) out += targetName
        aliases.forEach { if (it.targetForm.isNotBlank()) out += it.targetForm }
        val synthetic = CharacterNote(canonicalSourceName, targetName, "")
        CharacterNamePolicy.givenNameMapping(synthetic)?.targetGivenName?.let { if (it.isNotBlank()) out += it }
        return out.toList()
    }
}

data class RelationshipEdge(
    val fromId: String,
    val toId: String,
    val relation: String = "",
    val selfPronoun: String = "",
    val addressPronoun: String = "",
    val tone: String = "",
    val since: String = "",
    val confidence: Float = 0.7f,
    val evidence: String = "",
    val userEdited: Boolean = false,
) {
    fun key(): String = "$fromId->$toId"
}

data class CharacterGraph(
    val version: Int = CURRENT_VERSION,
    val bookId: String,
    val nextNodeNumber: Int = 1,
    val nodes: List<CharacterNode> = emptyList(),
    val edges: List<RelationshipEdge> = emptyList(),
    val deniedNames: List<String> = emptyList(),
) {
    fun nodeById(id: String): CharacterNode? =
        nodes.firstOrNull { it.id.equals(id.trim(), ignoreCase = true) }

    fun edge(fromId: String, toId: String): RelationshipEdge? =
        edges.firstOrNull {
            it.fromId.equals(fromId.trim(), ignoreCase = true) &&
                it.toId.equals(toId.trim(), ignoreCase = true)
        }

    fun resolveNodeId(ref: String): String? {
        val clean = ref.trim()
        if (clean.isEmpty() || clean == "?" || clean.equals("unknown", ignoreCase = true)) return null
        nodeById(clean)?.let { return it.id }
        val c = CharacterNamePolicy.compact(clean)
        return nodes.firstOrNull { n ->
            CharacterNamePolicy.compact(n.canonicalSourceName) == c ||
                CharacterNamePolicy.compact(n.targetName) == c ||
                n.allSourceForms().any { CharacterNamePolicy.compact(it) == c }
        }?.id
    }

    /** TTS pronunciation replace pairs (target text -> spoken pronunciation) for every node and alias. */
    fun pronunciationPairs(): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        nodes.forEach { n ->
            if (n.targetName.isNotBlank() && n.pronunciation.isNotBlank()) {
                out[n.targetName] = n.pronunciation
            }
            n.aliases.forEach { a ->
                if (a.targetForm.isNotBlank() && a.pronunciation.isNotBlank()) {
                    out.putIfAbsent(a.targetForm, a.pronunciation)
                }
            }
        }
        return out.entries.map { it.key to it.value }
    }

    companion object {
        const val CURRENT_VERSION = 1
    }
}

object CharacterGraphJson {
    fun encode(graph: CharacterGraph): String {
        val root = JSONObject()
            .put("version", graph.version)
            .put("bookId", graph.bookId)
            .put("nextNodeNumber", graph.nextNodeNumber)
            .put("deniedNames", JSONArray(graph.deniedNames))
        val nodesArr = JSONArray()
        graph.nodes.forEach { n ->
            val aliasesArr = JSONArray()
            n.aliases.forEach { a ->
                aliasesArr.put(
                    JSONObject()
                        .put("sourceForm", a.sourceForm)
                        .put("targetForm", a.targetForm)
                        .put("page", a.page)
                        .put("evidence", a.evidence)
                        .put("pronunciation", a.pronunciation)
                        .put("userEdited", a.userEdited),
                )
            }
            nodesArr.put(
                JSONObject()
                    .put("id", n.id)
                    .put("canonicalSourceName", n.canonicalSourceName)
                    .put("targetName", n.targetName)
                    .put("aliases", aliasesArr)
                    .put("gender", n.gender)
                    .put("ageBand", n.ageBand)
                    .put("appearance", n.appearance)
                    .put("notes", n.notes)
                    .put("pronunciation", n.pronunciation)
                    .put("userEditedFields", JSONArray(n.userEditedFields.toList())),
            )
        }
        val edgesArr = JSONArray()
        graph.edges.forEach { e ->
            edgesArr.put(
                JSONObject()
                    .put("fromId", e.fromId)
                    .put("toId", e.toId)
                    .put("relation", e.relation)
                    .put("selfPronoun", e.selfPronoun)
                    .put("addressPronoun", e.addressPronoun)
                    .put("tone", e.tone)
                    .put("since", e.since)
                    .put("confidence", e.confidence.toDouble())
                    .put("evidence", e.evidence)
                    .put("userEdited", e.userEdited),
            )
        }
        root.put("nodes", nodesArr)
        root.put("edges", edgesArr)
        return root.toString()
    }

    fun decode(raw: String?): CharacterGraph? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val root = JSONObject(raw)
            val bookId = root.optString("bookId").trim()
            if (bookId.isEmpty()) return null
            val nodesArr = root.optJSONArray("nodes") ?: JSONArray()
            val nodes = buildList {
                for (i in 0 until nodesArr.length()) {
                    val o = nodesArr.optJSONObject(i) ?: continue
                    val id = o.optString("id").trim()
                    val src = o.optString("canonicalSourceName").trim()
                    if (id.isEmpty() || src.isEmpty()) continue
                    val aliasesArr = o.optJSONArray("aliases") ?: JSONArray()
                    val aliases = buildList {
                        for (j in 0 until aliasesArr.length()) {
                            val a = aliasesArr.optJSONObject(j) ?: continue
                            val sf = a.optString("sourceForm").trim()
                            if (sf.isEmpty()) continue
                            add(
                                GraphAlias(
                                    sourceForm = sf,
                                    targetForm = a.optString("targetForm").trim(),
                                    page = a.optInt("page", 0),
                                    evidence = a.optString("evidence").trim(),
                                    pronunciation = a.optString("pronunciation").trim(),
                                    userEdited = a.optBoolean("userEdited", false),
                                ),
                            )
                        }
                    }
                    val editedArr = o.optJSONArray("userEditedFields") ?: JSONArray()
                    val edited = buildSet {
                        for (j in 0 until editedArr.length()) {
                            editedArr.optString(j).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                        }
                    }
                    add(
                        CharacterNode(
                            id = id,
                            canonicalSourceName = src,
                            targetName = o.optString("targetName").trim().ifBlank { src },
                            aliases = aliases,
                            gender = o.optString("gender").trim(),
                            ageBand = o.optString("ageBand").trim(),
                            appearance = o.optString("appearance").trim(),
                            notes = o.optString("notes").trim(),
                            pronunciation = o.optString("pronunciation").trim(),
                            userEditedFields = edited,
                        ),
                    )
                }
            }
            val edgesArr = root.optJSONArray("edges") ?: JSONArray()
            val edges = buildList {
                for (i in 0 until edgesArr.length()) {
                    val o = edgesArr.optJSONObject(i) ?: continue
                    val fromId = o.optString("fromId").trim()
                    val toId = o.optString("toId").trim()
                    if (fromId.isEmpty() || toId.isEmpty() || fromId == toId) continue
                    add(
                        RelationshipEdge(
                            fromId = fromId,
                            toId = toId,
                            relation = o.optString("relation").trim(),
                            selfPronoun = o.optString("selfPronoun").trim(),
                            addressPronoun = o.optString("addressPronoun").trim(),
                            tone = o.optString("tone").trim(),
                            since = o.optString("since").trim(),
                            confidence = o.optDouble("confidence", 0.7).toFloat(),
                            evidence = o.optString("evidence").trim(),
                            userEdited = o.optBoolean("userEdited", false),
                        ),
                    )
                }
            }
            val deniedArr = root.optJSONArray("deniedNames") ?: JSONArray()
            val denied = buildList {
                for (i in 0 until deniedArr.length()) {
                    deniedArr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                }
            }
            val maxNum = nodes.mapNotNull { it.id.removePrefix("C").toIntOrNull() }.maxOrNull() ?: 0
            CharacterGraph(
                version = root.optInt("version", CharacterGraph.CURRENT_VERSION),
                bookId = bookId,
                nextNodeNumber = maxOf(root.optInt("nextNodeNumber", 1), maxNum + 1),
                nodes = nodes,
                edges = edges,
                deniedNames = denied,
            )
        }.getOrNull()
    }
}

class CharacterGraphStore(private val storageDir: File?) {
    private val cache = HashMap<String, CharacterGraph>()

    private fun safeBookId(bookId: String): String =
        bookId.ifBlank { "none" }.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)

    private fun file(bookId: String): File? = storageDir?.let { File(File(it, safeBookId(bookId)), FILE_NAME) }

    @Synchronized
    fun get(bookId: String): CharacterGraph? {
        cache[bookId]?.let { return it }
        val f = file(bookId)
        if (f == null || !f.isFile) return null
        val decoded = runCatching { CharacterGraphJson.decode(f.readText(Charsets.UTF_8)) }.getOrNull()
        if (decoded != null) cache[bookId] = decoded
        return decoded
    }

    /** v86: optional sink for cleanup notes (wired to the Error Log). */
    @Volatile
    var onCleanupLog: ((String) -> Unit)? = null

    private fun cleanDenied(graph: CharacterGraph, profile: BookProfile?): CharacterGraph {
        val chars = (profile?.charactersAndAddress.orEmpty()) + graph.nodes.map {
            CharacterNote(it.canonicalSourceName, it.targetName, "", aliases = it.aliases.map { a -> a.sourceForm })
        }
        val (kept, removed) = CharacterNamePolicy.deniedCleanup(graph.deniedNames, chars, profile?.glossary.orEmpty())
        if (removed.isEmpty()) return graph
        val cleaned = graph.copy(deniedNames = kept)
        save(cleaned)
        onCleanupLog?.invoke("v86 removed denied name(s) from character graph of '" + (profile?.title ?: graph.bookId) + "': " + removed.joinToString())
        return cleaned
    }

    @Synchronized
    fun getOrMigrate(profile: BookProfile, targetLanguage: String): CharacterGraph {
        get(profile.id)?.let { return cleanDenied(it, profile) }
        val migrated = CharacterGraphMigration.fromBookProfile(profile, targetLanguage)
        save(migrated)
        return migrated
    }

    @Synchronized
    fun save(graph: CharacterGraph) {
        cache[graph.bookId] = graph
        val f = file(graph.bookId) ?: return
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(CharacterGraphJson.encode(graph), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(CharacterGraphJson.encode(graph), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    @Synchronized
    fun delete(bookId: String) {
        cache.remove(bookId)
        file(bookId)?.delete()
    }

    companion object {
        const val FILE_NAME = "graph.json"
    }
}

object CharacterGraphMigration {
    /** Migrates a v71 [BookProfile] into a versioned [CharacterGraph], preserving all user-edited fields and deniedNames. */
    fun fromBookProfile(profile: BookProfile, targetLanguage: String): CharacterGraph {
        val clean = CharacterNamePolicy.sanitizeProfile(profile, targetLanguage).profile
        var nextNum = 1
        val idByCompactName = LinkedHashMap<String, String>()
        val nodes = clean.charactersAndAddress.mapNotNull { note ->
            val src = note.name.trim()
            if (src.isEmpty() || ComicConsistency.isGenericTitle(src)) return@mapNotNull null
            val id = "C" + (nextNum++)
            val target = note.targetName.trim().ifBlank { src }
            val aliases = mutableListOf<GraphAlias>()
            val given = CharacterNamePolicy.givenNameMapping(note)
            if (given != null && given.sourceForms.isNotEmpty()) {
                val primaryGiven = given.sourceForms.first()
                aliases += GraphAlias(
                    sourceForm = primaryGiven,
                    targetForm = given.targetGivenName,
                    userEdited = note.userEdited,
                )
            }
            note.aliases.forEach { a ->
                val cleanA = a.trim()
                if (cleanA.length >= 2 &&
                    !ComicConsistency.isGenericTitle(cleanA) &&
                    aliases.none { CharacterNamePolicy.compact(it.sourceForm) == CharacterNamePolicy.compact(cleanA) }
                ) {
                    aliases += GraphAlias(
                        sourceForm = cleanA,
                        targetForm = if (given != null && CharacterNamePolicy.compact(cleanA) == CharacterNamePolicy.compact(given.sourceForms.first())) {
                            given.targetGivenName
                        } else {
                            target
                        },
                        userEdited = note.userEdited,
                    )
                }
            }
            val editedFields = buildSet {
                if (note.userEdited) {
                    add("targetName")
                    add("notes")
                    add("aliases")
                    if (note.appearance.isNotBlank()) add("appearance")
                }
                if (note.pronunciationUserEdited) add("pronunciation")
            }
            val node = CharacterNode(
                id = id,
                canonicalSourceName = src,
                targetName = target,
                aliases = aliases,
                appearance = note.appearance.trim(),
                notes = note.addressStyle.trim(),
                pronunciation = note.pronunciation.trim(),
                userEditedFields = editedFields,
            )
            idByCompactName[CharacterNamePolicy.compact(src)] = id
            idByCompactName[CharacterNamePolicy.compact(target)] = id
            node.allSourceForms().forEach { idByCompactName.putIfAbsent(CharacterNamePolicy.compact(it), id) }
            node
        }

        val edges = LinkedHashMap<String, RelationshipEdge>()
        clean.relationships.forEach { rel ->
            val fromId = idByCompactName[CharacterNamePolicy.compact(rel.from)] ?: return@forEach
            val toId = idByCompactName[CharacterNamePolicy.compact(rel.to)] ?: return@forEach
            if (fromId == toId) return@forEach
            val edge = RelationshipEdge(
                fromId = fromId,
                toId = toId,
                relation = rel.relation.trim(),
                selfPronoun = rel.fromSelf.trim(),
                addressPronoun = rel.fromCallsTo.trim(),
                tone = rel.ageOrStatus.trim(),
                since = rel.since.trim(),
                confidence = if (rel.formsConfirmed || rel.userEdited) 0.95f else 0.7f,
                evidence = rel.evidence.trim(),
                userEdited = rel.userEdited,
            )
            edges[edge.key()] = edge
        }

        return CharacterGraph(
            version = CharacterGraph.CURRENT_VERSION,
            bookId = clean.id,
            nextNodeNumber = nextNum,
            nodes = nodes,
            edges = edges.values.toList(),
            deniedNames = clean.deniedNames,
        )
    }

    /** Projects [graph] back onto [profile] so legacy UI/prompt readers stay synchronized. */
    fun syncToBookProfile(profile: BookProfile, graph: CharacterGraph): BookProfile {
        val byId = graph.nodes.associateBy { it.id }
        val chars = graph.nodes.map { n ->
            CharacterNote(
                name = n.canonicalSourceName,
                targetName = n.targetName,
                addressStyle = n.notes,
                userEdited = n.isUserEdited("targetName") || n.isUserEdited("notes"),
                appearance = n.appearance,
                pronunciation = n.pronunciation,
                pronunciationUserEdited = n.isUserEdited("pronunciation"),
                aliases = n.aliases.map { it.sourceForm }.distinctBy { it.lowercase(Locale.ROOT) },
            )
        }
        val rels = graph.edges.mapNotNull { e ->
            val from = byId[e.fromId]?.canonicalSourceName ?: return@mapNotNull null
            val to = byId[e.toId]?.canonicalSourceName ?: return@mapNotNull null
            RelationshipEntry(
                from = from,
                to = to,
                relation = e.relation,
                ageOrStatus = e.tone,
                fromSelf = e.selfPronoun,
                fromCallsTo = e.addressPronoun,
                userEdited = e.userEdited,
                since = e.since,
                formsConfirmed = e.userEdited || e.confidence >= 0.85f,
                evidence = e.evidence,
            )
        }
        return profile.copy(
            charactersAndAddress = chars,
            relationships = rels,
            deniedNames = graph.deniedNames,
        )
    }
}

object CharacterGraphPrompt {
    data class Subgraph(
        val nodes: List<CharacterNode>,
        val edges: List<RelationshipEdge>,
        val matchedNodeIds: Set<String>,
    )

    fun detectNodesInSource(graph: CharacterGraph, sourceText: String): List<CharacterNode> {
        if (sourceText.isBlank() || graph.nodes.isEmpty()) return emptyList()
        return graph.nodes.filter { node ->
            node.allSourceForms().any { form -> GlossaryTermMatcher.nameAppearsIn(sourceText, form) }
        }
    }

    /**
     * Selects only the characters detected on the current page/chunk plus up to [maxRecentCast]
     * recent-cast nodes, and all directed edges between selected nodes.
     */
    fun selectSubgraph(
        graph: CharacterGraph,
        sourceText: String,
        recentCastRefs: List<String> = emptyList(),
        maxRecentCast: Int = 4,
    ): Subgraph {
        val detected = detectNodesInSource(graph, sourceText)
        val matchedIds = detected.map { it.id }.toSet()
        val selected = LinkedHashMap<String, CharacterNode>()
        detected.forEach { selected[it.id] = it }
        var addedRecent = 0
        for (ref in recentCastRefs) {
            if (addedRecent >= maxRecentCast) break
            val id = graph.resolveNodeId(ref) ?: continue
            if (id in selected) continue
            val node = graph.nodeById(id) ?: continue
            selected[id] = node
            addedRecent++
        }
        val selectedIds = selected.keys
        val edges = graph.edges.filter { it.fromId in selectedIds && it.toId in selectedIds }
        return Subgraph(
            nodes = selected.values.toList(),
            edges = edges,
            matchedNodeIds = matchedIds,
        )
    }

    fun formatSubgraph(
        subgraph: Subgraph,
        includeAppearance: Boolean = false,
        sourceLanguage: String = "en",
        targetLanguage: String = "vi",
    ): String {
        if (subgraph.nodes.isEmpty()) return ""
        return buildString {
            append("CHARACTERS ON THIS PAGE (use these renderings exactly; never invent names)\n")
            subgraph.nodes.forEach { n ->
                append("[").append(n.id).append("] ")
                // v85: a copied, untranslated title is not an enforced rendering.
                val copiedTitle = GlossaryCopyGuard.isBlockedCharacterCopy(
                    n.canonicalSourceName, n.targetName, n.isUserEdited("targetName"), sourceLanguage, targetLanguage,
                )
                if (copiedTitle) {
                    append(n.canonicalSourceName).append(" → (translate the title into the target language)")
                } else {
                    append(n.canonicalSourceName).append(" → ").append(n.targetName)
                }
                val aliasSummary = n.aliases
                    .filter { it.sourceForm.isNotBlank() && it.targetForm.isNotBlank() }
                    // v85: drop copied, untranslated title aliases.
                    .filterNot {
                        GlossaryCopyGuard.isBlockedCharacterCopy(
                            it.sourceForm, it.targetForm, n.isUserEdited("targetName"), sourceLanguage, targetLanguage,
                        )
                    }
                    .distinctBy { it.sourceForm.lowercase(Locale.ROOT) }
                    .take(3)
                    .joinToString(", ") { "${it.sourceForm} → ${it.targetForm}" }
                if (aliasSummary.isNotBlank()) {
                    append(" | also: ").append(aliasSummary)
                }
                val meta = listOf(n.gender, n.ageBand).filter { it.isNotBlank() }.joinToString(", ")
                if (meta.isNotBlank()) append(" | ").append(meta)
                if (includeAppearance && n.appearance.isNotBlank()) {
                    append(" | looks: ").append(n.appearance)
                }
                append('\n')
            }
            if (subgraph.edges.isNotEmpty()) {
                append("RELATIONSHIPS (speaker → listener: self / you, tone)\n")
                subgraph.edges.forEach { e ->
                    append(e.fromId).append(" → ").append(e.toId).append(": ")
                    val pronouns = listOf(e.selfPronoun, e.addressPronoun).filter { it.isNotBlank() }.joinToString(" / ")
                    if (pronouns.isNotBlank()) append(pronouns)
                    val desc = listOf(e.relation, e.tone).filter { it.isNotBlank() }.joinToString(", ")
                    if (desc.isNotBlank()) {
                        if (pronouns.isNotBlank()) append(", ")
                        append(desc)
                    }
                    append('\n')
                }
            }
        }.trim()
    }
}
