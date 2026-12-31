package com.grokbookreader.app.translation

import org.json.JSONObject
import java.util.Locale

/** v60: short description of the current scene, returned by the same translation request. */
data class SceneContext(
    val setting: String = "",
    val mood: String = "",
    val formality: String = "",
    val shift: Boolean = false,
) {
    val isEmpty: Boolean get() = setting.isBlank() && mood.isBlank() && formality.isBlank()

    fun label(): String = listOf(setting, mood, formality).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" · ")

    fun encode(): String = JSONObject()
        .put("setting", setting)
        .put("mood", mood)
        .put("formality", formality)
        .put("shift", shift)
        .toString()

    val intimate: Boolean
        get() = formality.equals("intimate", true) || mood.contains("romantic", true) || mood.contains("intimate", true)

    companion object {
        const val OPEN = "<<<SCENE>>>"
        const val CLOSE = "<<<END SCENE>>>"
        private const val MAX_FIELD = 40

        fun decode(raw: String?): SceneContext? {
            if (raw.isNullOrBlank()) return null
            return parseObject(runCatching { JSONObject(raw) }.getOrNull())
        }

        private fun clip(value: String): String =
            value.trim().replace(Regex("\\s+"), " ").take(MAX_FIELD).trim()

        fun parseObject(obj: JSONObject?): SceneContext? {
            if (obj == null) return null
            val scene = SceneContext(
                setting = clip(obj.optString("setting").takeIf { it != "null" }.orEmpty()),
                mood = clip(obj.optString("mood").takeIf { it != "null" }.orEmpty()),
                formality = clip(obj.optString("formality").takeIf { it != "null" }.orEmpty()),
                shift = obj.optBoolean("shift", false) || obj.optString("shift").equals("true", true),
            )
            return scene.takeUnless { it.isEmpty }
        }

        /** Lenient: accepts the delimited block, or a bare trailing JSON object with a "scene" key. */
        fun parseFromText(raw: String): SceneContext? {
            val start = raw.indexOf(OPEN)
            val body = if (start >= 0) {
                val end = raw.indexOf(CLOSE, start)
                raw.substring(start + OPEN.length, if (end > start) end else raw.length)
            } else {
                val idx = raw.lastIndexOf("\"scene\"")
                if (idx < 0) return null
                raw.substring(idx)
            }
            val objStart = body.indexOf('{')
            val objEnd = body.lastIndexOf('}')
            if (objStart < 0 || objEnd <= objStart) return null
            val obj = runCatching { JSONObject(body.substring(objStart, objEnd + 1)) }.getOrNull() ?: return null
            val inner = obj.optJSONObject("scene") ?: obj
            return parseObject(inner)
        }

        /** Removes any scene block so it is never shown, cached as speech, or spoken. */
        fun strip(text: String): String {
            var out = text
            while (true) {
                val start = out.indexOf(OPEN)
                if (start < 0) break
                val end = out.indexOf(CLOSE, start)
                out = if (end > start) out.removeRange(start, end + CLOSE.length) else out.substring(0, start)
            }
            out = out.replace(CLOSE, "")
            // Lenient: a trailing bare {"scene":{...}} or bare scene object without markers.
            val bare = Regex("""(?s)\s*(\{\s*"scene"\s*:\s*\{[^{}]*\}\s*\}|\{\s*"(?:setting|mood|formality)"\s*:[^{}]*\})\s*$""")
            out = bare.replace(out, "")
            return out.trim()
        }

        /**
         * Next stored scene. Missing/malformed keeps the previous one, unless the chapter changed.
         * A shift replaces the previous scene with the new one.
         */
        fun next(previous: SceneContext?, parsed: SceneContext?, chapterChanged: Boolean): SceneContext? {
            if (chapterChanged) return parsed?.copy(shift = false)
            if (parsed == null) return previous
            return parsed
        }

        fun isVietnamese(targetLanguage: String): Boolean {
            val lang = targetLanguage.trim().lowercase(Locale.ROOT)
            return lang == "vi" || lang.startsWith("vi-") || lang == "vietnamese"
        }

        fun requestInstruction(): String =
            "Then " + OPEN +
                "{\"setting\":\"few words\",\"mood\":\"tense|playful|romantic|formal|sad|calm|action\",\"formality\":\"formal|neutral|casual|intimate|hostile\",\"shift\":false}" +
                CLOSE + ". shift=true only on a clear scene change."

        fun comicInstruction(): String =
            "Also return \"scene\":{\"setting\":\"few words\",\"mood\":\"tense|playful|romantic|formal|sad|calm|action\",\"formality\":\"formal|neutral|casual|intimate|hostile\",\"shift\":false}. shift=true only on a clear scene change."

        fun promptLine(scene: SceneContext?, targetLanguage: String): String {
            if (scene == null || scene.isEmpty) return ""
            val vi = isVietnamese(targetLanguage)
            return buildString {
                append("Current scene (from the previous page): ")
                append(scene.label())
                append(". Update it if this page changes it. ")
                append("Relationship forms and seniority defaults stay the base. ")
                append("Scene may shift register only slightly: ")
                if (vi) {
                    append("formal: more polite forms/titles; intimate: softer forms fitting the relationship; casual: casual forms; ")
                    append("harsher forms such as tao/mày only with clear dialogue evidence (insults, shouting), never mood alone. ")
                } else {
                    append("adjust register/honorifics to the scene's formality; harsher forms only with clear dialogue evidence (insults, shouting), never mood alone. ")
                }
                append("Match tone to the mood (terse in tense/action, gentle in sad scenes). ")
                append("A one-page shift must not replace stored relationship forms.")
            }
        }
    }
}
