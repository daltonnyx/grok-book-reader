package com.grokbookreader.app.comic

import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.RelationshipEntry
import com.grokbookreader.app.memory.RelationshipRules

/** v54: speaker/listener labels returned per comic bubble. */
object ComicSpeakers {
    const val UNKNOWN = "unknown"
    const val RECENT_CAST_PAGES = 5
    const val DECENT_CONFIDENCE = 0.6

    private val nonCharacters = setOf("unknown", "narration", "narrator", "sfx", "sound", "none", "n/a", "")

    fun clean(value: String?): String {
        val v = value?.trim().orEmpty()
        return if (v.lowercase() in nonCharacters) UNKNOWN.takeIf { v.isNotEmpty() } ?: "" else v
    }

    /** Missing confidence counts as decent: the model named the speaker but did not rate it. */
    fun decentConfidence(confidence: Double?): Boolean = confidence == null || confidence >= DECENT_CONFIDENCE

    fun isCharacter(value: String?): Boolean {
        val v = value?.trim().orEmpty()
        return v.isNotEmpty() && v.lowercase() !in nonCharacters
    }

    fun parseConfidence(raw: Any?): Double? = when (raw) {
        null -> null
        is Number -> raw.toDouble().let { if (it > 1.0) it / 100.0 else it }.coerceIn(0.0, 1.0)
        is String -> raw.trim().lowercase().let { s ->
            s.toDoubleOrNull()?.let { if (it > 1.0) it / 100.0 else it }?.coerceIn(0.0, 1.0) ?: when (s) {
                "high" -> 0.9
                "medium", "med" -> 0.6
                "low" -> 0.3
                else -> null
            }
        }
        else -> null
    }

    fun label(speaker: String, listener: String): String {
        if (!isCharacter(speaker) && !isCharacter(listener)) return ""
        return "[" + speaker.ifBlank { UNKNOWN } + "→" + listener.ifBlank { UNKNOWN } + "]"
    }

    /** Canonical cast name for a returned speaker label, or null if it is not a known character. */
    fun canonical(label: String?, characters: List<CharacterNote>): String? {
        if (!isCharacter(label)) return null
        return RelationshipRules.resolveCharacter(label!!, characters)
    }

    /**
     * Recent cast: speakers/listeners from the last [RECENT_CAST_PAGES] pages (persisted),
     * plus cast names found in the OCR text.
     */
    fun recentCast(profile: BookProfile?, recentPages: List<List<String>>, ocrText: String): List<String> {
        if (profile == null) return emptyList()
        val chars = profile.charactersAndAddress
        val out = LinkedHashSet<String>()
        recentPages.takeLast(RECENT_CAST_PAGES).flatten().forEach { name ->
            canonical(name, chars)?.let { out += it }
        }
        chars.forEach { c ->
            if (RelationshipRules.present(ocrText, c.name, chars)) out += c.name
        }
        return out.toList()
    }

    /** Relationship pairs whose both characters are in the recent cast. */
    fun selectComicRelationships(profile: BookProfile?, cast: List<String>): List<RelationshipEntry> {
        if (profile == null || profile.relationships.isEmpty() || cast.isEmpty()) return emptyList()
        val chars = profile.charactersAndAddress
        val keys = cast.mapNotNull { canonical(it, chars) ?: it }.map { RelationshipRules.norm(it) }.toSet()
        fun inCast(name: String): Boolean {
            val c = RelationshipRules.resolveCharacter(name, chars) ?: name
            return RelationshipRules.norm(c) in keys
        }
        return RelationshipRules.prioritize(profile.relationships.filter { inCast(it.from) && inCast(it.to) })
    }

    /** Cast list with appearance notes for the comic prompt. */
    fun formatCast(profile: BookProfile?, cast: List<String>): String {
        if (profile == null || profile.charactersAndAddress.isEmpty()) return ""
        val chars = profile.charactersAndAddress
        val ordered = (cast.mapNotNull { c -> chars.firstOrNull { it.name == c } } +
            chars.filter { c -> cast.none { it == c.name } }).distinctBy { it.name }.take(12)
        return buildString {
            append("Cast (use these names for speaker/listener):\n")
            ordered.forEach { c ->
                append("- ").append(c.name)
                if (c.targetName.isNotBlank() && !c.targetName.equals(c.name, ignoreCase = true)) {
                    append(" (").append(c.targetName).append(")")
                }
                if (c.appearance.isNotBlank()) append(": ").append(c.appearance.trim())
                append('\n')
            }
        }
    }

    /** Previous-page context lines annotated with speaker→listener. */
    fun annotateContextLine(speaker: String, listener: String, translated: String): String {
        val l = label(speaker, listener)
        return if (l.isEmpty()) translated else l + " " + translated
    }
}
