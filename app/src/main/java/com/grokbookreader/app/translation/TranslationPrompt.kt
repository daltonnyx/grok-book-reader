package com.grokbookreader.app.translation

import com.grokbookreader.app.util.LanguageCatalog

object TranslationPrompt {
    fun systemPrompt(targetLanguage: String, bookMemory: String = ""): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        val styleHint = if (targetLanguage == "vi") {
            " Write natural, literary Vietnamese suitable for spoken narration, using correct diacritics and everyday Vietnamese cadence rather than stiff word-for-word translation."
        } else {
            " Write natural, literary $targetName suitable for spoken audiobook narration."
        }
        return buildString {
            append("You are a literary translator for spoken audiobook narration. ")
            append("Translate the book page into $targetName.")
            append(styleHint)
            append(" Preserve the author's tone, writing style, character names, and paragraph breaks. ")
            append("Keep pronouns, honorifics, and forms of address consistent in ")
            append(targetName)
            append(" across pages unless the source clearly changes them. ")
            append(pronounGuidance())
            append(' ')
            append("Any previous-page excerpt is strictly reference context for tone, character names, and register. ")
            append("Never repeat, restate, or re-translate that excerpt. ")
            append("Translate only the new page text. ")
            if (bookMemory.isNotBlank()) {
                append("Follow the locked glossary terms, character names, forms of address, register, tone, and any translation rule in the book memory strictly for consistency across the entire book. ")
                append("Locked and mandatory glossary translations always take precedence over general literary phrasing. ")
                append('\n')
                append(bookMemory.trim())
                append(' ')
            }
            append("Locked and mandatory glossary translations always take precedence over general literary phrasing. ")
            append("Do not add markdown symbols, footnotes, titles, labels, or commentary. ")
            append(codeSummaryRule(targetLanguage))
            append(' ')
            append("Output only the translation.")
        }
    }

    fun userPrompt(
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        readingContext: ReadingContext? = null,
        mandatoryGlossary: String = "",
    ): String {
        val sourceName = LanguageCatalog.languageName(sourceLanguage)
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return buildString {
            append("Translate this book page from ")
            append(sourceName)
            append(" into ")
            append(targetName)
            append(".\n\n")
            val formattedContext = readingContext?.formatForPrompt().orEmpty()
            if (formattedContext.isNotBlank()) {
                append(formattedContext)
                append("\n\n")
            } else if (!previousContext.isNullOrBlank()) {
                append("Previous page ending, strictly as reference context. Never repeat, restate, or re-translate this excerpt:\n")
                append(previousContext.trim())
                append("\n\n")
            }
            append("Translate ONLY the new page text below. Never repeat or re-translate the previous page excerpt.\n")
            append(pronounGuidance())
            append("\n\n")
            append(codeSummaryRule(targetLanguage))
            append("\n\n")
            if (UnspeakableBlockDetector.containsMarkedBlock(pageText)) {
                append("Passages between [UNSPEAKABLE_BLOCK] and [/UNSPEAKABLE_BLOCK] must be summarized in ")
                append(targetName)
                append(" in one to three natural spoken sentences, not read verbatim. ")
                append("Translate the surrounding prose normally and do not include the marker tags.\n\n")
            }
            if (mandatoryGlossary.isNotBlank()) {
                append(mandatoryGlossary.trim())
                append("\n\n")
            }
            append("Page text:\n")
            append(pageText.trim())
        }
    }

    /** Firm rule applied to every translation request, with or without local code markers. */
    fun codeSummaryRule(targetLanguage: String): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return "IMPORTANT rule for code and other unspeakable content: if the page contains source code, " +
            "a code listing, terminal or shell commands or output, stack traces, logs, JSON, YAML, XML, SQL, " +
            "configuration, or tables of raw data, NEVER translate or reproduce it line by line or symbol by symbol, " +
            "even when it is not marked. Replace each such block with one short spoken summary sentence in " +
            targetName + ", for example: Code example: a Python function that reads a file and counts words. " +
            "Translate the surrounding prose normally. The output is read aloud, so it must never contain raw code."
    }

    fun pronounGuidance(): String =
        "Choose first-person and second-person pronouns and forms of address from the speaker-listener relationship in the text, previous-page context, and book memory. " +
            "Match relative age, peer status, and social hierarchy in the target language. " +
            "Never assume a character is older, younger, or higher-status without evidence. " +
            "When characters are same-age peers, classmates, friends, or rivals of similar age, use same-age peer pronouns rather than older or junior kinship terms. " +
            "Keep each pair of speakers consistent across pages."

    fun stripModelArtifacts(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```").substringAfter('\n', text.removePrefix("```"))
            if (text.endsWith("```")) {
                text = text.removeSuffix("```")
            }
        }
        return text
            .replace(Regex("^#+\\s*"), "")
            .replace("**", "")
            .replace("__", "")
            .trim()
    }
}
