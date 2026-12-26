package com.grokbookreader.app.translation

object TextChunker {
    private val sentenceSplit = Regex("(?<=[.!?…。！？])\\s+")

    fun normalize(text: String): String {
        return text
            .replace("\r\n", "\n")
            .replace('\u00A0', ' ')
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    fun paragraphs(text: String): List<String> {
        return normalize(text)
            .split(Regex("\\n\\s*\\n"))
            .map { it.replace('\n', ' ').trim() }
            .filter { it.isNotBlank() }
    }

    fun chunkTranslatedTextForPlayback(text: String, isolateFirstSentence: Boolean): List<String> {
        if (!isolateFirstSentence) return chunk(text)
        val split = TrailingSentenceSplitter.splitFirstCompleteSentence(text)
        if (split.firstSentence.isBlank()) return chunk(text)
        if (split.remainder.isBlank()) return listOf(split.firstSentence)
        return listOf(split.firstSentence) + chunk(split.remainder)
    }

    fun chunk(text: String, maxChars: Int = 700): List<String> {
        val cleaned = normalize(text)
        if (cleaned.isBlank()) return emptyList()
        val chunks = mutableListOf<String>()
        val buffer = StringBuilder()

        fun flush() {
            val value = buffer.toString().trim()
            if (value.isNotEmpty()) chunks += value
            buffer.clear()
        }

        for (paragraph in paragraphs(cleaned)) {
            flush()
            val pieces = if (paragraph.length <= maxChars) {
                listOf(paragraph)
            } else {
                splitLongParagraph(paragraph, maxChars)
            }
            for (piece in pieces) {
                if (buffer.isEmpty()) {
                    buffer.append(piece)
                } else if (buffer.length + 1 + piece.length <= maxChars) {
                    buffer.append(' ').append(piece)
                } else {
                    flush()
                    buffer.append(piece)
                }
            }
            flush()
        }
        return chunks
    }

    fun lastSentences(text: String, count: Int = 2): String {
        val cleaned = normalize(text).replace('\n', ' ')
        if (cleaned.isBlank()) return ""
        val sentences = cleaned.split(sentenceSplit).map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.isEmpty()) return cleaned.takeLast(240)
        return sentences.takeLast(count).joinToString(" ")
    }

    fun fingerprint(text: String): String {
        return normalize(text)
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
    }

    fun isInsufficientBody(text: String, minChars: Int = 80): Boolean {
        val cleaned = normalize(text)
        if (cleaned.length < minChars) return true
        val letters = cleaned.count { it.isLetter() }
        return letters < minChars / 2
    }

    private fun splitLongParagraph(paragraph: String, maxChars: Int): List<String> {
        val sentences = paragraph.split(sentenceSplit).map { it.trim() }.filter { it.isNotEmpty() }
        if (sentences.size <= 1) {
            return paragraph.chunked(maxChars)
        }
        val parts = mutableListOf<String>()
        val buffer = StringBuilder()
        for (sentence in sentences) {
            if (sentence.length > maxChars) {
                if (buffer.isNotEmpty()) {
                    parts += buffer.toString().trim()
                    buffer.clear()
                }
                parts += sentence.chunked(maxChars)
                continue
            }
            if (buffer.isEmpty()) {
                buffer.append(sentence)
            } else if (buffer.length + 1 + sentence.length <= maxChars) {
                buffer.append(' ').append(sentence)
            } else {
                parts += buffer.toString().trim()
                buffer.clear()
                buffer.append(sentence)
            }
        }
        if (buffer.isNotEmpty()) parts += buffer.toString().trim()
        return parts
    }
}
