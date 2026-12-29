package com.grokbookreader.app.translation

/**
 * v51: block-level evidence, prose-word ratio, and speech normalization for inline code tokens.
 * Language-agnostic: "natural" words are alphabetic tokens that are not identifiers, keywords in code position,
 * or symbol-heavy tokens.
 */
object InlineCode {
    private val wordToken = Regex("\\S+")
    private val naturalWord = Regex("^[\\p{L}][\\p{L}'’-]*$")
    private val camel = Regex("[a-z][A-Z]")
    private val codeKeywords = setOf(
        "def", "return", "import", "class", "fun", "function", "val", "var", "let", "const", "public",
        "private", "static", "void", "if", "else", "elif", "for", "while", "print", "println",
    )

    private fun core(token: String): String = token.trim { !it.isLetterOrDigit() && it != '_' && it != '\'' }

    fun isNaturalWord(token: String): Boolean {
        val t = token.trim(',', '.', ';', ':', '!', '?', '"', '“', '”', '‘', '’', '(', ')')
        if (t.isEmpty()) return false
        if (!naturalWord.matches(t)) return false
        if (camel.containsMatchIn(t)) return false
        return true
    }

    private fun isIdentifierToken(token: String): Boolean =
        token.contains('_') || camel.containsMatchIn(token) ||
            Regex("\\w\\(").containsMatchIn(token) ||
            Regex("[<>]").containsMatchIn(token) && Regex("\\w").containsMatchIn(token) ||
            token.startsWith("--") || token.startsWith("/") && token.length > 1 && token.drop(1).any { it.isLetter() }

    /** Share of word tokens that are ordinary natural-language words. */
    fun proseWordRatio(text: String): Double {
        val toks = wordToken.findAll(text).map { it.value }.filter { it.any { c -> c.isLetterOrDigit() } }.toList()
        if (toks.isEmpty()) return 0.0
        return toks.count { isNaturalWord(it) }.toDouble() / toks.size
    }

    private val shellPrompt = Regex("(^|\\s)(\\$|>>>|PS [^>]*>|PS>)\\s*\\S")
    private val stackOrLog = Regex(
        "(^|\\s)(at\\s+[\\w.$]+\\(|Traceback \\(most recent call last\\)|Caused by:|Exception in thread)|" +
            "\\b(TRACE|DEBUG|INFO|WARN|ERROR|FATAL)\\b.*\\d{2}:\\d{2}|" +
            "\\d{2}:\\d{2}(:\\d{2})?.*\\b(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)\\b",
    )
    private val jsonLike = Regex("\\{\\s*\"[^\"]+\"\\s*:|^\\s*[\\{\\[]|[\\}\\]]\\s*$|\"[^\"]+\"\\s*:\\s*")
    private val xmlLike = Regex("</?[A-Za-z][\\w:-]*(\\s[^>]*)?>")
    private val yamlLike = Regex("(^|\\s)[A-Za-z_][\\w-]*:\\s+\\S")
    private val sqlLike = Regex(
        "\\b(SELECT\\b.+\\bFROM|INSERT\\s+INTO|UPDATE\\s+\\w+\\s+SET|DELETE\\s+FROM|CREATE\\s+TABLE)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val statementKeyword = Regex(
        "(^|[\\s;{}:])(def|return|import|class|fun|function|val|var|let|const|if|else|elif|for|while|print|println|public|static|void)\\b",
    )

