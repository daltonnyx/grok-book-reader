package com.grokbookreader.app.comic

import com.grokbookreader.app.memory.BookMemoryLimits
import com.grokbookreader.app.util.LanguageCatalog
import org.json.JSONArray
import org.json.JSONObject

object ComicTranslationPrompt {
    fun systemPrompt(
        targetLanguage: String,
        bookMemory: String = "",
        hasVisionImage: Boolean = false,
        sceneContext: Boolean = false,
    ): String {
        val targetName = LanguageCatalog.languageName(targetLanguage)
        return buildString {
            append("You are a comic and manga translator. ")
            append("Translate each speech bubble into natural, concise ")
            append(targetName)
            append(" that fits a speech bubble. ")
            append("Use the page image, when provided, to fix OCR mistakes and to understand speakers, expressions, and pronouns. ")
            append("Keep character names, honorifics, and glossary translations consistent. ")
            append(pronounGuidance())
            append(' ')
            append(speakerInstructions(hasVisionImage))
            append(' ')
            if (bookMemory.isNotBlank()) {
                append("Follow the locked glossary terms, character names, forms of address, register, tone, and any translation rule in the book memory strictly. ")
                append("Locked and mandatory glossary translations always take precedence over general phrasing. ")
                append('\n')
                append(bookMemory.trim())
                append(' ')
            }
            if (hasVisionImage) {
                append("Return only strict JSON of the form ")
                append("{\"bubbles\":[{\"id\":\"b1\",\"src\":\"...\",\"translation\":\"...\",\"speaker\":\"...\",\"listener\":\"...\",\"confidence\":0.0}],\"extra\":[{\"box\":[left,top,right,bottom],\"source\":\"...\",\"translation\":\"...\",\"speaker\":\"...\",\"listener\":\"...\"}],\"appearanceUpdates\":[{\"name\":\"...\",\"appearance\":\"...\"}]}. ")
                append("Translate every OCR bubble id in \"bubbles\" exactly once. ")
                append(ComicBubbleMatch.PROMPT_RULE)
                append("Use \"extra\" only for readable dialogue, narration, or unboxed/outlined text over artwork that is visible in the screenshot and is not already covered by any item in \"bubbles\". ")
                append("If nothing was missed, return \"extra\" as an empty array []. ")
                append("Do not return any item, translation, or extra entry for scanlator credits (such as CASVAL-SUBS), watermarks, site logos, or page numbers. Ignore watermarks, site logos, scanlator credits, and page numbers such as \"11-10/11\" or \"Mangazone\". ")
                append("If the screenshot is not a comic or manga page — for example a chapter-transition screen (\"Next Chapter\", \"Previous Chapter\", \"End of Chapter\"), a comment or rating section, an advertisement, a blank or loading screen, or an app library, chapter list, menu, or settings screen — do not translate UI buttons, chapter-end notices, comments, or ads; return exactly {\"bubbles\":[],\"extra\":[],\"non_comic_screen\":true}. ")
                append("Each extra \"box\" must be [left, top, right, bottom] normalized integers in 0..1000 relative to the attached image, where 0 is the top/left edge and 1000 is the bottom/right edge. ")
                append("Do not add markdown, commentary, or extra keys other than \"non_comic_screen\", \"speaker\", \"listener\", \"confidence\", and \"appearanceUpdates\"")
                append(if (sceneContext) ", and \"scene\". " else ". ")
            } else {
                append("Return only strict JSON of the form {\"bubbles\":[{\"id\":\"b1\",\"src\":\"...\",\"translation\":\"...\",\"speaker\":\"...\",\"listener\":\"...\"}]}. ")
                append("Include every bubble id exactly once. ")
                append(ComicBubbleMatch.PROMPT_RULE)
                append("Do not add markdown, commentary, or extra keys")
                append(if (sceneContext) " other than \"scene\"." else ".")
            }
            if (sceneContext) {
                append(' ')
                append(com.grokbookreader.app.translation.SceneContext.comicInstruction())
            }
        }
    }

