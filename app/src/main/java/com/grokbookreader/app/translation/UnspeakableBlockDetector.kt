package com.grokbookreader.app.translation

enum class PageSegmentKind {
    PROSE,
    UNSPEAKABLE,
}

data class PageSegment(
    val kind: PageSegmentKind,
    val text: String,
)

data class PageSegmentation(
    val segments: List<PageSegment>,
) {
    val startsWithUnspeakable: Boolean
        get() = segments.firstOrNull { it.text.isNotBlank() }?.kind == PageSegmentKind.UNSPEAKABLE

    val endsWithUnspeakable: Boolean
        get() = segments.lastOrNull { it.text.isNotBlank() }?.kind == PageSegmentKind.UNSPEAKABLE

    val entirelyUnspeakable: Boolean
        get() = segments.any { it.kind == PageSegmentKind.UNSPEAKABLE && it.text.isNotBlank() } &&
            segments.none { it.kind == PageSegmentKind.PROSE && it.text.isNotBlank() }

    val proseText: String
        get() = segments.filter { it.kind == PageSegmentKind.PROSE }.joinToString("\n\n") { it.text }.trim()

    val leadingUnspeakable: String
        get() = if (startsWithUnspeakable) {
            segments.first { it.text.isNotBlank() }.text
        } else {
            ""
        }

    val trailingUnspeakable: String
        get() = if (endsWithUnspeakable) {
            segments.last { it.text.isNotBlank() }.text
        } else {
            ""
        }

    fun textBeforeTrailingUnspeakable(): String {
        if (!endsWithUnspeakable) return joined()
        val lastIndex = segments.indexOfLast { it.text.isNotBlank() }
        return segments.take(lastIndex).joinToString("\n\n") { it.text }.trim()
    }

    fun textAfterLeadingUnspeakable(): String {
        if (!startsWithUnspeakable) return joined()
        val firstIndex = segments.indexOfFirst { it.text.isNotBlank() }
        return segments.drop(firstIndex + 1).joinToString("\n\n") { it.text }.trim()
    }

    fun joined(): String = segments.joinToString("\n\n") { it.text }.trim()
}

object UnspeakableBlockDetector {
    const val OPEN_MARKER = "[UNSPEAKABLE_BLOCK]"
    const val CLOSE_MARKER = "[/UNSPEAKABLE_BLOCK]"
    const val MAX_UNSPEAKABLE_SPAN_PAGES = 5

    private val proseWord = Regex("[\\p{L}]{2,}")
    private val inlineCode = Regex("`[^`]+`")
    private val lineNumberPrefix = Regex("^\\s*\\d{1,4}[:|.)\\-]?\\s+\\S")
    private val stackFrame = Regex(
        "^(at\\s+[\\w.$]+\\(.*\\)|Caused by:|Exception in thread|Traceback \\(most recent call last\\)|File \".+\", line \\d+)",
    )
    private val logLine = Regex(
        "^(\\d{4}-\\d{2}-\\d{2}[ T]\\d{2}:\\d{2}:\\d{2}|\\d{2}:\\d{2}:\\d{2}).*\\b(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)\\b|" +
            "^\\s*(TRACE|DEBUG|INFO|WARN|WARNING|ERROR|FATAL)\\b[:\\s]",
    )
    private val cliLine = Regex(
        "^\\s*([$#>]|>>>|\\.\\.\\.)\\s+\\S|" +
            "^\\s*(sudo|npm|yarn|pnpm|git|adb|kubectl|docker|python3?|pip3?|node|cargo|go|gradle|\\./gradlew|mvn|curl|wget|ssh|chmod|mkdir|cd)\\b",
    )
    private val markupLine = Regex("^\\s*</?[A-Za-z][^>]*>\\s*$|^\\s*<\\?xml\\b|^\\s*<!DOCTYPE\\b", RegexOption.IGNORE_CASE)
    private val jsonYamlLine = Regex("^\\s*[\\{\\}\\[\\]],?\\s*$|^\\s*\"[^\"]+\"\\s*:|^\\s*[A-Za-z0-9_.-]+\\s*:\\s*\\S")
    private val uuid = Regex("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b")
    private val longHash = Regex("\\b[0-9a-fA-F]{24,}\\b")
    private val longUrl = Regex("https?://\\S{24,}")
    private val diagramChars = Regex("[┌┐└┘├┤┬┴┼─│═║╔╗╚╝╠╣╦╩╬+|\\\\/_]{3,}")
    private val mathChars = Regex("[∑∫√≈≠≤≥±∞∂∆∇]|\\\\(frac|sum|int|sqrt|begin|end)\\b|\\$\\$")
    private val codeKeywords = setOf(
        "def", "class", "fun", "function", "return", "import", "from", "package", "public", "private",
        "protected", "static", "void", "const", "let", "var", "val", "if", "else", "elif", "for", "while",
        "switch", "case", "break", "continue", "try", "catch", "finally", "throw", "throws", "new",
        "async", "await", "yield", "lambda", "struct", "enum", "impl", "trait", "fn", "mut", "pub",
        "select", "insert", "update", "delete", "where", "join", "create", "table", "endif", "end",
    )

