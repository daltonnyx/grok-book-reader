package com.grokbookreader.app.memory

import com.grokbookreader.app.util.LanguageCatalog
import org.json.JSONArray
import org.json.JSONObject

data class RewritePreviewItem(
    val glossary: Boolean,
    val key: String,
    val sourceLabel: String,
    val oldPrimary: String,
    val oldSecondary: String,
    val newPrimary: String,
    val newSecondary: String,
)

object GlossaryRewritePrompt {
    fun systemPrompt(targetLanguage: String): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return buildString {
            append("You rewrite selected book-memory translations into ")
            append(targetName)
            append(". Return ONLY a JSON object with keys glossaryUpdates and characterUpdates. ")
            append("glossaryUpdates items use sourceTerm, targetTerm, and optional note. ")
            append("targetTerm must be the translation or rendering in the TARGET language, written as a native reader of that language would see it. Translate titles, honorifics, ranks, factions, and places; render personal names according to the target-language convention (for example Sino-Vietnamese for Chinese names translated into Vietnamese). Never copy the source term into targetTerm unchanged unless the target language genuinely keeps that term unchanged. ")
            append("characterUpdates items use name, targetName, and addressStyle. ")
            append("Update ONLY the selected items supplied in the request, and keep each sourceTerm or name exactly as given. ")
            append("Follow the user's instruction. ")
            append("Do not add markdown or commentary.")
        }
    }

    fun userPrompt(
        profile: BookProfile,
        glossary: List<GlossaryEntry>,
        characters: List<CharacterNote>,
        instruction: String,
        targetLanguage: String,
    ): String = requestJson(profile, glossary, characters, instruction, targetLanguage).toString()

    fun requestJson(
        profile: BookProfile,
        glossary: List<GlossaryEntry>,
        characters: List<CharacterNote>,
        instruction: String,
        targetLanguage: String,
    ): JSONObject {
        val glossaryJson = JSONArray()
        glossary.forEach { entry ->
            glossaryJson.put(
                JSONObject()
                    .put("sourceTerm", entry.sourceTerm)
                    .put("targetTerm", entry.targetTerm)
                    .put("note", entry.note),
            )
        }
        val characterJson = JSONArray()
        characters.forEach { note ->
            characterJson.put(
                JSONObject()
                    .put("name", note.name)
                    .put("targetName", note.targetName)
                    .put("addressStyle", note.addressStyle),
            )
        }
        val domain = buildString {
            if (profile.toneAndStyle.isNotBlank()) {
                append(profile.toneAndStyle.trim())
            }
            if (profile.rollingSummary.isNotBlank()) {
                if (isNotEmpty()) append(' ')
                append(profile.rollingSummary.trim())
            }
            if (profile.customTranslationRule.isNotBlank()) {
                if (isNotEmpty()) append(' ')
                append(profile.customTranslationRule.trim())
            }
        }
        return JSONObject()
            .put("bookTitle", profile.title)
            .put("domainContext", domain)
            .put("targetLanguage", targetLanguage)
            .put("targetLanguageName", LanguageCatalog.languageName(targetLanguage))
            .put("instruction", instruction.trim())
            .put("glossaryTerms", glossaryJson)
            .put("characters", characterJson)
    }
}

object GlossaryRewriteApplier {
    fun preview(
        profile: BookProfile,
        selectedGlossary: Set<String>,
        selectedCharacters: Set<String>,
        update: BookMemoryUpdate,
    ): List<RewritePreviewItem> {
        val glossaryKeys = selectedGlossary.map { it.lowercase() }.toSet()
        val characterKeys = selectedCharacters.map { it.lowercase() }.toSet()
        val glossaryPreview = profile.glossary.mapNotNull { entry ->
            if (entry.sourceTerm.lowercase() !in glossaryKeys) return@mapNotNull null
            val incoming = update.glossaryUpdates.firstOrNull {
                it.sourceTerm.equals(entry.sourceTerm, ignoreCase = true)
            } ?: return@mapNotNull null
            val nextTarget = incoming.targetTerm.trim().ifBlank { entry.targetTerm }
            val nextNote = incoming.note.trim().ifBlank { entry.note }
            RewritePreviewItem(
                glossary = true,
                key = entry.sourceTerm,
                sourceLabel = entry.sourceTerm,
                oldPrimary = entry.targetTerm,
                oldSecondary = entry.note,
                newPrimary = nextTarget,
                newSecondary = nextNote,
            )
        }
        val characterPreview = profile.charactersAndAddress.mapNotNull { note ->
            if (note.name.lowercase() !in characterKeys) return@mapNotNull null
            val incoming = update.characterUpdates.firstOrNull {
                it.name.equals(note.name, ignoreCase = true)
            } ?: return@mapNotNull null
            RewritePreviewItem(
                glossary = false,
                key = note.name,
                sourceLabel = note.name,
                oldPrimary = note.targetName,
                oldSecondary = note.addressStyle,
                newPrimary = incoming.targetName.trim().ifBlank { note.targetName },
                newSecondary = incoming.addressStyle.trim().ifBlank { note.addressStyle },
            )
        }
        return glossaryPreview + characterPreview
    }

