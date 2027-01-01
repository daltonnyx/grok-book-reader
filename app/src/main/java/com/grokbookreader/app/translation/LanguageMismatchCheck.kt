package com.grokbookreader.app.translation

import java.text.Normalizer
import java.util.Locale

/**
 * v56: cheap local check for sentences that are still in the source language.
 * Script-based for non-Latin targets; diacritics and stopword heuristics for Latin targets.
 */
object LanguageMismatchCheck {
    private val englishStops = setOf(
        "the", "and", "of", "to", "is", "was", "in", "that", "it", "he", "she", "you", "with", "for",
        "on", "his", "her", "they", "this", "but", "had", "have", "not", "be", "at", "as", "from",
        "were", "are", "said", "would", "could", "there", "their", "what", "which", "been", "has",
        "my", "me", "we", "our", "your", "him", "them", "will", "did", "do", "if", "or", "so", "when",
        "then", "about", "into", "than", "who", "all", "one", "up", "out", "no", "just", "like",
    )

    private val vietnameseStops = setOf(
        "và", "của", "là", "có", "không", "được", "một", "những", "các", "người", "này", "đó", "cho",
        "với", "trong", "đã", "sẽ", "tôi", "anh", "cô", "em", "nó", "hắn", "thì", "mà", "như", "khi",
        "để", "ra", "vào", "lại", "cũng", "rất", "nhưng", "ở", "từ", "đến", "về", "còn", "nói", "đi",
    )

    private val vietnameseSpecific = "ăâđêôơưĂÂĐÊÔƠƯ"

    private fun base(lang: String): String = lang.trim().lowercase(Locale.ROOT).substringBefore('-')

    private enum class Script { LATIN, CJK, KANA, HANGUL, CYRILLIC, OTHER }

    private fun scriptOf(c: Char): Script {
        val block = Character.UnicodeBlock.of(c)
        return when (block) {
            Character.UnicodeBlock.HIRAGANA, Character.UnicodeBlock.KATAKANA -> Script.KANA
            Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS, Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A,
            Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS,
            -> Script.CJK
            Character.UnicodeBlock.HANGUL_SYLLABLES, Character.UnicodeBlock.HANGUL_JAMO -> Script.HANGUL
            Character.UnicodeBlock.CYRILLIC -> Script.CYRILLIC
            else -> if (c.code < 0x250 && Character.isLetter(c)) Script.LATIN else Script.OTHER
        }
    }

    private fun counts(text: String): Map<Script, Int> {
        val m = HashMap<Script, Int>()
        text.forEach { c -> if (Character.isLetter(c)) m.merge(scriptOf(c), 1, Int::plus) }
        return m
    }

    private fun words(text: String): List<String> =
        text.lowercase(Locale.ROOT).split(Regex("[^\\p{L}']+")).filter { it.isNotBlank() }

    private fun hasVietnameseMarks(text: String): Boolean {
        if (text.any { it in vietnameseSpecific }) return true
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        // Vietnamese tone marks: grave, acute, hook, tilde, dot below.
        return decomposed.any { it == '\u0300' || it == '\u0301' || it == '\u0309' || it == '\u0303' || it == '\u0323' }
    }

    /** Whether the check applies at all for this language pair. */
    fun applicable(sourceLanguage: String, targetLanguage: String): Boolean {
        val s = base(sourceLanguage)
        val t = base(targetLanguage)
        if (t.isEmpty() || t == "auto") return false
        if (s == t) return false
        return true
    }

    /** True when [sentence] looks like it is still in the source language rather than the target. */
    fun looksLikeSource(sentence: String, sourceLanguage: String, targetLanguage: String): Boolean {
        if (!applicable(sourceLanguage, targetLanguage)) return false
        val text = sentence.trim()
        val letters = text.count { it.isLetter() }
        if (letters < 3) return false
        val c = counts(text)
        val latin = c[Script.LATIN] ?: 0
        val kana = c[Script.KANA] ?: 0
        val cjk = c[Script.CJK] ?: 0
        val hangul = c[Script.HANGUL] ?: 0
        val cyr = c[Script.CYRILLIC] ?: 0
        val target = base(targetLanguage)
        val source = base(sourceLanguage)
        val w = words(text)
        fun englishScore() = w.count { it in englishStops }
        fun sourceIsEnglishLike() = source == "en" || source == "auto" || source.isEmpty()

        return when (target) {
            "ja" -> {
                // Japanese uses kana; a sentence with no kana and no kanji is not Japanese.
                if (kana > 0) false
                else if (cjk > 0 && latin == 0) false // kanji-only Japanese is possible
                else latin >= 3 && (source != "zh")
            }
            "zh" -> cjk == 0 && kana == 0 && latin >= 3
            "ko" -> hangul == 0 && latin >= 3 && cjk == 0
            "ru" -> cyr == 0 && latin >= 3
            "vi" -> {
                if (latin < letters * 0.8) return false
                if (hasVietnameseMarks(text)) return false
                val vi = w.count { it in vietnameseStops }
                val en = englishScore()
                if (vi > 0) return false
                // Unaccented text: needs English evidence, and enough words to be a sentence.
                sourceIsEnglishLike() && w.size >= 3 && (en >= 1 || w.size >= 6) && looksEnglishWords(w)
            }
            else -> {
                // Other Latin targets: only flag clear English when the source is English.
                if (!sourceIsEnglishLike() || target == "en") return false
                if (latin < letters * 0.8) return false
                val en = englishScore()
                w.size >= 4 && en >= 2 && en.toDouble() / w.size >= 0.2
            }
        }
    }

    /** Avoid flagging names/foreign phrases: at least one common English function word or typical ending. */
    private fun looksEnglishWords(w: List<String>): Boolean =
        w.any { it in englishStops } || w.count { it.endsWith("ing") || it.endsWith("ed") || it.endsWith("ly") } >= 1

    data class SentenceSpan(val start: Int, val end: Int, val text: String)

    fun sentences(text: String): List<SentenceSpan> {
        val out = mutableListOf<SentenceSpan>()
        val re = Regex("[^.!?…\\n]+(?:[.!?…]+[\"”’'\\)\\]]*|$)")
        for (m in re.findAll(text)) {
            if (m.value.isNotBlank()) out += SentenceSpan(m.range.first, m.range.last + 1, m.value.trim())
        }
        return out
    }

    private val nonLatinTargets = setOf("ja", "zh", "ko", "ru", "uk", "bg", "ar", "th", "hi", "el", "he")

    /**
     * v70: true when [text] contains foreign script characters that do not belong in [targetLanguage],
     * such as leaked Chinese characters ("拿出") inside a Vietnamese or other Latin-script translation.
     */
    fun hasScriptLeak(text: String, targetLanguage: String): Boolean {
        val target = base(targetLanguage)
        if (target.isEmpty() || target == "auto") return false
        val c = counts(text)
        val cjk = c[Script.CJK] ?: 0
        val kana = c[Script.KANA] ?: 0
        val hangul = c[Script.HANGUL] ?: 0
        return when (target) {
            "ja", "zh" -> false
            "ko" -> kana > 0
            "ru", "uk", "bg" -> cjk + kana + hangul > 0
            else -> if (target !in nonLatinTargets) cjk + kana + hangul > 0 else false
        }
    }

    fun mismatchedSentences(text: String, sourceLanguage: String, targetLanguage: String): List<SentenceSpan> {
        if (!applicable(sourceLanguage, targetLanguage)) return emptyList()
        return sentences(text).filter {
            looksLikeSource(it.text, sourceLanguage, targetLanguage) || hasScriptLeak(it.text, targetLanguage)
        }
    }
}