    fun userPrompt(
        bubbles: List<ComicBubble>,
        sourceLanguage: String,
        targetLanguage: String,
        previousContext: String?,
        mandatoryGlossary: String = "",
        hasVisionImage: Boolean,
        sceneLine: String = "",
        recentCast: String = "",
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
                append("First decide whether the screenshot is a comic or manga page. If it is a chapter-transition screen, comment/rating section, advertisement, blank/loading screen, or app library/menu/settings screen, output {\"bubbles\":[],\"extra\":[],\"non_comic_screen\":true} and nothing else.\n")
                append("Also look for readable dialogue, narration, or unboxed/outlined text over artwork that OCR missed. ")
                append("Put those missed items in \"extra\" with a normalized 0..1000 box. Do not repeat text already listed in Bubbles JSON. ")
                append("Ignore watermarks, site logos, and page numbers.\n")
            }
            append("Translate every line inside each speech bubble, including a larger or bolder last line, even if that line is missing from the OCR text. If OCR missed such a line, either include it in that bubble translation or return it in extra with its box.\n")
            append("Keep each translation short enough for its bubble. Do not translate the previous-page excerpt.\n")
            append(pronounGuidance())
            append("\n\n")
            if (sceneLine.isNotBlank()) {
                append(sceneLine.trim())
                append("\n\n")
            }
            if (!previousContext.isNullOrBlank()) {
                append("Previous page excerpt, strictly as reference context for who is speaking to whom, relative age, peer status, and pronoun pairs. Do not translate or repeat this excerpt:\n")
                append(previousContext.trim())
                append("\n\n")
            }
            if (recentCast.isNotBlank()) {
                append(recentCast.trim())
                append("\n\n")
            }
            if (mandatoryGlossary.isNotBlank()) {
                append(mandatoryGlossary.trim())
                append("\n\n")
            }
            append("Bubbles JSON:\n")
            append(bubblesJson(bubbles))
            if (hasVisionImage) {
                append("\n\nOutput only JSON: {\"bubbles\":[{\"id\":\"b1\",\"src\":\"...\",\"translation\":\"...\",\"speaker\":\"...\",\"listener\":\"...\",\"confidence\":0.0}],\"extra\":[{\"box\":[left,top,right,bottom],\"source\":\"...\",\"translation\":\"...\",\"speaker\":\"...\",\"listener\":\"...\"}],\"appearanceUpdates\":[{\"name\":\"...\",\"appearance\":\"...\"}]}. Write the bubbles array first, then extra, and put scene, appearance, and other metadata after them.")
            } else {
                append("\n\nOutput only JSON: {\"bubbles\":[{\"id\":\"b1\",\"src\":\"...\",\"translation\":\"...\",\"speaker\":\"...\",\"listener\":\"...\"}]}")
            }
        }
    }

    fun speakerInstructions(hasVisionImage: Boolean): String = if (hasVisionImage) {
        "SPEAKER TRACKING: before translating, decide for every bubble and extra entry who is speaking (\"speaker\") and who is being spoken to (\"listener\"). " +
            "Use the character IDs (e.g. C1, C2) or cast names given below, and include \"names\":[\"C2\"] for any character named in the bubble; otherwise write \"?\" or \"unknown\", or \"narration\" for narration boxes and \"sfx\" for sound effects. " +
            "Decide from visual cues: the bubble tail direction and which character it points to; which character the bubble is closest to or shares a panel with; " +
            "reading order and turn-taking between characters; facial expressions and open mouths; speech versus thought bubble shape (thought bubbles belong to the character thinking); " +
            "the previous page's speakers; and the character appearance notes. " +
            "Add \"confidence\" from 0 to 1. " +
            "Prefer a name written in the bubble or a tail pointing at a character; recent cast and appearance are only hints. If unsure, write \"unknown\". " +
            "Character names: translate only using the Name table; never invent nicknames; a name in the source must appear as its listed rendering. " +
            "Keep every character name written in a bubble (or that name's glossary form); never swap in another character. " +
            "Use the confirmed form for speaker→listener, otherwise the seniority default in the address guide." +
            "Keep output compact: return ONLY {\"bubbles\":[{\"id\":\"b1\",\"t\":\"translation\",\"s\":\"C3\"}]} where \"s\" is the optional speaker character ID (omit \"s\" if unknown). Omit src echo, listener, names, confidence, scene, and appearanceUpdates. Only include \"extra\":[{\"box\":[y1,x1,y2,x2],\"t\":\"translation\"}] if OCR clearly missed a speech bubble."
    } else {
        "SPEAKER TRACKING: no image is available, so give your best guess of \"speaker\" and \"listener\" for every bubble from the dialogue, turn-taking, the previous page excerpt, and book memory, using cast names or \"unknown\", \"narration\", or \"sfx\". " +
            "Prefer a name written in the bubble; if unsure, write \"unknown\". " +
            "Character names: translate only using the Name table; never invent nicknames; a name in the source must appear as its listed rendering. " +
            "Keep every character name written in a bubble (or that name's glossary form); never swap in another character. " +
            "Use the confirmed form for speaker→listener, otherwise the seniority default in the address guide."
    }

    fun pronounGuidance(): String =
        "Before translating each bubble, identify who is speaking to whom, using bubble tails, character placement, expressions, apparent age, and relationship cues in the page image when provided, plus the previous page excerpt and book memory. " +
            "Choose first-person and second-person pronouns and forms of address that accurately match the speakers' relative age, peer status, and social relationship in the target language. " +
            "Never assume a character is older, younger, or higher-status without evidence from the text, visual appearance, or book memory. " +
            "When characters appear to be peers — the same age, classmates, friends, or rivals of similar age — use same-age peer pronouns rather than older or junior kinship terms. " +
            "Keep pronoun pairs consistent between the same two characters across all bubbles on the page and across consecutive pages."

    fun bubblesJson(bubbles: List<ComicBubble>): String {
        val array = JSONArray()
        val labels = ComicBubbleMatch.labels(bubbles)
        bubbles.forEach { bubble ->
            array.put(
                JSONObject()
                    .put("id", labels[bubble.id] ?: bubble.id.toString())
                    .put("text", bubble.sourceText)
                    .put(
                        "pos",
                        "${bubble.boundsPx.left},${bubble.boundsPx.top},${bubble.boundsPx.right},${bubble.boundsPx.bottom}",
                    ),
            )
        }
        return array.toString()
    }

    fun parseTranslations(raw: String): Map<Int, String> = parseResult(raw).translations

    fun parseResult(raw: String): ComicTranslationResult {
        val jsonText = extractJsonObject(raw) ?: return ComicTranslationResult(emptyMap())
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return ComicTranslationResult(emptyMap())
        val translations = LinkedHashMap<Int, String>()
        val returned = mutableListOf<ComicReturnedItem>()
        val speakers = LinkedHashMap<Int, ComicBubbleSpeaker>()
        val bubbleNames = LinkedHashMap<Int, List<String>>()
        val array = root.optJSONArray("bubbles") ?: root.optJSONArray("translations")
        if (array != null) {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val rawId = item.opt("id")?.toString()?.trim().orEmpty()
                // v63: keep items whose id is missing or unparseable; they are mapped by src later, never dropped.
                val id = ComicBubbleMatch.numericId(rawId) ?: -1
                // Prefixed labels are resolved against the sent bubbles later; keep a provisional key.
                val translation = item.optString("t").ifBlank { item.optString("translation") }.trim()
                if (translation.isNotEmpty()) translations[id] = translation
                val rawSpeaker = item.optString("s").ifBlank { item.optString("speaker") }
                val speakerInfo = if (rawSpeaker.isNotBlank() || item.has("speaker") || item.has("listener")) {
                    ComicBubbleSpeaker(
                        speaker = ComicSpeakers.clean(rawSpeaker).ifBlank { ComicSpeakers.UNKNOWN },
                        listener = ComicSpeakers.clean(item.optString("listener")).ifBlank { ComicSpeakers.UNKNOWN },
                        confidence = ComicSpeakers.parseConfidence(if (item.has("confidence")) item.opt("confidence") else null),
                    )
                } else null
                if (speakerInfo != null) speakers[id] = speakerInfo
                val namesArr = item.optJSONArray("names")
                val itemNames = buildList {
                    if (namesArr != null) {
                        for (j in 0 until namesArr.length()) {
                            namesArr.optString(j).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                        }
                    }
                }
                if (itemNames.isNotEmpty() && id >= 0) bubbleNames[id] = itemNames
                returned += ComicReturnedItem(
                    rawId = rawId,
                    translation = translation,
                    echo = item.optString("src").takeIf { it != "null" }.orEmpty().trim(),
                    speaker = speakerInfo,
                    names = itemNames,
                )
            }
        }
        val appearances = buildList {
            val arr = root.optJSONArray("appearanceUpdates") ?: return@buildList
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val name = item.optString("name").trim()
                val appearance = item.optString("appearance").trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS)
                if (name.isNotEmpty() && appearance.isNotEmpty()) add(ComicAppearanceUpdate(name, appearance))
            }
        }
        val nonComic = root.optBoolean("non_comic_screen", false) ||
            root.optString("non_comic_screen").equals("true", ignoreCase = true)
        return ComicTranslationResult(
            translations = if (nonComic) emptyMap() else translations,
            extraBubbles = if (nonComic) emptyList() else parseExtras(root.optJSONArray("extra")),
            nonComicScreen = nonComic,
            speakers = if (nonComic) emptyMap() else speakers,
            appearanceUpdates = if (nonComic) emptyList() else appearances,
            scene = if (nonComic) null else com.grokbookreader.app.translation.SceneContext.parseObject(root.optJSONObject("scene")),
            items = if (nonComic) emptyList() else returned.toList(),
            bubbleNames = if (nonComic) emptyMap() else bubbleNames,
        )
    }

    fun isVisionFailure(statusCode: Int?, message: String, rawBody: String): Boolean {
        if (statusCode != null && statusCode in 400..499 && statusCode != 401 && statusCode != 403) return true
        val text = "$message $rawBody".lowercase()
        return listOf("image", "vision", "multimodal", "invalid_image").any { it in text }
    }

    private fun parseExtras(array: JSONArray?): List<ComicVisionExtra> {
        if (array == null) return emptyList()
        val extras = mutableListOf<ComicVisionExtra>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val box = item.optJSONArray("box") ?: continue
            if (box.length() < 4) continue
            val source = item.optString("source").trim()
            val translation = item.optString("t").ifBlank { item.optString("translation") }.trim()
            if (translation.isEmpty()) continue
            extras += ComicVisionExtra(
                boxNorm = ComicRect(
                    left = box.optInt(0),
                    top = box.optInt(1),
                    right = box.optInt(2),
                    bottom = box.optInt(3),
                ),
                source = source,
                translation = translation,
                speaker = ComicSpeakers.clean(item.optString("speaker")),
                listener = ComicSpeakers.clean(item.optString("listener")),
                speakerConfidence = ComicSpeakers.parseConfidence(if (item.has("confidence")) item.opt("confidence") else null),
            )
        }
        return extras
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