    fun segment(text: String): PageSegmentation {
        val cleaned = TextChunker.normalize(text)
        if (cleaned.isBlank()) return PageSegmentation(emptyList())
        val lines = cleaned.split('\n').flatMap { line ->
            if (line.isBlank()) listOf(line) else InlineCode.splitSpans(line)
        }
        val kinds = lines.map { classifyLine(it) }.toMutableList()
        absorbCodeContinuations(lines, kinds)
        demoteWeakSingletons(lines, kinds)
        demoteRunsWithoutBlockEvidence(lines, kinds)
        return PageSegmentation(groupSegments(lines, kinds))
    }

    fun endsWithUnspeakable(text: String): Boolean = segment(text).endsWithUnspeakable

    fun startsWithUnspeakable(text: String): Boolean = segment(text).startsWithUnspeakable

    fun isEntirelyUnspeakable(text: String): Boolean = segment(text).entirelyUnspeakable

    fun splitTrailingUnspeakable(text: String): Pair<String, String> {
        val segmentation = segment(text)
        if (!segmentation.endsWithUnspeakable) return segmentation.joined() to ""
        return segmentation.textBeforeTrailingUnspeakable() to segmentation.trailingUnspeakable
    }

    fun wrapUnspeakableBlocks(text: String): String {
        val segmentation = segment(text)
        if (segmentation.segments.none { it.kind == PageSegmentKind.UNSPEAKABLE }) {
            return TextChunker.normalize(text)
        }
        return segmentation.segments.joinToString("\n\n") { segment ->
            if (segment.kind == PageSegmentKind.UNSPEAKABLE) {
                "$OPEN_MARKER\n${segment.text}\n$CLOSE_MARKER"
            } else {
                segment.text
            }
        }.trim()
    }

    fun wrapCompleteBlock(block: String): String {
        val cleaned = TextChunker.normalize(block)
        if (cleaned.isBlank()) return ""
        return "$OPEN_MARKER\n$cleaned\n$CLOSE_MARKER"
    }

    fun containsMarkedBlock(text: String): Boolean =
        text.contains(OPEN_MARKER) && text.contains(CLOSE_MARKER)

    fun textForBookMemory(text: String): String {
        if (!containsMarkedBlock(text)) return text
        val pattern = Regex(
            Regex.escape(OPEN_MARKER) + "[\\s\\S]*?" + Regex.escape(CLOSE_MARKER),
        )
        return pattern.replace(text, "A code or reference block was summarized here.").trim()
    }

    fun appendBlock(existing: String, addition: String): String {
        val left = TextChunker.normalize(existing)
        val right = TextChunker.normalize(addition)
        if (left.isBlank()) return right
        if (right.isBlank()) return left
        return "$left\n$right"
    }

