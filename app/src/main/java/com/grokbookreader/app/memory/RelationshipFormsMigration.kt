package com.grokbookreader.app.memory

import java.util.Locale

/** v55: one-time cleanup of forms of address saved before direct-only extraction. */
object RelationshipFormsMigration {
    const val VERSION = 1

    private val gossipWords = listOf(
        "gossip", "narrat", "third-person", "third person", "talking about", "talks about", "spoke about",
        "about her", "about him", "about them", "rumor", "rumour", "overheard",
        "nói về", "bàn tán", "buôn chuyện", "đồn",
    )

    fun suggestsGossip(text: String): Boolean {
        val t = text.lowercase(Locale.ROOT)
        return t.isNotBlank() && gossipWords.any { it in t }
    }

    fun cleanPair(rel: RelationshipEntry, targetLanguage: String): RelationshipEntry {
        if (rel.userEdited) {
            return rel.copy(formsConfirmed = true)
        }
        val hasForms = rel.fromSelf.isNotBlank() || rel.fromCallsTo.isNotBlank()
        if (!hasForms) return rel.copy(selfCandidates = emptyMap(), callsCandidates = emptyMap(), formsConfirmed = false)
        val gossip = suggestsGossip(rel.since) || suggestsGossip(rel.evidence)
        val flagged = AddressFormCheck.conflict(rel, targetLanguage) != null
        val swapped = AddressFormCheck.looksSwapped(rel.fromSelf, rel.fromCallsTo, targetLanguage)
        if (gossip || flagged || swapped) {
            return rel.copy(
                fromSelf = "",
                fromCallsTo = "",
                selfCandidates = emptyMap(),
                callsCandidates = emptyMap(),
                formsConfirmed = false,
            )
        }
        // Keep the forms but require one more direct sighting before they are used.
        return rel.copy(
            selfCandidates = if (rel.fromSelf.isBlank()) emptyMap() else mapOf(RelationshipRules.norm(rel.fromSelf) to 1),
            callsCandidates = if (rel.fromCallsTo.isBlank()) emptyMap() else mapOf(RelationshipRules.norm(rel.fromCallsTo) to 1),
            formsConfirmed = false,
        )
    }

    /** Returns the migrated snapshot, bumping glossary revision of books whose pairs changed. */
    fun migrate(snapshot: BookMemorySnapshot, targetLanguage: String): BookMemorySnapshot {
        if (snapshot.relationshipFormsVersion >= VERSION) return snapshot
        val profiles = snapshot.profiles.map { profile ->
            if (profile.relationships.isEmpty()) return@map profile
            val cleaned = profile.relationships.map { cleanPair(it, targetLanguage) }
            if (cleaned == profile.relationships) profile
            else profile.copy(relationships = cleaned, userGlossaryRevision = profile.userGlossaryRevision + 1)
        }
        return snapshot.copy(profiles = profiles, relationshipFormsVersion = VERSION)
    }
}
