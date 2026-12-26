package com.grokbookreader.app.translation

import com.grokbookreader.app.util.LanguageCatalog

object TranslationPrompt {
    fun systemPrompt(targetLanguage: String): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        val vietnameseHint = if (targetLanguage == "vi") {
            " Write natural, literary Vietnamese suitable for spoken narration, using correct diacritics and everyday Vietnamese cadence rather than stiff word-for-word translation."
        } else {
            " Write natural, literary $targetName suitable for spoken audiobook narration."
        }
        return buildString {
            append("You are a literary translator for spoken audiobook narration. ")
            append("Translate the book page into $targetName.")
            append(vietnameseHint)
            append(" Preserve the author's tone, writing style, character names, and paragraph breaks. ")
            append("Keep pronouns and honorifics consistent across pages")
            if (targetLanguage == "vi") {
                append(" (for Vietnamese, keep forms such as tôi/anh/em/hắn/cô/ông stable unless the source clearly changes them)")
            }
            append(". ")
            append("If the previous page ended mid-sentence, continue that unfinished sentence naturally so it sounds continuous when read aloud. ")
            append("Translate only the new page text. Do not repeat the previous page excerpt. ")
            append("Do not add markdown symbols, footnotes, titles, labels, or commentary. ")
            append("Output only the translation.")
        }
    }

    fun userPrompt(
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        readingContext: ReadingContext? = null,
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
                append("Previous page ending, for continuity only. Do not translate or repeat this context:\n")
                append(previousContext.trim())
                append("\n\n")
            }
            append("Translate ONLY the new page text below. Do not repeat the previous page excerpt.\n\n")
            append("Page text:\n")
            append(pageText.trim())
        }
    }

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
