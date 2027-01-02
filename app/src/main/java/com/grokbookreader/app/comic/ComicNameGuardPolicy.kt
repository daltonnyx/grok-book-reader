package com.grokbookreader.app.comic

import com.grokbookreader.app.memory.GlossaryTermMatcher

/**
 * v80: a local name guard may change a translation only when the change is supported by
 * that bubble's own source text.
 *
 * - A character name may be written only if that character's source name or alias appears in the source.
 * - A name must not be inserted where the translation had none.
 * - A pronoun or kinship term must not be replaced by a name.
 * - A swap is kept only when both the removed name and the written name appear in the source.
 */
object ComicNameGuardPolicy {
    data class Decision(val text: String, val accepted: Boolean, val reason: String = "")

    private val pronounsAndKinship = setOf(
        "ta", "tôi", "mình", "tớ", "em", "anh", "chị", "đệ", "muội", "ngươi", "cậu", "tao", "mày",
        "hắn", "y", "nó", "họ", "chúng", "ta", "i", "you", "he", "she", "we", "they",
        "huynh", "tỷ", "muội", "đệ", "sư", "phụ", "ca", "tỷ",
        "brother", "sister", "master", "elder",
    )

    fun review(
        source: String,
        before: String,
        after: String,
        names: List<ComicConsistency.KnownName>,
    ): Decision {
        if (before == after) return Decision(after, true)
        val beforeNames = names.filter { mentionsTranslation(before, it) }
        val afterNames = names.filter { mentionsTranslation(after, it) }
        val introduced = afterNames.filter { it !in beforeNames }
        val removed = beforeNames.filter { it !in afterNames }

        if (introduced.isEmpty() && removed.isEmpty()) {
            // The text changed, but not by swapping known character names. Still reject if a
            // pronoun/kinship word disappeared and a capitalized name-like word appeared.
            if (removedPronounOrKinship(before, after) && addedCapitalized(before, after)) {
                return Decision(before, false, "rejected: pronoun or kinship term replaced by a name")
            }
            return Decision(after, true)
        }

        for (name in introduced) {
            if (!inSource(source, name)) {
                return Decision(before, false, "rejected: wrote \"" + name.canonical + "\" which is not in this bubble's source")
            }
        }
        if (introduced.isNotEmpty() && beforeNames.isEmpty() && removed.isEmpty()) {
            return Decision(before, false, "rejected: inserted a name where the translation had none")
        }
        if (removedPronounOrKinship(before, after) && introduced.isNotEmpty()) {
            return Decision(before, false, "rejected: pronoun or kinship term replaced by a name")
        }
        for (name in removed) {
            if (!inSource(source, name)) {
                return Decision(before, false, "rejected: replaced \"" + name.canonical + "\" which is not in this bubble's source")
            }
        }
        return Decision(after, true)
    }

    fun nicknameAllowed(source: String, nickname: String): Boolean =
        nickname.isNotBlank() && GlossaryTermMatcher.nameAppearsIn(source, nickname)

    private fun inSource(source: String, name: ComicConsistency.KnownName): Boolean =
        name.matchesSource(source) || GlossaryTermMatcher.nameAppearsIn(source, name.canonical)

    private fun mentionsTranslation(text: String, name: ComicConsistency.KnownName): Boolean {
        if (name.spellings.any { GlossaryTermMatcher.appearsIn(text, it) }) return true
        if (name.expected.isNotBlank() && GlossaryTermMatcher.appearsIn(text, name.expected)) return true
        if (!name.givenExpected.isNullOrBlank() && GlossaryTermMatcher.appearsIn(text, name.givenExpected!!)) return true
        return false
    }

    private fun words(text: String): List<String> =
        Regex("[\\p{L}\\p{M}'’]+").findAll(text).map { it.value.lowercase() }.toList()

    private fun removedPronounOrKinship(before: String, after: String): Boolean {
        val afterWords = words(after).toSet()
        return words(before).any { it in pronounsAndKinship && it !in afterWords }
    }

    private fun addedCapitalized(before: String, after: String): Boolean {
        val beforeCaps = Regex("\\p{Lu}[\\p{L}\\p{M}'’]+").findAll(before).map { it.value.lowercase() }.toSet()
        return Regex("\\p{Lu}[\\p{L}\\p{M}'’]+").findAll(after).any { it.value.lowercase() !in beforeCaps }
    }
}
