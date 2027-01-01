package com.grokbookreader.app.translation

import com.grokbookreader.app.util.LanguageCatalog

object TranslationPrompt {
    fun systemPrompt(targetLanguage: String, bookMemory: String = "", sceneContext: Boolean = false): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        val styleHint = if (targetLanguage == "vi") {
            " Write natural, literary Vietnamese suitable for spoken narration, using correct diacritics and everyday Vietnamese cadence rather than stiff word-for-word translation."
        } else {
            " Write natural, literary $targetName suitable for spoken audiobook narration."
        }
        return buildString {
            append("You are a literary translator for spoken audiobook narration. ")
            append("Translate the book page into $targetName.")
            append("\n\n")
            append(codeSummaryRule(targetLanguage))
            append("\n\n")
            append(styleHint)
            append(" Preserve the author's tone, writing style, character names, and paragraph breaks. ")
            append("Character names: translate only using the Name table; never invent nicknames; a name in the source must appear as its listed rendering. ")
            append("Keep pronouns, honorifics, and forms of address consistent in ")
            append(targetName)
            append(" across pages unless the source clearly changes them. ")
            append(pronounGuidance())
            append(' ')
            append("Any previous-page excerpt is strictly reference context for tone, character names, and register. ")
            append("Never repeat, restate, or re-translate that excerpt. ")
            append("Translate only the new page text. ")
            append(TRANSLATE_BLOCK_RULE)
            append(' ')
            if (bookMemory.isNotBlank()) {
                append("Follow the locked glossary terms, character names, forms of address, register, tone, and any translation rule in the book memory strictly for consistency across the entire book. ")
                append("Locked and mandatory glossary translations always take precedence over general literary phrasing. ")
                append('\n')
                append(bookMemory.trim())
                append(' ')
            }
            append("Locked and mandatory glossary translations always take precedence over general literary phrasing. ")
            append("Do not add markdown symbols, footnotes, titles, labels, or commentary. ")
            if (sceneContext) {
                append("Output the translation, then the scene line. ")
                append(SceneContext.requestInstruction())
            } else {
                append("Output only the translation.")
            }
        }
    }

    fun userPrompt(
        pageText: String,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        readingContext: ReadingContext? = null,
        mandatoryGlossary: String = "",
        sceneLine: String = "",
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
            if (sceneLine.isNotBlank()) {
                append(sceneLine.trim())
                append("\n\n")
            }
            if (mandatoryGlossary.isNotBlank()) {
                append(mandatoryGlossary.trim())
                if (mandatoryGlossary.contains("CHARACTERS ON THIS PAGE")) {
                    append("\n")
                    append(com.grokbookreader.app.memory.BookChunkMeta.promptInstruction())
                }
                append("\n\n")
            }
            append(TRANSLATE_OPEN)
            append("\n")
            append(delimitCodeBlocks(pageText.trim()))
            append("\n")
            append(TRANSLATE_CLOSE)
            append("\n\n")
            append(codeSummaryReminder(targetLanguage))
        }
    }

    const val TRANSLATE_OPEN = "<<<TRANSLATE>>>"
    const val TRANSLATE_CLOSE = "<<<END TRANSLATE>>>"

    const val TRANSLATE_BLOCK_RULE =
        "The text to translate is exactly what is between <<<TRANSLATE>>> and <<<END TRANSLATE>>>. " +
            "Translate ALL of it into the target language, including the very first sentence (even if it continues a sentence from the previous page), " +
            "headings, chapter titles, and short lines. Never copy any sentence from inside the block unchanged unless it is a name or code. " +
            "Do not output the markers."

    /** Converts internal code markers to the delimiters shown to the model. */
    fun delimitCodeBlocks(text: String): String = text
        .replace(UnspeakableBlockDetector.OPEN_MARKER, CodeSpeechGuard.CODE_OPEN)
        .replace(UnspeakableBlockDetector.CLOSE_MARKER, CodeSpeechGuard.CODE_CLOSE)

    /** Hard rule applied to every translation request, with or without local code markers. */
    fun codeSummaryRule(targetLanguage: String): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return "HARD, NON-NEGOTIABLE RULE — code is never read aloud. " +
            "Replace every non-prose block, marked or not, with exactly one spoken summary sentence in $targetName. " +
            "This includes source code in any language; pseudocode; terminal/shell sessions and output; logs; stack traces; " +
            "JSON, YAML, XML, HTML; SQL; regexes; file paths; lists of identifiers; config files; and data tables. " +
            "The capture may have joined code lines into one paragraph with no indentation: that is still code. " +
            "Replace each <code_block>…</code_block> with one summary. " +
            "One sentence per block, at most 20 words: say what it does and name the language if obvious. " +
            "Mark each summary as [[CS]]summary[[/CS]]. " +
            "NEVER output any of the original code, identifiers, symbols, or a line-by-line paraphrase. " +
            "Inline code words inside a prose sentence (e.g. call the `print` function) stay as natural spoken words.\n" +
            "EQUALLY FIRM RULE: inline code inside a normal sentence (getUser(), user_id, /etc/hosts, --verbose) is NOT a code block; " +
            "keep and translate the whole sentence, never summarize or drop it. Example: The method getUser() returns the user_id. -> translated in full." +
            "\n" + "Examples (write yours in $targetName):\n" +
            "def count(p): text = open(p).read() return len(text.split()) -> [[CS]]Code example in Python: a function that reads a file and counts the words.[[/CS]]\n" +
            "$ git add . $ git commit -m \"fix\" [main 1a2b] fix -> [[CS]]Shell session: staging changes and saving them as a Git commit.[[/CS]]\n" +
            "{\"name\":\"Mara\",\"age\":30,\"city\":\"Lisbon\"} -> [[CS]]JSON data describing a person's name, age, and city.[[/CS]]"
    }

    fun codeSummaryReminder(targetLanguage: String): String =
        "Reminder: every code, terminal, or data block above, delimited or joined into a paragraph, must become exactly one " +
            "[[CS]]summary sentence[[/CS]] in " + LanguageCatalog.languageName(targetLanguage) +
            ", summarized and not read verbatim; never output the code itself."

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
        return SceneContext.strip(text)
            .replace(TRANSLATE_OPEN, "")
            .replace(TRANSLATE_CLOSE, "")
            .replace(Regex("^#+\\s*"), "")
            .replace("**", "")
            .replace("__", "")
            .trim()
    }
}
