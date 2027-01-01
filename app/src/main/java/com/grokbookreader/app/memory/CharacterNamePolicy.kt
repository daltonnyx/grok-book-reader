package com.grokbookreader.app.memory

import java.text.Normalizer
import java.util.Locale

/**
 * v68: character target names, and keeping nicknames out of address style / relationships.
 */
object CharacterNamePolicy {
    fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace('đ', 'd').replace('Đ', 'D')
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun isVietnamese(targetLanguage: String): Boolean {
        val lang = targetLanguage.trim().lowercase(Locale.ROOT)
        return lang == "vi" || lang.startsWith("vi-") || lang == "vietnamese"
    }

    private fun compact(text: String): String = fold(text).replace(" ", "")

    /** True when the stored target name is just the source romanization (or blank). */
    fun isUntranslated(name: String, targetName: String): Boolean {
        val t = targetName.trim()
        if (t.isEmpty()) return true
        return compact(t) == compact(name)
    }

    private val sino = mapOf(
        "ye" to "Diệp", "xing" to "Tinh", "he" to "Hà", "yun" to "Vân", "xue" to "Tuyết", "an" to "An",
        "lin" to "Lâm", "yin" to "Âm", "chen" to "Trần", "wang" to "Vương", "li" to "Lý", "zhang" to "Trương",
        "liu" to "Lưu", "zhao" to "Triệu", "sun" to "Tôn", "zhou" to "Chu", "wu" to "Ngô", "xu" to "Từ",
        "hu" to "Hồ", "zhu" to "Chu", "gao" to "Cao", "luo" to "La", "liang" to "Lương", "song" to "Tống",
        "tang" to "Đường", "han" to "Hàn", "feng" to "Phong", "xiao" to "Tiêu", "long" to "Long",
        "tian" to "Thiên", "ming" to "Minh", "hua" to "Hoa", "yu" to "Ngọc", "qing" to "Thanh",
        "bai" to "Bạch", "jin" to "Kim", "mu" to "Mộc", "shui" to "Thủy", "huo" to "Hỏa", "shan" to "Sơn",
        "hai" to "Hải", "fei" to "Phi", "lei" to "Lôi", "jian" to "Kiếm", "dao" to "Đao", "xuan" to "Huyền",
        "mo" to "Mạc", "gu" to "Cố", "qin" to "Tần", "wei" to "Vệ", "jiang" to "Giang", "shen" to "Thẩm",
        "lu" to "Lô", "ding" to "Đinh", "ren" to "Nhậm", "yao" to "Diêu", "yang" to "Dương", "huang" to "Hoàng",
        "cheng" to "Thành", "lei" to "Lôi", "yan" to "Yên", "yi" to "Dịch", "fan" to "Phạm", "peng" to "Bành",
        "cai" to "Thái", "yuan" to "Nguyên", "dong" to "Đông", "nan" to "Nam", "bei" to "Bắc", "xi" to "Tây",
        "meng" to "Mộng", "ling" to "Linh", "lan" to "Lan", "mei" to "Mai", "lian" to "Liên", "hong" to "Hồng",
        "zi" to "Tử", "wen" to "Văn", "wu" to "Vũ", "jun" to "Quân", "hao" to "Hạo", "lei" to "Lôi",
        "qian" to "Tiền", "kong" to "Khổng", "cao" to "Tào", "deng" to "Đặng", "xiao" to "Tiêu",
        "ning" to "Ninh", "ruo" to "Nhược", "xi" to "Hi", "ya" to "Nhã", "xin" to "Hân", "yue" to "Nguyệt",
        "shu" to "Thục", "qi" to "Kỳ", "rui" to "Duệ", "ze" to "Trạch", "bo" to "Bá", "chao" to "Siêu",
        "gang" to "Cương", "lei" to "Lôi", "sheng" to "Thánh", "de" to "Đức", "zhi" to "Chí", "ping" to "Bình",
    )

    private fun segment(word: String): List<String>? {
        if (word.isEmpty()) return emptyList()
        for (len in minOf(6, word.length) downTo 1) {
            val head = word.substring(0, len)
            val mapped = sino[head] ?: continue
            val rest = segment(word.substring(len)) ?: continue
            return listOf(mapped) + rest
        }
        return null
    }

