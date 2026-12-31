package com.grokbookreader.app.network

import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.AudioQuality
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.translation.InlineCode
import com.grokbookreader.app.translation.TextChunker
import org.json.JSONObject
import java.util.Locale

data class TtsOptions(
    val customVoiceId: String = "",
    val textNormalization: Boolean = true,
    val useBookPronunciations: Boolean = true,
    val audioQuality: AudioQuality = AudioQuality.HIGH,
    val naturalPauses: Boolean = true,
    val glossary: List<GlossaryEntry> = emptyList(),
) {
    companion object {
        fun from(settings: AppSettings, profile: BookProfile?): TtsOptions {
            // Character names may live only in the character list; glossary entries take precedence.
            val characters = profile?.charactersAndAddress.orEmpty()
                .filter { it.pronunciation.isNotBlank() }
                .map {
                    GlossaryEntry(
                        sourceTerm = it.name,
                        targetTerm = it.targetName,
                        userEdited = it.userEdited,
                        pronunciation = it.pronunciation,
                        pronunciationUserEdited = it.pronunciationUserEdited,
                    )
                }
            val glossary = profile?.glossary.orEmpty()
            val glossaryNames = glossary.map { TtsRequest.canonicalKey(it.targetTerm) }.toSet()
            val enriched = glossary.map { entry ->
                if (entry.pronunciation.isBlank() && !entry.pronunciationUserEdited) {
                    val character = characters.firstOrNull {
                        TtsRequest.canonicalKey(it.targetTerm) == TtsRequest.canonicalKey(entry.targetTerm)
                    }
                    if (character != null) entry.copy(pronunciation = character.pronunciation) else entry
                } else entry
            }
            val all = enriched + characters.filterNot { TtsRequest.canonicalKey(it.targetTerm) in glossaryNames }
            return TtsOptions(
                customVoiceId = settings.customVoiceId.trim(),
                textNormalization = settings.textNormalization,
                useBookPronunciations = settings.useBookPronunciations,
                audioQuality = settings.audioQuality,
                naturalPauses = settings.naturalPauses,
                glossary = if (settings.useBookPronunciations) all else emptyList(),
            )
        }

        fun audioCacheKey(settings: AppSettings): String {
            val quality = settings.audioQuality
            return "v58|mp3|" + quality.sampleRate + "|" + quality.bitRate +
                "|normalize=" + settings.textNormalization +
                "|pronunciations=" + settings.useBookPronunciations +
                "|pauses=" + settings.naturalPauses
        }
    }
}

object TtsRequest {
    const val MAX_REPLACEMENTS = 50
    const val MAX_KEY_CHARS = 100
    const val MAX_VALUE_CHARS = 128
    const val MAX_EXPANDED_CHARS = 240_000

    fun build(
        text: String,
        voiceId: String,
        language: String,
        speed: Float,
        options: TtsOptions,
        pauseAfter: Boolean = false,
        legacy: Boolean = false,
    ): JSONObject {
        val quality = if (legacy) AudioQuality.STANDARD else options.audioQuality
        val spoken = if (!legacy && options.naturalPauses) NaturalPauses.apply(text, pauseAfter) else text
        val payload = JSONObject()
            .put("text", spoken)
            .put("voice_id", options.customVoiceId.trim().ifBlank { voiceId })
            .put("language", language)
            .put(
                "output_format",
                JSONObject()
                    .put("codec", "mp3")
                    .put("sample_rate", quality.sampleRate)
                    .put("bit_rate", quality.bitRate),
            )
            .put("speed", speed.coerceIn(0.7f, 1.5f).toDouble())
        if (!legacy) {
            payload.put("text_normalization", options.textNormalization)
            if (options.useBookPronunciations) {
                val replacements = replacements(text, options.glossary)
                if (replacements.isNotEmpty()) {
                    val map = JSONObject()
                    replacements.forEach { (key, value) -> map.put(key, value) }
                    payload.put("replace", map)
                }
            }
        }
        return payload
    }

