package com.grokbookreader.app.translation

/**
 * Extra code detection for OCR / accessibility text, where consecutive code lines are joined
 * with spaces into one paragraph and indentation is lost, plus a last-line validator that keeps
 * raw code out of TTS.
 */
object CodeSpeechGuard {
    private val strongKeywords = setOf(
        "def", "class", "fun", "function", "return", "import", "package", "public", "private",
        "protected", "static", "void", "const", "let", "var", "val", "elif", "println", "printf",
        "console", "sizeof", "typedef", "struct", "enum", "namespace", "include", "async", "await",
        "lambda", "yield", "implements", "extends", "override", "suspend", "null", "nullptr",
        "None", "True", "False", "self",
    )
    private val weakKeywords = setOf(
        "if", "else", "for", "while", "switch", "case", "break", "continue", "try", "catch",
        "finally", "throw", "throws", "new", "from", "do", "end", "then", "begin",
    )
    private val sqlKeywords = setOf(
        "SELECT", "INSERT", "UPDATE", "DELETE", "FROM", "WHERE", "JOIN", "GROUP", "ORDER", "CREATE",
        "TABLE", "INTO", "VALUES", "ALTER", "DROP", "HAVING", "LIMIT",
    )
    private val codeSymbols = setOf('{', '}', '(', ')', ';', '=', '<', '>', '[', ']', '|', '&', '#', '@', '+', '*')
    private val snakeCase = Regex("\\b[A-Za-z][A-Za-z0-9]*_[A-Za-z0-9_]+\\b")
    private val camelCase = Regex("\\b[a-z]+[A-Z][A-Za-z0-9]*\\b")
    private val callPattern = Regex("\\b[A-Za-z_]\\w*\\([^)]*\\)")
    private val assignment = Regex("(^|\\s)[A-Za-z_][\\w.\\[\\]]*\\s*(=[^=]|\\+=|-=|:=)")
    private val arrow = Regex("=>|->|::|==|!=|<=|>=")
    private val shellPrompt = Regex("(^|\\s)(\\$|>>>|#)\\s+[a-z./]")
    private val proseWord = Regex("[\\p{L}]{2,}")
    private val codeStart = Regex(
        "(?:(?<=[\\s.:;!?]))(?:def|class|fun|function|import|from|package|public|private|protected|const|let|var|val|return|select|SELECT|#include)\\b|(?:(?<=\\s))(?:\\$|>>>)\\s",
    )

    private fun tokens(text: String): List<String> =
        text.split(Regex("[^\\p{L}\\p{N}_#]+")).filter { it.isNotBlank() }

    fun symbolRatio(text: String): Double {
        if (text.isEmpty()) return 0.0
        return text.count { it in codeSymbols }.toDouble() / text.length
    }

    /** Strong evidence that [text] is code, terminal output, or structured data rather than prose. */
    fun looksLikeCode(text: String): Boolean {
        val t = text.trim()
        if (t.length < 4) return false
        if (t.startsWith("```") || t.startsWith("~~~")) return true
        val words = tokens(t)
        val strong = words.count { it in strongKeywords }
        val weak = words.count { it in weakKeywords }
        val sql = words.count { it in sqlKeywords }
        val symbols = symbolRatio(t)
        val snake = snakeCase.findAll(t).count()
        val camel = camelCase.findAll(t).count()
        val calls = callPattern.findAll(t).count()
        val assigns = assignment.findAll(t).count()
        val arrows = arrow.findAll(t).count()
        val braces = t.count { it == '{' || it == '}' }
        val semis = t.count { it == ';' }
        val parens = t.count { it == '(' || it == ')' }
        val proseWords = proseWord.findAll(t).count()
        val endsSentence = t.last() in ".!?…" && !t.endsWith(");")
        val shell = shellPrompt.containsMatchIn(t)

        val codePunct = braces + semis + assigns + arrows + calls + parens
        // Natural-language sentence with no code punctuation: never code.
        if (endsSentence && codePunct == 0 && snake == 0 && symbols < 0.03 && !shell) return false

        var score = 0
        score += strong * 2
        score += weak
        if (sql >= 2) score += 4
        if (symbols >= 0.05) score += 1
        if (symbols >= 0.10) score += 2
        score += snake.coerceAtMost(3)
        score += camel.coerceAtMost(2)
        score += (calls * 2).coerceAtMost(4)
        score += (assigns * 2).coerceAtMost(4)
        score += arrows * 2
        if (braces >= 2) score += 2
        if (semis >= 1) score += 2
        if (semis >= 3) score += 1
        if (shell) score += 4
        if (t.endsWith("{") || t.endsWith("}") || t.endsWith(";") || (t.endsWith(":") && (strong > 0 || weak > 0))) score += 1

        val structural = codePunct > 0 || snake > 0 || camel > 0 || shell || sql >= 2 ||
            (t.endsWith(":") && (strong > 0 || weak > 0))
        if (!structural) return false
        if (score >= 5) return true
        return score >= 4 && proseWords <= 12
    }