    /**
     * Sino-Vietnamese rendering of a romanized Chinese name, or null when any syllable is unknown.
     * "YE XINGHE" -> "Diệp Tinh Hà", "AN XUEYUN" -> "An Tuyết Vân".
     */
    fun sinoVietnameseName(name: String): String? {
        val words = fold(name).split(" ").filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 4) return null
        val out = mutableListOf<String>()
        for (w in words) {
            val direct = sino[w]
            if (direct != null) {
                out += direct
            } else {
                out += segment(w) ?: return null
            }
        }
        if (out.isEmpty()) return null
        // If nothing changed, it is not a rendering.
        if (compact(out.joinToString(" ")) == compact(name)) return null
        return out.joinToString(" ")
    }

    /** Proper target name for a character whose target is still the source spelling. */
    fun suggestedTargetName(name: String, targetLanguage: String): String? {
        if (!isVietnamese(targetLanguage)) return null
        return sinoVietnameseName(name)
    }

    private val quoted = Regex("[\"“”'‘’]([^\"“”'‘’]{1,40})[\"“”'‘’]")

    private fun looksLikeNamePhrase(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 4) return false
        return words.all { w -> w.first().isUpperCase() }
    }

    data class Cleaned(val text: String, val aliases: List<String>)

    /**
     * Removes quoted name-like strings from address style or relationship text.
     * A quoted phrase becomes an alias only when it literally appears in [sourceText].
     */
    fun cleanAddressText(text: String, sourceText: String = ""): Cleaned {
        if (text.isBlank()) return Cleaned(text, emptyList())
        val aliases = mutableListOf<String>()
        var cleaned = quoted.replace(text) { m ->
            val inner = m.groupValues[1].trim()
            if (!looksLikeNamePhrase(inner)) return@replace m.value
            if (sourceText.isNotBlank() && sourceText.contains(inner, ignoreCase = true)) aliases += inner
            ""
        }
        // "addressed ... as Hành Hạ by ..." without quotes.
        cleaned = cleaned.replace(
            Regex("(?i)\\b(addressed|called|nicknamed|known)\\b[^.;,]{0,40}?\\bas\\s+([A-ZĐ][\\p{L}]+(?:\\s+[A-ZĐ][\\p{L}]+){0,3})"),
        ) { m ->
            val inner = m.groupValues[2].trim()
            if (sourceText.isNotBlank() && sourceText.contains(inner, ignoreCase = true)) aliases += inner
            ""
        }
        cleaned = cleaned
            .replace(Regex("\\s{2,}"), " ")
            .replace(Regex("\\s*;\\s*;"), ";")
            .replace(Regex("^[\\s;,.]+|[\\s;,.]+$"), "")
            .trim()
        return Cleaned(cleaned, aliases.distinctBy { it.lowercase(Locale.ROOT) })
    }

    fun cleanCharacter(note: CharacterNote, targetLanguage: String, sourceText: String = ""): CharacterNote {
        val cleaned = cleanAddressText(note.addressStyle, sourceText)
        val aliases = (note.aliases + cleaned.aliases).distinctBy { it.lowercase(Locale.ROOT) }
        var target = note.targetName
        if (!note.userEdited && isUntranslated(note.name, target)) {
            suggestedTargetName(note.name, targetLanguage)?.let { target = it }
        }
        return note.copy(targetName = target, addressStyle = cleaned.text, aliases = aliases)
    }

    fun cleanRelationship(rel: RelationshipEntry, sourceText: String = ""): RelationshipEntry {
        if (rel.userEdited) return rel
        return rel.copy(
            relation = cleanAddressText(rel.relation, sourceText).text,
            ageOrStatus = cleanAddressText(rel.ageOrStatus, sourceText).text,
            since = cleanAddressText(rel.since, sourceText).text,
        )
    }

    fun cleanProfile(profile: BookProfile, targetLanguage: String): BookProfile = profile.copy(
        charactersAndAddress = profile.charactersAndAddress.map { cleanCharacter(it, targetLanguage) },
        relationships = profile.relationships.map { cleanRelationship(it) },
    )

    const val VERSION = 1

    /** One-time cleanup of stored characters: target names and nicknames in address text. */
    fun migrate(snapshot: BookMemorySnapshot, targetLanguage: String): BookMemorySnapshot {
        if (snapshot.characterNameVersion >= VERSION) return snapshot
        val profiles = snapshot.profiles.map { profile ->
            val cleaned = cleanProfile(profile, targetLanguage)
            if (cleaned == profile) profile
            else cleaned.copy(userGlossaryRevision = profile.userGlossaryRevision + 1)
        }
        return snapshot.copy(profiles = profiles, characterNameVersion = VERSION)
    }

    /** Nicknames leaked into address/relationship text, used by the name guard. */
    fun leakedNicknames(profile: BookProfile?): List<String> {
        if (profile == null) return emptyList()
        val out = mutableListOf<String>()
        fun collect(text: String) {
            quoted.findAll(text).forEach { m ->
                val inner = m.groupValues[1].trim()
                if (looksLikeNamePhrase(inner)) out += inner
            }
        }
        profile.charactersAndAddress.forEach {
            collect(it.addressStyle)
            out += it.aliases
        }
        profile.relationships.forEach {
            collect(it.relation)
            collect(it.ageOrStatus)
            collect(it.since)
        }
        return out.distinctBy { fold(it) }
    }
}
