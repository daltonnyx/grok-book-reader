package com.grokbookreader.app.memory

import java.text.Normalizer
import java.util.Locale

/** A title candidate read from the reader app (window title, toolbar title, window-state event text). */
data class TitleCandidate(
    val text: String,
    /** Higher wins: 3 = toolbar/action-bar title, 2 = window title, 1 = window-state event text. */
    val priority: Int,
)

/** Normalizes reader titles and filters out labels that do not identify a book. */
object BookTitleNormalizer {
    private val whitespace = Regex("\\s+")
    private val edgePunctuation = Regex("^[\\s\\p{Punct}\\p{IsPunctuation}「」『』【】《》〈〉]+|[\\s\\p{Punct}\\p{IsPunctuation}「」『』【】《》〈〉]+$")
    private val number = "(?:\\d+(?:\\.\\d+)?|[ivxlcdm]+|[零〇一二三四五六七八九十百千两兩]+)"
    private val chapterOnly = listOf(
        Regex("^(?:chapter|chap|ch|episode|ep|volume|vol|part|book|act|section|page|pg|p)\\.?\\s*#?\\s*$number(?:\\s*[:.\\-–—]\\s*)?$", RegexOption.IGNORE_CASE),
        Regex("^第\\s*$number\\s*[話话章巻卷回部集編编]$"),
        Regex("^$number\\s*[話话章巻卷回]$"),
        Regex("^(?:ตอนที่|บทที่|capitulo|capítulo|chapitre|kapitel)\\s*$number$", RegexOption.IGNORE_CASE),
    )
    private val trailingChapter = listOf(
        Regex("\\s*[-–—:|·/]?\\s*(?:chapter|chap|ch|episode|ep)\\.?\\s*#?\\s*$number\\s*$", RegexOption.IGNORE_CASE),
        Regex("\\s*[-–—:|·/]?\\s*第\\s*$number\\s*[話话章回]\\s*$"),
    )
    private val pageCounter = listOf(
        Regex("^\\d+\\s*[/／]\\s*\\d+$"),
        Regex("^\\d+(?:\\.\\d+)?\\s*[%％]$"),
        Regex("^(?:page|pg|p)\\.?\\s*\\d+(?:\\s*(?:of|/)\\s*\\d+)?$", RegexOption.IGNORE_CASE),
        Regex("^\\d+\\s+of\\s+\\d+$", RegexOption.IGNORE_CASE),
        Regex("^\\d+\\s*ページ(?:\\s*[/／]\\s*\\d+\\s*ページ)?$"),
        Regex("^\\d{1,2}:\\d{2}$"),
    )
    private val genericLabels = setOf(
        "library", "my library", "bookshelf", "book shelf", "shelf", "my books", "books", "settings",
        "setting", "home", "history", "recent", "recents", "downloads", "download", "search", "menu",
        "browse", "discover", "favorites", "favourites", "bookmarks", "bookmark", "collections",
        "collection", "reader", "viewer", "comic", "comics", "manga", "manhwa", "manhua", "webtoon",
        "novels", "novel", "store", "shop", "updates", "profile", "account", "notifications",
        "more", "back", "close", "loading", "untitled", "details", "info", "comments", "reviews",
        "ライブラリ", "ライブラリー", "本棚", "設定", "ホーム", "履歴", "検索", "メニュー",
        "ダウンロード", "お気に入り", "漫画", "マンガ", "コミック", "ブック", "リーダー",
        "书库", "書架", "书架", "设置", "設定", "首页", "历史", "搜索", "漫画",
        "thư viện", "cài đặt", "trang chủ", "lịch sử", "tìm kiếm", "tủ sách",
    )

    /** Display form: NFKC, collapsed whitespace, trimmed edge punctuation. */
    fun clean(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val nfkc = runCatching { Normalizer.normalize(raw, Normalizer.Form.NFKC) }.getOrDefault(raw)
        return nfkc.replace(whitespace, " ").trim().replace(edgePunctuation, "").trim()
    }

    /** Comparison key: cleaned, lower-cased, with a trailing chapter label removed. */
    fun normalize(raw: String?): String {
        var text = clean(raw)
        if (text.isEmpty()) return ""
        for (pattern in trailingChapter) {
            val stripped = text.replace(pattern, "").trim()
            // Only strip when something that looks like a title remains.
            if (stripped.isNotEmpty() && stripped != text && !isGeneric(stripped)) {
                text = stripped
                break
            }
        }
        return text.lowercase(Locale.ROOT).replace(edgePunctuation, "").trim()
    }

