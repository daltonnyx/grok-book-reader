package com.grokbookreader.app.comic

import com.grokbookreader.app.memory.AddressFormCheck
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.GlossaryTermMatcher
import com.grokbookreader.app.memory.RelationshipEntry
import com.grokbookreader.app.memory.RelationshipRules
import java.util.Locale

/**
 * v59: cheap local checks for comic bubbles.
 * - Names written in a source bubble must survive translation (or use that same name's glossary form).
 * - Vietnamese self-reference follows the speaker→listener seniority when the pair is known.
 * No extra network request.
 */
object ComicConsistency {
    data class KnownName(
        val canonical: String,
        val spellings: List<String>,
        val expected: String,
        val isCharacter: Boolean,
        val givenSourceForms: List<String> = emptyList(),
        val givenExpected: String? = null,
    ) {
        fun allSourceSpellings(): List<String> =
            (spellings + givenSourceForms).distinctBy { it.lowercase(Locale.ROOT) }

        fun matchesSource(source: String): Boolean =
            allSourceSpellings().any { GlossaryTermMatcher.nameAppearsIn(source, it) }

        fun expectedForSource(source: String): String {
            val fullHit = spellings.any { GlossaryTermMatcher.nameAppearsIn(source, it) }
            if (fullHit || givenExpected.isNullOrBlank()) return expected
            val givenHit = givenSourceForms.any { GlossaryTermMatcher.nameAppearsIn(source, it) }
            return if (givenHit) givenExpected else expected
        }
    }

    data class Fix(val text: String, val notes: List<String>)

    fun isVietnamese(targetLanguage: String): Boolean {
        val lang = targetLanguage.trim().lowercase(Locale.ROOT)
        return lang == "vi" || lang.startsWith("vi-") || lang == "vietnamese"
    }

    private val genericTitles = setOf(
        "elder brother", "elder sister", "big brother", "big sister", "older brother", "older sister",
        "younger brother", "younger sister", "little brother", "little sister", "brother", "sister",
        "senior", "senior brother", "senior sister", "junior", "junior brother", "junior sister",
        "master", "teacher", "lord", "lady", "young master", "young lady", "miss", "mister", "sir",
        "madam", "uncle", "aunt", "grandfather", "grandmother", "father", "mother", "brother xingyun",
        "sect master", "elder", "prince", "princess", "king", "queen", "emperor", "disciple",
        "su huynh", "su ty", "su muoi", "su de", "huynh truong", "dai su huynh", "tien boi", "su phu",
    )