    private fun classifyLine(line: String): PageSegmentKind {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return PageSegmentKind.PROSE
        // v51: a natural sentence that merely mentions inline code stays prose.
        if (InlineCode.isNaturalSentence(trimmed)) return PageSegmentKind.PROSE
        if (InlineCode.isCodeBlock(trimmed) || CodeSpeechGuard.looksLikeCode(trimmed)) return PageSegmentKind.UNSPEAKABLE
        if (stackFrame.containsMatchIn(trimmed) ||
            logLine.containsMatchIn(trimmed) ||
            cliLine.containsMatchIn(trimmed) ||
            markupLine.containsMatchIn(trimmed) ||
            trimmed.startsWith("```") ||
            trimmed.startsWith("~~~")
        ) {
            return PageSegmentKind.UNSPEAKABLE
        }
        if (looksLikeProse(trimmed)) return PageSegmentKind.PROSE
        return if (unspeakableScore(trimmed) >= 3) PageSegmentKind.UNSPEAKABLE else PageSegmentKind.PROSE
    }

    private fun looksLikeProse(line: String): Boolean {
        val withoutInline = inlineCode.replace(line, "code")
        val words = proseWord.findAll(withoutInline).count()
        if (words < 4) return false
        val letters = withoutInline.count { it.isLetter() }
        val letterRatio = letters.toDouble() / withoutInline.length.coerceAtLeast(1)
        if (letterRatio < 0.62) return false
        val symbols = withoutInline.count { char ->
            !char.isLetterOrDigit() && !char.isWhitespace() && char !in ".,;:'\"!?…-—"
        }
        val symbolRatio = symbols.toDouble() / withoutInline.length.coerceAtLeast(1)
        if (symbolRatio >= 0.08) return false
        val endsLikeSentence = withoutInline.last() in ".!?…\"”'"
        return endsLikeSentence || words >= 6
    }

    private fun unspeakableScore(line: String): Int {
        var score = 0
        if (lineNumberPrefix.containsMatchIn(line)) score += 2
        if (stackFrame.containsMatchIn(line)) score += 4
        if (logLine.containsMatchIn(line)) score += 4
        if (cliLine.containsMatchIn(line)) score += 3
        if (markupLine.containsMatchIn(line)) score += 3
        if (jsonYamlLine.containsMatchIn(line)) score += 2
        if (uuid.containsMatchIn(line) || longHash.containsMatchIn(line)) score += 3
        if (longUrl.containsMatchIn(line) && proseWord.findAll(line).count() < 4) score += 3
        if (diagramChars.containsMatchIn(line)) score += 3
        if (mathChars.containsMatchIn(line)) score += 3
        if (line.startsWith("```") || line.startsWith("~~~")) score += 4

        val letters = line.count { it.isLetter() }
        val letterRatio = letters.toDouble() / line.length.coerceAtLeast(1)
        val symbols = line.count { !it.isLetterOrDigit() && !it.isWhitespace() }
        val symbolRatio = symbols.toDouble() / line.length.coerceAtLeast(1)
        if (symbolRatio >= 0.22 && letterRatio < 0.7) score += 2
        if (line.endsWith("{") || line.endsWith("}") || line.endsWith(";") || line.endsWith(":")) score += 1
        if (line.contains("=>") || line.contains("->") || line.contains("::") || line.contains("==")) score += 2

        val tokens = line.lowercase().split(Regex("[^\\p{L}\\p{N}_]+")).filter { it.isNotBlank() }
        val keywordHits = tokens.count { it in codeKeywords }
        if (keywordHits >= 1 && proseWord.findAll(line).count() <= 8) score += 2
        if (keywordHits >= 2) score += 1
        if (line.startsWith(" ") || line.startsWith("\t")) score += 1
        if (callOrAssignment.matches(line) && proseWord.findAll(line).count() <= 4) score += 3
        if (line.count { it == ',' } >= 2 && !line.trimEnd().last().let { it in ".!?…" }) score += 3
        if (line.count { it == '|' } >= 2) score += 3
        if (line.count { it == '\t' } >= 2) score += 3
        return score
    }

    private val callOrAssignment = Regex(
        "^\\s*[A-Za-z_][\\w.]*\\s*(\\(.*\\)|\\s*=\\s*.+)$",
    )

