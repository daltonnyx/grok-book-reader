package com.grokbookreader.app.memory

import java.text.Normalizer
import java.util.Locale

/**
 * v85: detects glossary / character-name entries whose target is just a copy of the source
 * while the source and target languages differ (e.g. "Venerable Ancestor" -> "Venerable Ancestor"
 * for an English -> Vietnamese book). Such non-user entries are rejected at merge time, excluded
 * from the mandatory glossary and name guards, and queued for a one-shot repair call.
 *
 * Conservative by design: a copy is only allowed when it is a known character name or alias whose
 * stored target name is intentionally identical and the target language uses the Latin script.
 * Titles, ranks, honorifics and common-word terms are never accepted as copies.
 */
object GlossaryCopyGuard {
    const val STATUS_AUTO_FIXED = "auto-fixed"
    const val STATUS_NEEDS_TRANSLATION = "needs-translation"

    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
            .replace('đ', 'd').replace('Đ', 'D')
            .lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N} ]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun base(code: String): String =
        code.trim().lowercase(Locale.ROOT).substringBefore('-').substringBefore('_')

    /**
     * True when the pair is known to be (or may be) two different languages.
     * "auto" source is unknown, so it counts as different unless the target is also unknown.
     */
    fun languagesDiffer(sourceLanguage: String, targetLanguage: String): Boolean {
        val s = base(sourceLanguage)
        val t = base(targetLanguage)
        if (t.isEmpty() || t == "auto") return s.isNotEmpty() && s != "auto"
        if (s.isEmpty() || s == "auto") return true
        return s != t
    }

    private val latinTargets = setOf(
        "vi", "en", "fr", "de", "es", "pt", "it", "id", "tr", "nl", "pl", "ro", "ms", "tl", "cs", "sv",
        "da", "no", "fi", "hu", "hr", "sk", "sl", "lt", "lv", "et",
    )

    fun targetUsesLatinScript(targetLanguage: String): Boolean = base(targetLanguage) in latinTargets

    /** Folded target equals folded source (and the source is not blank). */
    fun isCopy(source: String, target: String): Boolean {
        val s = fold(source)
        return s.isNotEmpty() && s == fold(target)
    }

    private val titleWords = setOf(
        // English titles, ranks, honorifics, kinship and address words.
        "ancestor", "ancestors", "patriarch", "matriarch", "venerable", "elder", "elders", "master", "masters",
        "grandmaster", "lord", "lords", "lady", "ladies", "uncle", "aunt", "brother", "sister", "senior", "junior",
        "sect", "king", "queen", "emperor", "empress", "prince", "princess", "disciple", "teacher", "miss",
        "mister", "mr", "mrs", "sir", "madam", "madame", "grandfather", "grandmother", "grandpa", "grandma",
        "father", "mother", "saint", "immortal", "reverend", "supreme", "grand", "young", "old", "chief",
        "leader", "general", "marshal", "duke", "duchess", "baron", "majesty", "highness", "excellency",
        "sovereign", "monarch", "sage", "daoist", "taoist", "monk", "nun", "abbot", "god", "goddess", "deity",
        "demon", "devil", "heavenly", "holy", "sacred", "divine", "great", "honorable", "honourable", "noble",
        "sir", "commander", "captain", "guardian", "protector", "sovereign", "ruler", "clan", "family",
        "palace", "pavilion", "hall", "valley", "mountain", "peak", "city", "kingdom", "empire", "academy",
        "school", "temple", "sword", "cultivator", "cultivation", "realm", "stage", "rank",
        // Vietnamese equivalents (folded).
        "lao", "to", "tong", "chu", "su", "huynh", "de", "ty", "muoi", "tien", "boi", "phu", "dai", "nhan",
        "cong", "tu", "tieu", "thu", "vuong", "hoang", "de", "thanh", "than", "tien", "ma", "truong", "lao",
    )

    private val commonWords = setOf(
        "the", "a", "an", "of", "and", "or", "in", "on", "at", "to", "for", "with", "from", "by",
        "my", "your", "his", "her", "our", "their", "this", "that", "is", "are", "was", "were",
    )

    /** Titles, ranks, honorifics, factions/places with such words, or phrases containing common words. */
    fun isTitleOrCommonTerm(term: String): Boolean {
        if (com.grokbookreader.app.comic.ComicConsistency.isGenericTitle(term)) return true
        val tokens = fold(term).split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return true
        if (tokens.any { it in titleWords || it in commonWords }) return true
        // Multi-word lowercase phrases are descriptions, not names.
        if (tokens.size >= 2 && term.trim().split(Regex("""\s+""")).none { w -> w.firstOrNull()?.isUpperCase() == true }) return true
        return false
    }

    private fun sameTerm(a: String, b: String): Boolean {
        val fa = fold(a)
        return fa.isNotEmpty() && fa == fold(b)
    }

    /**
     * Name exception: [term] is a known character name or alias, that character's target name is
     * intentionally identical to its source name, the target language uses Latin script, and the
     * term is not a title/common-word term.
     */
    fun isConfirmedIdenticalName(term: String, characters: List<CharacterNote>, targetLanguage: String): Boolean {
        if (!targetUsesLatinScript(targetLanguage)) return false
        if (isTitleOrCommonTerm(term)) return false
        return characters.any { c ->
            val matches = sameTerm(c.name, term) || c.aliases.any { sameTerm(it, term) }
            if (!matches) return@any false
            if (isTitleOrCommonTerm(c.name)) return@any false
            val target = c.targetName.trim()
            target.isNotEmpty() && sameTerm(c.name, target)
        }
    }

    /** Non-user glossary entry that copies its source across different languages and is not an allowed name. */
    fun isBlockedGlossaryCopy(
        entry: GlossaryEntry,
        characters: List<CharacterNote>,
        sourceLanguage: String,
        targetLanguage: String,
    ): Boolean {
        if (entry.userEdited) return false
        if (!languagesDiffer(sourceLanguage, targetLanguage)) return false
        if (!isCopy(entry.sourceTerm, entry.targetTerm)) return false
        if (isConfirmedIdenticalName(entry.sourceTerm, characters, targetLanguage)) return false
        // A pronunciation marks a foreign name deliberately kept untranslated.
        if (entry.pronunciation.isNotBlank() && !isTitleOrCommonTerm(entry.sourceTerm)) return false
        return true
    }

    /** Incoming model update that must be rejected at merge time. */
    fun rejectsIncoming(
        sourceTerm: String,
        targetTerm: String,
        characters: List<CharacterNote>,
        sourceLanguage: String,
        targetLanguage: String,
        pronunciation: String = "",
    ): Boolean {
        if (!languagesDiffer(sourceLanguage, targetLanguage)) return false
        if (!isCopy(sourceTerm, targetTerm)) return false
        if (isConfirmedIdenticalName(sourceTerm, characters, targetLanguage)) return false
        if (pronunciation.isNotBlank() && !isTitleOrCommonTerm(sourceTerm)) return false
        return true
    }

    /**
     * Character / graph node whose target name copies a title (e.g. "Uncle Patriarch" -> "Uncle Patriarch")
     * and was not set by the user. Identical personal names are left alone.
     */
    fun isBlockedCharacterCopy(
        name: String,
        targetName: String,
        userEdited: Boolean,
        sourceLanguage: String,
        targetLanguage: String,
    ): Boolean {
        if (userEdited) return false
        if (!languagesDiffer(sourceLanguage, targetLanguage)) return false
        val target = targetName.trim().ifBlank { name }
        if (!isCopy(name, target)) return false
        return isTitleOrCommonTerm(name)
    }

    fun isBlockedCharacterCopy(note: CharacterNote, sourceLanguage: String, targetLanguage: String): Boolean =
        isBlockedCharacterCopy(note.name, note.targetName, note.userEdited, sourceLanguage, targetLanguage)

    /** Existing entries that still need a repair call. */
    fun repairCandidates(
        profile: BookProfile,
        sourceLanguage: String,
        targetLanguage: String,
    ): List<GlossaryEntry> = profile.glossary.filter {
        it.copyRepair != STATUS_NEEDS_TRANSLATION &&
            isBlockedGlossaryCopy(it, profile.charactersAndAddress, sourceLanguage, targetLanguage)
    }
}
