package com.grokbookreader.app.memory

import java.util.Locale

/**
 * v55: checks stored forms of address against the pair's relation and age/status.
 * Data-driven per target language; languages without a table never flag anything.
 */
object AddressFormCheck {
    private data class Table(
        /** Kinship / seniority terms that imply an age or status gap. */
        val seniorityTerms: Set<String>,
        /** Words that mark a third-person reference ("she", "that person"). */
        val thirdPersonMarkers: Set<String>,
        /** Terms typically used for "you" among peers, rarely for "I". */
        val secondPersonPeer: Set<String>,
        /** Terms typically used for "I". */
        val firstPerson: Set<String>,
    )

    private val vietnamese = Table(
        seniorityTerms = setOf("anh", "chị", "em", "cô", "chú", "bác", "ông", "bà", "cậu ruột", "dì", "thím", "mợ", "senpai", "tiền bối", "kohai", "kouhai", "hậu bối"),
        thirdPersonMarkers = setOf("ấy", "đó", "kia", "ta đây"),
        secondPersonPeer = setOf("cậu", "bạn", "mày"),
        firstPerson = setOf("tớ", "tôi", "mình", "tao", "ta"),
    )

    private fun table(targetLanguage: String): Table? {
        val lang = targetLanguage.trim().lowercase(Locale.ROOT)
        return if (lang == "vi" || lang.startsWith("vi-") || lang == "vietnamese") vietnamese else null
    }

    private fun words(form: String): List<String> =
        form.lowercase(Locale.ROOT).split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }

    private val peerWords = listOf(
        "same age", "same-age", "peer", "classmate", "friend", "rival", "equal", "cousin of same",
        "cùng tuổi", "bằng tuổi", "bạn học", "bạn cùng lớp", "bạn bè", "đồng trang lứa",
    )

    private val gapWords = listOf(
        "older", "younger", "elder", "senior", "junior", "senpai", "kouhai", "kohai", "teacher", "student",
        "brother", "sister", "parent", "father", "mother", "uncle", "aunt", "master", "boss", "superior",
        "subordinate", "adult", "child", "mentor",
    )

    /** True when relation/age say the two are peers (and nothing says there is a gap). */
    fun isPeerRelation(rel: RelationshipEntry): Boolean {
        val text = (rel.relation + " " + rel.ageOrStatus).lowercase(Locale.ROOT)
        if (text.isBlank()) return false
        val peer = peerWords.any { it in text }
        if (!peer) return false
        // "older classmate"? treat explicit gap words as a gap unless "same age" is stated.
        val gap = gapWords.any { Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(text) }
        return !gap || "same age" in text || "same-age" in text || "cùng tuổi" in text
    }

    fun isThirdPerson(form: String, targetLanguage: String): Boolean {
        val t = table(targetLanguage) ?: return false
        val w = words(form)
        return w.size >= 2 && w.drop(1).any { it in t.thirdPersonMarkers }
    }

    /** Self term looks like a second-person word while the calls term does not look like "you". */
    fun looksSwapped(self: String, calls: String, targetLanguage: String): Boolean {
        val t = table(targetLanguage) ?: return false
        val s = words(self)
        if (s.size != 1 || s[0] !in t.secondPersonPeer) return false
        val c = words(calls)
        return c.isEmpty() || c.none { it in t.secondPersonPeer } || c.any { it in t.firstPerson }
    }

    /**
     * Short reason the stored forms conflict with relation/age, or null when fine.
     * Example: "doesn't match same age".
     */
    fun conflict(rel: RelationshipEntry, targetLanguage: String): String? {
        val t = table(targetLanguage) ?: return null
        val forms = listOf(rel.fromSelf, rel.fromCallsTo).filter { it.isNotBlank() }
        if (forms.isEmpty()) return null
        if (forms.any { isThirdPerson(it, targetLanguage) }) return "third-person form"
        if (looksSwapped(rel.fromSelf, rel.fromCallsTo, targetLanguage)) return "self/calls look swapped"
        if (isPeerRelation(rel)) {
            val senior = forms.any { f -> words(f).any { it in t.seniorityTerms } }
            if (senior) {
                val text = (rel.relation + " " + rel.ageOrStatus).lowercase(Locale.ROOT)
                return if ("same age" in text || "same-age" in text || "cùng tuổi" in text) "doesn't match same age" else "doesn't match peer relation"
            }
        }
        return null
    }

    /** Conflict that should keep the forms out of prompts. User-edited forms are never removed automatically. */
    fun blocksPrompt(rel: RelationshipEntry, targetLanguage: String): Boolean =
        !rel.userEdited && conflict(rel, targetLanguage) != null
}