    /** Cleaned display title with a trailing chapter label removed ("One Piece - Chapter 12" -> "One Piece"). */
    fun displayTitle(raw: String?): String {
        var text = clean(raw)
        for (pattern in trailingChapter) {
            val stripped = text.replace(pattern, "").trim().replace(edgePunctuation, "").trim()
            if (stripped.isNotEmpty() && stripped != text && !isGeneric(stripped)) return stripped
        }
        return text
    }

    fun isChapterOnly(text: String): Boolean = chapterOnly.any { it.matches(text) }

    fun isPageCounter(text: String): Boolean = pageCounter.any { it.matches(text) }

    fun isGeneric(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower in genericLabels || isChapterOnly(text) || isPageCounter(text)
    }

    /** True when [raw] can identify a book. */
    fun isMeaningful(raw: String?): Boolean {
        val cleaned = clean(raw)
        if (cleaned.length < 2 || cleaned.length > 120) return false
        if (isGeneric(cleaned)) return false
        if (cleaned.none { it.isLetter() }) return false
        val normalized = normalize(cleaned)
        return normalized.isNotEmpty() && !isGeneric(normalized)
    }

    /** Same choice as [pickTitle], but keeps the original text, only trimmed. */
    fun pickOriginalTitle(candidates: List<TitleCandidate>): String? =
        candidates
            .filter { isMeaningful(it.text) }
            .sortedByDescending { it.priority }
            .firstOrNull()
            ?.text?.trim()

    /** Picks the best meaningful candidate, preferring toolbar titles over window titles. */
    fun pickTitle(candidates: List<TitleCandidate>): String? =
        candidates
            .filter { isMeaningful(it.text) }
            .sortedByDescending { it.priority }
            .firstOrNull()
            ?.let { clean(it.text) }
}

/** One persisted app + normalized title -> book profile mapping. */
data class BookAppMapping(
    val packageName: String,
    val normalizedTitle: String,
    val profileId: String,
    val displayTitle: String = "",
    val updatedAtMs: Long = 0L,
)

data class BookChangePrompt(
    val id: Long,
    val detectedTitle: String?,
    val packageName: String?,
    val normalizedTitle: String?,
    /** Best matching saved books (at most 2), excluding the active one. */
    val candidateIds: List<String>,
    val reason: Reason,
    val showChoose: Boolean,
) {
    enum class Reason { APP, TITLE, CONTENT }
}

data class BookChangeBanner(
    val id: Long,
    val bookId: String,
    val bookTitle: String,
    val previousBookId: String?,
    val packageName: String?,
    val normalizedTitle: String?,
    val isRename: Boolean = false,
    val note: String? = null,
)

sealed class BookChangeDecision {
    object None : BookChangeDecision()
    data class Link(val packageName: String?, val title: String?) : BookChangeDecision()
    data class AutoSwitch(val bookId: String, val packageName: String?, val title: String?) : BookChangeDecision()
    data class Prompt(val prompt: BookChangePrompt) : BookChangeDecision()
}

/**
 * Pure, session-scoped decision logic for "did the user move to a different book?".
 * No Android dependencies; the service feeds it observations and applies its decisions.
 */