    /**
     * Splits a line that mixes prose and code (common when OCR joins lines) so each part can be
     * classified separately.
     */
    fun splitMixedLine(line: String): List<String> {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return listOf(line)
        val match = codeStart.findAll(trimmed).firstOrNull { it.range.first > 0 }
        if (match != null) {
            val before = trimmed.substring(0, match.range.first).trim()
            val after = trimmed.substring(match.range.first).trim()
            val beforeWords = proseWord.findAll(before).count()
            if (beforeWords >= 3 && !looksLikeCode(before) && looksLikeCode(after)) {
                return listOf(before) + splitTrailingProse(after)
            }
        }
        if (looksLikeCode(trimmed)) return splitTrailingProse(trimmed)
        return listOf(line)
    }

    /** Code followed by prose: "return x; } The result is ..." */
    private fun splitTrailingProse(code: String): List<String> {
        val boundary = Regex("[;{}]\\s+(?=\\p{Lu}\\p{Ll}+\\s+\\p{L})").findAll(code).lastOrNull() ?: return listOf(code)
        val cut = boundary.range.first + 1
        val head = code.substring(0, cut).trim()
        val tail = code.substring(cut).trim()
        if (looksLikeCode(head) && !looksLikeCode(tail) && proseWord.findAll(tail).count() >= 4 &&
            tail.last() in ".!?…"
        ) {
            return listOf(head, tail)
        }
        return listOf(code)
    }

    /** v51: a part is replaceable only when it is code-heavy and has block-level evidence. */
    fun isReplaceableCode(part: String): Boolean {
        val t = part.trim()
        if (t.isEmpty()) return false
        if (InlineCode.isNaturalSentence(t)) return false
        if (!(looksLikeCode(t) || InlineCode.isCodeBlock(t))) return false
        return InlineCode.runIsCodeBlock(t) || legacyTableOrDiagram(t)
    }

    private fun legacyTableOrDiagram(t: String): Boolean =
        t.split('\n').any { line ->
            val l = line.trim()
            l.isNotEmpty() && (l.count { it == '|' } >= 2 || (l.count { it == ',' } >= 2 && InlineCode.proseWordRatio(l) < 0.5))
        }

    private fun spanParts(line: String): List<String> =
        InlineCode.splitSpans(line).flatMap { span ->
            // Keep the older mixed-line splitter for code that follows prose without a density jump.
            if (InlineCode.isNaturalSentence(span)) listOf(span) else splitMixedLine(span)
        }

    private fun parts(text: String): List<String> =
        TextChunker.normalize(text).split('\n').flatMap { spanParts(it) }

    fun containsRawCode(text: String): Boolean {
        val ps = parts(text).map { it.trim() }.filter { it.isNotEmpty() }
        if (ps.any { isReplaceableCode(it) }) return true
        // A run of code-looking lines that only has block evidence together.
        val codey = ps.filter { looksLikeCode(it) && !InlineCode.isNaturalSentence(it) }
        return codey.size >= 2 && InlineCode.runIsCodeBlock(codey.joinToString("\n"))
    }

