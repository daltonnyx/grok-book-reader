package com.grokbookreader.app.playback

import android.content.Context
import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.auth.AuthSession
import com.grokbookreader.app.cache.BookPageCachePolicy
import com.grokbookreader.app.cache.BookPageCacheUse
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicSpeakers
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.comic.ComicTranslationResult
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.SettingsRepository
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.errors.ErrorLogRepository
import com.grokbookreader.app.errors.ErrorLogSource
import com.grokbookreader.app.network.GrokApiException
import com.grokbookreader.app.auth.XaiAuthException
import com.grokbookreader.app.memory.BookMemoryJson
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookMemoryUpdate
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.GlossaryRewritePrompt
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.translation.ReadingContext
import com.grokbookreader.app.translation.TextChunker
import com.grokbookreader.app.memory.RelationshipRules
import com.grokbookreader.app.translation.CodeSpeechGuard
import com.grokbookreader.app.translation.LanguageMismatchCheck
import com.grokbookreader.app.translation.InlineCode
import com.grokbookreader.app.translation.UnspeakableBlockDetector
import com.grokbookreader.app.usage.UsageStatsRepository
import com.grokbookreader.app.util.LanguageCatalog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

class ReaderEngine(
    context: Context,
    private val settingsRepository: SettingsRepository,
    private val api: GrokApiClient,
    private val authSession: AuthSession,
    private val bookMemoryRepository: BookMemoryRepository,
    private val usageStatsRepository: UsageStatsRepository,
    private val bookPageStore: BookPageStore,
    private val errorLogRepository: ErrorLogRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /**
     * App-level scope for background book-memory extraction. It is never cancelled when the
     * overlay closes or reading stops, so the last page's glossary/character update can finish.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val bookMemoryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val foregroundInFlight = java.util.concurrent.atomic.AtomicInteger(0)
    private val metadataBatcher = com.grokbookreader.app.memory.BackgroundMetadataBatcher {
        settingsRepository.current().backgroundBatchSize
    }
    private val player = ChunkedTtsPlayer(context, scope)
    private val _state = MutableStateFlow(ReaderUiState())
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var lastOriginalText: String = ""
    private var readingContext: ReadingContext = ReadingContext()
    /** v60: latest scene per book, persisted next to the comic rolling context. */
    private val sceneStore = com.grokbookreader.app.translation.SceneStore(
        java.io.File(context.filesDir, com.grokbookreader.app.comic.ComicStampCache.ROOT_DIR_NAME),
    )
    /** v72: per-book character/relationship graph persisted next to scene.json. */
    private val characterGraphStore = com.grokbookreader.app.memory.CharacterGraphStore(
        java.io.File(context.filesDir, com.grokbookreader.app.comic.ComicStampCache.ROOT_DIR_NAME),
    )
    @Volatile
    private var sceneChapterBreak = false

    private fun sceneBookId(id: String? = bookMemoryRepository.activeProfile()?.id): String = id ?: "none"

    /** v60: a chapter transition / non-content screen was seen; the next page starts without the old scene. */
    fun noteSceneChapterTransition() {
        flushBackgroundMetadata(bookMemoryRepository.activeProfile()?.id)
        sceneChapterBreak = true
    }

    private fun publishScene(bookId: String?) {
        val label = if (settingsRepository.current().useSceneContext) sceneStore.current(sceneBookId(bookId))?.label().orEmpty() else ""
        _state.update { it.copy(sceneLabel = label) }
    }

    private fun sceneLineFor(bookId: String?, targetLanguage: String, enabled: Boolean): String {
        if (!enabled) return ""
        if (sceneChapterBreak) return ""
        return com.grokbookreader.app.translation.SceneContext.promptLine(sceneStore.current(sceneBookId(bookId)), targetLanguage)
    }

    private fun recordScene(bookId: String?, parsed: com.grokbookreader.app.translation.SceneContext?, enabled: Boolean, chapterChanged: Boolean = false) {
        val id = sceneBookId(bookId)
        if (chapterChanged) {
            sceneStore.reset(id)
            sceneChapterBreak = true
        } else if (enabled) {
            val broke = sceneChapterBreak
            sceneChapterBreak = false
            sceneStore.update(id, parsed, chapterChanged = broke)
        }
        publishScene(bookId)
    }
    private var carryOver = CarryOverSession()
    private var sessionJobActive = false
    private var sessionOpen = false
    private var pendingEndOfBookFlush = false
    private var lastComicSource: String = ""

    var onPlaybackFinished: (() -> Unit)? = null
    var onPlaybackChunkStarted: ((index: Int, total: Int, durationMs: Long) -> Unit)? = null
    var onPlaybackChunkProgress: ((index: Int, positionMs: Long, durationMs: Long) -> Unit)? = null
    var onPlaybackChunkFinished: ((index: Int, total: Int) -> Unit)? = null
    var onPlaybackFailed: (() -> Unit)? = null
    var onSessionInterrupted: (() -> Unit)? = null
    var voices: List<VoiceInfo> = VoiceInfo.FALLBACK
        private set

    init {
        scheduleCopiedGlossaryRepairOnLoad()
        player.onChunkStarted = { index, total, durationMs ->
            _state.update {
                it.copy(
                    phase = ReaderPhase.PLAYING,
                    status = if (it.status.contains("(cached)")) {
                        "Speaking ${index + 1} of $total (cached)"
                    } else {
                        "Speaking ${index + 1} of $total"
                    },
                    error = null,
                )
            }
            onPlaybackChunkStarted?.invoke(index, total, durationMs)
        }
        player.onChunkProgress = { index, positionMs, durationMs ->
            onPlaybackChunkProgress?.invoke(index, positionMs, durationMs)
        }
        player.onChunkFinished = { index, total ->
            onPlaybackChunkFinished?.invoke(index, total)
        }
        player.onFinished = {
            _state.update {
                it.copy(phase = ReaderPhase.IDLE, status = "Finished page")
            }
            sessionJobActive = false
            onPlaybackFinished?.invoke()
        }
        player.onError = { message ->
            recordFailure(
                source = ErrorLogSource.CAPTURE_PLAYBACK,
                message = message,
                rawBody = message,
            )
            _state.update {
                it.copy(phase = ReaderPhase.ERROR, status = message, error = message)
            }
            sessionJobActive = false
            onPlaybackFailed?.invoke()
        }
    }

    fun setOverlayRunning(running: Boolean) {
        _state.update { it.copy(overlayRunning = running) }
    }

    fun setCaptureReady(ready: Boolean) {
        _state.update { it.copy(captureReady = ready) }
    }

    fun setAutoNext(enabled: Boolean) {
        val watching = isWatchingForNextPage()
        settingsRepository.update { it.copy(autoTurnPage = enabled) }
        _state.update { it.copy(autoNext = enabled) }
        if (enabled && watching) {
            stopWatchingForNextPage(
                status = "Auto-next is on. Tap Read to continue.",
                clearCarryOver = false,
            )
            onSessionInterrupted?.invoke()
            return
        }
        if (!enabled && !watching) {
            if (!settingsRepository.current().detectManualPageTurn) {
                carryOver = carryOver.clearCarryOver()
                pendingEndOfBookFlush = false
            }
            onSessionInterrupted?.invoke()
        }
    }

    fun toggleCard() {
        _state.update { it.copy(showCard = !it.showCard) }
    }

    fun setShowCard(show: Boolean) {
        _state.update { it.copy(showCard = show) }
    }

    fun remainingPlaybackMs(): Long = player.remainingPlaybackMs()

    fun isFinalChunkPlaying(): Boolean = player.isFinalChunkPlaying()

    fun lastPageText(): String = lastOriginalText

    fun lastRawCapturedPage(): String = carryOver.lastRawCapturedPage

    fun pendingCarryOverFragment(): String = carryOver.pendingCarryOverFragment

    fun pendingUnspeakableBlock(): String = carryOver.pendingUnspeakableBlock

    fun carryOverSnapshot(): CarryOverSession = carryOver

    fun hasPendingUnspeakableBlock(): Boolean = carryOver.pendingUnspeakableBlock.isNotBlank()

    fun unspeakablePlanFlags(): UnspeakablePlanFlags {
        val settings = settingsRepository.current()
        val autoNext = settings.autoTurnPage || _state.value.autoNext
        val canContinue = autoNext || settings.detectManualPageTurn
        return UnspeakablePlanFlags(
            summarize = settings.summarizeUnspeakableBlocks,
            deferUnspeakable = settings.summarizeUnspeakableBlocks && canContinue,
            autoAdvance = settings.summarizeUnspeakableBlocks && autoNext,
            deferTrailingSentence = ManualPageTurnDetector.shouldDeferTrailingSentence(
                autoNext = autoNext,
                detectManualPageTurn = settings.detectManualPageTurn,
            ),
        )
    }

    fun consumeEndOfBookFlush(): Boolean {
        val pending = pendingEndOfBookFlush
        pendingEndOfBookFlush = false
        return pending
    }

    fun hasPendingEndOfBookFlush(): Boolean = pendingEndOfBookFlush

    fun isSameAsLastPage(raw: String): Boolean =
        carryOver.lastRawCapturedPage.isNotBlank() &&
            com.grokbookreader.app.capture.PageOverlapDeduper.analyze(carryOver.lastRawCapturedPage, raw).identical

    fun refreshVoices() {
        if (!authSession.isConfigured()) {
            voices = VoiceInfo.FALLBACK
            return
        }
        scope.launch {
            voices = withContext(Dispatchers.IO) {
                runCatching { api.listAllVoices(authSession.getValidAccessToken()) }
                    .getOrDefault(VoiceInfo.FALLBACK)
            }
        }
    }

    suspend fun testConnection(): String {
        if (!authSession.isConfigured()) {
            return if (authSession.mode() == AuthMode.OAUTH) {
                "Sign in with Grok OAuth first."
            } else {
                "Enter an xAI API key first."
            }
        }
        return try {
            withContext(Dispatchers.IO) {
            val settings = settingsRepository.current()
            val token = authSession.getValidAccessToken()
            val report = api.testConnection(
                token = token,
                authMode = settings.authMode,
                model = settings.translationModel,
                targetLanguage = settings.targetLanguage,
                voiceId = settings.effectiveVoiceId(),
                ttsLanguage = LanguageCatalog.ttsLanguageFor(settings.targetLanguage),
            )
            report.checks.filterNot { it.ok }.forEach { check ->
                recordFailure(
                    source = ErrorLogSource.AUTH,
                    message = "${check.name} failed: ${check.detail}",
                    endpoint = check.endpoint,
                    httpStatus = check.statusCode,
                    rawBody = check.rawBody.ifBlank { check.detail },
                )
            }
            report.summary()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordException(ErrorLogSource.AUTH, error)
            throw error
        }
    }

    suspend fun rewriteSelected(
        profile: BookProfile,
        glossary: List<GlossaryEntry>,
        characters: List<CharacterNote>,
        instruction: String,
    ): BookMemoryUpdate {
        val cleanInstruction = instruction.trim()
        if (cleanInstruction.isBlank()) {
            throw IllegalArgumentException("Enter a rewrite instruction.")
        }
        if (glossary.isEmpty() && characters.isEmpty()) {
            throw IllegalArgumentException("Select at least one term or character.")
        }
        if (!authSession.isConfigured()) {
            val message = if (authSession.mode() == AuthMode.OAUTH) {
                "Sign in with Grok OAuth first."
            } else {
                "Enter an xAI API key first."
            }
            recordFailure(ErrorLogSource.GLOSSARY_REWRITE, message, rawBody = message)
            throw IllegalStateException(message)
        }
        val settings = settingsRepository.current()
        return try {
            withContext(Dispatchers.IO) {
            val result = api.extractBookMemory(
                token = authSession.getValidAccessToken(),
                model = settings.translationModel,
                systemPrompt = GlossaryRewritePrompt.systemPrompt(settings.targetLanguage),
                userPrompt = GlossaryRewritePrompt.userPrompt(
                    profile = profile,
                    glossary = glossary,
                    characters = characters,
                    instruction = cleanInstruction,
                    targetLanguage = settings.targetLanguage,
                ),
            )
            usageStatsRepository.recordMemory(
                bookProfileId = profile.id,
                bookTitle = profile.title,
                model = result.model,
                usage = result.usage,
            )
            BookMemoryJson.parseUpdate(result.text)
                ?: throw IllegalStateException("Grok returned an unreadable rewrite.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordException(ErrorLogSource.GLOSSARY_REWRITE, error)
            throw error
        }
    }

    suspend fun previewVoice(): String {
        val settings = settingsRepository.current()
        if (!authSession.isConfigured()) {
            return if (settings.authMode == AuthMode.OAUTH) {
                "Sign in with Grok OAuth first."
            } else {
                "Enter an xAI API key first."
            }
        }
        val sample = if (settings.targetLanguage.startsWith("vi")) {
            "Xin chào. Đây là giọng đọc của Grok Book Reader."
        } else {
            "Hello. This is a Grok Book Reader voice preview."
        }
        return try {
            speakTranslated(sample, original = sample, rememberPage = false)
            "Playing voice preview."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordException(classifyReaderFailure(error), error)
            throw error
        }
    }

    fun readManualText(text: String) {
        scope.launch { translateAndSpeak(text, rememberPage = false, countAsPage = true) }
    }

    fun prepareIncomingPage(raw: String, continuation: Boolean): PreparedPage {
        val flags = unspeakablePlanFlags()
        return if (continuation) {
            carryOver.prepareContinuation(
                raw = raw,
                summarizeUnspeakable = flags.summarize,
                deferUnspeakable = flags.deferUnspeakable,
                autoAdvanceUnspeakable = flags.autoAdvance,
                deferTrailingSentence = flags.deferTrailingSentence,
            )
        } else {
            carryOver.clear().prepareManualRead(
                raw = raw,
                deferTrailingSentence = flags.deferTrailingSentence,
                summarizeUnspeakable = flags.summarize,
                deferUnspeakable = flags.deferUnspeakable,
                autoAdvanceUnspeakable = flags.autoAdvance,
            )
        }
    }

    suspend fun translateAndSpeak(
        original: String,
        rememberPage: Boolean,
        continuation: Boolean = false,
        countAsPage: Boolean = rememberPage,
    ): PageSpeakResult {
        val bookIdAtStart = bookMemoryRepository.activeProfile()?.id
        val settings = settingsRepository.current()
        val carriedBefore = carryOver.pendingCarryOverFragment
        val prepared = if (rememberPage) {
            prepareIncomingPage(original, continuation)
        } else {
            carryOver.clear().prepareManualRead(
                raw = original,
                deferTrailingSentence = false,
                summarizeUnspeakable = settings.summarizeUnspeakableBlocks,
                deferUnspeakable = false,
                autoAdvanceUnspeakable = false,
            )
        }
        if (rememberPage && !prepared.flushCarryOver) {
            carryOver = prepared.session
        }
        if (prepared.endOfBook && !prepared.flushCarryOver) {
            fail("This page matches the previous page, so reading stopped.")
            return PageSpeakResult.FAILED
        }
        if (prepared.flushCarryOver) {
            carryOver = carryOver.clearCarryOver()
        }
        if (prepared.needsMorePages || prepared.waitForNextPage) {
            sessionJobActive = prepared.waitForNextPage
            _state.update {
                it.copy(
                    phase = if (prepared.waitForNextPage) {
                        ReaderPhase.WATCHING_FOR_NEXT_PAGE
                    } else {
                        ReaderPhase.CAPTURING
                    },
                    status = if (prepared.waitForNextPage) {
                        "Captured code continuation — waiting for next page..."
                    } else {
                        "Capturing multi-page code..."
                    },
                    error = null,
                )
            }
            return if (prepared.waitForNextPage) {
                PageSpeakResult.WAITING_FOR_NEXT_PAGE
            } else {
                PageSpeakResult.HELD_FOR_MORE_PAGES
            }
        }
        val incoming = prepared.speakText
        if (incoming.isBlank()) {
            fail("No readable text was found on this page.")
            return PageSpeakResult.FAILED
        }
        val liveCarryRatio = if (continuation && carriedBefore.isNotBlank()) {
            CarryOverSplit.ratio(carriedBefore, incoming)
        } else {
            0f
        }
        pendingEndOfBookFlush = prepared.flushCarryOver
        if (!sessionOpen) {
            readingContext = ReadingContext()
            sessionOpen = true
        }

        sessionJobActive = true
        _state.update {
            it.copy(
                phase = ReaderPhase.TRANSLATING,
                status = if (retranslationStatus) "Retranslating…" else "Translating with Grok…",
                originalText = incoming,
                translatedText = "",
                error = null,
            )
        }

        return try {
            retranslationStatus = false
            val forceFresh = RetranslateRequest.consume()
            if (forceFresh) {
                invalidateBookTranslationCache(listOf(original, incoming), settings.targetLanguage)
            }
            val resolved = resolveSpeech(
                incoming,
                isolateFirstSentence = false,
                carryOverSplitRatio = liveCarryRatio,
                forceFresh = forceFresh,
            )
            if (resolved.translatedFromCache) showCachedGlossaryDebug(incoming)
            if (rememberPage) {
                rememberSpokenPage(incoming, resolved.translated)
            }
            if (!resolved.translatedFromCache) {
                scheduleBookMemoryUpdate(UnspeakableBlockDetector.textForBookMemory(incoming), resolved.translated, bookIdAtStart)
            }
            if (countAsPage) recordPageRead()
            notifyPageTranslated(incoming, resolved.translated)
            speakResolved(resolved, incoming)
            PageSpeakResult.SPOKEN
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordException(classifyReaderFailure(error), error)
            fail(error.message ?: "Translation failed.", record = false)
            PageSpeakResult.FAILED
        }
    }

    suspend fun prefetchPage(
        original: String,
        returnedToPreviousPage: Boolean = false,
    ): PrefetchedPage? = try {
        prefetchPageUnchecked(original, returnedToPreviousPage)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        recordException(classifyReaderFailure(error), error)
        null
    }

    private suspend fun prefetchPageUnchecked(
        original: String,
        returnedToPreviousPage: Boolean,
    ): PrefetchedPage? {
        val bookIdAtStart = bookMemoryRepository.activeProfile()?.id
        val carriedFragment = carryOver.pendingCarryOverFragment
        val hasCarriedOverSentence = carriedFragment.isNotBlank()
        val carryOverSplitRatio = if (hasCarriedOverSentence) {
            CarryOverSplit.ratio(carriedFragment, carryOver.continuationSource(original))
        } else {
            0f
        }
        val flags = unspeakablePlanFlags()
        val prepared = carryOver.prepareContinuation(
            raw = original,
            summarizeUnspeakable = flags.summarize,
            deferUnspeakable = flags.deferUnspeakable,
            autoAdvanceUnspeakable = flags.autoAdvance,
            deferTrailingSentence = flags.deferTrailingSentence,
        )
        if (prepared.endOfBook) {
            pendingEndOfBookFlush = prepared.flushCarryOver
            return null
        }
        if (prepared.needsMorePages || prepared.waitForNextPage || prepared.speakText.isBlank()) {
            return null
        }
        val incoming = prepared.speakText
        if (incoming.isBlank()) return null
        val resolved = resolveSpeech(
            incoming = incoming,
            isolateFirstSentence = hasCarriedOverSentence && returnedToPreviousPage,
            carryOverSplitRatio = carryOverSplitRatio,
        )
        if (!resolved.translatedFromCache) {
            scheduleBookMemoryUpdate(UnspeakableBlockDetector.textForBookMemory(incoming), resolved.translated, bookIdAtStart)
        }
        val translated = resolved.translated
        val chunks = resolved.chunks
        val audio = resolved.audio
        if (chunks.isEmpty()) return null
        return PrefetchedPage(
            originalText = incoming,
            translatedText = translated,
            chunks = chunks,
            audio = audio,
            rawCapturedPage = prepared.session.lastRawCapturedPage,
            deferredFragment = prepared.session.pendingCarryOverFragment,
            pendingUnspeakableBlock = prepared.session.pendingUnspeakableBlock,
            unspeakableSpanPages = prepared.session.unspeakableSpanPages,
            returnedToPreviousPage = returnedToPreviousPage,
            hasCarriedOverSentence = hasCarriedOverSentence,
            carryOverSplitRatio = carryOverSplitRatio,
            fromCache = resolved.fromCache,
        )
    }

    suspend fun flushCarryOver(): Boolean {
        val block = carryOver.pendingUnspeakableBlock
        val fragment = carryOver.pendingCarryOverFragment
        if (block.isBlank() && fragment.isBlank()) return false
        carryOver = carryOver.clearCarryOver()
        pendingEndOfBookFlush = false
        val speak = buildString {
            if (block.isNotBlank()) append(UnspeakableBlockDetector.wrapCompleteBlock(block))
            if (fragment.isNotBlank()) {
                if (isNotEmpty()) append("\n\n")
                append(fragment)
            }
        }
        return translateAndSpeak(speak, rememberPage = false) == PageSpeakResult.SPOKEN
    }

    suspend fun flushPendingUnspeakableNow(): PageSpeakResult {
        val prepared = carryOver.flushPendingUnspeakable()
        if (prepared.speakText.isBlank()) return PageSpeakResult.FAILED
        carryOver = prepared.session
        return speakAlreadyPrepared(prepared.speakText)
    }

    fun previewContinuation(session: CarryOverSession, raw: String): PreparedPage {
        val flags = unspeakablePlanFlags()
        return session.prepareContinuation(
            raw = raw,
            summarizeUnspeakable = flags.summarize,
            deferUnspeakable = flags.deferUnspeakable,
            autoAdvanceUnspeakable = flags.autoAdvance,
            deferTrailingSentence = flags.deferTrailingSentence,
        )
    }

    suspend fun prefetchPrepared(
        prepared: PreparedPage,
        returnedToPreviousPage: Boolean,
    ): PrefetchedPage? {
        val bookIdAtStart = bookMemoryRepository.activeProfile()?.id
        if (prepared.endOfBook) {
            pendingEndOfBookFlush = prepared.flushCarryOver
            return null
        }
        val incoming = prepared.speakText
        if (incoming.isBlank()) return null
        val carriedFragment = prepared.session.pendingCarryOverFragment
        val hasCarriedOverSentence = carriedFragment.isNotBlank() &&
            prepared.session.pendingUnspeakableBlock.isBlank() &&
            !UnspeakableBlockDetector.containsMarkedBlock(incoming)
        val resolved = try {
            resolveSpeech(
                incoming = incoming,
                isolateFirstSentence = hasCarriedOverSentence && returnedToPreviousPage,
                carryOverSplitRatio = 0f,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordException(classifyReaderFailure(error), error)
            return null
        }
        if (!resolved.translatedFromCache) {
            scheduleBookMemoryUpdate(UnspeakableBlockDetector.textForBookMemory(incoming), resolved.translated, bookIdAtStart)
        }
        val translated = resolved.translated
        val chunks = resolved.chunks
        val audio = resolved.audio
        if (chunks.isEmpty()) return null
        return PrefetchedPage(
            originalText = incoming,
            translatedText = translated,
            chunks = chunks,
            audio = audio,
            rawCapturedPage = prepared.session.lastRawCapturedPage,
            deferredFragment = prepared.session.pendingCarryOverFragment,
            pendingUnspeakableBlock = prepared.session.pendingUnspeakableBlock,
            unspeakableSpanPages = prepared.session.unspeakableSpanPages,
            returnedToPreviousPage = returnedToPreviousPage,
            hasCarriedOverSentence = hasCarriedOverSentence && returnedToPreviousPage,
            carryOverSplitRatio = 0f,
            fromCache = resolved.fromCache,
        )
    }

    private suspend fun speakAlreadyPrepared(incoming: String): PageSpeakResult {
        val bookIdAtStart = bookMemoryRepository.activeProfile()?.id
        sessionJobActive = true
        if (!sessionOpen) {
            sessionOpen = true
        }
        _state.update {
            it.copy(
                phase = ReaderPhase.TRANSLATING,
                status = "Translating with Grok…",
                originalText = incoming,
                translatedText = "",
                error = null,
            )
        }
        return try {
            val resolved = resolveSpeech(incoming, isolateFirstSentence = false, carryOverSplitRatio = 0f)
            rememberSpokenPage(incoming, resolved.translated)
            if (!resolved.translatedFromCache) {
                scheduleBookMemoryUpdate(UnspeakableBlockDetector.textForBookMemory(incoming), resolved.translated, bookIdAtStart)
            }
            recordPageRead()
            notifyPageTranslated(incoming, resolved.translated)
            speakResolved(resolved, incoming)
            PageSpeakResult.SPOKEN
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordException(classifyReaderFailure(error), error)
            fail(error.message ?: "Translation failed.", record = false)
            PageSpeakResult.FAILED
        }
    }

    fun playPrefetched(page: PrefetchedPage) {
        val prefetchedDebug = prefetchGlossaryDebug[page.originalText]
        if (prefetchedDebug != null) {
            _debugGlossary.value = prefetchedDebug
        } else {
            showCachedGlossaryDebug(page.originalText)
        }
        carryOver = CarryOverSession(
            lastRawCapturedPage = page.rawCapturedPage.ifBlank { page.originalText },
            pendingCarryOverFragment = page.deferredFragment,
            pendingUnspeakableBlock = page.pendingUnspeakableBlock,
            unspeakableSpanPages = page.unspeakableSpanPages,
        )
        rememberSpokenPage(page.originalText, page.translatedText)
        notifyPageTranslated(page.originalText, page.translatedText)
        sessionJobActive = true
        sessionOpen = true
        _state.update {
            it.copy(
                phase = ReaderPhase.SYNTHESIZING,
                status = if (page.fromCache) "Playing next page (cached)" else "Playing next page…",
                originalText = page.originalText,
                translatedText = page.translatedText,
                error = null,
            )
        }
        val settings = settingsRepository.current()
        recordPageRead()
        val playable = TextChunker.retainPlayableAudio(page.chunks, page.audio)
        if (playable.second.isEmpty()) {
            fail("Grok TTS returned empty audio.")
            return
        }
        player.play(
            chunks = playable.first,
            preparedAudio = playable.second,
            speed = settings.speechSpeed,
            synthesize = { chunk -> synthesizeChunk(chunk) },
        )
    }

    fun pauseOrResume() {
        when {
            player.isPlaying -> pause()
            player.isPaused || _state.value.phase == ReaderPhase.PAUSED -> resume()
        }
    }

    fun pause() {
        if (!player.isPlaying && _state.value.phase != ReaderPhase.PLAYING) return
        player.pause()
        _state.update { it.copy(phase = ReaderPhase.PAUSED, status = "Paused") }
    }

    fun resume() {
        if (!player.isPaused && _state.value.phase != ReaderPhase.PAUSED) return
        player.resume()
        _state.update { it.copy(phase = ReaderPhase.PLAYING, status = "Playing") }
    }

    fun isPlaybackPaused(): Boolean =
        player.isPaused || _state.value.phase == ReaderPhase.PAUSED

    fun markTranslationPaused() {
        if (player.isPlaying || _state.value.phase == ReaderPhase.PLAYING) {
            pause()
            return
        }
        sessionJobActive = false
        _state.update {
            it.copy(
                phase = if (it.phase == ReaderPhase.PAUSED) ReaderPhase.PAUSED else ReaderPhase.IDLE,
                status = "Paused",
                error = null,
            )
        }
    }

    private val _debugNameChanges = MutableStateFlow<List<String>>(emptyList())
    val debugNameChanges: StateFlow<List<String>> = _debugNameChanges.asStateFlow()

    private fun reviewNameGuards(
        source: String,
        before: String,
        after: String,
        names: List<com.grokbookreader.app.comic.ComicConsistency.KnownName>,
        enabled: Boolean,
        label: String,
        guardNotes: List<String>,
        changes: MutableList<String>,
    ): String {
        if (!enabled) return before
        if (before == after) return after
        val decision = com.grokbookreader.app.comic.ComicNameGuardPolicy.review(source, before, after, names)
        val step = guardNotes.joinToString("; ").ifBlank { "name guard" }
        if (!decision.accepted) {
            changes += label + ": " + step + " | " + before + " → " + after + " | " + decision.reason
            return before
        }
        changes += label + ": " + step + " | " + before + " → " + after
        return after
    }

    private fun stripModelNotes(text: String): String =
        com.grokbookreader.app.comic.ComicStampGeometry.stripAppendedNotes(text)

    private val _debugGlossary = MutableStateFlow<List<String>>(emptyList())
    val debugGlossary: StateFlow<List<String>> = _debugGlossary.asStateFlow()

    private val prefetchGlossaryDebug = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, List<String>>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean = size > 8
        },
    )

    @Volatile private var retranslationStatus = false

    fun isDebugOverlayEnabled(): Boolean = settingsRepository.current().debugOverlay

    fun showCachedGlossaryDebug(pageText: String) {
        if (!isDebugOverlayEnabled()) {
            _debugGlossary.value = emptyList()
            return
        }
        val matches = BookMemoryPrompt.matchTermsForPage(bookMemoryRepository.activeProfile(), pageText, settingsRepository.current().sourceLanguage, settingsRepository.current().targetLanguage)
        _debugGlossary.value = listOf("(cached translation; current glossary matches)") +
            BookMemoryPrompt.debugMandatoryGlossary(matches)
    }

    fun markRetranslating() {
        retranslationStatus = true
        _state.update {
            it.copy(
                phase = if (it.phase == ReaderPhase.IDLE) ReaderPhase.CAPTURING else it.phase,
                status = "Retranslating…",
                error = null,
            )
        }
    }

    fun clearRetranslationStatus() {
        retranslationStatus = false
    }

    fun stopSpeechForRetranslation() {
        player.stop()
        sessionJobActive = false
    }

    suspend fun invalidateBookTranslationCache(texts: List<String>, targetLanguage: String) {
        val bookId = BookPageStore.bucketId(bookMemoryRepository.activeProfile()?.id)
        withContext(Dispatchers.IO) {
            bookPageStore.invalidatePages(bookId, texts, targetLanguage)
        }
        texts.forEach { prefetchGlossaryDebug.remove(it) }
    }

    fun markComicCapturing() {
        sessionJobActive = true
        _state.update {
            it.copy(
                phase = ReaderPhase.CAPTURING,
                status = if (retranslationStatus) "Retranslating…" else "Reading comic bubbles…",
                error = null,
            )
        }
    }

    fun markComicTranslating(status: String = "Translating bubbles…") {
        val shown = if (retranslationStatus) "Retranslating…" else status
        retranslationStatus = false
        _state.update {
            it.copy(phase = ReaderPhase.TRANSLATING, status = shown, error = null)
        }
    }

    fun finishComic(original: String, translated: String, status: String) {
        if (original.isNotBlank()) notifyPageTranslated(original, translated)
        sessionJobActive = false
        lastComicSource = original
        _state.update {
            it.copy(
                phase = ReaderPhase.IDLE,
                status = status,
                originalText = original,
                translatedText = translated,
                error = null,
            )
        }
    }

    fun clearComicStatus(status: String = "Ready") {
        sessionJobActive = false
        _state.update {
            it.copy(phase = ReaderPhase.IDLE, status = status, error = null)
        }
    }

    /**
     * v54: comic memory prompt. Relationship pairs are chosen among the recent cast (speakers and
     * listeners of the last few pages, plus names in the OCR text) instead of names on the page,
     * and a cast list with appearance notes is added so Vision can name speakers.
     */
    internal fun comicBookMemory(
        profile: com.grokbookreader.app.memory.BookProfile?,
        pageText: String,
        comicContext: String?,
        recentCastPages: List<List<String>>,
        targetLanguage: String,
        maxMemoryPromptChars: Int,
    ): String {
        // v65: the system prompt is built from the whole book profile (all relationships), so it stays
        // byte-for-byte stable across pages and can be served from the provider's prompt cache.
        // The per-page recent cast is sent separately, near the end of the user prompt.
        val relationships = if (profile == null) emptyList() else RelationshipRules.prioritize(profile.relationships)
        val memory = BookMemoryPrompt.formatBookMemoryForPrompt(
            profile,
            targetLanguage,
            maxMemoryPromptChars,
            relationships = relationships,
            sourceLanguage = settingsRepository.current().sourceLanguage,
        )
        val guide = com.grokbookreader.app.comic.ComicConsistency.addressGuide(profile, relationships, targetLanguage)
        return listOf(memory, guide).filter { it.isNotBlank() }.joinToString("\n")
    }

    suspend fun translateComicBubbles(
        bubbles: List<ComicBubble>,
        imageDataUri: String?,
        previousContext: String? = null,
        recentCastPages: List<List<String>> = emptyList(),
        /** v65: called with bubble translations as streamed items complete (local bubble id -> translation). */
        onPartial: ((Map<Int, String>) -> Unit)? = null,
        /** v67: streamed progress (bubbles stamped so far). */
        onProgress: ((Int) -> Unit)? = null,
        timing: com.grokbookreader.app.comic.ComicPageTiming? = null,
        /** v74: the same toggle value used for the overlay's stamp cache key. */
        autoFixPronouns: Boolean? = null,
    ): ComicTranslationResult {
        val settings = settingsRepository.current()
        val bookIdAtStart = bookMemoryRepository.activeProfile()?.id
        requireAuth(settings.authMode)
        val pageText = bubbles.joinToString("\n") { it.sourceText }
        val target = currentStatsTarget()
        val comicContext = previousContext?.trim()?.ifBlank { null } ?: lastComicSource.ifBlank { null }
        val bookMemory = comicBookMemory(bookMemoryRepository.activeProfile(), pageText, comicContext, recentCastPages, settings.targetLanguage, settings.maxMemoryPromptChars)
        val sceneOn = settings.useSceneContext
        val sceneLine = sceneLineFor(bookIdAtStart, settings.targetLanguage, sceneOn)
        val activeGraph = bookMemoryRepository.activeProfile()?.let { characterGraphStore.getOrMigrate(it, settings.targetLanguage) }
        val comicSubgraph = activeGraph?.let {
            com.grokbookreader.app.memory.CharacterGraphPrompt.formatSubgraph(
                com.grokbookreader.app.memory.CharacterGraphPrompt.selectSubgraph(
                    it,
                    pageText,
                    recentCastPages.flatten().distinct(),
                ),
                includeAppearance = imageDataUri != null,
                sourceLanguage = settingsRepository.current().sourceLanguage,
                targetLanguage = settingsRepository.current().targetLanguage,
            )
        }.orEmpty()
        val pageMatches = BookMemoryPrompt.matchTermsForPage(bookMemoryRepository.activeProfile(), pageText, settings.sourceLanguage, settings.targetLanguage)
        val injected = BookMemoryPrompt.debugMandatoryGlossary(pageMatches)
        _debugGlossary.value = injected
        timing?.mandatoryGlossary = injected.joinToString("; ").ifBlank { "none" }
        android.util.Log.i("ComicTiming", "Mandatory glossary (" + injected.size + "): " + injected.joinToString("; ").ifBlank { "none" })
        val mandatory = listOf(
            BookMemoryPrompt.formatMandatoryGlossary(pageMatches),
            comicSubgraph,
        ).filter { it.isNotBlank() }.joinToString("\n\n")
        val recentCastText = ComicSpeakers.formatCast(
            bookMemoryRepository.activeProfile(),
            ComicSpeakers.recentCast(bookMemoryRepository.activeProfile(), recentCastPages, pageText),
        )
        val cacheKey = "comic-" + (bookIdAtStart ?: "none")
        return withContext(Dispatchers.IO) {
            ensurePageActive()
            var usedVision = !imageDataUri.isNullOrBlank()
            val streamParser = com.grokbookreader.app.comic.ComicStreamParser()
            var streamedChars = 0
            val partialSink: (String) -> Unit = { full ->
                // Each callback carries the whole content so far; feed only the new tail.
                if (full.length < streamedChars) streamedChars = 0
                val tail = full.substring(streamedChars)
                streamedChars = full.length
                val fresh = streamParser.append(tail)
                if (fresh.isNotEmpty() && onPartial != null && PageWork.current()?.isCancelled != true) {
                    val rawItems = fresh.mapNotNull { item ->
                        val translation = item.optString("t").ifBlank { item.optString("translation") }.trim()
                        if (translation.isEmpty()) null else com.grokbookreader.app.comic.ComicBubbleMatch.RawItem(
                            rawId = item.opt("id")?.toString()?.trim().orEmpty(),
                            translation = translation,
                            echo = item.optString("src").takeIf { it != "null" }.orEmpty().trim(),
                        )
                    }
                    val resolved = com.grokbookreader.app.comic.ComicBubbleMatch.resolveItems(bubbles, rawItems)
                    val partial = LinkedHashMap<Int, String>()
                    resolved.forEach { if (it.id >= 0 && it.id !in partial) partial[it.id] = it.translation }
                    if (partial.isNotEmpty()) runCatching { onPartial(partial) }
                    if (fresh.isNotEmpty()) runCatching { onProgress?.invoke(streamParser.completed.size) }
                }
            }
            foregroundInFlight.incrementAndGet()
            timing?.markRequestSent()
            val result = try {
                try {
                api.translateComicBubbles(
                    token = authSession.getValidAccessToken(),
                    model = settings.translationModel,
                    bubbles = bubbles,
                    sourceLanguage = settings.sourceLanguage,
                    targetLanguage = settings.targetLanguage,
                    previousContext = comicContext,
                    bookMemory = bookMemory,
                    mandatoryGlossary = mandatory,
                    imageDataUri = imageDataUri,
                    allowResponsesFallback = settings.authMode == AuthMode.OAUTH,
                    onAttemptFailed = { attempt -> recordException(ErrorLogSource.TRANSLATION, attempt) },
                    sceneContext = sceneOn,
                    sceneLine = sceneLine,
                    recentCast = recentCastText,
                    cacheKey = cacheKey,
                    stream = true,
                    onPartialText = partialSink,
                    onFirstByte = { timing?.markFirstByte() },
                    onStreamOutcome = { deltas, reason -> timing?.noteStreamOutcome(deltas, reason) },
                )
            } catch (error: GrokApiException) {
                ensurePageActive()
                val retryTextOnly = !imageDataUri.isNullOrBlank() &&
                    ComicTranslationPrompt.isVisionFailure(error.statusCode, error.message.orEmpty(), error.rawBody)
                if (!retryTextOnly) throw error
                recordException(ErrorLogSource.TRANSLATION, error)
                usedVision = false
                api.translateComicBubbles(
                    token = authSession.getValidAccessToken(),
                    model = settings.translationModel,
                    bubbles = bubbles,
                    sourceLanguage = settings.sourceLanguage,
                    targetLanguage = settings.targetLanguage,
                    previousContext = comicContext,
                    bookMemory = bookMemory,
                    mandatoryGlossary = mandatory,
                    imageDataUri = null,
                    allowResponsesFallback = settings.authMode == AuthMode.OAUTH,
                    onAttemptFailed = { attempt -> recordException(ErrorLogSource.TRANSLATION, attempt) },
                    sceneContext = sceneOn,
                    sceneLine = sceneLine,
                    recentCast = recentCastText,
                    cacheKey = cacheKey,
                    stream = true,
                    onPartialText = partialSink,
                    onFirstByte = { timing?.markFirstByte() },
                    onStreamOutcome = { deltas, reason -> timing?.noteStreamOutcome(deltas, reason) },
                )
                }
            } finally {
                foregroundInFlight.decrementAndGet()
            }
            usageStatsRepository.recordTranslation(
                bookProfileId = target.first,
                bookTitle = target.second,
                model = result.model,
                usage = result.usage,
            )
            ensurePageActive()
            val rawParsed = ComicTranslationPrompt.parseResult(result.text)
            val matchNotes = mutableListOf<String>()
            val matchItems = com.grokbookreader.app.comic.ComicBubbleMatch.resolveItems(
                bubbles,
                rawParsed.items.map {
                    com.grokbookreader.app.comic.ComicBubbleMatch.RawItem(it.rawId, it.translation, it.echo, it.speaker)
                },
                matchNotes,
            )
            val reconciled = com.grokbookreader.app.comic.ComicBubbleMatch.reconcile(bubbles, matchItems)
            val matched = reconciled.copy(notes = matchNotes + reconciled.notes)
            val parsed = rawParsed.copy(translations = matched.translations, speakers = matched.speakers)
            if (matched.notes.isNotEmpty()) commitPage {
                recordFailure(
                    source = ErrorLogSource.TRANSLATION,
                    message = "Comic bubble match (info): " + matched.notes.joinToString("; "),
                    endpoint = "comic bubble match",
                    rawBody = matched.notes.joinToString("\n"),
                )
            }
            val extras = if (usedVision) parsed.extraBubbles else emptyList()
            if (parsed.nonComicScreen) {
                // Not a comic page (chapter transition, comments, ad, library): no stamps, no memory update.
                commitPage { recordScene(bookIdAtStart, null, sceneOn, chapterChanged = true) }
                return@withContext ComicTranslationResult(translations = emptyMap(), extraBubbles = emptyList(), nonComicScreen = true)
            }
            if (parsed.translations.isEmpty() && extras.isEmpty()) {
                throw GrokApiException("Grok did not return comic bubble translations.", null, result.text, "comic")
            }
            val brokeBefore = commitPage {
                val before = sceneChapterBreak
                recordScene(bookIdAtStart, parsed.scene, sceneOn)
                before
            }
            // Scene used for this page's local fixes: the page's own scene, else the carried one (unless a chapter broke).
            val sceneForFix = if (!sceneOn) null else parsed.scene ?: if (brokeBefore) null else sceneStore.current(sceneBookId(bookIdAtStart))
            val intimateScene = sceneForFix?.intimate == true
            val profileNow = bookMemoryRepository.activeProfile()
            val knownNames = com.grokbookreader.app.comic.ComicConsistency.knownNames(profileNow, settings.sourceLanguage, settings.targetLanguage)
            val notes = mutableListOf<String>()
            val nameChanges = mutableListOf<String>()
            val fixedTranslations = LinkedHashMap<Int, String>()
            bubbles.forEach { bubble ->
                val raw = parsed.translations[bubble.id] ?: return@forEach
                val named0 = com.grokbookreader.app.comic.ComicConsistency.fixNames(bubble.sourceText, raw, knownNames)
                val guarded = com.grokbookreader.app.comic.ComicConsistency.guardSwappedNames(bubble.sourceText, named0.text, knownNames)
                val restored = com.grokbookreader.app.comic.ComicConsistency.restoreForeignNickname(
                    bubble.sourceText,
                    guarded.text,
                    knownNames,
                    com.grokbookreader.app.memory.CharacterNamePolicy.leakedNicknames(profileNow),
                    settings.targetLanguage,
                )
                val graphNamed = if (activeGraph != null) {
                    com.grokbookreader.app.memory.CharacterGraphGuard.guardNames(
                        source = bubble.sourceText,
                        translation = restored.text,
                        graph = activeGraph,
                        returnedNodeIds = parsed.bubbleNames[bubble.id].orEmpty(),
                        targetLanguage = settings.targetLanguage,
                    )
                } else null
                val afterNameText = graphNamed?.text ?: restored.text
                val reviewed = reviewNameGuards(
                    source = bubble.sourceText,
                    before = raw,
                    after = afterNameText,
                    names = knownNames,
                    enabled = settings.autoFixNames,
                    label = "bubble " + bubble.id,
                    guardNotes = named0.notes + guarded.notes + restored.notes + graphNamed?.notes.orEmpty(),
                    changes = nameChanges,
                )
                val named = restored.copy(
                    text = reviewed,
                    notes = named0.notes + guarded.notes + restored.notes + graphNamed?.notes.orEmpty(),
                )
                val speakerInfo = parsed.speakers[bubble.id]
                val pronounced = com.grokbookreader.app.comic.PronounAutoFix.apply(
                    enabled = autoFixPronouns ?: settings.autoFixPronouns,
                    translation = named.text,
                    speaker = speakerInfo?.speaker.orEmpty(),
                    listener = speakerInfo?.listener.orEmpty(),
                    confidence = speakerInfo?.confidence,
                    profile = profileNow,
                    graph = if (speakerInfo != null) activeGraph else null,
                    targetLanguage = settings.targetLanguage,
                    intimateScene = intimateScene,
                )
                notes += (named.notes + pronounced.notes).map { "bubble " + bubble.id + ": " + it }
                if (pronounced.text != named.text) {
                    nameChanges += "bubble " + bubble.id + ": pronoun " + named.text + " → " + pronounced.text
                }
                fixedTranslations[bubble.id] = stripModelNotes(pronounced.text)
            }
            val fixedExtras = extras.map { extra ->
                val named0 = com.grokbookreader.app.comic.ComicConsistency.fixNames(extra.source, extra.translation, knownNames)
                val guarded = com.grokbookreader.app.comic.ComicConsistency.guardSwappedNames(extra.source, named0.text, knownNames)
                val restored = com.grokbookreader.app.comic.ComicConsistency.restoreForeignNickname(
                    extra.source,
                    guarded.text,
                    knownNames,
                    com.grokbookreader.app.memory.CharacterNamePolicy.leakedNicknames(profileNow),
                    settings.targetLanguage,
                )
                val reviewedExtra = reviewNameGuards(
                    source = extra.source,
                    before = extra.translation,
                    after = restored.text,
                    names = knownNames,
                    enabled = settings.autoFixNames,
                    label = "extra",
                    guardNotes = named0.notes + guarded.notes + restored.notes,
                    changes = nameChanges,
                )
                val named = restored.copy(text = reviewedExtra, notes = named0.notes + guarded.notes + restored.notes)
                val pronounced = com.grokbookreader.app.comic.PronounAutoFix.apply(
                    enabled = autoFixPronouns ?: settings.autoFixPronouns,
                    translation = named.text,
                    speaker = extra.speaker,
                    listener = extra.listener,
                    confidence = extra.speakerConfidence,
                    profile = profileNow,
                    graph = null,
                    targetLanguage = settings.targetLanguage,
                    intimateScene = intimateScene,
                )
                notes += (named.notes + pronounced.notes).map { "extra: " + it }
                if (pronounced.text != named.text) {
                    nameChanges += "extra: pronoun " + named.text + " → " + pronounced.text
                }
                extra.copy(translation = stripModelNotes(pronounced.text))
            }
            _debugNameChanges.value = nameChanges.toList()
            if (nameChanges.isNotEmpty()) commitPage {
                recordFailure(
                    source = ErrorLogSource.TRANSLATION,
                    message = "Comic name/pronoun changes: " + nameChanges.joinToString("; "),
                    endpoint = "comic name guard",
                    rawBody = nameChanges.joinToString("\n"),
                )
            }
            if (notes.isNotEmpty()) commitPage {
                recordFailure(
                    source = ErrorLogSource.TRANSLATION,
                    message = "Comic consistency check: " + notes.joinToString("; "),
                    endpoint = "comic consistency",
                    rawBody = notes.joinToString("\n"),
                )
            }
            // v70: detect mixed-script leaks (e.g. CJK inside Vietnamese output) and repair those bubbles once.
            val leakedBubbles = bubbles.filter { b ->
                val t = fixedTranslations[b.id].orEmpty()
                t.isNotBlank() && LanguageMismatchCheck.hasScriptLeak(t, settings.targetLanguage)
            }
            if (leakedBubbles.isNotEmpty()) {
                var repairedCount = 0
                try {
                    val repairNote = "Strictly translate every word into " +
                        com.grokbookreader.app.util.LanguageCatalog.languageName(settings.targetLanguage) +
                        "; do not leave any Chinese, Japanese, or Korean characters."
                    val repairResult = api.translateComicBubbles(
                        token = authSession.getValidAccessToken(),
                        model = settings.translationModel,
                        bubbles = leakedBubbles,
                        sourceLanguage = settings.sourceLanguage,
                        targetLanguage = settings.targetLanguage,
                        previousContext = listOfNotNull(comicContext, repairNote).joinToString("\n"),
                        bookMemory = bookMemory,
                        mandatoryGlossary = mandatory,
                        imageDataUri = null,
                        allowResponsesFallback = settings.authMode == AuthMode.OAUTH,
                        sceneContext = false,
                        cacheKey = cacheKey,
                        stream = false,
                    )
                    usageStatsRepository.recordTranslation(
                        bookProfileId = target.first,
                        bookTitle = target.second,
                        model = repairResult.model,
                        usage = repairResult.usage,
                    )
                    val repairParsed = ComicTranslationPrompt.parseResult(repairResult.text)
                    val repairResolved = com.grokbookreader.app.comic.ComicBubbleMatch.resolveItems(
                        leakedBubbles,
                        repairParsed.items.map {
                            com.grokbookreader.app.comic.ComicBubbleMatch.RawItem(it.rawId, it.translation, it.echo, it.speaker)
                        },
                    )
                    val repairMatched = com.grokbookreader.app.comic.ComicBubbleMatch.reconcile(leakedBubbles, repairResolved)
                    leakedBubbles.forEach { b ->
                        val clean = repairMatched.translations[b.id]?.trim().orEmpty()
                        if (clean.isNotEmpty() && !LanguageMismatchCheck.hasScriptLeak(clean, settings.targetLanguage)) {
                            fixedTranslations[b.id] = clean
                            repairedCount++
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    recordException(ErrorLogSource.TRANSLATION, error)
                }
                commitPage {
                    recordFailure(
                        source = ErrorLogSource.TRANSLATION,
                        message = "Comic script-leak check: " + leakedBubbles.size + " bubble(s) had foreign script; repaired " + repairedCount,
                        endpoint = "comic script-leak check",
                        rawBody = leakedBubbles.joinToString("\n") { b -> "b" + b.id + ": " + fixedTranslations[b.id].orEmpty() },
                    )
                }
            }
            val checked = parsed.copy(translations = fixedTranslations, extraBubbles = fixedExtras)

            val translatedBubbles = bubbles.joinToString("\n") { bubble ->
                checked.translations[bubble.id] ?: bubble.sourceText
            }
            val translatedExtras = fixedExtras.joinToString("\n") { it.translation }
            val translated = listOf(translatedBubbles, translatedExtras).filter { it.isNotBlank() }.joinToString("\n")
            val source = listOf(pageText, extras.joinToString("\n") { it.source }).filter { it.isNotBlank() }.joinToString("\n")
            val out = checked
            commitPage {
                scheduleBookMemoryUpdate(source.ifBlank { pageText }, translated, bookIdAtStart)
                if (bookIdAtStart != null) {
                    runCatching {
                        val appearances = out.appearanceUpdates.map {
                            CharacterNote(name = it.name, targetName = it.name, addressStyle = "", appearance = it.appearance)
                        }
                        val pairs = buildList {
                            out.speakers.values.forEach { s ->
                                if (ComicSpeakers.decentConfidence(s.confidence)) add(s.speaker to s.listener)
                            }
                            extras.forEach { e ->
                                if (ComicSpeakers.decentConfidence(e.speakerConfidence)) add(e.speaker to e.listener)
                            }
                        }.filter { ComicSpeakers.isCharacter(it.first) && ComicSpeakers.isCharacter(it.second) }
                        bookMemoryRepository.applyComicObservations(bookIdAtStart, appearances, pairs)
                    }
                }
            }
            out
        }
    }

    fun stop() {
        player.stop()
        sessionJobActive = false
        sessionOpen = false
        pendingEndOfBookFlush = false
        resetPageMemory()
        lastComicSource = ""
        onSessionInterrupted?.invoke()
        _state.update {
            it.copy(phase = ReaderPhase.IDLE, status = "Stopped", error = null)
        }
    }

    fun beginWatchingForNextPage(
        status: String = if (carryOver.pendingUnspeakableBlock.isNotBlank()) {
            "Captured code continuation — waiting for next page..."
        } else {
            "Waiting for next page..."
        },
    ) {
        sessionJobActive = true
        _state.update {
            it.copy(
                phase = ReaderPhase.WATCHING_FOR_NEXT_PAGE,
                status = status,
                error = null,
            )
        }
    }

    fun markCapturingUnspeakable() {
        _state.update {
            it.copy(
                phase = ReaderPhase.CAPTURING,
                status = "Capturing multi-page code...",
                error = null,
            )
        }
    }

    fun clearReadingBuffers() {
        resetPageMemory()
        lastComicSource = ""
    }

    fun stopWatchingForNextPage(
        status: String = "Stopped waiting for the next page.",
        clearCarryOver: Boolean = true,
    ) {
        sessionJobActive = false
        if (clearCarryOver) {
            sessionOpen = false
            pendingEndOfBookFlush = false
            resetPageMemory()
        }
        _state.update {
            it.copy(phase = ReaderPhase.IDLE, status = status, error = null)
        }
    }

    fun isWatchingForNextPage(): Boolean =
        _state.value.phase == ReaderPhase.WATCHING_FOR_NEXT_PAGE

    fun resetPageMemory() {
        lastOriginalText = ""
        readingContext = ReadingContext()
        carryOver = CarryOverSession()
    }

    fun isBusy(): Boolean {
        val phase = _state.value.phase
        return sessionJobActive || phase == ReaderPhase.CAPTURING ||
            phase == ReaderPhase.TRANSLATING || phase == ReaderPhase.SYNTHESIZING ||
            phase == ReaderPhase.PLAYING || phase == ReaderPhase.PAUSED ||
            phase == ReaderPhase.WATCHING_FOR_NEXT_PAGE
    }

    fun markCapturing() {
        _state.update {
            it.copy(
                phase = ReaderPhase.CAPTURING,
                status = if (retranslationStatus) "Retranslating…" else "Reading the screen…",
                error = null,
            )
        }
    }

    fun fail(message: String, record: Boolean = true) {
        if (record) {
            recordFailure(ErrorLogSource.CAPTURE_PLAYBACK, message, rawBody = message)
        }
        sessionJobActive = false
        _state.update {
            it.copy(phase = ReaderPhase.ERROR, status = message, error = message)
        }
    }

    private suspend fun translatePage(pageText: String, recordSceneResult: Boolean = true): String {
        val settings = settingsRepository.current()
        val target = currentStatsTarget()
        val sceneOn = settings.useSceneContext && recordSceneResult
        val sceneBook = bookMemoryRepository.activeProfile()?.id
        return withContext(Dispatchers.IO) {
            val result = api.translate(
                token = authSession.getValidAccessToken(),
                model = settings.translationModel,
                onAttemptFailed = { attempt ->
                    recordException(ErrorLogSource.TRANSLATION, attempt)
                },
                pageText = pageText,
                sourceLanguage = settings.sourceLanguage,
                targetLanguage = settings.targetLanguage,
                previousContext = readingContext.previousOriginalTail.ifBlank { null },
                allowResponsesFallback = settings.authMode == AuthMode.OAUTH,
                readingContext = readingContext.takeUnless { it.isEmpty },
                bookMemory = BookMemoryPrompt.formatBookMemoryForPrompt(
                    bookMemoryRepository.activeProfile(),
                    settings.targetLanguage,
                    settings.maxMemoryPromptChars,
                    sourceLanguage = settings.sourceLanguage,
                    relationships = RelationshipRules.selectForPage(
                        bookMemoryRepository.activeProfile(),
                        pageText,
                        listOf(readingContext.previousOriginalTail, readingContext.previousTranslatedTail)
                            .filter { it.isNotBlank() }.joinToString("\n").ifBlank { null },
                    ),
                ),
                mandatoryGlossary = run {
                    val activeProfile = bookMemoryRepository.activeProfile()
                    val pageMatches = BookMemoryPrompt.matchTermsForPage(activeProfile, pageText, settingsRepository.current().sourceLanguage, settingsRepository.current().targetLanguage)
                    val injected = BookMemoryPrompt.debugMandatoryGlossary(pageMatches)
                    prefetchGlossaryDebug[pageText] = injected
                    if (recordSceneResult) {
                        _debugGlossary.value = injected
                        android.util.Log.i("BookTranslation", "Mandatory glossary (" + injected.size + "): " + injected.joinToString("; ").ifBlank { "none" })
                    }
                    val g = activeProfile?.let { characterGraphStore.getOrMigrate(it, settings.targetLanguage) }
                    val sub = g?.let {
                        com.grokbookreader.app.memory.CharacterGraphPrompt.formatSubgraph(
                            com.grokbookreader.app.memory.CharacterGraphPrompt.selectSubgraph(it, pageText),
                            includeAppearance = false,
                            sourceLanguage = settingsRepository.current().sourceLanguage,
                            targetLanguage = settingsRepository.current().targetLanguage,
                        )
                    }.orEmpty()
                    listOf(
                        BookMemoryPrompt.formatMandatoryGlossary(pageMatches),
                        sub,
                    ).filter { it.isNotBlank() }.joinToString("\n\n")
                },
                sceneContext = sceneOn,
                sceneLine = sceneLineFor(sceneBook, settings.targetLanguage, sceneOn),
            )
            usageStatsRepository.recordTranslation(
                bookProfileId = target.first,
                bookTitle = target.second,
                model = result.model,
                usage = result.usage,
            )
            commitPage { if (recordSceneResult) recordScene(sceneBook, result.scene, sceneOn) }
            val (strippedText, chunkMeta) = com.grokbookreader.app.memory.BookChunkMeta.parseAndStrip(result.text)
            val bookGraph = bookMemoryRepository.activeProfile()?.let { characterGraphStore.getOrMigrate(it, settings.targetLanguage) }
            if (bookGraph != null && settings.autoFixNames) {
                val guardedBook = com.grokbookreader.app.memory.CharacterGraphGuard.guardNames(
                    source = pageText,
                    translation = strippedText,
                    graph = bookGraph,
                    returnedNodeIds = chunkMeta.names,
                    targetLanguage = settings.targetLanguage,
                )
                val reviewedBook = com.grokbookreader.app.comic.ComicNameGuardPolicy.review(
                    source = pageText,
                    before = strippedText,
                    after = guardedBook.text,
                    names = com.grokbookreader.app.comic.ComicConsistency.knownNames(bookMemoryRepository.activeProfile(), settingsRepository.current().sourceLanguage, settingsRepository.current().targetLanguage),
                )
                if (reviewedBook.text != strippedText || !reviewedBook.accepted) {
                    val line = "book page: " + strippedText + " → " + reviewedBook.text +
                        (if (reviewedBook.accepted) "" else " (" + reviewedBook.reason + ")")
                    _debugNameChanges.value = listOf(line)
                    commitPage {
                        recordFailure(
                            source = ErrorLogSource.TRANSLATION,
                            message = "Book name guard: " + line,
                            endpoint = "book name guard",
                            rawBody = line,
                        )
                    }
                }
                reviewedBook.text
            } else {
                strippedText
            }
        }
    }

    /** v48: notified after each translated page (reading or comic) with source and translation. */
    @Volatile
    var onPageTranslated: ((source: String, translated: String) -> Unit)? = null

    private fun notifyPageTranslated(source: String, translated: String) {
        runCatching { onPageTranslated?.invoke(source, translated) }
    }

    /** v73: single unified low-priority, source-only background metadata & book-memory job (batched every N pages). */
    private fun scheduleBookMemoryUpdate(
        sourceText: String,
        translatedText: String,
        profileId: String? = bookMemoryRepository.activeProfile()?.id,
        isComic: Boolean = false,
    ) {
        val pid = profileId ?: return
        if (!authSession.isConfigured()) return
        val batch = metadataBatcher.enqueue(
            com.grokbookreader.app.memory.BackgroundPageEntry(
                bookId = pid,
                sourceText = sourceText,
                isComic = isComic,
            ),
        ) ?: return
        launchBackgroundBatch(batch)
    }

    private val copyRepairAttempted = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * v85: on book load, repair copied glossary terms of the active book with one batched call.
     * Also retried on the next background batch (see launchBackgroundBatch).
     */
    private fun scheduleCopiedGlossaryRepairOnLoad() {
        if (!authSession.isConfigured()) return
        val pid = bookMemoryRepository.activeProfile()?.id ?: return
        bookMemoryScope.launch {
            try {
                repairCopiedGlossary(pid)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordException(ErrorLogSource.BOOK_MEMORY, error)
            }
        }
    }

    /** v85: one batched, cheap call translating copied (untranslated) non-user glossary entries. */
    private suspend fun repairCopiedGlossary(profileId: String) {
        val profile = bookMemoryRepository.current().profiles.firstOrNull { it.id == profileId } ?: return
        val settings = settingsRepository.current()
        val candidates = com.grokbookreader.app.memory.GlossaryCopyGuard.repairCandidates(
            profile, settings.sourceLanguage, settings.targetLanguage,
        ).take(com.grokbookreader.app.memory.GlossaryCopyRepair.MAX_TERMS_PER_CALL)
        if (candidates.isEmpty()) return
        val attemptKey = profileId + "|" + settings.sourceLanguage + "|" + settings.targetLanguage + "|" +
            candidates.joinToString("\u0001") { it.sourceTerm.lowercase() }
        if (!copyRepairAttempted.add(attemptKey)) return
        if (!authSession.isConfigured()) return
        val model = settings.backgroundMetadataModel.ifBlank { settings.translationModel }
        val result = api.extractBookMemory(
            token = authSession.getValidAccessToken(),
            model = model,
            systemPrompt = com.grokbookreader.app.memory.GlossaryCopyRepair.systemPrompt(settings.sourceLanguage, settings.targetLanguage),
            userPrompt = com.grokbookreader.app.memory.GlossaryCopyRepair.userPrompt(candidates, settings.sourceLanguage, settings.targetLanguage),
        )
        usageStatsRepository.recordMemory(bookProfileId = profile.id, bookTitle = profile.title, model = result.model, usage = result.usage)
        val answers = BookMemoryJson.parseUpdate(result.text)?.glossaryUpdates.orEmpty()
        var outcome: com.grokbookreader.app.memory.GlossaryCopyRepair.Outcome? = null
        bookMemoryRepository.mutate(profileId) { cur ->
            val o = com.grokbookreader.app.memory.GlossaryCopyRepair.apply(
                cur, candidates, answers, settings.sourceLanguage, settings.targetLanguage, System.currentTimeMillis(),
            )
            outcome = o
            o.profile
        }
        val o = outcome ?: return
        val parts = mutableListOf<String>()
        if (o.fixed.isNotEmpty()) parts += "auto-fixed " + o.fixed.joinToString("; ") { it.first + " → " + it.second }
        if (o.unresolved.isNotEmpty()) parts += "needs translation " + o.unresolved.joinToString("; ")
        if (parts.isNotEmpty()) {
            recordFailure(
                source = ErrorLogSource.BOOK_MEMORY,
                message = "Glossary copy repair (" + profile.title + "): " + parts.joinToString(" | "),
                endpoint = "glossary-copy-repair",
            )
        }
    }

    /** Flushes any pending background metadata pages on chapter/book change or app idle. */
    fun flushBackgroundMetadata(bookId: String? = null) {
        if (!authSession.isConfigured()) return
        metadataBatcher.flush(bookId).forEach { launchBackgroundBatch(it) }
    }

    private fun launchBackgroundBatch(batch: com.grokbookreader.app.memory.BackgroundBatch) {
        val profile = bookMemoryRepository.current().profiles.firstOrNull { it.id == batch.bookId } ?: return
        bookMemoryScope.launch {
            try {
                // Never compete with an active foreground translation request.
                if (foregroundInFlight.get() > 0) return@launch
                val settings = settingsRepository.current()
                val graph = characterGraphStore.getOrMigrate(profile, settings.targetLanguage)
                val sysPrompt = com.grokbookreader.app.memory.BackgroundMetadataBatcher.buildSystemPrompt(
                    settings.sourceLanguage,
                    settings.targetLanguage,
                )
                val userPrompt = com.grokbookreader.app.memory.BackgroundMetadataBatcher.buildUserPrompt(
                    batch = batch,
                    graph = graph,
                    sourceLanguage = settings.sourceLanguage,
                    targetLanguage = settings.targetLanguage,
                )
                val bgModel = settings.backgroundMetadataModel.ifBlank { settings.translationModel }
                val result = api.extractBookMemory(
                    token = authSession.getValidAccessToken(),
                    model = bgModel,
                    systemPrompt = sysPrompt,
                    userPrompt = userPrompt,
                )
                usageStatsRepository.recordMemory(
                    bookProfileId = profile.id,
                    bookTitle = profile.title,
                    model = result.model,
                    usage = result.usage,
                )
                val combinedSource = batch.combinedSource()
                val ops = com.grokbookreader.app.memory.CharacterGraphOps.parseOps(result.text)
                if (ops.isNotEmpty()) {
                    val opRes = com.grokbookreader.app.memory.CharacterGraphOps.applyOps(
                        graph,
                        ops,
                        combinedSource,
                        settings.targetLanguage,
                    )
                    if (opRes.appliedCount > 0) {
                        characterGraphStore.save(opRes.graph)
                        bookMemoryRepository.mutate(profile.id) { cur ->
                            com.grokbookreader.app.memory.CharacterGraphMigration.syncToBookProfile(cur, opRes.graph)
                        }
                    }
                    if (opRes.rejections.isNotEmpty()) {
                        recordFailure(
                            source = ErrorLogSource.BOOK_MEMORY,
                            message = "Graph ops rejected (" + opRes.rejections.size + "): " +
                                opRes.rejections.joinToString("; ") { it.opType + ": " + it.reason },
                            endpoint = "character-graph-ops",
                        )
                    }
                }
                // Apply scene update if returned by the background job.
                runCatching {
                    val start = result.text.indexOf('{')
                    val end = result.text.lastIndexOf('}')
                    if (start >= 0 && end > start) {
                        val root = org.json.JSONObject(result.text.substring(start, end + 1))
                        val parsedScene = com.grokbookreader.app.translation.SceneContext.parseObject(root.optJSONObject("scene"))
                        if (parsedScene != null) recordScene(profile.id, parsedScene, settings.useSceneContext)
                    }
                }
                repairCopiedGlossary(profile.id)
                val update = BookMemoryJson.parseUpdate(result.text)
                if (update != null) {
                    val merged = bookMemoryRepository.applyUpdate(profile.id, update, combinedSource)
                    if (merged != null) {
                        characterGraphStore.save(
                            com.grokbookreader.app.memory.CharacterGraphMigration.fromBookProfile(merged, settings.targetLanguage),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                recordException(ErrorLogSource.BOOK_MEMORY, error)
            }
        }
    }

    private data class SynthesizedChunks(
        val chunks: List<String>,
        val audio: List<ByteArray>,
        val voiceId: String,
        val audioCacheKey: String,
    )

    private suspend fun synthesizeChunks(chunks: List<String>, translated: String): SynthesizedChunks {
        return withContext(Dispatchers.IO) {
            val settings = settingsRepository.current()
            val profile = bookMemoryRepository.activeProfile()
            val options = com.grokbookreader.app.network.TtsOptions.from(settings, profile)
            val pauses = com.grokbookreader.app.network.NaturalPauses.paragraphEnds(translated, chunks)
            val audio = ArrayList<ByteArray?>(chunks.size)
            var emptyAudioError: GrokApiException? = null
            for ((index, chunk) in chunks.withIndex()) {
                try {
                    audio += synthesizeChunk(
                        chunk,
                        settings = settings,
                        options = options,
                        pauseAfter = pauses[index],
                    )
                } catch (error: GrokApiException) {
                    if (!isEmptyTtsAudio(error)) throw error
                    emptyAudioError = error
                    audio += null
                }
            }
            val playable = TextChunker.retainPlayableAudio(chunks, audio)
            if (playable.second.isEmpty()) {
                throw emptyAudioError
                    ?: GrokApiException("Grok TTS returned empty audio.", 200, "", "POST /v1/tts")
            }
            SynthesizedChunks(
                playable.first,
                playable.second,
                voiceId = settings.effectiveVoiceId(),
                audioCacheKey = // Fallback audio is still valid MP3; cache it to avoid paying for the same page again.
                com.grokbookreader.app.network.TtsOptions.audioCacheKey(settings),
            )
        }
    }

    private fun isEmptyTtsAudio(error: GrokApiException): Boolean =
        error.message == "Grok TTS returned empty audio." && error.endpoint.contains("/tts")

    private suspend fun synthesizeChunk(
        chunk: String,
        settings: AppSettings = settingsRepository.current(),
        options: com.grokbookreader.app.network.TtsOptions? = null,
        pauseAfter: Boolean = false,
    ): ByteArray {
        val target = currentStatsTarget()
        val audio = api.synthesize(
            token = authSession.getValidAccessToken(),
            text = chunk,
            voiceId = settings.effectiveVoiceId(),
            language = LanguageCatalog.ttsLanguageFor(settings.targetLanguage),
            speed = settings.speechSpeed,
            pauseAfter = pauseAfter,
            options = options ?: com.grokbookreader.app.network.TtsOptions.from(settings, bookMemoryRepository.activeProfile()),
        )
        usageStatsRepository.recordTts(target.first, target.second, chunk.length)
        return audio
    }

    private fun recordPageRead() {
        val target = currentStatsTarget()
        usageStatsRepository.recordPageRead(target.first, target.second)
    }

    private fun currentStatsTarget(): Pair<String?, String?> {
        val profile = bookMemoryRepository.activeProfile()
        return if (profile == null) {
            null to null
        } else {
            profile.id to profile.title
        }
    }

    private fun rememberSpokenPage(original: String, translated: String) {
        lastOriginalText = original
        readingContext = readingContext.advance(original, translated)
    }

    private suspend fun speakTranslated(translated: String, original: String, rememberPage: Boolean) {
        val resolved = resolveSpeech(original.ifBlank { translated }, isolateFirstSentence = false, carryOverSplitRatio = 0f)
        speakResolved(resolved.copy(translated = translated), original)
        if (rememberPage) {
            rememberSpokenPage(original, translated)
        }
    }

    private fun speakResolved(resolved: ResolvedSpeech, original: String) {
        val settings = settingsRepository.current()
        val playable = TextChunker.retainPlayableAudio(resolved.chunks, resolved.audio)
        if (playable.second.isEmpty()) {
            fail(if (resolved.chunks.isEmpty()) "The translation was empty." else "Grok TTS returned empty audio.")
            return
        }
        _state.update {
            it.copy(
                phase = ReaderPhase.SYNTHESIZING,
                status = if (resolved.fromCache) "Playing (cached)" else "Preparing Grok speech…",
                originalText = original,
                translatedText = resolved.translated,
            )
        }
        player.play(
            chunks = playable.first,
            preparedAudio = playable.second,
            speed = settings.speechSpeed,
            synthesize = { chunk ->
                runBlocking { synthesizeChunk(chunk) }
            },
        )
    }

    /**
     * v56 safety net: if sentences of [translated] still look like the source language, re-translate
     * just those sentences in ONE small follow-up request and splice them back. Logs to the Error Log.
     */
    private suspend fun repairUntranslatedSentences(incoming: String, translated: String, fromCache: Boolean): String {
        val settings = settingsRepository.current()
        val bad = LanguageMismatchCheck.mismatchedSentences(translated, settings.sourceLanguage, settings.targetLanguage)
        if (bad.isEmpty()) return translated
        val snippet = bad.joinToString(" ") { it.text }.take(200)
        var repaired = translated
        var fixed = false
        try {
            val request = bad.joinToString("\n") { it.text }
            val reply = CodeSpeechGuard.translateOnce(settings.targetLanguage, settings.summarizeUnspeakableBlocks) {
                translatePage(request, recordSceneResult = false)
            }.trim()
            val lines = reply.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val replacements: List<String>? = when {
                reply.isBlank() -> null
                bad.size == 1 -> listOf(reply.replace('\n', ' '))
                lines.size == bad.size -> lines
                else -> null
            }
            if (replacements != null && replacements.none {
                    LanguageMismatchCheck.mismatchedSentences(it, settings.sourceLanguage, settings.targetLanguage).isNotEmpty()
                }
            ) {
                val sb = StringBuilder(translated)
                for (i in bad.indices.reversed()) {
                    val span = bad[i]
                    val original = translated.substring(span.start, span.end)
                    val lead = original.takeWhile { it.isWhitespace() }
                    sb.replace(span.start, span.end, lead + replacements[i])
                }
                repaired = sb.toString()
                fixed = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            recordException(ErrorLogSource.TRANSLATION, error)
        }
        recordFailure(
            source = ErrorLogSource.TRANSLATION,
            message = "Untranslated sentence(s) detected before TTS: " + bad.size + " sentence(s), " +
                (if (fixed) "re-translated" else "follow-up did not fix") + (if (fromCache) " (cached page)" else ""),
            endpoint = "language-mismatch check",
            rawBody = "page: " + incoming.take(80) + "\nsnippet: " + snippet,
        )
        return repaired
    }

    private suspend fun resolveSpeech(
        incoming: String,
        isolateFirstSentence: Boolean,
        carryOverSplitRatio: Float,
        forceFresh: Boolean = false,
    ): ResolvedSpeech {
        val settings = settingsRepository.current()
        val bookId = BookPageStore.bucketId(bookMemoryRepository.activeProfile()?.id)
        val match = if (settings.useBookPageCache && !forceFresh) {
            bookPageStore.findCachedPage(
                bookId = bookId,
                normalizedText = incoming,
                targetLanguage = settings.targetLanguage,
                summarizeUnspeakableBlocks = settings.summarizeUnspeakableBlocks,
                ttsVoice = settings.effectiveVoiceId(),
                glossaryRevision = bookMemoryRepository.activeProfile()?.userGlossaryRevision ?: 0L,
                audioCacheKey = com.grokbookreader.app.network.TtsOptions.audioCacheKey(settings),
            )?.takeUnless {
                // Old entries saved before code summarization worked would replay raw code.
                CodeSpeechGuard.cachedTranslationIsVerbatimCode(
                    it.page.translatedText,
                    settings.summarizeUnspeakableBlocks,
                )
            }
        } else {
            null
        }
        when (BookPageCachePolicy.classify(settings.useBookPageCache, match)) {
            BookPageCacheUse.FULL_HIT -> {
                val page = match!!.page.let { cached ->
                    val repaired = repairUntranslatedSentences(incoming, cached.translatedText, fromCache = true)
                    if (repaired != cached.translatedText) cached.copy(translatedText = repaired) else cached
                }
                val repairedCache = page.translatedText != match.page.translatedText
                val plainChunks = speakableChunks(
                    TextChunker.chunkTranslatedTextForPlayback(page.translatedText, isolateFirstSentence),
                )
                val chunks = plainChunks.map(InlineCode::normalizeForSpeech)
                // Audio saved before inline-code normalization would still speak symbols; redo it.
                val audio = if (chunks == plainChunks && !repairedCache) bookPageStore.readAudioChunks(bookId, page) else null
                if (audio == null && (chunks != plainChunks || repairedCache) && chunks.isNotEmpty()) {
                    val synthesized = synthesizeChunks(chunks, page.translatedText)
                    maybeSavePage(incoming, page.translatedText, synthesized.chunks, synthesized.audio, carryOverSplitRatio, synthesized)
                    return ResolvedSpeech(
                        translated = page.translatedText,
                        chunks = synthesized.chunks,
                        audio = synthesized.audio,
                        fromCache = false,
                        translatedFromCache = true,
                    )
                }
                if (audio != null && chunks.size == audio.size && chunks.isNotEmpty() && audio.all { it.isNotEmpty() }) {
                    return ResolvedSpeech(
                        translated = page.translatedText,
                        chunks = chunks,
                        audio = audio,
                        fromCache = true,
                        translatedFromCache = true,
                    )
                }
            }
            BookPageCacheUse.TRANSLATION_ONLY -> {
                requireAuth(settings.authMode)
                val translated = repairUntranslatedSentences(incoming, match!!.page.translatedText, fromCache = true)
                val chunks = speakableChunks(TextChunker.chunkTranslatedTextForPlayback(translated, isolateFirstSentence)).map(InlineCode::normalizeForSpeech)
                if (chunks.isEmpty()) throw IllegalStateException("The translation was empty.")
                val synthesized = synthesizeChunks(chunks, translated)
                maybeSavePage(incoming, translated, synthesized.chunks, synthesized.audio, carryOverSplitRatio, synthesized)
                return ResolvedSpeech(
                    translated,
                    synthesized.chunks,
                    synthesized.audio,
                    fromCache = false,
                    translatedFromCache = true,
                )
            }
            BookPageCacheUse.MISS -> Unit
        }
        requireAuth(settings.authMode)
        val translated = repairUntranslatedSentences(
            incoming,
            CodeSpeechGuard.translateOnce(settings.targetLanguage, settings.summarizeUnspeakableBlocks) {
                translatePage(incoming)
            },
            fromCache = false,
        )
        val chunks = speakableChunks(TextChunker.chunkTranslatedTextForPlayback(translated, isolateFirstSentence)).map(InlineCode::normalizeForSpeech)
        if (chunks.isEmpty()) throw IllegalStateException("The translation was empty.")
        val synthesized = synthesizeChunks(chunks, translated)
        kotlinx.coroutines.currentCoroutineContext().let { ctx ->
            ctx[kotlinx.coroutines.Job]?.let { job -> if (!job.isActive) throw kotlinx.coroutines.CancellationException("Page cancelled") }
        }
        maybeSavePage(incoming, translated, synthesized.chunks, synthesized.audio, carryOverSplitRatio, synthesized)
        return ResolvedSpeech(
            translated,
            synthesized.chunks,
            synthesized.audio,
            fromCache = false,
            translatedFromCache = false,
        )
    }

    private fun speakableChunks(chunks: List<String>): List<String> =
        chunks.filter { TextChunker.hasSpeakableContent(it) }

    private fun maybeSavePage(
        sourceText: String,
        translatedText: String,
        chunks: List<String>,
        audio: List<ByteArray>,
        carryOverSplitRatio: Float,
        synthesized: SynthesizedChunks,
    ) {
        val settings = settingsRepository.current()
        if (!BookPageCachePolicy.shouldSave(settings.saveBookPageCache)) return
        if (chunks.isEmpty() || audio.size != chunks.size) return
        bookPageStore.savePage(
            bookId = BookPageStore.bucketId(bookMemoryRepository.activeProfile()?.id),
            sourceText = sourceText,
            translatedText = translatedText,
            sourceLanguage = settings.sourceLanguage,
            targetLanguage = settings.targetLanguage,
            translationModel = settings.translationModel,
            ttsVoice = synthesized.voiceId,
            summarizeUnspeakableBlocks = settings.summarizeUnspeakableBlocks,
            carryOverSplitRatio = carryOverSplitRatio,
            audioChunks = audio,
            glossaryRevision = bookMemoryRepository.activeProfile()?.userGlossaryRevision ?: 0L,
            audioCacheKey = synthesized.audioCacheKey,
        )
    }

    fun cancelPageSpeech() {
        player.stop()
        sessionJobActive = false
        _state.update {
            it.copy(
                phase = ReaderPhase.IDLE,
                status = "New page…",
                originalText = "",
                translatedText = "",
                error = null,
            )
        }
    }

    private fun recordException(source: ErrorLogSource, error: Throwable) {
        if (error.isPageCancellation()) return
        val api = error as? GrokApiException
        val auth = error as? XaiAuthException
        recordFailure(
            source = source,
            message = error.message ?: "Request failed.",
            endpoint = api?.endpoint ?: auth?.endpoint.orEmpty(),
            httpStatus = api?.statusCode ?: auth?.statusCode,
            rawBody = api?.rawBody?.ifBlank { error.toString() }
                ?: auth?.rawBody?.ifBlank { error.toString() }
                ?: error.toString(),
        )
    }

    private fun recordFailure(
        source: ErrorLogSource,
        message: String,
        endpoint: String = "",
        httpStatus: Int? = null,
        rawBody: String = "",
    ) {
        errorLogRepository.record(
            source = source,
            message = message,
            endpoint = endpoint,
            httpStatus = httpStatus,
            rawBody = rawBody,
            bookTitle = bookMemoryRepository.activeProfile()?.title.orEmpty(),
        )
    }

    private fun classifyReaderFailure(error: Throwable): ErrorLogSource {
        val endpoint = (error as? GrokApiException)?.endpoint.orEmpty()
        return when {
            error is XaiAuthException -> ErrorLogSource.AUTH
            endpoint.contains("/tts") -> ErrorLogSource.TTS
            endpoint.contains("/chat/completions") || endpoint.contains("/responses") -> ErrorLogSource.TRANSLATION
            else -> ErrorLogSource.CAPTURE_PLAYBACK
        }
    }

    private fun requireAuth(authMode: AuthMode) {
        if (authSession.isConfigured()) return
        throw IllegalStateException(
            if (authMode == AuthMode.OAUTH) {
                "Sign in with Grok OAuth in Settings."
            } else {
                "Add your xAI API key in Settings."
            },
        )
    }

    private data class ResolvedSpeech(
        val translated: String,
        val chunks: List<String>,
        val audio: List<ByteArray>,
        val fromCache: Boolean,
        val translatedFromCache: Boolean,
    )
}