    private fun fold(text: String): String =
        java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "").replace('đ', 'd').replace('Đ', 'D')
            .lowercase(Locale.ROOT).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("""\s+"""), " ").trim()

    /** v67: generic titles/forms of address must never act as a character name or alias. */
    fun isGenericTitle(term: String): Boolean = fold(term) in genericTitles

    /** Known names: characters (name/target name) and glossary terms that look like names. */
    fun knownNames(
        profile: BookProfile?,
        sourceLanguage: String = "en",
        targetLanguage: String = "vi",
    ): List<KnownName> {
        if (profile == null) return emptyList()
        val out = LinkedHashMap<String, KnownName>()
        profile.charactersAndAddress.forEach { c ->
            if (isGenericTitle(c.name)) return@forEach
            // v85: a title whose target name is just the copied source is not an enforced rendering.
            if (com.grokbookreader.app.memory.GlossaryCopyGuard.isBlockedCharacterCopy(c, sourceLanguage, targetLanguage)) return@forEach
            val fullForms = com.grokbookreader.app.memory.CharacterNamePolicy.fullSourceForms(c)
            val given = com.grokbookreader.app.memory.CharacterNamePolicy.givenNameMapping(c)
            val spellings = (fullForms + listOf(c.targetName))
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase(Locale.ROOT) }
            out[RelationshipRules.norm(c.name)] = KnownName(
                canonical = c.name,
                spellings = spellings,
                expected = c.targetName.trim().ifBlank { c.name.trim() },
                isCharacter = true,
                givenSourceForms = given?.sourceForms.orEmpty(),
                givenExpected = given?.targetGivenName,
            )
        }
        profile.glossary.forEach { g ->
            val source = g.sourceTerm.trim()
            val target = g.targetTerm.trim()
            if (source.length < 2 || target.isEmpty()) return@forEach
            if (!looksLikeName(source) || isGenericTitle(source)) return@forEach
            // v85: never restore an untranslated copied term.
            if (com.grokbookreader.app.memory.GlossaryCopyGuard.isBlockedGlossaryCopy(
                    g, profile.charactersAndAddress, sourceLanguage, targetLanguage,
                )
            ) return@forEach
            val existingCharacter = profile.charactersAndAddress.firstOrNull {
                RelationshipRules.norm(it.name) == RelationshipRules.norm(source)
            }
            if (existingCharacter != null) return@forEach
            out.putIfAbsent(
                RelationshipRules.norm(source),
                KnownName(source, listOf(source, target).distinctBy { it.lowercase(Locale.ROOT) }, target, isCharacter = false),
            )
        }
        return out.values.toList()
    }

    private fun looksLikeName(term: String): Boolean {
        val words = term.split(Regex("\\s+"))
        if (words.size > 3) return false
        return words.all { w ->
            w.isNotEmpty() && (
                w[0].isUpperCase() || w.any {
                    val script = Character.UnicodeScript.of(it.code)
                    script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.KATAKANA
                }
                )
        }
    }

    private fun mentions(text: String, name: KnownName): Boolean =
        name.allSourceSpellings().any { GlossaryTermMatcher.appearsIn(text, it) } ||
            GlossaryTermMatcher.appearsIn(text, name.expected) ||
            (!name.givenExpected.isNullOrBlank() && GlossaryTermMatcher.appearsIn(text, name.givenExpected)) ||
            sinoVietnameseMention(text, name)

    /**
     * v68: Vietnamese translations often render Chinese names in Sino-Vietnamese
     * (YE XINGHE -> Diệp Tinh Hà, LIN -> Lâm). Those are the same name, not a mismatch.
     */
    private fun sinoVietnameseMention(text: String, name: KnownName): Boolean {
        val forms = (name.spellings + listOf(name.canonical, name.expected)).distinct()
        val foldedText = " " + fold(text) + " "
        for (form in forms) {
            val rendered = sinoVietnamese(form)
            if (rendered == null) continue
            if (rendered.isNotBlank() && foldedText.contains(" " + rendered + " ")) return true
        }
        // Titles translated rather than kept: Master -> sư phụ.
        val canon = fold(name.canonical)
        val titleForms = titleTranslations[canon].orEmpty()
        if (titleForms.any { foldedText.contains(" " + it + " ") }) return true
        return false
    }

    private val titleTranslations = mapOf(
        "master" to listOf("su phu", "su ton", "chu nhan", "lao su"),
        "clan" to listOf("gia", "toc", "gia toc"),
    )

    private fun sinoVietnamese(name: String): String? =
        com.grokbookreader.app.memory.CharacterNamePolicy.sinoVietnameseName(name)?.let { fold(it) }

    private fun segmentPinyin(word: String): List<String>? {
        if (word.isEmpty()) return emptyList()
        for (len in minOf(6, word.length) downTo 1) {
            val head = word.substring(0, len)
            val mapped = sino[head] ?: continue
            val rest = segmentPinyin(word.substring(len)) ?: continue
            return listOf(mapped) + rest
        }
        return null
    }

    private val sino = mapOf(
        "ye" to "diep", "xing" to "tinh", "he" to "ha", "lin" to "lam",
        "yin" to "am", "chen" to "tran", "wang" to "vuong", "li" to "ly", "zhang" to "truong",
        "liu" to "luu", "zhao" to "trieu", "sun" to "ton", "zhou" to "chu", "wu" to "ngo",
        "xu" to "tu", "hu" to "ho", "zhu" to "chu", "gao" to "cao", "luo" to "la",
        "liang" to "luong", "song" to "tong", "tang" to "duong", "han" to "han", "feng" to "phong",
        "xiao" to "tieu", "long" to "long", "tian" to "thien", "ming" to "minh", "hua" to "hoa",
        "yu" to "ngoc", "qing" to "thanh", "bai" to "bach", "jin" to "kim", "mu" to "moc",
        "shui" to "thuy", "huo" to "hoa", "shan" to "son", "hai" to "hai", "yun" to "van",
        "fei" to "phi", "lei" to "loi", "jian" to "kiem", "dao" to "dao", "xuan" to "huyen",
        "mo" to "mac", "gu" to "co", "qin" to "tan", "wei" to "ve", "jiang" to "giang",
        "shen" to "than", "lu" to "lo", "ding" to "dinh", "ren" to "nham", "yao" to "dieu",
        "clan" to "gia", "family" to "gia", "an" to "an",
    )

    private fun findOccurrences(text: String, spelling: String): List<IntRange> {
        if (spelling.isBlank()) return emptyList()
        val out = mutableListOf<IntRange>()
        var start = 0
        while (start <= text.length - spelling.length) {
            val idx = text.indexOf(spelling, start, ignoreCase = true)
            if (idx < 0) break
            val end = idx + spelling.length
            val beforeOk = idx == 0 || !Character.isLetterOrDigit(text[idx - 1]) || nonSpaced(text[idx - 1]) || nonSpaced(spelling[0])
            val afterOk = end >= text.length || !Character.isLetterOrDigit(text[end]) || nonSpaced(text[end]) || nonSpaced(spelling.last())
            if (beforeOk && afterOk) out += idx until end
            start = idx + 1
        }
        return out
    }

    private fun nonSpaced(ch: Char): Boolean = when (Character.UnicodeScript.of(ch.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> true
        else -> false
    }

    /**
     * If the source bubble names known character(s) and the translation contains a different known
     * character name but none of the expected forms, replace that wrong name when the mapping is unambiguous.
     */
    fun fixNames(source: String, translation: String, names: List<KnownName>): Fix {
        if (source.isBlank() || translation.isBlank() || names.isEmpty()) return Fix(translation, emptyList())
        val inSource = names.filter { n -> n.matchesSource(source) }
        if (inSource.isEmpty()) return Fix(translation, emptyList())
        val missing = inSource.filterNot { mentions(translation, it) }
        if (missing.isEmpty()) return Fix(translation, emptyList())

        val allowed = inSource.flatMap { it.spellings + it.expected }.map { RelationshipRules.norm(it) }.toSet()
        data class Hit(val range: IntRange, val name: KnownName)
        val wrong = mutableListOf<Hit>()
        names.filter { it.isCharacter && it !in inSource }.forEach { n ->
            n.spellings.forEach { spelling ->
                if (RelationshipRules.norm(spelling) in allowed) return@forEach
                findOccurrences(translation, spelling).forEach { wrong += Hit(it, n) }
            }
        }
        val hits = wrong.filter { h ->
            wrong.none { o -> o !== h && o.range.first <= h.range.first && o.range.last >= h.range.last && o.range != h.range }
        }.distinctBy { it.range }.sortedBy { it.range.first }
        val wrongNames = hits.map { it.name.canonical }.distinct()
        // v86: never replace text that validly renders a name written in this source.
        val protectedHits = hits.any { h -> com.grokbookreader.app.memory.CharacterNamePolicy.isRenderingOfSourceToken(translation.substring(h.range), source) }
        if (missing.size == 1 && wrongNames.size == 1 && !protectedHits) {
            val replacement = missing.single().expectedForSource(source)
            val sb = StringBuilder(translation)
            hits.sortedByDescending { it.range.first }.forEach { h ->
                val original = translation.substring(h.range)
                val fixed = if (original.first().isLowerCase()) replacement.replaceFirstChar { it.lowercase(Locale.ROOT) } else replacement
                sb.replace(h.range.first, h.range.last + 1, fixed)
            }
            return Fix(
                sb.toString(),
                listOf("name \"" + wrongNames.single() + "\" replaced with \"" + missing.single().canonical + "\""),
            )
        }
        return Fix(
            translation,
            listOf(
                "name mismatch: source names " + missing.joinToString { it.canonical } +
                    "; translation has " + wrongNames.joinToString().ifBlank { "none of them" },
            ),
        )
    }

    private val titleWords = setOf(
        "ELDER", "BROTHER", "SISTER", "BIG", "OLDER", "YOUNGER", "LITTLE", "SENIOR", "JUNIOR", "MASTER",
        "LORD", "LADY", "YOUNG", "MISS", "MISTER", "SIR", "MADAM", "UNCLE", "AUNT", "SECT", "DISCIPLE",
    )
    private val commonCaps = setOf(
        "THE", "AND", "BUT", "YOU", "YOUR", "STOP", "HITTING", "WHY", "WHAT", "DID", "ARE", "THIS", "THAT",
        "LET", "JUST", "ENOUGH", "REALLY", "KILL", "HIM", "HER", "THEY", "THERE", "SIXTEEN", "SURE", "GO",
        "NOT", "DON", "WILL", "CAN", "HAVE", "HAS", "WAS", "FOR", "WITH", "FROM", "ALL", "NOW", "WHO",
    )

    /** Name-like tokens written in the source bubble (capitalised words that are not titles or common words). */
    fun sourceNameTokens(source: String): List<String> {
        val out = mutableListOf<String>()
        Regex("[A-Za-z][A-Za-z'’-]*").findAll(source).forEach { m ->
            val w = m.value.trim('\'', '’')
            val upper = w.uppercase(Locale.ROOT)
            if (w.length < 3 || upper in titleWords || upper in commonCaps) return@forEach
            val capitalised = w[0].isUpperCase()
            if (!capitalised) return@forEach
            // Lower-case sentence words are not names; all-caps bubbles still count.
            out += w
        }
        return out.distinctBy { it.uppercase(Locale.ROOT) }
    }

    /**
     * v67 guard: if the source bubble writes name(s) and the translation contains a known character name
     * that is not the rendering of any name in the source, the model swapped names.
     * When the swapped name appears once per missing source name, restore each source name
     * (its glossary rendering if known, otherwise the source spelling). Otherwise flag it.
     */
    fun guardSwappedNames(source: String, translation: String, names: List<KnownName>): Fix {
        if (source.isBlank() || translation.isBlank()) return Fix(translation, emptyList())
        val tokens = sourceNameTokens(source)
        if (tokens.isEmpty()) return Fix(translation, emptyList())
        fun rendering(token: String): String {
            val known = names.firstOrNull { n -> n.allSourceSpellings().any { it.equals(token, ignoreCase = true) } }
            return known?.expectedForSource(source) ?: token.lowercase(Locale.ROOT).replaceFirstChar { it.uppercase(Locale.ROOT) }
        }
        val sourceRenderings = tokens.map { rendering(it) }
        val sourceKnown = names.filter { n -> n.matchesSource(source) }
        val allowed = (sourceRenderings + sourceKnown.flatMap { it.spellings + it.expected } + tokens)
            .map { fold(it) }.filter { it.isNotEmpty() }.toSet()
        // Source names whose rendering is absent from the translation.
        val missing = tokens.filterIndexed { i, t ->
            !GlossaryTermMatcher.appearsIn(translation, sourceRenderings[i]) && !GlossaryTermMatcher.appearsIn(translation, t) &&
                (sinoVietnamese(t)?.let { sv -> !(" " + fold(translation) + " ").contains(" " + sv + " ") } ?: true)
        }
        if (missing.isEmpty()) return Fix(translation, emptyList())
        val foreign = names.filter { it.isCharacter }.filter { n ->
            val forms = (n.spellings + n.expected).filter { it.length >= 2 }
            forms.none { fold(it) in allowed } && forms.any { GlossaryTermMatcher.appearsIn(translation, it) }
        }
        if (foreign.isEmpty()) return Fix(translation, emptyList())
        data class Hit(val range: IntRange)
        val hits = mutableListOf<IntRange>()
        foreign.forEach { n ->
            (n.spellings + n.expected).distinctBy { it.lowercase(Locale.ROOT) }.forEach { form ->
                findOccurrences(translation, form).forEach { r -> if (hits.none { it.first <= r.first && it.last >= r.last }) hits += r }
            }
        }
        val ordered = hits.sortedBy { it.first }
        val protectedHit = ordered.any { r -> com.grokbookreader.app.memory.CharacterNamePolicy.isRenderingOfSourceToken(translation.substring(r), source) }
        if (ordered.size == missing.size && !protectedHit) {
            val sb = StringBuilder(translation)
            ordered.indices.reversed().forEach { i ->
                val r = ordered[i]
                sb.replace(r.first, r.last + 1, rendering(missing[i]))
            }
            return Fix(sb.toString(), listOf("swapped name " + foreign.joinToString { it.canonical } + " restored to " + missing.joinToString { rendering(it) }))
        }
        return Fix(translation, listOf("name mismatch: source names " + missing.joinToString() + "; translation uses " + foreign.joinToString { it.canonical }))
    }

    /**
     * v68: the source bubble names character X, but the translation uses a nickname that is not
     * X's rendering (for example "Hành Hạ" copied from an address style). Restore X's target name.
     */
    fun restoreForeignNickname(
        source: String,
        translation: String,
        names: List<KnownName>,
        leakedNicknames: List<String>,
        targetLanguage: String,
    ): Fix {
        if (source.isBlank() || translation.isBlank()) return Fix(translation, emptyList())
        val named = names.filter { n -> n.matchesSource(source) || GlossaryTermMatcher.nameAppearsIn(source, n.canonical) }
        val sourceNames = if (named.isNotEmpty()) named else {
            sourceNameTokens(source).map { token ->
                KnownName(token, listOf(token), token, true)
            }
        }
        if (sourceNames.size != 1) return Fix(translation, emptyList())
        val who = sourceNames.single()
        if (mentions(translation, who)) return Fix(translation, emptyList())
        val policy = com.grokbookreader.app.memory.CharacterNamePolicy
        val expected = who.expectedForSource(source).trim().ifBlank { who.canonical }
        val rendered = if (policy.isUntranslated(who.canonical, expected) && policy.isVietnamese(targetLanguage)) {
            policy.sinoVietnameseName(who.canonical) ?: expected
        } else expected
        if (rendered.isBlank()) return Fix(translation, emptyList())
        if ((" " + fold(translation) + " ").contains(" " + fold(rendered) + " ")) return Fix(translation, emptyList())

        // 1. A nickname leaked from address style / relationships.
        val leak = leakedNicknames.firstOrNull { nick ->
            nick.isNotBlank() && GlossaryTermMatcher.appearsIn(translation, nick) &&
                !fold(nick).equals(fold(rendered)) &&
                !com.grokbookreader.app.memory.CharacterNamePolicy.isRenderingOfSourceToken(nick, source)
        }
        if (leak != null && GlossaryTermMatcher.nameAppearsIn(source, leak)) {
            val replaced = replaceIgnoreCase(translation, leak, rendered)
            return Fix(replaced, listOf("nickname \"" + leak + "\" restored to \"" + rendered + "\""))
        }

        // 2. The whole translation is a short name-like phrase that is not X's rendering.
        val stripped = translation.trim().trimEnd('!', '?', '.', '…', ',')
        val words = stripped.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val nameLike = words.size in 1..3 && words.all { it.first().isUpperCase() }
        val sourceIsName = fold(source).replace(" ", "").contains(fold(who.canonical).replace(" ", "")) &&
            sourceNameTokens(source).isNotEmpty() && words(source) <= 4
        if (nameLike && sourceIsName && GlossaryTermMatcher.nameAppearsIn(source, stripped) && !fold(stripped).equals(fold(rendered))) {
            val suffix = translation.trim().removePrefix(stripped)
            return Fix(rendered + suffix, listOf("name \"" + stripped + "\" restored to \"" + rendered + "\""))
        }

        // 3. A capitalized two- or three-word phrase inside the translation that is not X's rendering
        // and is not a sentence-initial ordinary word. Only when the source bubble names X.
        val phrase = Regex("\\b(\\p{Lu}\\p{Ll}+(?:\\s+\\p{Lu}\\p{Ll}+){1,2})\\b").findAll(translation)
            .map { it.value }
            .firstOrNull { candidate ->
                val f = fold(candidate)
                f != fold(rendered) && !f.equals(fold(who.canonical)) &&
                    candidate.split(Regex("\\s+")).none { fold(it) in ordinaryCapitalized }
            }
        if (phrase != null && sourceNames.isNotEmpty() && GlossaryTermMatcher.nameAppearsIn(source, phrase)) {
            val replaced = translation.replace(phrase, rendered)
            return Fix(replaced, listOf("name \"" + phrase + "\" restored to \"" + rendered + "\""))
        }
        return Fix(translation, emptyList())
    }

    private val ordinaryCapitalized = setOf(
        "cau", "toi", "anh", "chi", "em", "ta", "nguoi", "sao", "dung", "khong", "duoc",
    )

    private fun words(text: String): Int = text.trim().split(Regex("\\s+")).count { it.isNotBlank() }

    private fun replaceIgnoreCase(text: String, needle: String, replacement: String): String {
        val idx = text.indexOf(needle, ignoreCase = true)
        if (idx < 0) return text
        return text.substring(0, idx) + replacement + text.substring(idx + needle.length)
    }

    enum class Seniority { YOUNGER_TO_OLDER, OLDER_TO_YOUNGER, PEER, HOSTILE, UNKNOWN }

    fun seniority(rel: RelationshipEntry): Seniority {
        val age = rel.ageOrStatus.lowercase(Locale.ROOT)
        val relation = rel.relation.lowercase(Locale.ROOT)
        val text = "$relation $age"
        if (listOf("hostile", "enemy", "rude", "contempt").any { it in text }) return Seniority.HOSTILE
        val fromYounger = listOf("from is younger", "from younger", "from is junior", "from is subordinate", "speaker is younger").any { it in age } ||
            (
                listOf("older brother", "older sister", "elder brother", "elder sister", "senior", "senpai", "teacher", "master", "parent", "father", "mother", "uncle", "aunt", "boss").any { it in relation } &&
                    listOf("younger brother", "younger sister").none { it in relation }
                )
        val fromOlder = listOf("from is older", "from older", "from is senior", "from is superior", "speaker is older").any { it in age } ||
            listOf("younger brother", "younger sister", "junior", "kohai", "kouhai", "student", "subordinate").any { it in relation }
        if (fromYounger && !fromOlder) return Seniority.YOUNGER_TO_OLDER
        if (fromOlder && !fromYounger) return Seniority.OLDER_TO_YOUNGER
        if (AddressFormCheck.isPeerRelation(rel) || listOf("same age", "peer", "classmate").any { it in text }) return Seniority.PEER
        return Seniority.UNKNOWN
    }

    private fun genderOf(text: String, female: List<String>, male: List<String>): String {
        val t = text.lowercase(Locale.ROOT)
        if (female.any { Regex("\\b" + it + "\\b").containsMatchIn(t) }) return "f"
        if (male.any { Regex("\\b" + it + "\\b").containsMatchIn(t) }) return "m"
        return ""
    }

    private fun listenerGender(rel: RelationshipEntry, profile: BookProfile?): String {
        val fromRelation = genderOf(rel.relation, listOf("sister", "mother", "aunt", "woman", "girl", "female"), listOf("brother", "father", "uncle", "man", "boy", "male"))
        if (fromRelation.isNotEmpty()) return fromRelation
        val note = profile?.charactersAndAddress?.firstOrNull { RelationshipRules.norm(it.name) == RelationshipRules.norm(rel.to) }
        return genderOf(note?.addressStyle.orEmpty(), listOf("female", "woman", "girl"), listOf("male", "man", "boy"))
    }

    private fun speakerGender(rel: RelationshipEntry, profile: BookProfile?): String {
        val note = profile?.charactersAndAddress?.firstOrNull { RelationshipRules.norm(it.name) == RelationshipRules.norm(rel.from) }
        return genderOf(note?.addressStyle.orEmpty(), listOf("female", "woman", "girl"), listOf("male", "man", "boy"))
    }

    data class Forms(val self: String, val calls: String, val reason: String)

    fun vietnameseDefault(rel: RelationshipEntry, profile: BookProfile?): Forms? {
        return when (seniority(rel)) {
            Seniority.YOUNGER_TO_OLDER -> Forms("em", when (listenerGender(rel, profile)) { "f" -> "chị"; "m" -> "anh"; else -> "anh/chị" }, "younger→older")
            Seniority.OLDER_TO_YOUNGER -> Forms(when (speakerGender(rel, profile)) { "f" -> "chị"; "m" -> "anh"; else -> "anh/chị" }, "em", "older→younger")
            Seniority.PEER -> Forms("tớ", "cậu", "peers")
            Seniority.HOSTILE -> null
            Seniority.UNKNOWN -> null
        }
    }

    private fun confirmedSelf(rel: RelationshipEntry, targetLanguage: String): String? =
        rel.fromSelf.trim().takeIf { it.isNotEmpty() && rel.selfConfirmed() && !AddressFormCheck.blocksPrompt(rel, targetLanguage) }

    private fun confirmedCalls(rel: RelationshipEntry, targetLanguage: String): String? =
        rel.fromCallsTo.trim().takeIf { it.isNotEmpty() && rel.callsConfirmed() && !AddressFormCheck.blocksPrompt(rel, targetLanguage) }

    fun addressGuide(profile: BookProfile?, relationships: List<RelationshipEntry>, targetLanguage: String): String {
        if (relationships.isEmpty()) return ""
        val vi = isVietnamese(targetLanguage)
        val lines = relationships.take(12).mapNotNull { rel ->
            val self = confirmedSelf(rel, targetLanguage)
            val calls = confirmedCalls(rel, targetLanguage)
            val head = rel.from.trim() + "→" + rel.to.trim() + ": "
            when {
                self != null || calls != null -> head + listOfNotNull(
                    self?.let { "self \"$it\"" },
                    calls?.let { "calls \"$it\"" },
                ).joinToString(", ") + " (confirmed)"
                !vi -> {
                    val s = seniority(rel)
                    if (s == Seniority.UNKNOWN) null else head + s.name.lowercase(Locale.ROOT).replace('_', ' ')
                }
                else -> vietnameseDefault(rel, profile)?.let { head + "self \"" + it.self + "\", calls \"" + it.calls + "\" (" + it.reason + ")" }
            }
        }
        if (lines.isEmpty()) return ""
        return buildString {
            append(
                if (vi) {
                    "Address guide (confirmed forms win; otherwise use the seniority default, never \"mình\" for a younger speaker talking to an older listener):\n"
                } else {
                    "Address guide (confirmed forms win; else follow honorific and seniority norms):\n"
                },
            )
            lines.forEach { append("- ").append(it).append('\n') }
        }.trim()
    }

    private val selfMinh = Regex("(?<![\\p{L}])[Mm]ình(?![\\p{L}])")
    private val pluralBefore = Regex("(?i)(chúng|tụi|bọn)\\s+$")

    fun fixPronouns(
        translation: String,
        speaker: String,
        listener: String,
        confidence: Double?,
        profile: BookProfile?,
        targetLanguage: String,
        intimateScene: Boolean = false,
    ): Fix {
        if (intimateScene) return Fix(translation, emptyList())
        if (!isVietnamese(targetLanguage) || profile == null) return Fix(translation, emptyList())
        if (!ComicSpeakers.decentConfidence(confidence)) return Fix(translation, emptyList())
        val chars = profile.charactersAndAddress
        val from = ComicSpeakers.canonical(speaker, chars) ?: return Fix(translation, emptyList())
        val to = ComicSpeakers.canonical(listener, chars) ?: return Fix(translation, emptyList())
        if (from == to) return Fix(translation, emptyList())
        val rel = profile.relationships.firstOrNull {
            RelationshipRules.norm(it.from) == RelationshipRules.norm(from) && RelationshipRules.norm(it.to) == RelationshipRules.norm(to)
        } ?: return Fix(translation, emptyList())
        if (confirmedSelf(rel, targetLanguage) != null) return Fix(translation, emptyList())
        if (seniority(rel) != Seniority.YOUNGER_TO_OLDER) return Fix(translation, emptyList())
        var changed = false
        val out = selfMinh.replace(translation) { m ->
            val before = translation.substring(0, m.range.first)
            if (pluralBefore.containsMatchIn(before)) {
                m.value
            } else {
                changed = true
                if (m.value.first().isUpperCase()) "Em" else "em"
            }
        }
        return if (changed) Fix(out, listOf("pronoun: " + from + "→" + to + " is younger→older; \"mình\" → \"em\"")) else Fix(translation, emptyList())
    }

    /** Speaker label safe to remember: low-confidence guesses become unknown. */
    fun reliableSpeaker(speaker: String, confidence: Double?): String =
        if (ComicSpeakers.decentConfidence(confidence)) speaker else if (speaker.isBlank()) "" else ComicSpeakers.UNKNOWN
}