    /** Short spoken replacement in the target language. */
    fun skippedCodePhrase(targetLanguage: String): String = when (targetLanguage.lowercase().substringBefore('-')) {
        "vi" -> "Đoạn mã ở đây được bỏ qua."
        "zh" -> "这里的代码部分已跳过。"
        "ja" -> "ここのコード部分は省略します。"
        "ko" -> "여기의 코드 부분은 건너뜁니다."
        "fr" -> "Le bloc de code ici est ignoré."
        "de" -> "Der Codeblock hier wird übersprungen."
        "es" -> "El bloque de código aquí se omite."
        "pt" -> "O bloco de código aqui é ignorado."
        "ru" -> "Блок кода здесь пропущен."
        "it" -> "Il blocco di codice qui viene saltato."
        else -> "Code block skipped."
    }

    const val CODE_OPEN = "<code_block>"
    const val CODE_CLOSE = "</code_block>"
    const val SUMMARY_OPEN = "[[CS]]"
    const val SUMMARY_CLOSE = "[[/CS]]"

    private val markedSummary = Regex(Regex.escape(SUMMARY_OPEN) + "(.*?)" + Regex.escape(SUMMARY_CLOSE), RegexOption.DOT_MATCHES_ALL)
    private val delimitedCode = Regex("<code_block>.*?</code_block>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val fencedCode = Regex("```.*?```", RegexOption.DOT_MATCHES_ALL)
    private val strongCodeSyntax = Regex("[{};=]|=>|->|::|\\b[A-Za-z_]\\w*_[\\w]+\\b|\\b[A-Za-z_]\\w*\\([^)]*\\)")

    private enum class Kind { PROSE, CODE, BLANK }
    private data class Piece(val text: String, val kind: Kind)

    private const val SENTINEL = '\u0001'

    /**
     * Turns a model reply into text safe for TTS, entirely locally. Marked model summaries
     * ([[CS]]...[[/CS]]) are kept when they are natural prose; the markers are always removed.
     * Consecutive code parts, including those separated only by blank lines, become one phrase.
     */
    fun sanitizeTranslation(translated: String, targetLanguage: String): Pair<String, Boolean> {
        val normalized = TextChunker.normalize(translated)
        if (normalized.isBlank()) return translated to false

        val summaries = mutableListOf<String>()
        var text = normalized
        text = markedSummary.replace(text) { m ->
            val body = m.groupValues[1].trim()
            if (body.isNotEmpty() && containsRawCode(body) && strongCodeSyntax.containsMatchIn(body)) {
                "\n$SENTINEL\n"
            } else {
                summaries += stripMarkers(body)
                "\u0002" + (summaries.size - 1) + "\u0003"
            }
        }
        // Leaked delimited or fenced blocks are removed as a whole.
        text = delimitedCode.replace(text, "\n$SENTINEL\n")
        text = fencedCode.replace(text) { m ->
            val inner = m.value.removePrefix("```").removeSuffix("```")
            if (inner.contains('\u0002') && !containsRawCode(inner)) m.value else "\n$SENTINEL\n"
        }
        text = stripMarkers(text)

        val restore = Regex("\u0002(\\d+)\u0003")
        fun restoreText(value: String): String = restore.replace(value) { summaries[it.groupValues[1].toInt()] }

        val pieces = mutableListOf<Piece>()
        for (rawLine in text.split('\n')) {
            if (rawLine.isBlank()) {
                pieces += Piece(rawLine, Kind.BLANK)
                continue
            }
            val segments = rawLine.split(SENTINEL)
            segments.forEachIndexed { index, segment ->
                if (index > 0) pieces += Piece("", Kind.CODE)
                if (segment.isBlank()) return@forEachIndexed
                if (segment.contains('\u0002')) {
                    // Keep validated summaries intact while still checking surrounding prose.
                    var cursor = 0
                    for (m in restore.findAll(segment)) {
                        addPlain(pieces, segment.substring(cursor, m.range.first))
                        val summary = summaries[m.groupValues[1].toInt()]
                        if (summary.isNotBlank()) pieces += Piece(summary, Kind.PROSE)
                        cursor = m.range.last + 1
                    }
                    addPlain(pieces, segment.substring(cursor))
                } else {
                    addPlain(pieces, segment)
                }
            }
        }

        // Punctuation-only lines between code lines ("}", "};") belong to the same block.
        for (i in pieces.indices) {
            val p = pieces[i]
            if (p.kind == Kind.PROSE && p.text.none { it.isLetterOrDigit() } && p.text.any { it in codeSymbols }) {
                val prev = (i - 1 downTo 0).map { pieces[it] }.firstOrNull { it.kind != Kind.BLANK }
                val next = (i + 1 until pieces.size).map { pieces[it] }.firstOrNull { it.kind != Kind.BLANK }
                if (prev?.kind == Kind.CODE || next?.kind == Kind.CODE) pieces[i] = Piece("", Kind.CODE)
            }
        }

        demoteRunsWithoutBlockEvidence(pieces)
        val replaced = pieces.any { it.kind == Kind.CODE }
        if (!replaced) {
            val clean = restoreText(text)
            return (if (clean == normalized) translated else clean.trim()) to false
        }
        val out = mutableListOf<String>()
        val blanks = mutableListOf<String>()
        var previousWasCode = false
        for (p in pieces) {
            when (p.kind) {
                Kind.BLANK -> blanks += p.text
                Kind.CODE -> {
                    if (previousWasCode) {
                        blanks.clear()
                    } else {
                        out += blanks
                        blanks.clear()
                        out += skippedCodePhrase(targetLanguage)
                    }
                    previousWasCode = true
                }
                Kind.PROSE -> {
                    out += blanks
                    blanks.clear()
                    out += p.text
                    previousWasCode = false
                }
            }
        }
        return out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim() to true
    }

    private fun addPlain(pieces: MutableList<Piece>, value: String) {
        val v = value.trim()
        if (v.isEmpty()) return
        for (part in spanParts(v)) {
            val t = part.trim()
            if (t.isEmpty()) continue
            if (!InlineCode.isNaturalSentence(t) && (looksLikeCode(t) || InlineCode.isCodeBlock(t))) {
                pieces += Piece(t, Kind.CODE)
            } else {
                pieces += Piece(t, Kind.PROSE)
            }
        }
    }

    /** v51: demote candidate code runs that lack block-level evidence, so inline code in prose is kept. */
    private fun demoteRunsWithoutBlockEvidence(pieces: MutableList<Piece>) {
        var i = 0
        while (i < pieces.size) {
            if (pieces[i].kind != Kind.CODE) { i++; continue }
            var end = i
            var j = i + 1
            while (j < pieces.size && (pieces[j].kind == Kind.CODE || pieces[j].kind == Kind.BLANK)) {
                if (pieces[j].kind == Kind.CODE) end = j
                j++
            }
            val codePieces = (i..end).filter { pieces[it].kind == Kind.CODE }
            // Empty code pieces are sentinels for removed delimited/fenced blocks: already decided.
            if (codePieces.any { pieces[it].text.isBlank() }) { i = end + 1; continue }
            val run = codePieces.joinToString("\n") { pieces[it].text }
            if (!InlineCode.runIsCodeBlock(run) && !legacyTableOrDiagram(run)) {
                for (k in i..end) if (pieces[k].kind == Kind.CODE) pieces[k] = Piece(pieces[k].text, Kind.PROSE)
            }
            i = end + 1
        }
    }

    fun stripMarkers(text: String): String {
        if (!text.contains(SUMMARY_OPEN) && !text.contains(SUMMARY_CLOSE) &&
            !text.contains(CODE_OPEN) && !text.contains(CODE_CLOSE)
        ) return text
        return text.replace(SUMMARY_OPEN, "").replace(SUMMARY_CLOSE, "")
            .replace(CODE_OPEN, "").replace(CODE_CLOSE, "")
    }

    /**
     * The single translation request for a page. Any code left in the reply is replaced locally;
     * the model is never asked again.
     */
    suspend fun translateOnce(
        targetLanguage: String,
        summarizeEnabled: Boolean,
        request: suspend () -> String,
    ): String {
        val reply = request()
        return if (summarizeEnabled) sanitizeTranslation(reply, targetLanguage).first else stripMarkers(reply)
    }

    /** A cached translation is unusable when summarization is on and it still contains raw code. */
    fun cachedTranslationIsVerbatimCode(translated: String, summarizeEnabled: Boolean): Boolean =
        summarizeEnabled && containsRawCode(translated)
}