    private val parameterErrors = listOf(
        "text_normalization", "textnormalization", "text normalization", "text-normalization",
        "replace", "replacement", "replacements", "pronunciation",
        "output_format", "output format", "outputformat",
        "sample_rate", "sample rate", "samplerate",
        "bit_rate", "bit rate", "bitrate",
        "44100", "192000",
        "speech tag", "speech tags", "speech_tag", "pause tag",
        "inline tag", "inline tags", "ssml",
    ).map { key -> Regex("(?<![a-z0-9_])" + Regex.escape(key) + "(?![a-z0-9_])") }

    fun isNewParameterError(body: String): Boolean {
        val s = body.lowercase(Locale.ROOT)
        return s.contains("[pause]") || parameterErrors.any { it.containsMatchIn(s) }
    }

    fun validKey(key: String): Boolean {
        if (key.isBlank() || key.length > MAX_KEY_CHARS) return false
        var i = 0
        while (i < key.length) {
            val cp = key.codePointAt(i)
            if (!(Character.isLetterOrDigit(cp) || isMark(cp) || cp == 39 || cp == 32)) return false
            i += Character.charCount(cp)
        }
        return true
    }

    fun canonicalKey(key: String): String =
        key.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    fun replacements(text: String, glossary: List<GlossaryEntry>): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>()
        val seen = HashSet<String>()
        val prioritized = BookMemoryPrompt.prioritizeGlossary(glossary)
            .sortedByDescending { it.pronunciationUserEdited }
        var expandedLength = text.length.toLong()
        for (entry in prioritized) {
            if (result.size >= MAX_REPLACEMENTS) break
            val key = entry.targetTerm.trim()
            val value = entry.pronunciation.trim()
            if (!validKey(key)) continue
            val canonical = canonicalKey(key)
            if (canonical in seen) continue
            if (entry.pronunciationUserEdited && value.isEmpty()) {
                seen += canonical
                continue
            }
            if (value.isEmpty() || value.length > MAX_VALUE_CHARS) continue
            val count = occurrences(text, key)
            if (count == 0) continue
            val increase = count.toLong() * (value.length - key.length).coerceAtLeast(0)
            if (expandedLength + increase > MAX_EXPANDED_CHARS) continue
            expandedLength += increase
            seen += canonical
            result[key] = value
        }
        return result
    }

    private fun isMark(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        -> true
        else -> false
    }

    private fun nonSpaced(cp: Int): Boolean = when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.HAN,
        Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI,
        Character.UnicodeScript.LAO,
        Character.UnicodeScript.KHMER,
        Character.UnicodeScript.MYANMAR,
        -> true
        else -> false
    }

    private fun word(cp: Int): Boolean = Character.isLetterOrDigit(cp) || isMark(cp)

    private fun boundary(text: String, index: Int, before: Boolean, adjacentKey: Int): Boolean {
        if (before && index <= 0) return true
        if (!before && index >= text.length) return true
        val neighborIndex = if (before) text.offsetByCodePoints(index, -1) else index
        val cp = text.codePointAt(neighborIndex)
        if (nonSpaced(cp) || nonSpaced(adjacentKey)) return true
        if (word(cp)) return false
        if (cp == '-'.code || cp == 0x2010 || cp == 0x2011) {
            val beyond = if (before) neighborIndex else neighborIndex + Character.charCount(cp)
            if (before && beyond > 0 && word(text.codePointBefore(beyond))) return false
            if (!before && beyond < text.length && word(text.codePointAt(beyond))) return false
        }
        return true
    }

    fun occurrences(text: String, key: String): Int {
        if (key.isEmpty() || text.isEmpty()) return 0
        var count = 0
        var start = 0
        while (start <= text.length - key.length) {
            if (text.regionMatches(start, key, 0, key.length, ignoreCase = true)) {
                val end = start + key.length
                if (boundary(text, start, true, key.codePointAt(0)) &&
                    boundary(text, end, false, key.codePointBefore(key.length))
                ) {
                    count++
                    start = end
                    continue
                }
            }
            start++
        }
        return count
    }
}
