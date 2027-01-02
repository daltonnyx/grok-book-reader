package com.grokbookreader.app.memory

import com.grokbookreader.app.comic.ComicConsistency
import org.json.JSONObject
import java.util.Locale

data class BookChunkMeta(
    val names: List<String> = emptyList(),
    val pairs: List<Pair<String, String>> = emptyList(),
) {
    companion object {
        const val OPEN = "<<<GRAPH>>>"
        const val CLOSE = "<<<END_GRAPH>>>"

        fun promptInstruction(): String =
            "After the translation, append " + OPEN +
                "{\"names\":[\"C1\"],\"pairs\":[[\"C1\",\"C2\"]]}" +
                CLOSE + " listing only character IDs named or speaking in this chunk (empty arrays if none)."

        fun parseAndStrip(raw: String): Pair<String, BookChunkMeta> {
            val start = raw.indexOf(OPEN)
            if (start < 0) return raw to BookChunkMeta()
            val end = raw.indexOf(CLOSE, start + OPEN.length)
            val body = if (end >= 0) {
                (raw.substring(0, start) + raw.substring(end + CLOSE.length)).trim()
            } else {
                raw.substring(0, start).trim()
            }
            val jsonStr = if (end >= 0) {
                raw.substring(start + OPEN.length, end).trim()
            } else {
                raw.substring(start + OPEN.length).trim()
            }
            val meta = runCatching {
                val obj = JSONObject(jsonStr)
                val namesArr = obj.optJSONArray("names")
                val names = buildList {
                    if (namesArr != null) {
                        for (i in 0 until namesArr.length()) {
                            namesArr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                        }
                    }
                }
                val pairsArr = obj.optJSONArray("pairs")
                val pairs = buildList {
                    if (pairsArr != null) {
                        for (i in 0 until pairsArr.length()) {
                            val pair = pairsArr.optJSONArray(i) ?: continue
                            if (pair.length() >= 2) {
                                val a = pair.optString(0).trim()
                                val b = pair.optString(1).trim()
                                if (a.isNotEmpty() && b.isNotEmpty()) add(a to b)
                            }
                        }
                    }
                }
                BookChunkMeta(names = names, pairs = pairs)
            }.getOrDefault(BookChunkMeta())
            return body to meta
        }
    }
}

object CharacterGraphGuard {
    data class GuardFix(
        val text: String,
        val notes: List<String>,
    )