    /** Number of statement-like units: separate lines plus `;`, `{`, `}` separators inside joined text. */
    fun statementUnits(text: String): Int {
        var units = 0
        for (line in text.split('\n')) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val pieces = t.split(Regex("(?<=[;{}])\\s+|\\s+(?=[}])")).filter { it.isNotBlank() }
            units += pieces.size.coerceAtLeast(1)
            // Joined statements without separators: "def f(x): return x * 2 print(f(3))"
            val kw = statementKeyword.findAll(t).count()
            if (kw >= 2 && pieces.size < kw) units += kw - pieces.size.coerceAtLeast(1)
        }
        return units
    }

    fun hasStructuralEvidence(text: String): Boolean {
        val t = text.trim()
        if (shellPrompt.containsMatchIn(t)) return true
        if (stackOrLog.containsMatchIn(t)) return true
        if (xmlLike.findAll(t).count() >= 2) return true
        if (sqlLike.containsMatchIn(t)) return true
        val braces = t.count { it == '{' || it == '}' }
        val semis = t.count { it == ';' }
        if (jsonLike.containsMatchIn(t) && (braces >= 1 || t.contains("\":"))) return true
        if (braces >= 2 || semis >= 1 && (braces >= 1 || semis >= 2)) return true
        if (statementUnits(t) >= 2 && (statementKeyword.containsMatchIn(t) || braces >= 1 || semis >= 1 || t.contains(" = "))) return true
        if (yamlLike.findAll(t).count() >= 2 && proseWordRatio(t) < 0.5) return true
        return false
    }

    /**
     * True only for a real code block: structural block evidence and not mostly natural-language words.
     * A sentence with inline code tokens stays prose.
     */
    fun isCodeBlock(text: String): Boolean {
        val t = text.trim()
        if (t.length < 6) return false
        if (t.startsWith("```") || t.startsWith("~~~")) return true
        if (!hasStructuralEvidence(t)) return false
        // A natural sentence (capital start, sentence ending) that is mostly ordinary words is prose,
        // even when it mentions inline code. Shell prompts are never sentences.
        if (shellPrompt.containsMatchIn(t)) return true
        val sentenceLike = t.firstOrNull { it.isLetter() }?.isUpperCase() == true &&
            t.last() in ".!?…" && !t.endsWith(");")
        if (sentenceLike && proseWordRatio(t) >= 0.6) return false
        return true
    }

    // ---------------------------------------------------------------- speech normalization

    private fun splitIdentifier(id: String): String {
        var s = id.replace('_', ' ')
        s = s.replace(Regex("([a-z\\d])([A-Z])"), "$1 $2")
        s = s.replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
        val words = s.replace(Regex("\\s+"), " ").trim().split(' ')
        // Lowercase split-off parts (getUser -> get user) but keep acronyms (parseJSON -> parse JSON).
        return words.mapIndexed { i, w ->
            if (i > 0 && w.length > 1 && w[0].isUpperCase() && w.drop(1).any { it.isLowerCase() } &&
                words[i - 1].lastOrNull()?.isLowerCase() == true
            ) w.replaceFirstChar { it.lowercase() } else w
        }.joinToString(" ")
    }

    fun normalizeForSpeech(text: String): String {
        var s = text.replace("`", "")
        // Generic types: HashMap<String, Int> -> HashMap of String, Int
        s = Regex("\\b([A-Za-z_]\\w*)<([^<>\n]+)>").replace(s) { m ->
            m.groupValues[1].replace('_', ' ') + " of " + m.groupValues[2].split(',').joinToString(", ") { splitIdentifier(it.trim()) }
        }
        // Calls: getUser() / foo(a, b) -> get user / foo a, b
        s = Regex("\\b([A-Za-z_]\\w*)\\(([^()\n]*)\\)").replace(s) { m ->
            val args = m.groupValues[2].trim()
            splitIdentifier(m.groupValues[1]) + if (args.isEmpty()) "" else " " + args
        }
        // Paths: /etc/hosts -> etc hosts ; ./gradlew -> gradlew
        s = Regex("(?<![\\w/])(?:\\.{1,2})?/(?:[\\w.-]+/?)+").replace(s) { m ->
            m.value.split('/').filter { it.isNotBlank() && it != "." && it != ".." }.joinToString(" ") { it.replace('.', ' ') }
        }
        // Flags: --verbose -> verbose ; -v stays
        s = Regex("(?<!\\S)--([A-Za-z][\\w-]*)").replace(s) { m -> m.groupValues[1].replace('-', ' ') }
        // snake_case and camelCase identifiers
        s = Regex("\\b[A-Za-z][A-Za-z0-9]*(?:_[A-Za-z0-9]+)+\\b").replace(s) { splitIdentifier(it.value) }
        s = Regex("\\b[a-z]+(?:[A-Z][a-z0-9]*)+\\b").replace(s) { splitIdentifier(it.value) }
        return s.replace(Regex("[ \\t]{2,}"), " ")
    }

    /** Splits a paragraph into sentence-like pieces, keeping the pieces in order. */
    private fun sentences(line: String): List<String> {
        val out = mutableListOf<String>()
        val re = Regex("(?<=[.!?\u2026])\\s+(?=\\S)")
        var start = 0
        for (m in re.findAll(line)) {
            val piece = line.substring(start, m.range.first).trim()
            if (piece.isNotEmpty()) out += piece
            start = m.range.last + 1
        }
        val tail = line.substring(start).trim()
        if (tail.isNotEmpty()) out += tail
        return out.ifEmpty { listOf(line) }
    }

    private fun codeWord(token: String): Boolean {
        val t = token.trim()
        if (t.isEmpty()) return false
        if (shellPrompt.containsMatchIn(" " + t + " x")) return true
        if (isIdentifierToken(t)) return true
        if (t.any { it in "{}();=<>[]" }) return true
        val bare = t.trim { !it.isLetter() }
        return bare in codeKeywords && bare.isNotEmpty()
    }

    /**
     * Splits one captured line into prose and code spans. Sentence pieces are classified, then a
     * sentence that introduces code after a colon is split at the point where code tokens begin,
     * and trailing prose after the code is split off again.
     */
    fun splitSpans(line: String): List<String> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return listOf(line)
        val pieces = sentences(trimmed)
        val spans = mutableListOf<String>()
        for (piece in pieces) spans += splitPiece(piece)
        // Merge adjacent spans of the same kind later; here just return.
        return spans
    }

    private fun splitPiece(piece: String): List<String> {
        if (isCodeBlock(piece)) return listOf(piece)
        val words = Regex("\\S+").findAll(piece).toList()
        if (words.size < 3) return listOf(piece)
        // Find first code-dense window start after some prose.
        var startIdx = -1
        for (i in 1 until words.size - 1) {
            val window = words.subList(i, minOf(words.size, i + 4))
            val dense = window.count { codeWord(it.value) } >= 2 && codeWord(words[i].value)
            val prevProse = (0 until i).count { isNaturalWord(words[it].value) } >= 2
            if (dense && prevProse) { startIdx = i; break }
        }
        if (startIdx < 0) return listOf(piece)
        val cut = words[startIdx].range.first
        val before = piece.substring(0, cut).trim()
        var rest = piece.substring(cut).trim()
        // Trailing prose: last sentence-like tail starting with a capital natural word.
        val tailMatch = Regex("\\s+(?=[\\p{Lu}][\\p{Ll}]+\\s+[\\p{L}])").findAll(rest).toList()
        for (m in tailMatch) {
            val head = rest.substring(0, m.range.first).trim()
            val tail = rest.substring(m.range.last + 1).trim()
            if (isCodeBlock(head) && !isCodeBlock(tail) && proseWordRatio(tail) >= 0.6 &&
                tail.split(Regex("\\s+")).count { isNaturalWord(it) } >= 2
            ) {
                return listOf(before, head, tail).filter { it.isNotBlank() }
            }
        }
        if (!isCodeBlock(rest)) return listOf(piece)
        return listOf(before, rest).filter { it.isNotBlank() }
    }

    /** True when a span is code-block material on its own or as part of a run. */
    fun isCodeSpan(span: String): Boolean = isCodeBlock(span)

    /** A sentence of mostly natural words (any language) that may mention inline code. */
    fun isNaturalSentence(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || shellPrompt.containsMatchIn(t)) return false
        val words = t.split(Regex("\\s+")).count { isNaturalWord(it) }
        return words >= 4 && proseWordRatio(t) >= 0.6 && (t.last() in ".!?" || t.last().code in listOf(0x2026, 0x201d, 0x22, 0x27))
    }

    /** Block evidence for a whole run of consecutive code-marked spans. */
    fun runIsCodeBlock(run: String): Boolean {
        val t = run.trim()
        if (t.isEmpty()) return false
        if (t.startsWith("```") || t.startsWith("~~~")) return true
        if (isNaturalSentence(t) ) return false
        if (shellPrompt.containsMatchIn(t) || stackOrLog.containsMatchIn(t) || sqlLike.containsMatchIn(t)) return true
        val nonBlank = t.split('\n').count { it.isNotBlank() }
        // Structural evidence is enough unless the run reads as a natural sentence
        // (checked above). Code keywords are ordinary words, so the prose ratio alone
        // cannot separate joined Java/Kotlin/shell from prose.
        if (hasStructuralEvidence(t)) return true
        // Several short code lines in a row (e.g. assignments) without braces.
        if (nonBlank >= 2 && proseWordRatio(t) < 0.5) return true
        return false
    }
}
