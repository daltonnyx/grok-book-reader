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

    private fun parts(text: String): List<String> =
        TextChunker.normalize(text).split('\n').flatMap { splitMixedLine(it) }

    fun containsRawCode(text: String): Boolean = parts(text).any { looksLikeCode(it) }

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

    /**
     * Replaces code-like parts of a model reply with a short spoken phrase. Consecutive code parts
     * collapse into one phrase.
     */
    fun sanitizeTranslation(translated: String, targetLanguage: String): Pair<String, Boolean> {
        val normalized = TextChunker.normalize(translated)
        if (normalized.isBlank()) return translated to false
        val out = mutableListOf<String>()
        var replaced = false
        var previousWasCode = false
        for (rawLine in normalized.split('\n')) {
            if (rawLine.isBlank()) {
                out += rawLine
                previousWasCode = false
                continue
            }
            for (part in splitMixedLine(rawLine)) {
                if (looksLikeCode(part)) {
                    replaced = true
                    if (!previousWasCode) out += skippedCodePhrase(targetLanguage)
                    previousWasCode = true
                } else {
                    if (part.trim().isNotEmpty()) out += part.trim()
                    previousWasCode = false
                }
            }
        }
        if (!replaced) return translated to false
        return out.joinToString("\n").replace(Regex("\\n{3,}"), "\n\n").trim() to true
    }

    /** A cached translation is unusable when summarization is on and it still contains raw code. */
    fun cachedTranslationIsVerbatimCode(translated: String, summarizeEnabled: Boolean): Boolean =
        summarizeEnabled && containsRawCode(translated)
}