    fun guardNames(
        source: String,
        translation: String,
        graph: CharacterGraph,
        returnedNodeIds: List<String> = emptyList(),
        targetLanguage: String = "vi",
    ): GuardFix {
        if (translation.isBlank() || graph.nodes.isEmpty()) return GuardFix(translation, emptyList())
        val expectedNodes = LinkedHashMap<String, CharacterNode>()
        // v80: a node the model returned counts only if that character is written in this source.
        // v86: ignore denied entries that are plausible renderings of another character's name.
        val deniedNames = graph.deniedNames.filterNot { d ->
            graph.nodes.any { n ->
                (listOf(n.canonicalSourceName) + n.aliases.map { it.sourceForm }).any { form ->
                    CharacterNamePolicy.fold(d) in CharacterNamePolicy.renderingsOf(form)
                }
            }
        }
        val detected = CharacterGraphPrompt.detectNodesInSource(graph, source)
        val detectedIds = detected.map { it.id }.toSet()
        returnedNodeIds.forEach { ref ->
            val id = graph.resolveNodeId(ref) ?: return@forEach
            if (id !in detectedIds) return@forEach
            graph.nodeById(id)?.let { expectedNodes[id] = it }
        }
        detected.forEach { node ->
            expectedNodes.putIfAbsent(node.id, node)
        }
        if (expectedNodes.isEmpty()) return GuardFix(translation, emptyList())

        var out = translation
        val notes = mutableListOf<String>()
        val missing = expectedNodes.values.filter { node ->
            node.validTargetRenderings().none { v -> GlossaryTermMatcher.appearsIn(out, v) }
        }
        if (missing.isEmpty()) return GuardFix(out, emptyList())

        val expectedIds = expectedNodes.keys
        if (missing.size == 1) {
            val who = missing.single()
            val replacement = who.expectedTargetForSource(source)
            // v86: never replace text that is a valid rendering of a name written in this source,
            // and only act when the expected character is genuinely written in the source.
            val expectedInSource = who.allSourceForms().any { GlossaryTermMatcher.nameAppearsIn(source, it) }
            val bad = if (!expectedInSource) null else deniedNames.firstOrNull { d ->
                d.isNotBlank() && GlossaryTermMatcher.appearsIn(out, d) &&
                    !CharacterNamePolicy.isRenderingOfSourceToken(d, source)
            }
            if (bad != null) {
                out = replaceIgnoreCase(out, bad, replacement)
                notes += "graph-guard[" + who.id + "]: denied " + bad + " -> " + replacement
                return GuardFix(out, notes)
            }
            val foreign = graph.nodes.filter { it.id !in expectedIds }.firstOrNull { other ->
                other.allSourceForms().any { GlossaryTermMatcher.nameAppearsIn(source, it) } &&
                    other.validTargetRenderings().any { GlossaryTermMatcher.appearsIn(out, it) }
            }
            if (foreign != null) {
                val hit = foreign.validTargetRenderings().sortedByDescending { it.length }.first { GlossaryTermMatcher.appearsIn(out, it) }
                out = replaceIgnoreCase(out, hit, replacement)
                notes += "graph-guard[" + who.id + "]: swapped " + hit + " (" + foreign.id + ") -> " + replacement
                return GuardFix(out, notes)
            }
        }
        return GuardFix(out, notes)
    }

    fun applyEdgePronouns(
        translation: String,
        speakerRef: String,
        listenerRef: String,
        graph: CharacterGraph,
        targetLanguage: String,
    ): GuardFix? {
        if (translation.isBlank()) return null
        val fromId = graph.resolveNodeId(speakerRef) ?: return null
        val toId = graph.resolveNodeId(listenerRef) ?: return null
        val edge = graph.edge(fromId, toId) ?: return null
        if (edge.selfPronoun.isBlank()) return null
        if (!ComicConsistency.isVietnamese(targetLanguage)) {
            return GuardFix(translation, emptyList())
        }
        val fixed = enforceVietnameseSelfPronoun(translation, edge.selfPronoun)
        return if (fixed != translation) {
            GuardFix(fixed, listOf("graph-edge[" + fromId + "->" + toId + "]: self pronoun -> " + edge.selfPronoun))
        } else {
            GuardFix(translation, emptyList())
        }
    }

    private val viSelfPronouns = Regex("(?i)(?<!\\p{L})(ta|tôi|mình|tớ|em|đệ|muội)(?!\\p{L})")

    private fun enforceVietnameseSelfPronoun(text: String, selfPronoun: String): String {
        val target = selfPronoun.trim()
        if (target.isEmpty()) return text
        if (GlossaryTermMatcher.appearsIn(text, target)) return text
        val match = viSelfPronouns.find(text) ?: return text
        val orig = match.value
        val replacement = if (orig.isNotEmpty() && orig.first().isUpperCase()) {
            target.replaceFirstChar { it.uppercase(Locale.ROOT) }
        } else {
            target.replaceFirstChar { it.lowercase(Locale.ROOT) }
        }
        return text.replaceRange(match.range, replacement)
    }

    private fun replaceIgnoreCase(text: String, target: String, replacement: String): String {
        val regex = Regex("(?i)(?<!\\p{L})" + Regex.escape(target) + "(?!\\p{L})")
        return regex.replace(text) { m ->
            val orig = m.value
            if (orig.isNotEmpty() && orig.first().isLowerCase()) {
                replacement.replaceFirstChar { it.lowercase(Locale.ROOT) }
            } else {
                replacement
            }
        }
    }
}