class BookChangeDetector(
    private val baseContentPages: Int = DEFAULT_CONTENT_PAGES,
    private val minMemoryTerms: Int = MIN_MEMORY_TERMS,
) {
    private data class Link(var packageName: String?, var title: String?, var normalizedTitle: String?)

    private val links = mutableMapOf<String, Link>()
    private val keptPairs = mutableSetOf<String>()
    private val promptedSignals = mutableSetOf<String>()
    private var contentStreakBookId: String? = null
    private var contentStreak = 0
    private var contentRequired = baseContentPages
    private var nextId = 1L

    fun linkFor(bookId: String): Pair<String?, String?>? = links[bookId]?.let { it.packageName to it.title }

    /** Records that [bookId] is being read in [packageName] / [title] (after a switch or confirmation). */
    fun rememberLink(bookId: String, packageName: String?, title: String?) {
        val meaningful = title?.takeIf { BookTitleNormalizer.isMeaningful(it) }
        links[bookId] = Link(
            packageName?.takeIf { it.isNotBlank() },
            meaningful?.let { BookTitleNormalizer.displayTitle(it) },
            meaningful?.let { BookTitleNormalizer.normalize(it) },
        )
        resetContentStreak()
    }

    fun forgetBook(bookId: String) {
        links.remove(bookId)
    }

    fun onActiveBookChanged() {
        resetContentStreak()
    }

    private fun resetContentStreak() {
        contentStreak = 0
        contentStreakBookId = null
    }

    private fun pairKey(packageName: String?, normalizedTitle: String?) =
        packageName.orEmpty() + "\u0000" + normalizedTitle.orEmpty()

    /**
     * Called when the foreground reader app or its visible title may have changed.
     * [mappings] are the persisted remembered mappings; [promptShowing] suppresses new prompts.
     */
    fun onReaderContext(
        activeBook: BookProfile?,
        packageName: String?,
        visibleTitle: String?,
        mappings: List<BookAppMapping>,
        profiles: List<BookProfile>,
        detectionEnabled: Boolean,
        autoSwitchEnabled: Boolean,
        promptShowing: Boolean = false,
    ): BookChangeDecision {
        if (activeBook == null) return BookChangeDecision.None
        val pkg = packageName?.takeIf { it.isNotBlank() }
        val title = visibleTitle?.takeIf { BookTitleNormalizer.isMeaningful(it) }?.let { BookTitleNormalizer.displayTitle(it) }
        val normalized = title?.let { BookTitleNormalizer.normalize(it) }
        val link = links[activeBook.id]
        if (link == null) {
            links[activeBook.id] = Link(pkg, title, normalized)
            return BookChangeDecision.Link(pkg, title)
        }
        // Fill in pieces of the link we did not know yet, without judging them.
        if (link.packageName == null && pkg != null) link.packageName = pkg
        if (link.normalizedTitle == null && normalized != null) {
            link.title = title
            link.normalizedTitle = normalized
        }
        if (!detectionEnabled || promptShowing) return BookChangeDecision.None

        val appChanged = pkg != null && link.packageName != null && pkg != link.packageName
        val titleChanged = normalized != null && link.normalizedTitle != null && normalized != link.normalizedTitle
        if (!appChanged && !titleChanged) return BookChangeDecision.None

        val pair = pairKey(pkg, normalized ?: link.normalizedTitle)
        if (pair in keptPairs) return BookChangeDecision.None

        // Remembered mapping for the detected app + title.
        val remembered = if (normalized != null && pkg != null) {
            mappings.firstOrNull { it.packageName == pkg && it.normalizedTitle == normalized }
                ?.profileId
                ?.takeIf { id -> profiles.any { it.id == id } }
        } else {
            null
        }
        if (remembered != null && remembered == activeBook.id) {
            // The detected title is remembered for the current book (e.g. another app showing the same book).
            link.packageName = pkg ?: link.packageName
            link.title = title
            link.normalizedTitle = normalized
            return BookChangeDecision.None
        }
        if (remembered != null && remembered != activeBook.id && autoSwitchEnabled) {
            return BookChangeDecision.AutoSwitch(remembered, pkg, title)
        }

        val reason = if (titleChanged) BookChangePrompt.Reason.TITLE else BookChangePrompt.Reason.APP
        val signalKey = activeBook.id + "|" + reason.name + "|" + pair
        if (signalKey in promptedSignals) return BookChangeDecision.None
        promptedSignals += signalKey

        val candidates = LinkedHashSet<String>()
        if (remembered != null && remembered != activeBook.id) candidates += remembered
        if (normalized != null) {
            profiles.filter { it.id != activeBook.id && BookTitleNormalizer.normalize(it.title) == normalized }
                .forEach { candidates += it.id }
            mappings.filter { it.normalizedTitle == normalized && it.profileId != activeBook.id }
                .map { it.profileId }
                .filter { id -> profiles.any { it.id == id } }
                .forEach { candidates += it }
        }
        if (appChanged && pkg != null) {
            mappings.filter { it.packageName == pkg && it.profileId != activeBook.id }
                .sortedByDescending { it.updatedAtMs }
                .map { it.profileId }
                .filter { id -> profiles.any { it.id == id } }
                .forEach { candidates += it }
        }
        return BookChangeDecision.Prompt(
            BookChangePrompt(
                id = nextId++,
                detectedTitle = title,
                packageName = pkg,
                normalizedTitle = normalized,
                candidateIds = candidates.take(2),
                reason = reason,
                showChoose = profiles.count { it.id != activeBook.id } > candidates.take(2).size,
            ),
        )
    }

    /** Known names/terms of a book: character names, their target names, glossary source and target terms. */
    fun knownTerms(profile: BookProfile): List<String> {
        val terms = LinkedHashSet<String>()
        fun add(value: String?) {
            val v = value?.trim().orEmpty()
            if (v.length >= 2) terms += v.lowercase(Locale.ROOT)
        }
        profile.charactersAndAddress.forEach {
            add(it.name)
            add(it.targetName)
        }
        profile.glossary.forEach {
            add(it.sourceTerm)
            add(it.targetTerm)
        }
        return terms.toList()
    }

    private fun memorySize(profile: BookProfile): Int {
        val terms = HashSet<String>()
        profile.charactersAndAddress.forEach { if (it.name.trim().length >= 2) terms += it.name.trim().lowercase(Locale.ROOT) }
        profile.glossary.forEach { if (it.sourceTerm.trim().length >= 2) terms += it.sourceTerm.trim().lowercase(Locale.ROOT) }
        return terms.size
    }

    private fun hits(terms: List<String>, text: String): Int = terms.count { text.contains(it) }

    /**
     * Called after each translated page with the page's source and translation.
     * [packageName]/[visibleTitle] describe the reader at that moment (used for suppression keys).
     */
    fun onTranslatedPage(
        activeBook: BookProfile?,
        profiles: List<BookProfile>,
        sourceText: String,
        translatedText: String,
        packageName: String?,
        visibleTitle: String?,
        detectionEnabled: Boolean,
        promptShowing: Boolean = false,
    ): BookChangeDecision {
        if (activeBook == null || !detectionEnabled) return BookChangeDecision.None
        if (memorySize(activeBook) < minMemoryTerms) return BookChangeDecision.None
        val text = (sourceText + "\n" + translatedText).lowercase(Locale.ROOT)
        if (text.isBlank()) return BookChangeDecision.None
        if (contentStreakBookId != activeBook.id) {
            contentStreak = 0
            contentStreakBookId = activeBook.id
        }
        if (hits(knownTerms(activeBook), text) > 0) {
            contentStreak = 0
            return BookChangeDecision.None
        }
        contentStreak++
        if (contentStreak < contentRequired || promptShowing) return BookChangeDecision.None

        val others = profiles
            .filter { it.id != activeBook.id }
            .map { it to hits(knownTerms(it), text) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
        val normalized = visibleTitle?.takeIf { BookTitleNormalizer.isMeaningful(it) }?.let { BookTitleNormalizer.normalize(it) }
        val pair = pairKey(packageName, normalized)
        if (pair in keptPairs) {
            contentStreak = 0
            return BookChangeDecision.None
        }
        val signalKey = activeBook.id + "|CONTENT|" + pair + "|" + contentRequired
        contentStreak = 0
        if (signalKey in promptedSignals) return BookChangeDecision.None
        promptedSignals += signalKey
        val candidates = others.map { it.first.id }.take(2)
        return BookChangeDecision.Prompt(
            BookChangePrompt(
                id = nextId++,
                detectedTitle = visibleTitle?.takeIf { BookTitleNormalizer.isMeaningful(it) }?.let { BookTitleNormalizer.displayTitle(it) },
                packageName = packageName?.takeIf { it.isNotBlank() },
                normalizedTitle = normalized,
                candidateIds = candidates,
                reason = BookChangePrompt.Reason.CONTENT,
                showChoose = profiles.count { it.id != activeBook.id } > candidates.size,
            ),
        )
    }

    /** "Keep current": never ask again for this app + title pair this session; back off content prompts. */
    fun onKeepCurrent(prompt: BookChangePrompt) {
        keptPairs += pairKey(prompt.packageName, prompt.normalizedTitle)
        if (prompt.reason == BookChangePrompt.Reason.CONTENT) {
            contentRequired = (contentRequired * 2).coerceAtMost(MAX_CONTENT_PAGES)
        }
        resetContentStreak()
    }

    /** Ignored until timeout: same as Keep for this session. */
    fun onPromptTimeout(prompt: BookChangePrompt) = onKeepCurrent(prompt)

    /** Undo of an automatic switch: do not auto-switch or prompt for that pair again this session. */
    fun onUndoAutoSwitch(packageName: String?, title: String?) {
        val normalized = title?.takeIf { BookTitleNormalizer.isMeaningful(it) }?.let { BookTitleNormalizer.normalize(it) }
        keptPairs += pairKey(packageName, normalized)
    }

    fun contentPagesRequired(): Int = contentRequired

    companion object {
        const val DEFAULT_CONTENT_PAGES = 3
        const val MIN_MEMORY_TERMS = 5
        const val MAX_CONTENT_PAGES = 24
    }
}
