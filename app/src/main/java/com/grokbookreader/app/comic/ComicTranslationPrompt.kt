package com.grokbookreader.app.comic

import com.grokbookreader.app.util.LanguageCatalog
import org.json.JSONArray
import org.json.JSONObject

object ComicTranslationPrompt {
    fun systemPrompt(targetLanguage: String, bookMemory: String = ""): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return buildString {
            append("You are a comic and manga translator. ")
            append("Translate each speech bubble into natural, concise ")
            append(targetName)
            append(" that fits a speech bubble. ")
            append("Use the page image, when provided, to fix OCR mistakes and to understand speakers, expressions, and pronouns. ")
            append("Keep character names, honorifics, and glossary translations consistent. ")
            if (bookMemory.isNotBlank()) {
                append("Follow the locked glossary terms, character names, forms of address, register, tone, and any translation rule in the book memory strictly. ")
                append("Locked and mandatory glossary translations always take precedence over general phrasing. ")
                append('\n')
                append(bookMemory.trim())
                append(' ')
            }
            append("Return only strict JSON of the form {\"bubbles\":[{\"id\":1,\"translation\":\"...\"}]}. ")
            append("Include every bubble id exactly once. Do not add markdown, commentary, or extra keys.")
        }
    }

    fun userPrompt(
        bubbles: List<ComicBubble>,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        mandatoryGlossary: String = "",
        hasVisionImage: Boolean,
    ): String {
        val sourceName = LanguageCatalog.languageName(sourceLanguage)
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return buildString {
            append("Translate these comic speech bubbles from ")
            append(sourceName)
            append(" into ")
            append(targetName)
            append(".\n")
            if (hasVisionImage) {
                append("A screenshot of this page is attached. Use it to correct OCR errors and to see who is speaking.\n")
            }
            append("Keep each translation short enough for its bubble. Do not translate the previous-page excerpt.\n\n")
            if (!previousContext.isNullOrBlank()) {
                append("Previous page excerpt, strictly as reference context:\n")
                append(previousContext.trim())
                append("\n\n")
            }
            if (mandatoryGlossary.isNotBlank()) {
                append(mandatoryGlossary.trim())
                append("\n\n")
            }
            append("Bubbles JSON:\n")
            append(bubblesJson(bubbles))
            append("\n\nOutput only JSON: {\"bubbles\":[{\"id\":1,\"translation\":\"...\"}]}")
        }
    }

    fun bubblesJson(bubbles: List<ComicBubble>): String {
        val array = JSONArray()
        bubbles.forEach { bubble ->
            array.put(
                JSONObject()
                    .put("id", bubble.id)
                    .put("text", bubble.sourceText)
                    .put(
                        "pos",
                        "${bubble.boundsPx.left},${bubble.boundsPx.top},${bubble.boundsPx.right},${bubble.boundsPx.bottom}",
                    ),
            )
        }
        return array.toString()
    }

    fun parseTranslations(raw: String): Map<Int, String> {
        val jsonText = extractJsonObject(raw) ?: return emptyMap()
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyMap()
        val array = root.optJSONArray("bubbles") ?: return emptyMap()
        val out = LinkedHashMap<Int, String>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optInt("id", Int.MIN_VALUE)
            if (id == Int.MIN_VALUE) continue
            val translation = item.optString("translation").trim()
            if (translation.isNotEmpty()) out[id] = translation
        }
        return out
    }

    fun isVisionFailure(statusCode: Int?, message: String, rawBody: String): Boolean {
        if (statusCode != null && statusCode in 400..499 && statusCode != 401 && statusCode != 403) return true
        val text = "$message $rawBody".lowercase()
        return listOf("image", "vision", "multimodal", "invalid_image").any { it in text }
    }

    private fun extractJsonObject(raw: String): String? {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```")
            text = text.substringAfter('\n', text)
            if (text.endsWith("```")) text = text.removeSuffix("```")
            text = text.trim()
        }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }
}