    private fun absorbCodeContinuations(lines: List<String>, kinds: MutableList<PageSegmentKind>) {
        for (index in lines.indices) {
            if (lines[index].isBlank() || kinds[index] == PageSegmentKind.UNSPEAKABLE) continue
            if (looksLikeProse(lines[index].trim())) continue
            val previous = (index - 1 downTo 0).firstOrNull { lines[it].isNotBlank() }
            val next = (index + 1 until lines.size).firstOrNull { lines[it].isNotBlank() }
            val besideCode = (previous != null && kinds[previous] == PageSegmentKind.UNSPEAKABLE) ||
                (next != null && kinds[next] == PageSegmentKind.UNSPEAKABLE)
            // v51: a finished natural sentence next to code is prose, not a continuation.
            val t = lines[index].trim()
            val finishedSentence = t.last() in ".!?" && proseWord.findAll(t).count() >= 2 &&
                InlineCode.proseWordRatio(t) >= 0.6 && !InlineCode.isCodeBlock(t)
            if (besideCode && !finishedSentence && proseWord.findAll(lines[index]).count() <= 5) {
                kinds[index] = PageSegmentKind.UNSPEAKABLE
            }
        }
    }

    private fun demoteWeakSingletons(lines: List<String>, kinds: MutableList<PageSegmentKind>) {
        var index = 0
        while (index < kinds.size) {
            if (kinds[index] != PageSegmentKind.UNSPEAKABLE || lines[index].isBlank()) {
                index++
                continue
            }
            var end = index
            while (end + 1 < kinds.size &&
                (lines[end + 1].isBlank() || kinds[end + 1] == PageSegmentKind.UNSPEAKABLE)
            ) {
                end++
            }
            val blockLines = (index..end).filter { lines[it].isNotBlank() }
            val strong = blockLines.size >= 2 || blockLines.any { unspeakableScore(lines[it].trim()) >= 4 || lines[it].trim().length >= 36 }
            if (!strong) {
                for (cursor in index..end) {
                    if (kinds[cursor] == PageSegmentKind.UNSPEAKABLE) kinds[cursor] = PageSegmentKind.PROSE
                }
            }
            index = end + 1
        }
    }

    /** v51: a run marked as code must have block-level evidence as a whole, otherwise it is prose. */
    private fun demoteRunsWithoutBlockEvidence(lines: List<String>, kinds: MutableList<PageSegmentKind>) {
        var index = 0
        while (index < kinds.size) {
            if (kinds[index] != PageSegmentKind.UNSPEAKABLE || lines[index].isBlank()) {
                index++
                continue
            }
            var end = index
            while (end + 1 < kinds.size &&
                (lines[end + 1].isBlank() || kinds[end + 1] == PageSegmentKind.UNSPEAKABLE)
            ) {
                end++
            }
            val run = (index..end).joinToString("\n") { lines[it] }.trim()
            val legacyTableOrDiagram = (index..end).any { i ->
                val t = lines[i].trim()
                t.isNotEmpty() && (t.count { it == '|' } >= 2 || (t.count { it == ',' } >= 2 && InlineCode.proseWordRatio(t) < 0.5))
            }
            if (!InlineCode.runIsCodeBlock(run) && !legacyTableOrDiagram) {
                for (cursor in index..end) {
                    if (kinds[cursor] == PageSegmentKind.UNSPEAKABLE) kinds[cursor] = PageSegmentKind.PROSE
                }
            }
            index = end + 1
        }
    }

    private fun groupSegments(lines: List<String>, kinds: List<PageSegmentKind>): List<PageSegment> {
        val segments = mutableListOf<PageSegment>()
        var currentKind: PageSegmentKind? = null
        val buffer = mutableListOf<String>()

        fun flush() {
            val text = buffer.joinToString("\n").trim()
            val kind = currentKind
            if (text.isNotBlank() && kind != null) {
                segments += PageSegment(kind, text)
            }
            buffer.clear()
        }

        lines.forEachIndexed { index, line ->
            val kind = if (line.isBlank()) currentKind ?: PageSegmentKind.PROSE else kinds[index]
            if (currentKind == null) {
                currentKind = kind
            } else if (kind != currentKind && line.isNotBlank()) {
                flush()
                currentKind = kind
            }
            buffer += line
        }
        flush()
        return segments
    }
}
