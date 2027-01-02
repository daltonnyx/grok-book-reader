package com.grokbookreader.app.memory

import com.grokbookreader.app.comic.ComicConsistency
import java.text.Normalizer
import java.util.Locale

/**
 * v68/v71: single source of truth for character target names, partial/given-name aliases,
 * duplicate-character merging, per-book bad-name denylist, and stored-data sanitization.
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

    fun compact(text: String): String = fold(text).replace(" ", "")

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
        "cheng" to "Thành", "yan" to "Yên", "yi" to "Dịch", "fan" to "Phạm", "peng" to "Bành",
        "cai" to "Thái", "yuan" to "Nguyên", "dong" to "Đông", "nan" to "Nam", "bei" to "Bắc", "xi" to "Tây",
        "meng" to "Mộng", "ling" to "Linh", "lan" to "Lan", "mei" to "Mai", "lian" to "Liên", "hong" to "Hồng",
        "zi" to "Tử", "wen" to "Văn", "jun" to "Quân", "hao" to "Hạo",
        "qian" to "Tiền", "kong" to "Khổng", "cao" to "Tào", "deng" to "Đặng",
        "ning" to "Ninh", "ruo" to "Nhược", "ya" to "Nhã", "xin" to "Hân", "yue" to "Nguyệt",
        "shu" to "Thục", "qi" to "Kỳ", "rui" to "Duệ", "ze" to "Trạch", "bo" to "Bá", "chao" to "Siêu",
        "gang" to "Cương", "sheng" to "Thánh", "de" to "Đức", "zhi" to "Chí", "ping" to "Bình",
    )


    /** v86: additional common pinyin syllables, used only for rendering checks and alias analysis (not for automatic renaming). */
    private val extraSino: Map<String, String> = mapOf(
        "guang" to "Quang", "duan" to "Đoan", "ming" to "Minh", "jian" to "Kiếm", "qiang" to "Cường", "xiang" to "Tương",
        "xiong" to "Hùng", "quan" to "Toàn", "chuan" to "Xuyên", "shuang" to "Sương", "zhen" to "Chân", "zheng" to "Chính",
        "zhong" to "Trung", "zhuo" to "Trác", "zong" to "Tông", "zun" to "Tôn", "zuo" to "Tả", "chang" to "Trường",
        "chao" to "Triều", "chen" to "Thần", "chi" to "Trì", "chou" to "Sừu", "chu" to "Sở", "chun" to "Xuân",
        "cong" to "Thông", "cui" to "Thôi", "dai" to "Đới", "dan" to "Đan", "dang" to "Đảng", "di" to "Địch",
        "dian" to "Điền", "diao" to "Điêu", "dou" to "Đậu", "du" to "Đỗ", "duo" to "Đa", "er" to "Nhị",
        "fa" to "Pháp", "fang" to "Phương", "fu" to "Phù", "gan" to "Cam", "ge" to "Cát", "geng" to "Canh",
        "gong" to "Cung", "gou" to "Câu", "guan" to "Quan", "gui" to "Quế", "guo" to "Quách", "heng" to "Hành",
        "hou" to "Hầu", "hui" to "Huy", "hun" to "Hồn", "ji" to "Kỷ", "jia" to "Gia", "jie" to "Kiệt",
        "jing" to "Kinh", "jiu" to "Cửu", "ju" to "Cư", "jue" to "Quyết", "kai" to "Khải", "kan" to "Kham",
        "kang" to "Khang", "ke" to "Khắc", "kuang" to "Khuông", "kun" to "Côn", "lai" to "Lai", "lang" to "Lang",
        "le" to "Lạc", "leng" to "Lãnh", "lian" to "Liêm", "liao" to "Liêu", "lie" to "Liệt", "ling" to "Lăng",
        "lou" to "Lâu", "luan" to "Loan", "lun" to "Luân", "lv" to "Lữ", "man" to "Mạn", "mao" to "Mao",
        "mei" to "Mỹ", "men" to "Môn", "mi" to "Mễ", "mian" to "Miễn", "miao" to "Miêu", "min" to "Mẫn",
        "mou" to "Mưu", "na" to "Na", "nai" to "Nại", "ni" to "Ni", "nian" to "Niên", "niao" to "Điểu",
        "nie" to "Niếp", "niu" to "Ngưu", "nong" to "Nông", "nu" to "Nỗ", "ou" to "Âu", "pan" to "Phan",
        "pang" to "Bàng", "pei" to "Bùi", "pi" to "Bì", "pian" to "Thiên", "piao" to "Phiêu", "pin" to "Phẩm",
        "po" to "Phá", "pu" to "Phổ", "qi" to "Tề", "qiao" to "Kiều", "qie" to "Thiết", "qin" to "Cầm",
        "qiu" to "Khâu", "qu" to "Cù", "que" to "Khuyết", "ran" to "Nhiên", "rang" to "Nhượng", "rong" to "Dung",
        "rou" to "Nhu", "ru" to "Như", "ruan" to "Nguyễn", "run" to "Nhuận", "sai" to "Sài", "san" to "Tam",
        "sang" to "Tang", "se" to "Sắc", "sha" to "Sa", "shang" to "Thượng", "shao" to "Thiệu", "she" to "Xà",
        "shi" to "Thạch", "shou" to "Thủ", "si" to "Tư", "su" to "Tô", "sui" to "Tùy", "tai" to "Thái",
        "tan" to "Đàm", "tao" to "Đào", "teng" to "Đằng", "ti" to "Thể", "tie" to "Thiết", "ting" to "Đình",
        "tong" to "Đồng", "tu" to "Đồ", "tuan" to "Đoàn", "tun" to "Đồn", "tuo" to "Thác", "wan" to "Vạn",
        "wang" to "Vãng", "wei" to "Vi", "wo" to "Ngọa", "wu" to "Vũ", "xia" to "Hạ", "xian" to "Tiên",
        "xiao" to "Hiểu", "xie" to "Tạ", "xing" to "Hành", "xiu" to "Tú", "xu" to "Hứa", "xue" to "Học",
        "xun" to "Huân", "yan" to "Nghiêm", "yao" to "Yêu", "yin" to "Dần", "ying" to "Anh", "yong" to "Dũng",
        "you" to "Hữu", "yu" to "Vũ", "yuan" to "Viên", "yun" to "Duẫn", "zan" to "Tán", "zang" to "Tang",
        "zao" to "Tảo", "zhai" to "Trại", "zhan" to "Chiến", "zhao" to "Chiêu", "zhe" to "Giả", "zhi" to "Trí",
        "zhou" to "Châu", "zhuang" to "Trang", "zhui" to "Truy", "zhun" to "Chuẩn",
    )
    private val sinoAll: Map<String, String> by lazy { extraSino + sino }

    private fun segmentSyllables(word: String): List<String>? {
        if (word.isEmpty()) return emptyList()
        for (len in minOf(6, word.length) downTo 1) {
            val head = word.substring(0, len)
            if (head !in sino) continue
            val rest = segmentSyllables(word.substring(len)) ?: continue
            return listOf(head) + rest
        }
        return null
    }

    private fun segment(word: String): List<String>? {
        val parts = segmentSyllables(word) ?: return null
        return parts.map { sino.getValue(it) }
    }

    /**
     * Sino-Vietnamese rendering of a romanized Chinese name, or null when any syllable is unknown.
     * "YE XINGHE" -> "Diệp Tinh Hà", "AN XUEYUN" -> "An Tuyết Vân", "XUEYUN" -> "Tuyết Vân".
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
        if (compact(out.joinToString(" ")) == compact(name)) return null
        return out.joinToString(" ")
    }

    /** Proper target name for a character whose target is still the source spelling. */
    fun suggestedTargetName(name: String, targetLanguage: String): String? {
        if (!isVietnamese(targetLanguage)) return null
        return sinoVietnameseName(name)
    }

    /**
     * v71: spacing/hyphen variants for a name form (e.g. "AN XUEYUN" -> "AN XUEYUN", "AN XUE YUN", "AN XUE-YUN";
     * "XUEYUN" -> "XUEYUN", "XUE YUN", "XUE-YUN").
     */
    fun spacingVariants(form: String): List<String> {
        val trimmed = form.trim()
        if (trimmed.length < 2) return emptyList()
        val out = LinkedHashSet<String>()
        out += trimmed
        val words = trimmed.split(Regex("[\\s-]+")).filter { it.isNotEmpty() }
        if (words.size >= 2) {
            out += words.joinToString(" ")
            out += words.joinToString("-")
            // Surname + joined given name (e.g. "AN XUE YUN" -> "AN XUEYUN")
            if (words.size == 3) {
                out += words[0] + " " + words[1] + words[2]
                out += words[0] + " " + words[1] + "-" + words[2]
            }
        }
        // Pinyin syllable split for joined given names (e.g. "XUEYUN" -> "XUE YUN", "XUE-YUN")
        val splitParts = mutableListOf<String>()
        var splitHappened = false
        for (w in words) {
            val folded = fold(w)
            val seg = if (folded.length >= 4 && folded !in sino) segmentSyllables(folded) else null
            if (seg != null && seg.size >= 2) {
                splitParts += seg
                splitHappened = true
            } else {
                splitParts += w
            }
        }
        if (splitHappened) {
            out += splitParts.joinToString(" ")
            if (splitParts.size == 2) out += splitParts.joinToString("-")
            if (splitParts.size == 3) out += splitParts[0] + " " + splitParts[1] + "-" + splitParts[2]
        }
        return out.filter { it.length >= 2 }.distinctBy { it.lowercase(Locale.ROOT) }
    }

    data class GivenNameMapping(
        val sourceForms: List<String>,
        val targetGivenName: String,
    )

    /**
     * v71: extracts the given-name source forms and corresponding target given name for a multi-word character.
     * Example: CharacterNote("AN XUEYUN", "An Tuyết Vân") -> sourceForms=["XUEYUN", "xue yun", "xue-yun"], targetGivenName="Tuyết Vân".
     */
    fun givenNameMapping(note: CharacterNote): GivenNameMapping? {
        val srcWords = note.name.trim().split(Regex("[\\s-]+")).filter { it.isNotEmpty() }
        if (srcWords.size < 2) return null
        val givenSrc = srcWords.drop(1).joinToString(" ").trim()
        if (givenSrc.length < 3 || ComicConsistency.isGenericTitle(givenSrc)) return null
        val fullTarget = note.targetName.trim().ifBlank { note.name.trim() }
        val targetWords = fullTarget.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val targetGiven = if (targetWords.size >= 2) targetWords.drop(1).joinToString(" ") else fullTarget
        val forms = LinkedHashSet<String>()
        forms += spacingVariants(givenSrc)
        val joined = srcWords.drop(1).joinToString("")
        if (joined.length >= 3) forms += spacingVariants(joined)
        return GivenNameMapping(
            sourceForms = forms.filter { it.length >= 3 && !ComicConsistency.isGenericTitle(it) }.distinctBy { it.lowercase(Locale.ROOT) },
            targetGivenName = targetGiven,
        )
    }

    /** All full-name source forms (canonical + spacing variants + explicit source aliases). */
    fun fullSourceForms(note: CharacterNote): List<String> {
        val forms = LinkedHashSet<String>()
        forms += spacingVariants(note.name)
        strongAliases(note).forEach { a ->
            val clean = a.trim()
            if (clean.length >= 2 && !ComicConsistency.isGenericTitle(clean)) {
                forms += spacingVariants(clean)
            }
        }
        return forms.distinctBy { it.lowercase(Locale.ROOT) }
    }

    /** All source forms (full + given + aliases) that identify [note] in source text. */
    fun allSourceForms(note: CharacterNote): List<String> {
        val forms = LinkedHashSet<String>()
        forms += fullSourceForms(note)
        givenNameMapping(note)?.sourceForms?.let { forms += it }
        return forms.distinctBy { it.lowercase(Locale.ROOT) }
    }

    private val quoted = Regex("[\"“”'‘’]([^\"“”'‘’]{1,40})[\"“”'‘’]")

    private fun looksLikeNamePhrase(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > 4) return false
        return words.all { w -> w.first().isUpperCase() }
    }

    data class Cleaned(val text: String, val aliases: List<String>, val removedNames: List<String> = emptyList())

    /**
     * Removes quoted or "addressed as X" name-like strings from address style or relationship text.
     * A phrase becomes an alias only when it literally appears in [sourceText]; otherwise it is
     * recorded in [Cleaned.removedNames] so it can be added to the book's denylist.
     */
    fun cleanAddressText(text: String, sourceText: String = ""): Cleaned {
        if (text.isBlank()) return Cleaned(text, emptyList(), emptyList())
        val aliases = mutableListOf<String>()
        val removed = mutableListOf<String>()
        var cleaned = quoted.replace(text) { m ->
            val inner = m.groupValues[1].trim()
            if (!looksLikeNamePhrase(inner)) return@replace m.value
            if (sourceText.isNotBlank() && sourceText.contains(inner, ignoreCase = true)) {
                aliases += inner
            } else {
                removed += inner
            }
            ""
        }
        cleaned = cleaned.replace(
            Regex("(?i)\\b(addressed|called|nicknamed|known)\\b[^.;,]{0,40}?\\bas\\s+([A-ZĐ][\\p{L}]+(?:\\s+[A-ZĐ][\\p{L}]+){0,3})"),
        ) { m ->
            val inner = m.groupValues[2].trim()
            if (sourceText.isNotBlank() && sourceText.contains(inner, ignoreCase = true)) {
                aliases += inner
            } else {
                removed += inner
            }
            ""
        }
        cleaned = cleaned
            .replace(Regex("\\s{2,}"), " ")
            .replace(Regex("\\s*;\\s*;"), ";")
            .replace(Regex("^[\\s;,.]+|[\\s;,.]+$"), "")
            .trim()
        return Cleaned(
            text = cleaned,
            aliases = aliases.distinctBy { it.lowercase(Locale.ROOT) },
            removedNames = removed.distinctBy { fold(it) },
        )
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

    /** True when two character notes refer to the same person (exact, spacing variant, or given-name subset). */
    fun isDuplicateCharacter(a: CharacterNote, b: CharacterNote): Boolean {
        val ca = compact(a.name)
        val cb = compact(b.name)
        if (ca.isEmpty() || cb.isEmpty()) return false
        if (ca == cb) return true
        val formsA = allSourceForms(a).map { compact(it) }.toSet()
        val formsB = allSourceForms(b).map { compact(it) }.toSet()
        if (ca in formsB || cb in formsA) return true
        return false
    }

    data class DedupResult(
        val characters: List<CharacterNote>,
        val droppedBadTargets: List<String>,
        val mergedCount: Int,
    )

    /**
     * v71: merges duplicate character entries (e.g. "AN XUEYUN" and "XUEYUN") into one canonical entry.
     * Preference order for targetName: userEdited > non-untranslated full-name entry > Sino-Vietnamese.
     */
    fun mergeDuplicateCharacters(characters: List<CharacterNote>, targetLanguage: String): DedupResult {
        if (characters.size <= 1) return DedupResult(characters, emptyList(), 0)
        val groups = mutableListOf<MutableList<CharacterNote>>()
        for (c in characters) {
            val group = groups.firstOrNull { g -> g.any { isDuplicateCharacter(it, c) } }
            if (group != null) group += c else groups += mutableListOf(c)
        }
        val droppedBad = mutableListOf<String>()
        var mergedCount = 0
        val result = groups.map { group ->
            if (group.size == 1) return@map group.single()
            mergedCount += group.size - 1
            // Canonical entry: prefer full name (more words / longer), then userEdited.
            val canonical = group.sortedWith(
                compareByDescending<CharacterNote> { it.userEdited }
                    .thenByDescending { it.name.trim().split(Regex("\\s+")).size }
                    .thenByDescending { it.name.trim().length },
            ).first()
            val bestTarget = group
                .filter { !isUntranslated(it.name, it.targetName) }
                .sortedWith(
                    compareByDescending<CharacterNote> { it.userEdited }
                        .thenByDescending { it.name.trim().split(Regex("\\s+")).size }
                        .thenByDescending { it.updatedAtMs },
                )
                .firstOrNull()?.targetName
                ?: suggestedTargetName(canonical.name, targetLanguage)
                ?: canonical.targetName
            val bestTargetFold = fold(bestTarget)
            val givenFold = givenNameMapping(canonical.copy(targetName = bestTarget))?.targetGivenName?.let { fold(it) }
            group.forEach { entry ->
                val t = entry.targetName.trim()
                val tf = fold(t)
                if (t.isNotEmpty() && !isUntranslated(entry.name, t) && tf != bestTargetFold && tf != givenFold) {
                    droppedBad += t
                }
            }
            val mergedAliases = (group.flatMap { it.aliases } + group.map { it.name })
                .map { it.trim() }
                .filter { it.length >= 2 && compact(it) != compact(canonical.name) && !ComicConsistency.isGenericTitle(it) }
                .distinctBy { it.lowercase(Locale.ROOT) }
            val mergedAddress = group.map { it.addressStyle.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
            val mergedAppearance = group.map { it.appearance.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
            val mergedPron = group.firstOrNull { it.pronunciationUserEdited && it.pronunciation.isNotBlank() }?.pronunciation
                ?: group.map { it.pronunciation.trim() }.firstOrNull { it.isNotBlank() }.orEmpty()
            canonical.copy(
                targetName = bestTarget,
                addressStyle = mergedAddress,
                appearance = mergedAppearance,
                pronunciation = mergedPron,
                pronunciationUserEdited = group.any { it.pronunciationUserEdited },
                userEdited = group.any { it.userEdited },
                aliases = mergedAliases,
                updatedAtMs = group.maxOf { it.updatedAtMs },
            )
        }
        return DedupResult(result, droppedBad.distinctBy { fold(it) }, mergedCount)
    }

    /** Strips any denied name occurrences from non-authoritative text (rollingSummary, scene setting, etc.). */
    fun stripDeniedFromText(text: String, deniedNames: List<String>): String {
        if (text.isBlank() || deniedNames.isEmpty()) return text
        var out = text
        for (bad in deniedNames.sortedByDescending { it.length }) {
            if (bad.length < 2) continue
            val regex = Regex("(?i)(?<!\\p{L})" + Regex.escape(bad) + "(?!\\p{L})")
            out = regex.replace(out, "")
        }
        return out
            .replace(Regex("[ \t]{2,}"), " ")
            .replace(Regex("\\s+([,.;:!?])"), "$1")
            .trim()
    }

    data class SanitizeReport(
        val profile: BookProfile,
        val notes: List<String>,
        val changed: Boolean,
    )

    /**
     * v71: full profile sanitization. Cleans address/relationships, merges duplicate characters,
     * drops non-user glossary terms shadowing a character with a conflicting target, records all
     * removed bad names in [BookProfile.deniedNames], and cleans rollingSummary/toneAndStyle.
     */
    fun sanitizeProfile(profile: BookProfile, targetLanguage: String): SanitizeReport {
        val notes = mutableListOf<String>()
        val newlyDenied = mutableListOf<String>()

        val cleanedChars0 = profile.charactersAndAddress.map { note ->
            val addr = cleanAddressText(note.addressStyle)
            newlyDenied += addr.removedNames
            val cleaned = cleanCharacter(note, targetLanguage)
            if (cleaned.targetName != note.targetName) {
                notes += "targetName(${note.name}): '${note.targetName}' -> '${cleaned.targetName}'"
            }
            if (addr.removedNames.isNotEmpty()) {
                notes += "stripped address nickname(s) from ${note.name}: ${addr.removedNames.joinToString()}"
            }
            cleaned
        }

        val dedup = mergeDuplicateCharacters(cleanedChars0, targetLanguage)
        if (dedup.mergedCount > 0) {
            notes += "merged ${dedup.mergedCount} duplicate character(s)"
        }
        if (dedup.droppedBadTargets.isNotEmpty()) {
            newlyDenied += dedup.droppedBadTargets
            notes += "denied conflicting duplicate target(s): ${dedup.droppedBadTargets.joinToString()}"
        }
        val chars = dedup.characters

        val cleanedRels = profile.relationships.map { rel ->
            if (rel.userEdited) return@map rel
            val r1 = cleanAddressText(rel.relation)
            val r2 = cleanAddressText(rel.ageOrStatus)
            val r3 = cleanAddressText(rel.since)
            val removed = r1.removedNames + r2.removedNames + r3.removedNames
            if (removed.isNotEmpty()) {
                newlyDenied += removed
                notes += "stripped relationship nickname(s) (${rel.from}->${rel.to}): ${removed.joinToString()}"
            }
            rel.copy(relation = r1.text, ageOrStatus = r2.text, since = r3.text)
        }

        // Drop non-user-edited glossary entries that shadow a character with a conflicting target.
        val charTargetsByForm = mutableMapOf<String, Set<String>>()
        chars.forEach { c ->
            val validTargets = buildSet {
                add(fold(c.targetName))
                givenNameMapping(c)?.targetGivenName?.let { add(fold(it)) }
            }
            allSourceForms(c).forEach { form ->
                charTargetsByForm[compact(form)] = validTargets
            }
        }
        val cleanedGlossary = profile.glossary.filter { g ->
            if (g.userEdited) return@filter true
            val valid = charTargetsByForm[compact(g.sourceTerm)] ?: return@filter true
            if (fold(g.targetTerm) in valid) return@filter true
            // v86: a target that validly renders its own source term (e.g. "Hong" => "Hồng") or another
            // character's name is not a bad name; drop the shadowing entry but do not deny the target.
            val rendersOwnSource = fold(g.targetTerm) in renderingsOf(g.sourceTerm) ||
                words(g.sourceTerm).any { fold(g.targetTerm) in renderingsOf(it) }
            if (!rendersOwnSource) newlyDenied += g.targetTerm.trim()
            notes += "dropped shadowing glossary '${g.sourceTerm} => ${g.targetTerm}'"
            false
        }

        // Authoritative target names must never be in deniedNames.
        val authoritativeFolds = chars.flatMap { c ->
            listOfNotNull(fold(c.targetName), givenNameMapping(c)?.targetGivenName?.let { fold(it) })
        }.toSet()
        val allDenied = (profile.deniedNames + newlyDenied)
            .map { it.trim() }
            .filter { it.length >= 2 && fold(it) !in authoritativeFolds && !ComicConsistency.isGenericTitle(it) }
            .distinctBy { fold(it) }

        val cleanedSummary = if (!profile.summaryLocked && allDenied.isNotEmpty()) {
            stripDeniedFromText(profile.rollingSummary, allDenied)
        } else {
            profile.rollingSummary
        }
        if (cleanedSummary != profile.rollingSummary) {
            notes += "cleaned denied name(s) from rollingSummary"
        }
        val cleanedTone = if (!profile.toneLocked && allDenied.isNotEmpty()) {
            stripDeniedFromText(profile.toneAndStyle, allDenied)
        } else {
            profile.toneAndStyle
        }
        val finalChars = chars.map { c ->
            if (c.userEdited || allDenied.isEmpty()) c
            else c.copy(appearance = stripDeniedFromText(c.appearance, allDenied))
        }

        val updated = profile.copy(
            glossary = cleanedGlossary,
            charactersAndAddress = finalChars,
            relationships = cleanedRels,
            rollingSummary = cleanedSummary,
            toneAndStyle = cleanedTone,
            deniedNames = allDenied,
        )
        return SanitizeReport(profile = updated, notes = notes, changed = updated != profile)
    }

    fun cleanProfile(profile: BookProfile, targetLanguage: String): BookProfile =
        sanitizeProfile(profile, targetLanguage).profile

    const val VERSION = 3

    data class MigrationResult(
        val snapshot: BookMemorySnapshot,
        val logLines: List<String>,
    )

    /** One-time cleanup of stored profiles: target names, duplicates, shadowing glossary, and deniedNames. */
    fun migrateWithReport(snapshot: BookMemorySnapshot, targetLanguage: String): MigrationResult {
        if (snapshot.characterNameVersion >= VERSION) return MigrationResult(snapshot, emptyList())
        val logs = mutableListOf<String>()
        val profiles = snapshot.profiles.map { profile ->
            val report = sanitizeProfile(profile, targetLanguage)
            // v86: remove denied names that are plausible renderings of another name or a short surname.
            val (keptDenied, removedDenied) = deniedCleanup(report.profile.deniedNames, report.profile.charactersAndAddress, report.profile.glossary)
            if (removedDenied.isNotEmpty()) {
                logs += "[" + profile.title + "] v86 removed denied name(s): " + removedDenied.joinToString()
            }
            val cleanedReport = report.copy(profile = report.profile.copy(deniedNames = keptDenied))
            if (report.notes.isNotEmpty()) {
                logs += "[${profile.title}] " + report.notes.joinToString("; ")
            }
            if (!cleanedReport.changed && removedDenied.isEmpty()) profile
            else cleanedReport.profile.copy(userGlossaryRevision = profile.userGlossaryRevision + 1)
        }
        return MigrationResult(
            snapshot = snapshot.copy(profiles = profiles, characterNameVersion = VERSION),
            logLines = logs,
        )
    }

    fun migrate(snapshot: BookMemorySnapshot, targetLanguage: String): BookMemorySnapshot =
        migrateWithReport(snapshot, targetLanguage).snapshot

    /** Known-bad nicknames (from profile.deniedNames + any uncleaned address/relationship quotes), used by the name guard. */
    fun leakedNicknames(profile: BookProfile?): List<String> {
        if (profile == null) return emptyList()
        val out = mutableListOf<String>()
        out += profile.deniedNames
        fun collect(text: String) {
            quoted.findAll(text).forEach { m ->
                val inner = m.groupValues[1].trim()
                if (looksLikeNamePhrase(inner)) out += inner
            }
        }
        profile.charactersAndAddress.forEach {
            collect(it.addressStyle)
        }
        profile.relationships.forEach {
            collect(it.relation)
            collect(it.ageOrStatus)
            collect(it.since)
        }
        val authoritative = profile.charactersAndAddress.flatMap { c ->
            listOfNotNull(fold(c.targetName), givenNameMapping(c)?.targetGivenName?.let { fold(it) })
        }.toSet()
        return out
            .map { it.trim() }
            .filter { it.length >= 2 && fold(it) !in authoritative && !ComicConsistency.isGenericTitle(it) }
            .distinctBy { fold(it) }
    }

    // ---------------- v86: weak aliases and protected renderings ----------------

    private val syllableKeys: Set<String> by lazy { sinoAll.keys }

    /** Common Chinese surnames in pinyin (folded), used to reject surname-only aliases. */
    private val commonSurnames = setOf(
        "hong", "ye", "li", "wang", "zhang", "liu", "chen", "yang", "zhao", "huang", "zhou", "wu", "xu", "sun",
        "hu", "zhu", "gao", "lin", "he", "guo", "ma", "luo", "liang", "song", "zheng", "xie", "han", "tang",
        "feng", "yu", "dong", "xiao", "cheng", "cao", "yuan", "deng", "xu", "fu", "shen", "zeng", "peng", "lv",
        "su", "lu", "jiang", "cai", "jia", "ding", "wei", "xue", "ye", "yan", "du", "dai", "xia", "zhong",
        "wang", "tian", "ren", "jiang", "fan", "fang", "shi", "yao", "tan", "liao", "zou", "xiong", "jin",
        "lu", "hao", "kong", "bai", "cui", "kang", "mao", "qiu", "qin", "jiang", "shi", "gu", "hou", "shao",
        "meng", "long", "wan", "duan", "cao", "qian", "tang", "yin", "li", "yi", "chang", "wu", "qiao", "he",
        "lai", "gong", "wen", "pang", "lan", "yin", "ni", "ou", "rong", "leng", "xin", "chu", "ji", "mi",
    )

    private fun words(text: String): List<String> =
        fold(text).split(Regex("""[\s\-]+""")).filter { it.isNotEmpty() }

    private fun segmentAll(word: String): List<String>? {
        if (word.isEmpty()) return emptyList()
        for (len in minOf(6, word.length) downTo 1) {
            val head = word.substring(0, len)
            if (head !in sinoAll) continue
            val rest = segmentAll(word.substring(len)) ?: continue
            return listOf(head) + rest
        }
        return null
    }

    private fun sinoVietnameseAll(name: String): String? {
        val ws = fold(name).split(" ").filter { it.isNotEmpty() }
        if (ws.isEmpty() || ws.size > 4) return null
        val out = mutableListOf<String>()
        for (w in ws) {
            val direct = sinoAll[w]
            if (direct != null) out += direct
            else out += (segmentAll(w) ?: return null).map { sinoAll.getValue(it) }
        }
        if (compact(out.joinToString(" ")) == compact(name)) return null
        return out.joinToString(" ")
    }

    /** True when [word] is a single pinyin syllable (or a short Latin token that behaves like one). */
    fun isSingleSyllable(word: String): Boolean {
        val w = fold(word).replace(" ", "")
        if (w.isEmpty()) return false
        if (w.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) return w.length <= 1
        if (w in syllableKeys) return true
        val seg = segmentAll(w)
        if (seg != null) return seg.size <= 1
        return w.length <= 4
    }

    /**
     * v86: an alias that is only one syllable or only a surname must not identify a character
     * (e.g. alias "Hong" on "xinghe" matched "Hong Guang" / "Hong Duan").
     */
    fun isWeakAlias(alias: String, canonical: String): Boolean {
        val a = alias.trim()
        if (a.isEmpty()) return true
        if (compact(a) == compact(canonical)) return false
        val aw = words(a)
        if (aw.size != 1) return false
        val w = aw.single()
        val canonWords = words(canonical)
        if (canonWords.size >= 2 && w == canonWords.first()) return true
        if (w in commonSurnames) return true
        return isSingleSyllable(w)
    }

    /** Aliases of [note] that may identify it in source text. */
    fun strongAliases(note: CharacterNote): List<String> =
        note.aliases.filter { it.trim().length >= 2 && !isWeakAlias(it, note.name) }

    /**
     * v86: plausible target-language renderings of one source name token/phrase:
     * the folded source itself plus its Sino-Vietnamese rendering (when segmentable).
     */
    fun renderingsOf(sourceForm: String): Set<String> {
        val out = LinkedHashSet<String>()
        val f = fold(sourceForm)
        if (f.isEmpty()) return out
        out += f
        sinoVietnameseAll(sourceForm)?.let { out += fold(it) }
        // Also allow each syllable's rendering on its own (surname or given syllable).
        words(sourceForm).forEach { w ->
            out += w
            sinoAll[w]?.let { out += fold(it) }
            segmentAll(w)?.forEach { syl -> sinoAll[syl]?.let { out += fold(it) } }
        }
        return out
    }

    /**
     * v86: true when [candidate] (a denied name or replacement victim) is a plausible rendering of a
     * name token that is actually written in [source]. Such text must never be replaced by a guard.
     */
    fun isRenderingOfSourceToken(candidate: String, source: String): Boolean {
        val c = fold(candidate).trim()
        if (c.isEmpty() || source.isBlank()) return false
        val cWords = c.split(" ").filter { it.isNotEmpty() }
        val srcWords = Regex("""[\p{L}\p{M}]+""").findAll(source).map { it.value }.toList()
        if (srcWords.isEmpty()) return false
        val n = cWords.size
        for (start in 0..srcWords.size - n) {
            val phrase = srcWords.subList(start, start + n).joinToString(" ")
            if (c in renderingsOf(phrase)) return true
        }
        // Single candidate word equal to the rendering of one syllable inside a joined source token.
        if (n == 1) {
            for (w in srcWords) {
                if (c in renderingsOf(w)) return true
            }
        }
        return false
    }

    /** v86: denied entries that are plausible renderings of some character/glossary source name, or a short surname. */
    fun deniedCleanup(
        denied: List<String>,
        characters: List<CharacterNote>,
        glossary: List<GlossaryEntry>,
    ): Pair<List<String>, List<String>> {
        val renderings = HashSet<String>()
        characters.forEach { c ->
            (listOf(c.name) + c.aliases).forEach { form ->
                renderings += renderingsOf(form)
                words(form).forEach { renderings += renderingsOf(it) }
            }
        }
        glossary.forEach { g ->
            renderings += renderingsOf(g.sourceTerm)
            words(g.sourceTerm).forEach { renderings += renderingsOf(it) }
        }
        val kept = mutableListOf<String>()
        val removed = mutableListOf<String>()
        denied.forEach { d ->
            val f = fold(d)
            val single = !f.contains(' ')
            val shortSurname = single && (f in commonSurnames || sinoAll.values.any { fold(it) == f } || isSingleSyllable(f))
            if (f in renderings || shortSurname) removed += d else kept += d
        }
        return kept to removed
    }
}
