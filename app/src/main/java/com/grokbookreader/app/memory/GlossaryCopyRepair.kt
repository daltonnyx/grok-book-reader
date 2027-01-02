package com.grokbookreader.app.memory

import com.grokbookreader.app.util.LanguageCatalog
import org.json.JSONArray
import org.json.JSONObject

/** v85: one cheap batched call that asks for real target-language renderings of copied glossary terms. */
object GlossaryCopyRepair {
    const val MAX_TERMS_PER_CALL = 40

    fun systemPrompt(sourceLanguage: String, targetLanguage: String): String {
        val src = LanguageCatalog.languageName(sourceLanguage)
        val tgt = LanguageCatalog.languageName(targetLanguage)
        return "You fix glossary entries for translation from $src to $tgt. " +
            "Each supplied term was stored with targetTerm equal to its sourceTerm, so it was never translated. " +
            "For every term return targetTerm as the translation or rendering in $tgt as a native $tgt reader would see it. " +
            "Translate titles, honorifics, ranks, factions, and places; render personal names according to the $tgt convention " +
            "(for example Sino-Vietnamese for Chinese names translated into Vietnamese). " +
            "Keep a term unchanged only if $tgt genuinely uses it unchanged. " +
            "Return ONLY a JSON object {\"glossaryUpdates\":[{\"sourceTerm\":\"...\",\"targetTerm\":\"...\"}]} " +
            "with each sourceTerm copied exactly as given. No markdown or commentary."
    }

    fun userPrompt(terms: List<GlossaryEntry>, sourceLanguage: String, targetLanguage: String): String {
        val arr = JSONArray()
        terms.forEach { arr.put(JSONObject().put("sourceTerm", it.sourceTerm).put("targetTerm", it.targetTerm)) }
        return "Source language: " + LanguageCatalog.languageName(sourceLanguage) +
            "\nTarget language: " + LanguageCatalog.languageName(targetLanguage) +
            "\nUntranslated glossary entries:\n" + arr.toString()
    }

    data class Outcome(
        val profile: BookProfile,
        val fixed: List<Pair<String, String>>,
        val unresolved: List<String>,
    )

    /**
     * Applies repair answers. A term whose answer is missing or is again a copy is marked
     * "needs-translation" (and stays out of the mandatory glossary). User-edited entries are never touched.
     */
    fun apply(
        profile: BookProfile,
        candidates: List<GlossaryEntry>,
        answers: List<GlossaryEntry>,
        sourceLanguage: String,
        targetLanguage: String,
        nowMs: Long,
    ): Outcome {
        val bySource = answers.associateBy { it.sourceTerm.trim().lowercase() }
        val candidateKeys = candidates.map { it.sourceTerm.trim().lowercase() }.toSet()
        val fixed = mutableListOf<Pair<String, String>>()
        val unresolved = mutableListOf<String>()
        val glossary = profile.glossary.map { entry ->
            val key = entry.sourceTerm.trim().lowercase()
            if (key !in candidateKeys || entry.userEdited) return@map entry
            if (!GlossaryCopyGuard.isBlockedGlossaryCopy(entry, profile.charactersAndAddress, sourceLanguage, targetLanguage)) {
                return@map entry
            }
            val answer = bySource[key]?.targetTerm?.trim().orEmpty()
            val stillCopy = answer.isEmpty() ||
                GlossaryCopyGuard.rejectsIncoming(entry.sourceTerm, answer, profile.charactersAndAddress, sourceLanguage, targetLanguage)
            if (stillCopy) {
                unresolved += entry.sourceTerm
                entry.copy(copyRepair = GlossaryCopyGuard.STATUS_NEEDS_TRANSLATION, updatedAtMs = nowMs)
            } else {
                fixed += entry.sourceTerm to answer
                entry.copy(
                    targetTerm = answer,
                    copyRepair = GlossaryCopyGuard.STATUS_AUTO_FIXED,
                    pronunciation = if (entry.pronunciationUserEdited) entry.pronunciation else "",
                    updatedAtMs = nowMs,
                )
            }
        }
        return Outcome(profile.copy(glossary = glossary), fixed, unresolved)
    }
}