    fun apply(
        profile: BookProfile,
        selectedGlossary: Set<String>,
        selectedCharacters: Set<String>,
        update: BookMemoryUpdate,
    ): BookProfile {
        val glossaryKeys = selectedGlossary.map { it.lowercase() }.toSet()
        val characterKeys = selectedCharacters.map { it.lowercase() }.toSet()
        val glossary = profile.glossary.map { entry ->
            if (entry.sourceTerm.lowercase() !in glossaryKeys) return@map entry
            val incoming = update.glossaryUpdates.firstOrNull {
                it.sourceTerm.equals(entry.sourceTerm, ignoreCase = true)
            } ?: return@map entry
            val nextTarget = incoming.targetTerm.trim()
            if (nextTarget.isBlank()) return@map entry
            entry.copy(
                targetTerm = nextTarget,
                pronunciation = if (entry.targetTerm.equals(nextTarget, ignoreCase = true)) entry.pronunciation else "",
                pronunciationUserEdited = if (entry.targetTerm.equals(nextTarget, ignoreCase = true)) entry.pronunciationUserEdited else false,
                note = incoming.note.trim().ifBlank { entry.note },
                userEdited = true,
                updatedAtMs = System.currentTimeMillis(),
            )
        }
        val characters = profile.charactersAndAddress.map { note ->
            if (note.name.lowercase() !in characterKeys) return@map note
            val incoming = update.characterUpdates.firstOrNull {
                it.name.equals(note.name, ignoreCase = true)
            } ?: return@map note
            note.copy(
                pronunciation = incoming.targetName.trim().let {
                    if (it.isBlank() || it.equals(note.targetName, ignoreCase = true)) note.pronunciation else ""
                },
                pronunciationUserEdited = incoming.targetName.trim().let {
                    if (it.isBlank() || it.equals(note.targetName, ignoreCase = true)) note.pronunciationUserEdited else false
                },
                targetName = incoming.targetName.trim().ifBlank { note.targetName },
                addressStyle = incoming.addressStyle.trim().ifBlank { note.addressStyle },
                userEdited = true,
                updatedAtMs = System.currentTimeMillis(),
            )
        }
        return profile.copy(glossary = glossary, charactersAndAddress = characters)
    }

    fun applyPreview(
        profile: BookProfile,
        items: List<RewritePreviewItem>,
    ): BookProfile {
        val glossaryUpdates = items.filter { it.glossary }.map { item ->
            GlossaryEntry(
                sourceTerm = item.key,
                targetTerm = item.newPrimary.trim(),
                note = item.newSecondary.trim(),
                userEdited = true,
            )
        }
        val characterUpdates = items.filterNot { it.glossary }.map { item ->
            CharacterNote(
                name = item.key,
                targetName = item.newPrimary.trim().ifBlank { item.key },
                addressStyle = item.newSecondary.trim(),
                userEdited = true,
            )
        }
        return apply(
            profile = profile,
            selectedGlossary = glossaryUpdates.map { it.sourceTerm }.toSet(),
            selectedCharacters = characterUpdates.map { it.name }.toSet(),
            update = BookMemoryUpdate(
                glossaryUpdates = glossaryUpdates,
                characterUpdates = characterUpdates,
            ),
        )
    }
}
