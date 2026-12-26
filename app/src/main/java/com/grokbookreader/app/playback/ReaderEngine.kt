package com.grokbookreader.app.playback

import android.content.Context
import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.auth.AuthSession
import com.grokbookreader.app.data.SettingsRepository
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.memory.BookMemoryExtractorPrompt
import com.grokbookreader.app.memory.BookMemoryJson
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.translation.ReadingContext
import com.grokbookreader.app.translation.TextChunker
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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = ChunkedTtsPlayer(context, scope)
    private val _state = MutableStateFlow(ReaderUiState())
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var lastOriginalText: String = ""
    private var readingContext: ReadingContext = ReadingContext()
    private var carryOver = CarryOverSession()
    private var sessionJobActive = false
    private var sessionOpen = false
    private var pendingEndOfBookFlush = false

    var onPlaybackFinished: (() -> Unit)? = null
    var onPlaybackChunkStarted: ((index: Int, total: Int, durationMs: Long) -> Unit)? = null
    var onPlaybackChunkProgress: ((index: Int, positionMs: Long, durationMs: Long) -> Unit)? = null
    var onPlaybackChunkFinished: ((index: Int, total: Int) -> Unit)? = null
    var onPlaybackFailed: (() -> Unit)? = null
    var onSessionInterrupted: (() -> Unit)? = null
    var voices: List<VoiceInfo> = VoiceInfo.FALLBACK
        private set

    init {
        player.onChunkStarted = { index, total, durationMs ->
            _state.update {
                it.copy(
                    phase = ReaderPhase.PLAYING,
                    status = "Speaking ${index + 1} of $total",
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
                runCatching { api.listVoices(authSession.getValidAccessToken()) }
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
        return withContext(Dispatchers.IO) {
            val settings = settingsRepository.current()
            val token = authSession.getValidAccessToken()
            api.testConnection(
                token = token,
                authMode = settings.authMode,
                model = settings.translationModel,
                targetLanguage = settings.targetLanguage,
                voiceId = settings.voiceId,
                ttsLanguage = LanguageCatalog.ttsLanguageFor(settings.targetLanguage),
            ).summary()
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
        speakTranslated(sample, original = sample, rememberPage = false)
        return "Playing voice preview."
    }

    fun readManualText(text: String) {
        scope.launch { translateAndSpeak(text, rememberPage = false, countAsPage = true) }
    }

    fun prepareIncomingPage(raw: String, continuation: Boolean): PreparedPage {
        val settings = settingsRepository.current()
        val deferTrailing = ManualPageTurnDetector.shouldDeferTrailingSentence(
            autoNext = settings.autoTurnPage || _state.value.autoNext,
            detectManualPageTurn = settings.detectManualPageTurn,
        )
        return if (continuation) {
            carryOver.prepareContinuation(raw)
        } else {
            carryOver.clear().prepareManualRead(raw, deferTrailing)
        }
    }

    suspend fun translateAndSpeak(
        original: String,
        rememberPage: Boolean,
        continuation: Boolean = false,
        countAsPage: Boolean = rememberPage,
    ): Boolean {
        val prepared = if (rememberPage) {
            prepareIncomingPage(original, continuation)
        } else {
            carryOver.clear().prepareManualRead(original, deferTrailingSentence = false)
        }
        if (rememberPage && !prepared.flushCarryOver) {
            carryOver = prepared.session
        }
        if (prepared.endOfBook && !prepared.flushCarryOver) {
            fail("This page matches the previous page, so reading stopped.")
            return false
        }
        if (prepared.flushCarryOver) {
            carryOver = carryOver.clearCarryOver()
        }
        val incoming = prepared.speakText
        if (incoming.isBlank()) {
            fail("No readable text was found on this page.")
            return false
        }
        pendingEndOfBookFlush = prepared.flushCarryOver
        if (!sessionOpen) {
            readingContext = ReadingContext()
            sessionOpen = true
        }

        val settings = settingsRepository.current()
        if (!authSession.isConfigured()) {
            fail(
                if (settings.authMode == AuthMode.OAUTH) {
                    "Sign in with Grok OAuth in Settings."
                } else {
                    "Add your xAI API key in Settings."
                },
            )
            return false
        }

        sessionJobActive = true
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
            val translated = translatePage(incoming)
            if (rememberPage) {
                rememberSpokenPage(incoming, translated)
            }
            scheduleBookMemoryUpdate(incoming, translated)
            if (countAsPage) recordPageRead()
            speakTranslated(translated, incoming, rememberPage = false)
            true
        } catch (error: Exception) {
            fail(error.message ?: "Translation failed.")
            false
        }
    }

    suspend fun prefetchPage(
        original: String,
        returnedToPreviousPage: Boolean = false,
    ): PrefetchedPage? {
        val carriedFragment = carryOver.pendingCarryOverFragment
        val hasCarriedOverSentence = carriedFragment.isNotBlank()
        val carryOverSplitRatio = if (hasCarriedOverSentence) {
            CarryOverSplit.ratio(carriedFragment, carryOver.continuationSource(original))
        } else {
            0f
        }
        val prepared = carryOver.prepareContinuation(original)
        if (prepared.endOfBook) {
            pendingEndOfBookFlush = prepared.flushCarryOver
            return null
        }
        val incoming = prepared.speakText
        if (incoming.isBlank() || !authSession.isConfigured()) return null
        val translated = translatePage(incoming)
        scheduleBookMemoryUpdate(incoming, translated)
        val chunks = TextChunker.chunkTranslatedTextForPlayback(
            translated,
            isolateFirstSentence = hasCarriedOverSentence && returnedToPreviousPage,
        )
        if (chunks.isEmpty()) return null
        val audio = synthesizeChunks(chunks)
        return PrefetchedPage(
            originalText = incoming,
            translatedText = translated,
            chunks = chunks,
            audio = audio,
            rawCapturedPage = prepared.session.lastRawCapturedPage,
            deferredFragment = prepared.session.pendingCarryOverFragment,
            returnedToPreviousPage = returnedToPreviousPage,
            hasCarriedOverSentence = hasCarriedOverSentence,
            carryOverSplitRatio = carryOverSplitRatio,
        )
    }

    suspend fun flushCarryOver(): Boolean {
        val fragment = carryOver.pendingCarryOverFragment
        if (fragment.isBlank()) return false
        carryOver = carryOver.clearCarryOver()
        pendingEndOfBookFlush = false
        return translateAndSpeak(fragment, rememberPage = false)
    }

    fun playPrefetched(page: PrefetchedPage) {
        carryOver = CarryOverSession(
            lastRawCapturedPage = page.rawCapturedPage.ifBlank { page.originalText },
            pendingCarryOverFragment = page.deferredFragment,
        )
        rememberSpokenPage(page.originalText, page.translatedText)
        sessionJobActive = true
        sessionOpen = true
        _state.update {
            it.copy(
                phase = ReaderPhase.SYNTHESIZING,
                status = "Playing next page…",
                originalText = page.originalText,
                translatedText = page.translatedText,
                error = null,
            )
        }
        val settings = settingsRepository.current()
        recordPageRead()
        player.play(
            chunks = page.chunks,
            preparedAudio = page.audio,
            speed = settings.speechSpeed,
            synthesize = { chunk -> synthesizeChunk(chunk) },
        )
    }

    fun pauseOrResume() {
        when {
            player.isPlaying -> {
                player.pause()
                _state.update { it.copy(phase = ReaderPhase.PAUSED, status = "Paused") }
            }
            player.isPaused || _state.value.phase == ReaderPhase.PAUSED -> {
                player.resume()
                _state.update { it.copy(phase = ReaderPhase.PLAYING, status = "Playing") }
            }
        }
    }

    fun stop() {
        player.stop()
        sessionJobActive = false
        sessionOpen = false
        pendingEndOfBookFlush = false
        resetPageMemory()
        onSessionInterrupted?.invoke()
        _state.update {
            it.copy(phase = ReaderPhase.IDLE, status = "Stopped", error = null)
        }
    }

    fun beginWatchingForNextPage() {
        sessionJobActive = true
        _state.update {
            it.copy(
                phase = ReaderPhase.WATCHING_FOR_NEXT_PAGE,
                status = "Waiting for next page...",
                error = null,
            )
        }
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
            it.copy(phase = ReaderPhase.CAPTURING, status = "Reading the screen…", error = null)
        }
    }

    fun fail(message: String) {
        sessionJobActive = false
        _state.update {
            it.copy(phase = ReaderPhase.ERROR, status = message, error = message)
        }
    }

    private suspend fun translatePage(pageText: String): String {
        val settings = settingsRepository.current()
        val target = currentStatsTarget()
        return withContext(Dispatchers.IO) {
            val result = api.translate(
                token = authSession.getValidAccessToken(),
                model = settings.translationModel,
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
                ),
            )
            usageStatsRepository.recordTranslation(
                bookProfileId = target.first,
                bookTitle = target.second,
                model = result.model,
                usage = result.usage,
            )
            result.text
        }
    }

    private fun scheduleBookMemoryUpdate(sourceText: String, translatedText: String) {
        val profile = bookMemoryRepository.activeProfile() ?: return
        if (!authSession.isConfigured()) return
        scope.launch(Dispatchers.IO) {
            try {
                val settings = settingsRepository.current()
                val result = api.extractBookMemory(
                    token = authSession.getValidAccessToken(),
                    model = settings.translationModel,
                    systemPrompt = BookMemoryExtractorPrompt.systemPrompt(
                        settings.sourceLanguage,
                        settings.targetLanguage,
                    ),
                    userPrompt = BookMemoryExtractorPrompt.userPrompt(
                        profile = profile,
                        sourceText = sourceText,
                        translatedText = translatedText,
                        sourceLanguage = settings.sourceLanguage,
                        targetLanguage = settings.targetLanguage,
                        maxPromptChars = settings.maxMemoryPromptChars,
                    ),
                )
                usageStatsRepository.recordMemory(
                    bookProfileId = profile.id,
                    bookTitle = profile.title,
                    model = result.model,
                    usage = result.usage,
                )
                val update = BookMemoryJson.parseUpdate(result.text) ?: return@launch
                bookMemoryRepository.applyUpdate(profile.id, update)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Book memory is best-effort and must never interrupt reading.
            }
        }
    }

    private suspend fun synthesizeChunks(chunks: List<String>): List<ByteArray> {
        return withContext(Dispatchers.IO) {
            chunks.map { chunk -> synthesizeChunk(chunk) }
        }
    }

    private suspend fun synthesizeChunk(chunk: String): ByteArray {
        val settings = settingsRepository.current()
        val target = currentStatsTarget()
        val audio = api.synthesize(
            token = authSession.getValidAccessToken(),
            text = chunk,
            voiceId = settings.voiceId,
            language = LanguageCatalog.ttsLanguageFor(settings.targetLanguage),
            speed = settings.speechSpeed,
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
        val settings = settingsRepository.current()
        val chunks = TextChunker.chunk(translated)
        if (chunks.isEmpty()) {
            fail("The translation was empty.")
            return
        }
        _state.update {
            it.copy(
                phase = ReaderPhase.SYNTHESIZING,
                status = "Preparing Grok speech…",
                originalText = original,
                translatedText = translated,
            )
        }
        player.play(
            chunks = chunks,
            speed = settings.speechSpeed,
            synthesize = { chunk ->
                runBlocking { synthesizeChunk(chunk) }
            },
        )
        if (rememberPage) {
            rememberSpokenPage(original, translated)
        }
    }
}
