package com.grokbookreader.app.capture

object BookChromeFilter {
    private val navWords = setOf(
        "back", "menu", "more", "close", "search", "home", "ok", "cancel",
        "next", "previous", "prev", "settings", "share", "done", "save",
        "library", "contents", "toc", "font", "aa", "display", "brightness",
    )

    private val chromePatterns = listOf(
        Regex("""^\d{1,4}$"""),
        Regex("""^\d{1,4}\s*/\s*\d{1,5}$"""),
        Regex("""^(page|p\.?)\s*\d{1,4}(\s*(of|/)\s*\d{1,5})?$""", RegexOption.IGNORE_CASE),
        Regex("""^\d{1,3}\s*%$"""),
        Regex("""^loc(ation)?\.?\s*\d+(\s*of\s*\d+)?$""", RegexOption.IGNORE_CASE),
        Regex("""^\d+\s*(min|mins|minute|minutes)\s*left(\s+in\s+(chapter|book))?$""", RegexOption.IGNORE_CASE),
        Regex("""^\d+\s*hrs?(\s+\d+\s*mins?)?\s*left(\s+in\s+(chapter|book))?$""", RegexOption.IGNORE_CASE),
        Regex("""^\d+\s*h(ours?)?\s*\d*\s*m(ins?)?\s*left.*$""", RegexOption.IGNORE_CASE),
        Regex("""^\d{1,2}:\d{2}(\s*[ap]m)?$""", RegexOption.IGNORE_CASE),
        Regex("""^(5g|4g|3g|lte|wi-?fi|wifi|volte)$""", RegexOption.IGNORE_CASE),
        Regex("""^(battery\s*)?\d{1,3}\s*%$""", RegexOption.IGNORE_CASE),
    )

    fun isChromeLine(raw: String): Boolean {
        val text = raw.trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return true
        if (looksLikeBodySentence(text)) return false
        val lowered = text.lowercase()
        if (lowered in navWords) return true
        if (chromePatterns.any { it.matches(text) }) return true
        if (text.length <= 2 && text.none { it.isLetter() }) return true
        return false
    }

    fun filterExtractedText(text: String): String {
        return text
            .replace("\r\n", "\n")
            .split(Regex("\\n+"))
            .map { it.trim() }
            .filter { it.isNotBlank() && !isChromeLine(it) }
            .joinToString("\n\n")
            .trim()
    }

    private fun looksLikeBodySentence(text: String): Boolean {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.size >= 6) return true
        if (text.length >= 48) return true
        if (words.size >= 4 && text.any { it == '.' || it == '!' || it == '?' || it == ',' }) return true
        return false
    }
}
