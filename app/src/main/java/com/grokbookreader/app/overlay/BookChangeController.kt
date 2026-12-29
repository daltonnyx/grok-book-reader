package com.grokbookreader.app.overlay

import com.grokbookreader.app.memory.BookAppMappingStore
import com.grokbookreader.app.memory.BookChangeBanner
import com.grokbookreader.app.memory.BookChangeDecision
import com.grokbookreader.app.memory.BookChangeDetector
import com.grokbookreader.app.memory.BookChangePrompt
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookTitleNormalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Connects [BookChangeDetector] to the book repository and persisted app/title mappings.
 * Book switches themselves are performed by the overlay service through its existing switch path.
 */
class BookChangeController(
    private val books: BookMemoryRepository,
    private val store: BookAppMappingStore,
    private val detector: BookChangeDetector = BookChangeDetector(),
) {
    private val _prompt = MutableStateFlow<BookChangePrompt?>(null)
    val prompt: StateFlow<BookChangePrompt?> = _prompt.asStateFlow()

    private val _banner = MutableStateFlow<BookChangeBanner?>(null)
    val banner: StateFlow<BookChangeBanner?> = _banner.asStateFlow()

    private var bannerCounter = 1L
    private var lastObservedActiveId: String? = books.activeProfile()?.id

    val promptShowing: Boolean get() = _prompt.value != null

    init {
        store.retainProfiles(books.current().profiles.map { it.id }.toSet())
        seedLinksFromStore()
    }

    private fun seedLinksFromStore() {
        books.current().profiles.forEach { profile ->
            if (detector.linkFor(profile.id) == null) {
                store.latestFor(profile.id)?.let { m ->
                    detector.rememberLink(profile.id, m.packageName, m.displayTitle.ifBlank { m.normalizedTitle })
                }
            }
        }
    }

    fun currentReaderPackage(fallback: String?): String? = fallback

    /** Foreground app / visible title changed. Returns a book id to auto-switch to, if any. */
    fun onReaderContext(
        packageName: String?,
        visibleTitle: String?,
        detectionEnabled: Boolean,
        autoSwitchEnabled: Boolean,
    ): String? {
        seedLinksFromStore()
        val snapshot = books.current()
        val decision = detector.onReaderContext(
            activeBook = snapshot.activeProfile(),
            packageName = packageName,
            visibleTitle = visibleTitle,
            mappings = store.all(),
            profiles = snapshot.profiles,
            detectionEnabled = detectionEnabled,
            autoSwitchEnabled = autoSwitchEnabled,
            promptShowing = promptShowing,
        )
        return apply(decision, packageName, visibleTitle)
    }

    fun onTranslatedPage(
        source: String,
        translated: String,
        packageName: String?,
        visibleTitle: String?,
        detectionEnabled: Boolean,
    ) {
        val snapshot = books.current()
        val decision = detector.onTranslatedPage(
            activeBook = snapshot.activeProfile(),
            profiles = snapshot.profiles,
            sourceText = source,
            translatedText = translated,
            packageName = packageName,
            visibleTitle = visibleTitle,
            detectionEnabled = detectionEnabled,
            promptShowing = promptShowing,
        )
        apply(decision, packageName, visibleTitle)
    }

    private fun apply(decision: BookChangeDecision, packageName: String?, title: String?): String? {
        when (decision) {
            is BookChangeDecision.Link -> {
                // First sight of this book: remember where it is read, if we have a usable title.
                books.activeProfile()?.let { active ->
                    if (store.latestFor(active.id) == null) store.put(decision.packageName, decision.title, active.id)
                }
            }
            is BookChangeDecision.Prompt -> {
                _banner.value = null
                _prompt.value = decision.prompt
            }
            is BookChangeDecision.AutoSwitch -> return decision.bookId
            BookChangeDecision.None -> Unit
        }
        return null
    }

    fun showAutoSwitchBanner(bookId: String, previousBookId: String?, packageName: String?, title: String?) {
        val profile = books.current().profiles.firstOrNull { it.id == bookId } ?: return
        _banner.value = BookChangeBanner(
            id = bannerCounter++,
            bookId = bookId,
            bookTitle = profile.title,
            previousBookId = previousBookId,
            packageName = packageName,
            normalizedTitle = title?.let { BookTitleNormalizer.normalize(it) }?.takeIf { it.isNotEmpty() },
        )
    }

    private data class RenameUndo(
        val bannerId: Long,
        val bookId: String,
        val oldTitle: String,
        val newTitle: String,
        val before: List<com.grokbookreader.app.memory.BookAppMapping>,
        val after: List<com.grokbookreader.app.memory.BookAppMapping>,
        val previousLink: Pair<String?, String?>?,
        val dismissedPrompt: BookChangePrompt?,
    )
    private var renameUndo: RenameUndo? = null

    /** Renames the active book to the title detected in the current reader app. Never merges books. */
    fun renameActiveToDetected(
        expected: com.grokbookreader.app.memory.BookRenameSuggestion,
        detected: com.grokbookreader.app.memory.DetectedBookTitle?,
        currentPackage: String?,
    ): Boolean {
        val suggestion = com.grokbookreader.app.memory.DetectedBookRename.suggestion(
            books.current(), detected, currentPackage,
        ) ?: return false
        // The reader may have changed between displaying the chip and tapping it.
        if (suggestion.bookId != expected.bookId || suggestion.packageName != expected.packageName ||
            suggestion.title != expected.title
        ) return false
        val book = books.activeProfile() ?: return false
        val before = store.all()
        val previousLink = detector.linkFor(book.id)
        if (!store.put(suggestion.packageName, suggestion.title, book.id)) return false
        books.rename(book.id, suggestion.title)
        detector.rememberLink(book.id, suggestion.packageName, suggestion.title)

        val prompt = _prompt.value
        val dismissed = prompt?.takeIf {
            BookTitleNormalizer.normalize(it.detectedTitle) == BookTitleNormalizer.normalize(suggestion.title) &&
                (it.packageName == null || it.packageName == suggestion.packageName)
        }
        if (dismissed != null) _prompt.value = null

        val banner = BookChangeBanner(
            id = bannerCounter++,
            bookId = book.id,
            bookTitle = suggestion.title,
            previousBookId = book.id,
            packageName = suggestion.packageName,
            normalizedTitle = BookTitleNormalizer.normalize(suggestion.title),
            isRename = true,
            note = if (suggestion.duplicate) "Another saved book has this name. Books were not merged." else null,
        )
        renameUndo = RenameUndo(banner.id, book.id, book.title, suggestion.title, before, store.all(), previousLink, dismissed)
        _banner.value = banner
        return true
    }

    fun undoRename(banner: BookChangeBanner): Boolean {
        val undo = renameUndo ?: return false
        if (!banner.isRename || undo.bannerId != banner.id) return false
        renameUndo = null
        if (_banner.value?.id == banner.id) _banner.value = null
        val profiles = books.current().profiles
        val book = profiles.firstOrNull { it.id == undo.bookId }
        store.revertChanges(undo.before, undo.after, profiles.map { it.id }.toSet())
        if (book != null) {
            if (book.title == undo.newTitle) books.rename(book.id, undo.oldTitle)
            val previous = undo.previousLink
            if (previous == null) detector.forgetBook(book.id)
            else detector.rememberLink(book.id, previous.first, previous.second)
            if (undo.dismissedPrompt != null && _prompt.value == null && books.activeProfile()?.id == book.id) {
                _prompt.value = undo.dismissedPrompt
            }
        }
        return true
    }

    fun dismissBanner() {
        _banner.value = null
    }

    fun currentBanner(): BookChangeBanner? = _banner.value

    fun currentPrompt(): BookChangePrompt? = _prompt.value

    /** Prompt answered by switching to [bookId] (candidate or chosen from the picker). */
    fun onPromptSwitched(bookId: String, packageName: String?, title: String?) {
        _prompt.value = null
        rememberMapping(bookId, packageName, title)
        detector.rememberLink(bookId, packageName, title)
    }

    /** Prompt answered with "New book"; [bookId] is the newly created active book. */
    fun onPromptNewBook(bookId: String, packageName: String?, title: String?) {
        _prompt.value = null
        rememberMapping(bookId, packageName, title)
        detector.rememberLink(bookId, packageName, title)
    }

    fun onKeepCurrent() {
        val prompt = _prompt.value ?: return
        _prompt.value = null
        detector.onKeepCurrent(prompt)
    }

    fun onPromptTimeout(promptId: Long) {
        val prompt = _prompt.value ?: return
        if (prompt.id != promptId) return
        _prompt.value = null
        detector.onPromptTimeout(prompt)
    }

    fun onUndoAutoSwitch(banner: BookChangeBanner) {
        _banner.value = null
        detector.onUndoAutoSwitch(banner.packageName, banner.normalizedTitle)
        banner.previousBookId?.let { previous ->
            detector.rememberLink(previous, banner.packageName, banner.normalizedTitle)
        }
    }

    /**
     * The active book changed (overlay picker, Books screen, prompt, auto-switch).
     * A manual switch records the current app + title for the newly active book.
     */
    fun onActiveBookChanged(packageName: String?, title: String?, recordMapping: Boolean) {
        val active = books.activeProfile()
        val id = active?.id
        if (id == lastObservedActiveId) return
        lastObservedActiveId = id
        detector.onActiveBookChanged()
        if (id != null) {
            if (recordMapping && store.put(packageName, title, id)) {
                detector.rememberLink(id, packageName, title)
            } else {
                val latest = store.latestFor(id)
                if (latest != null) {
                    detector.rememberLink(id, latest.packageName, latest.displayTitle.ifBlank { latest.normalizedTitle })
                } else {
                    detector.rememberLink(id, packageName, title)
                }
            }
        }
        // A prompt about the previous book is stale once the user switched manually.
        if (recordMapping) _prompt.value = null
    }

    fun noteAutoSwitchTarget(bookId: String) {
        lastObservedActiveId = bookId
    }

    private fun rememberMapping(bookId: String, packageName: String?, title: String?) {
        store.put(packageName, title, bookId)
    }

    fun onProfilesChanged() {
        store.retainProfiles(books.current().profiles.map { it.id }.toSet())
        val prompt = _prompt.value
        if (prompt != null) {
            val ids = books.current().profiles.map { it.id }.toSet()
            _prompt.value = prompt.copy(candidateIds = prompt.candidateIds.filter { it in ids })
        }
    }
}
