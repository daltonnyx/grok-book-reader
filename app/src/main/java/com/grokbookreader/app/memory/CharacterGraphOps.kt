package com.grokbookreader.app.memory

import com.grokbookreader.app.comic.ComicConsistency
import org.json.JSONObject
import java.util.Locale

sealed class GraphOp {
    abstract val evidence: String

    data class AddNode(
        val canonicalSourceName: String,
        val targetName: String,
        val gender: String = "",
        val ageBand: String = "",
        val notes: String = "",
        override val evidence: String = "",
    ) : GraphOp()

    data class AddAlias(
        val nodeId: String,
        val sourceForm: String,
        val targetForm: String,
        val page: Int = 0,
        override val evidence: String = "",
    ) : GraphOp()

    data class SetTargetName(
        val nodeId: String,
        val targetName: String,
        override val evidence: String = "",
    ) : GraphOp()

    data class SetEdge(
        val fromId: String,
        val toId: String,
        val relation: String = "",
        val selfPronoun: String = "",
        val addressPronoun: String = "",
        val tone: String = "",
        val since: String = "",
        val confidence: Float = 0.75f,
        override val evidence: String = "",
    ) : GraphOp()

    data class MergeNodes(
        val keepId: String,
        val mergeId: String,
        override val evidence: String = "",
    ) : GraphOp()

    data class SetAppearance(
        val nodeId: String,
        val appearance: String,
        override val evidence: String = "",
    ) : GraphOp()
}

data class OpRejection(
    val opType: String,
    val reason: String,
)

data class OpApplyResult(
    val graph: CharacterGraph,
    val appliedCount: Int,
    val rejections: List<OpRejection>,
)

object CharacterGraphOps {

    fun evidenceInSource(evidence: String, sourceText: String): Boolean {
        val ev = evidence.trim()
        if (ev.length < 2 || sourceText.isBlank()) return false
        val normSource = normalizeSpace(sourceText)
        val normEv = normalizeSpace(ev)
        if (normSource.contains(normEv, ignoreCase = true)) return true
        val foldedSource = CharacterNamePolicy.fold(sourceText)
        val foldedEv = CharacterNamePolicy.fold(ev)
        return foldedEv.length >= 2 && foldedSource.contains(foldedEv)
    }

    private fun normalizeSpace(text: String): String =
        text.replace(Regex("\\s+"), " ").trim()

    fun isDenied(name: String, deniedNames: List<String>): Boolean {
        val f = CharacterNamePolicy.fold(name)
        if (f.isEmpty()) return false
        return deniedNames.any { CharacterNamePolicy.fold(it) == f }
    }

