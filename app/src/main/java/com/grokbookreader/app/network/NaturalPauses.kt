package com.grokbookreader.app.network

import com.grokbookreader.app.translation.InlineCode
import com.grokbookreader.app.translation.TextChunker

/** Adds speech-only pauses. The result is used solely for the TTS request body. */
object NaturalPauses {
    const val PAUSE = "[pause]"
    private val tag = Regex("""\[(?:pause|long-pause)\]""", RegexOption.IGNORE_CASE)
    private val newlines = Regex("""\r?\n\s*""")
    private val dialogue = Regex(
        "“[^”]+”|" + "\"[^\"]+\"|" + "«[^»]+»|「[^」]+」|『[^』]+』|„[^“”]+[“”]|‘[^’]+’",
    )
    private val tags = listOf("[long-pause]", "[pause]")
    private const val TERMINAL = ".!?…。！？؟۔"
    private val closers = "\"'”’»」』)]}"
    private val openers = "\"“«「『„‘"

    fun apply(text: String, pauseAfter: Boolean = false): String {
        if (!TextChunker.hasSpeakableContent(text)) return text
        val gaps = mutableListOf<Pair<Int, Int>>()

        for (m in newlines.findAll(text)) {
            val gap = expand(text, m.range.first, m.range.last + 1)
            val separator = text.substring(gap.first, gap.second)
            val blankLine = separator.count { it == '\n' } >= 2
            if (blankLine || endsSentence(text, gap.first)) gaps += gap
        }

        for (m in dialogue.findAll(text)) {
            val start = m.range.first
            val before = expand(text, start, start)
            if (before.first > 0 && endsSentence(text, before.first)) gaps += before

            var end = m.range.last + 1
            var outsideTerminal = false
            while (end < text.length && text[end] in TERMINAL) {
                outsideTerminal = true
                end++
            }
            val inner = m.value.drop(1).dropLast(1)
            if (!outsideTerminal && !endsSentence(inner, inner.length)) continue
            val after = expand(text, end, end)
            if (after.second >= text.length) continue
            val next = text.codePointAt(after.second)
            // "Really?" she asked. — attribution continues the same sentence.
            if (Character.isLowerCase(next)) continue
            if (Character.isLetterOrDigit(next) || text[after.second] in openers) {
                gaps += after
            }
        }

        if (pauseAfter) gaps += expand(text, text.length, text.length)

        val merged = mutableListOf<Pair<Int, Int>>()
        for (gap in gaps.sortedWith(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })) {
            val last = merged.lastOrNull()
            if (last != null && (gap == last || (gap.first < last.second && gap.second > last.first))) {
                merged[merged.lastIndex] = minOf(last.first, gap.first) to maxOf(last.second, gap.second)
            } else {
                merged += gap
            }
        }

        val out = StringBuilder()
        var cursor = 0
        for ((start, end) in merged) {
            if (start < cursor) continue
            if (!TextChunker.hasSpeakableContent(text.substring(0, start))) continue
            val trailing = end == text.length
            if (!trailing && !TextChunker.hasSpeakableContent(text.substring(end))) continue
            if (trailing && !pauseAfter) continue
            out.append(text, cursor, start)
            val existing = tag.find(text.substring(start, end))
            // Single line breaks are preserved along with other original line structure.
            val separator = text.substring(start, end)
            if (separator.contains('\n')) {
                out.append(' ').append(existing?.value ?: PAUSE).append('\n')
            } else {
                out.append(' ').append(existing?.value ?: PAUSE)
                if (!trailing) out.append(' ')
            }
            cursor = end
        }
        out.append(text, cursor, text.length)
        return out.toString()
    }

    /** For each playback chunk, whether the next chunk begins a new paragraph. */
    fun paragraphEnds(translated: String, chunks: List<String>): List<Boolean> {
        if (chunks.isEmpty()) return emptyList()
        val paragraphs = TextChunker.paragraphs(translated)
            .filter { TextChunker.hasSpeakableContent(it) }
            .map { InlineCode.normalizeForSpeech(it).trim() }
        val owners = IntArray(chunks.size) { -1 }
        var pi = 0
        var pos = 0
        for (i in chunks.indices) {
            val chunk = chunks[i].trim()
            var search = pi
            while (search < paragraphs.size) {
                val index = paragraphs[search].indexOf(chunk, if (search == pi) pos else 0)
                if (index >= 0) {
                    pi = search
                    pos = index + chunk.length
                    owners[i] = search
                    break
                }
                search++
            }
        }
        return chunks.indices.map { i ->
            when {
                i == chunks.lastIndex -> false
                owners[i] >= 0 && owners[i + 1] >= 0 -> owners[i] != owners[i + 1]
                else -> paragraphs.any { it.endsWith(chunks[i].trim()) } && endsSentence(chunks[i], chunks[i].length)
            }
        }
    }

    private fun expand(text: String, from: Int, to: Int): Pair<Int, Int> {
        var start = from
        var end = to
        while (true) {
            while (start > 0 && text[start - 1].isWhitespace()) start--
            val found = tags.firstOrNull { t ->
                start >= t.length && text.regionMatches(start - t.length, t, 0, t.length, ignoreCase = true)
            } ?: break
            start -= found.length
        }
        while (true) {
            while (end < text.length && text[end].isWhitespace()) end++
            val found = tags.firstOrNull { t -> text.startsWith(t, end, ignoreCase = true) } ?: break
            end += found.length
        }
        return start to end
    }

    private fun endsSentence(text: String, end: Int): Boolean {
        var i = end - 1
        while (i >= 0 && (text[i].isWhitespace() || text[i] in closers)) i--
        return i >= 0 && text[i] in TERMINAL
    }
}