    fun parseOps(raw: String): List<GraphOp> {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        val root = runCatching { JSONObject(raw.substring(start, end + 1)) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("ops") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val type = o.optString("op").ifBlank { o.optString("type") }.trim().lowercase(Locale.ROOT)
                val ev = o.optString("evidence").trim()
                when (type) {
                    "add_node" -> {
                        val src = o.optString("canonicalSourceName").ifBlank { o.optString("name") }.trim()
                        val tgt = o.optString("targetName").trim()
                        if (src.isNotEmpty()) {
                            add(GraphOp.AddNode(src, tgt.ifBlank { src }, o.optString("gender").trim(), o.optString("ageBand").trim(), o.optString("notes").trim(), ev))
                        }
                    }
                    "add_alias" -> {
                        val id = o.optString("nodeId").ifBlank { o.optString("id") }.trim()
                        val sf = o.optString("sourceForm").ifBlank { o.optString("alias") }.trim()
                        val tf = o.optString("targetForm").trim()
                        if (id.isNotEmpty() && sf.isNotEmpty()) add(GraphOp.AddAlias(id, sf, tf, o.optInt("page", 0), ev))
                    }
                    "set_target_name" -> {
                        val id = o.optString("nodeId").ifBlank { o.optString("id") }.trim()
                        val tgt = o.optString("targetName").trim()
                        if (id.isNotEmpty() && tgt.isNotEmpty()) add(GraphOp.SetTargetName(id, tgt, ev))
                    }
                    "set_edge" -> {
                        val from = o.optString("fromId").ifBlank { o.optString("from") }.trim()
                        val to = o.optString("toId").ifBlank { o.optString("to") }.trim()
                        if (from.isNotEmpty() && to.isNotEmpty()) {
                            add(GraphOp.SetEdge(from, to, o.optString("relation").trim(), o.optString("selfPronoun").trim(), o.optString("addressPronoun").trim(), o.optString("tone").trim(), o.optString("since").trim(), o.optDouble("confidence", 0.75).toFloat(), ev))
                        }
                    }
                    "merge_nodes" -> {
                        val keep = o.optString("keepId").trim()
                        val merge = o.optString("mergeId").trim()
                        if (keep.isNotEmpty() && merge.isNotEmpty()) add(GraphOp.MergeNodes(keep, merge, ev))
                    }
                    "set_appearance" -> {
                        val id = o.optString("nodeId").ifBlank { o.optString("id") }.trim()
                        val app = o.optString("appearance").trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS)
                        if (id.isNotEmpty() && app.isNotEmpty()) add(GraphOp.SetAppearance(id, app, ev))
                    }
                }
            }
        }
    }

    fun applyOps(
        graph: CharacterGraph,
        ops: List<GraphOp>,
        sourceText: String,
        targetLanguage: String,
    ): OpApplyResult {
        var current = graph
        var applied = 0
        val rejections = mutableListOf<OpRejection>()

        for (op in ops) {
            when (op) {
                is GraphOp.AddNode -> {
                    val src = op.canonicalSourceName.trim()
                    var tgt = op.targetName.trim().ifBlank { src }
                    if (ComicConsistency.isGenericTitle(src)) {
                        rejections += OpRejection("add_node", "generic title rejected: " + src)
                        continue
                    }
                    if (!evidenceInSource(op.evidence, sourceText) || !evidenceInSource(src, sourceText)) {
                        rejections += OpRejection("add_node", "evidence or name not in source: " + src)
                        continue
                    }
                    if (isDenied(tgt, current.deniedNames)) {
                        rejections += OpRejection("add_node", "target in deniedNames: " + tgt)
                        continue
                    }
                    if (CharacterNamePolicy.isUntranslated(src, tgt)) {
                        CharacterNamePolicy.suggestedTargetName(src, targetLanguage)?.let { tgt = it }
                    }
                    val existingId = current.resolveNodeId(src)
                    if (existingId != null) {
                        rejections += OpRejection("add_node", "node already exists: " + existingId)
                        continue
                    }
                    val id = "C" + current.nextNodeNumber
                    val aliases = mutableListOf<GraphAlias>()
                    CharacterNamePolicy.givenNameMapping(CharacterNote(src, tgt, ""))?.let { g ->
                        if (g.sourceForms.isNotEmpty()) {
                            aliases += GraphAlias(g.sourceForms.first(), g.targetGivenName, evidence = op.evidence)
                        }
                    }
                    val node = CharacterNode(
                        id = id,
                        canonicalSourceName = src,
                        targetName = tgt,
                        aliases = aliases,
                        gender = op.gender,
                        ageBand = op.ageBand,
                        notes = CharacterNamePolicy.cleanAddressText(op.notes, sourceText).text,
                    )
                    current = current.copy(nextNodeNumber = current.nextNodeNumber + 1, nodes = current.nodes + node)
                    applied++
                }
                is GraphOp.AddAlias -> {
                    val node = current.nodeById(op.nodeId)
                    if (node == null) {
                        rejections += OpRejection("add_alias", "unknown nodeId: " + op.nodeId)
                        continue
                    }
                    val sf = op.sourceForm.trim()
                    val tf = op.targetForm.trim().ifBlank { node.targetName }
                    if (ComicConsistency.isGenericTitle(sf)) {
                        rejections += OpRejection("add_alias", "generic title alias rejected: " + sf)
                        continue
                    }
                    if (!evidenceInSource(op.evidence, sourceText) || !evidenceInSource(sf, sourceText)) {
                        rejections += OpRejection("add_alias", "alias or evidence not in source: " + sf)
                        continue
                    }
                    if (isDenied(tf, current.deniedNames)) {
                        rejections += OpRejection("add_alias", "alias target in deniedNames: " + tf)
                        continue
                    }
                    val exists = node.aliases.any { CharacterNamePolicy.compact(it.sourceForm) == CharacterNamePolicy.compact(sf) }
                    if (exists) continue
                    val updatedNode = node.copy(aliases = node.aliases + GraphAlias(sf, tf, op.page, op.evidence))
                    current = current.copy(nodes = current.nodes.map { if (it.id == node.id) updatedNode else it })
                    applied++
                }
                is GraphOp.SetTargetName -> {
                    val node = current.nodeById(op.nodeId)
                    if (node == null) {
                        rejections += OpRejection("set_target_name", "unknown nodeId: " + op.nodeId)
                        continue
                    }
                    if (node.isUserEdited("targetName")) {
                        rejections += OpRejection("set_target_name", "targetName is user-edited: " + node.id)
                        continue
                    }
                    if (!evidenceInSource(op.evidence, sourceText)) {
                        rejections += OpRejection("set_target_name", "evidence not in source")
                        continue
                    }
                    if (isDenied(op.targetName, current.deniedNames)) {
                        rejections += OpRejection("set_target_name", "target in deniedNames: " + op.targetName)
                        continue
                    }
                    val updatedNode = node.copy(targetName = op.targetName.trim())
                    current = current.copy(nodes = current.nodes.map { if (it.id == node.id) updatedNode else it })
                    applied++
                }
                is GraphOp.SetEdge -> {
                    val fromId = current.resolveNodeId(op.fromId)
                    val toId = current.resolveNodeId(op.toId)
                    if (fromId == null || toId == null || fromId == toId) {
                        rejections += OpRejection("set_edge", "invalid edge endpoints: " + op.fromId + "->" + op.toId)
                        continue
                    }
                    if (!evidenceInSource(op.evidence, sourceText)) {
                        rejections += OpRejection("set_edge", "edge evidence not in source")
                        continue
                    }
                    val existing = current.edge(fromId, toId)
                    if (existing != null && existing.userEdited) {
                        rejections += OpRejection("set_edge", "edge is user-edited: " + fromId + "->" + toId)
                        continue
                    }
                    val selfValue = op.selfPronoun.trim().ifBlank { existing?.selfPronoun.orEmpty() }
                    val addressValue = op.addressPronoun.trim().ifBlank { existing?.addressPronoun.orEmpty() }
                    if (looksLikeCharacterName(current, selfValue) || looksLikeCharacterName(current, addressValue)) {
                        rejections += OpRejection("set_edge", "pronoun matches a character name or alias: " + selfValue + " / " + addressValue)
                        continue
                    }
                    val nextEdge = RelationshipEdge(
                        fromId = fromId,
                        toId = toId,
                        relation = CharacterNamePolicy.cleanAddressText(op.relation, sourceText).text.ifBlank { existing?.relation.orEmpty() },
                        selfPronoun = op.selfPronoun.trim().ifBlank { existing?.selfPronoun.orEmpty() },
                        addressPronoun = op.addressPronoun.trim().ifBlank { existing?.addressPronoun.orEmpty() },
                        tone = CharacterNamePolicy.cleanAddressText(op.tone, sourceText).text.ifBlank { existing?.tone.orEmpty() },
                        since = op.since.trim().ifBlank { existing?.since.orEmpty() },
                        confidence = op.confidence.coerceIn(0f, 1f),
                        evidence = op.evidence,
                        userEdited = false,
                    )
                    val remaining = current.edges.filterNot { it.fromId == fromId && it.toId == toId }
                    current = current.copy(edges = remaining + nextEdge)
                    applied++
                }
                is GraphOp.MergeNodes -> {
                    if (!evidenceInSource(op.evidence, sourceText)) {
                        rejections += OpRejection("merge_nodes", "merge evidence not in source")
                        continue
                    }
                    val merged = mergeNodes(current, op.keepId, op.mergeId)
                    if (merged == null) {
                        rejections += OpRejection("merge_nodes", "invalid merge: " + op.keepId + " <- " + op.mergeId)
                        continue
                    }
                    current = merged
                    applied++
                }
                is GraphOp.SetAppearance -> {
                    val node = current.nodeById(op.nodeId)
                    if (node == null) {
                        rejections += OpRejection("set_appearance", "unknown nodeId: " + op.nodeId)
                        continue
                    }
                    if (node.isUserEdited("appearance")) {
                        rejections += OpRejection("set_appearance", "appearance is user-edited: " + node.id)
                        continue
                    }
                    val cleanApp = CharacterNamePolicy.stripDeniedFromText(op.appearance, current.deniedNames)
                    if (cleanApp.isBlank()) continue
                    val updatedNode = node.copy(appearance = cleanApp.take(BookMemoryLimits.MAX_APPEARANCE_CHARS))
                    current = current.copy(nodes = current.nodes.map { if (it.id == node.id) updatedNode else it })
                    applied++
                }
            }
        }
        return OpApplyResult(current, applied, rejections)
    }

    fun mergeNodes(graph: CharacterGraph, keepId: String, mergeId: String): CharacterGraph? {
        if (keepId.equals(mergeId, ignoreCase = true)) return null
        val keep = graph.nodeById(keepId) ?: return null
        val drop = graph.nodeById(mergeId) ?: return null

        val extraAliases = mutableListOf<GraphAlias>()
        if (CharacterNamePolicy.compact(drop.canonicalSourceName) != CharacterNamePolicy.compact(keep.canonicalSourceName)) {
            val dropTargetValid = CharacterNamePolicy.fold(drop.targetName) in keep.validTargetRenderings().map { CharacterNamePolicy.fold(it) }
            extraAliases += GraphAlias(
                sourceForm = drop.canonicalSourceName,
                targetForm = if (dropTargetValid) drop.targetName else keep.targetName,
            )
        }
        val combinedAliases = (keep.aliases + extraAliases + drop.aliases)
            .distinctBy { CharacterNamePolicy.compact(it.sourceForm) }
            .filter { CharacterNamePolicy.compact(it.sourceForm) != CharacterNamePolicy.compact(keep.canonicalSourceName) }

        val updatedKeep = keep.copy(
            aliases = combinedAliases,
            gender = keep.gender.ifBlank { drop.gender },
            ageBand = keep.ageBand.ifBlank { drop.ageBand },
            appearance = keep.appearance.ifBlank { drop.appearance },
            notes = keep.notes.ifBlank { drop.notes },
            pronunciation = keep.pronunciation.ifBlank { drop.pronunciation },
        )

        val validKeepFolds = updatedKeep.validTargetRenderings().map { CharacterNamePolicy.fold(it) }.toSet()
        val extraDenied = if (drop.targetName.isNotBlank() &&
            !CharacterNamePolicy.isUntranslated(drop.canonicalSourceName, drop.targetName) &&
            CharacterNamePolicy.fold(drop.targetName) !in validKeepFolds
        ) listOf(drop.targetName) else emptyList()

        val rewrittenEdges = LinkedHashMap<String, RelationshipEdge>()
        graph.edges.forEach { e ->
            val nf = if (e.fromId == drop.id) keep.id else e.fromId
            val nt = if (e.toId == drop.id) keep.id else e.toId
            if (nf == nt) return@forEach
            val rewritten = e.copy(fromId = nf, toId = nt)
            val prev = rewrittenEdges[rewritten.key()]
            if (prev == null || (rewritten.userEdited && !prev.userEdited) || (!prev.userEdited && rewritten.confidence > prev.confidence)) {
                rewrittenEdges[rewritten.key()] = rewritten
            }
        }

        val nextNodes = graph.nodes.filterNot { it.id == drop.id }.map { if (it.id == keep.id) updatedKeep else it }
        val nextDenied = (graph.deniedNames + extraDenied).distinctBy { CharacterNamePolicy.fold(it) }
        return graph.copy(nodes = nextNodes, edges = rewrittenEdges.values.toList(), deniedNames = nextDenied)
    }

    fun opsPromptInstruction(): String =
        "Emit character/relationship updates as JSON {\"ops\":[...]} using only: " +
            "add_node, add_alias, set_target_name, set_edge, merge_nodes, set_appearance. " +
            "Every op MUST include an exact \"evidence\" quote copied verbatim from the source text; never invent nicknames. targetName and targetForm must be the rendering in the TARGET language as a native reader would see it (translate titles, honorifics and ranks; names per target-language convention, e.g. Sino-Vietnamese for Chinese names into Vietnamese), never a copy of the source unless the target language genuinely keeps it unchanged."

    private fun looksLikeCharacterName(graph: CharacterGraph, value: String): Boolean {
        val v = value.trim()
        if (v.length < 2) return false
        return graph.nodes.any { node ->
            node.allSourceForms().any { it.equals(v, ignoreCase = true) } ||
                node.validTargetRenderings().any { it.equals(v, ignoreCase = true) }
        }
    }
}