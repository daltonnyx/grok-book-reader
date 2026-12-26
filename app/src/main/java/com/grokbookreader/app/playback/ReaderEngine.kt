package com.grokbookreader.app.playback

import android.content.Context
import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.auth.AuthSession
import com.grokbookreader.app.data.SettingsRepository
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.network.GrokApiClient
import com.grokbookreader.app.translation.TextChunker
import com.grokbookreader.app.util.LanguageCatalog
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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = ChunkedTtsPlayer(context, scope)
    private val _state = MutableStateFlow(ReaderUiState())
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var lastOriginalFingerprint: String = ""
    private var previousPageEnding: String = ""
    private var sessionJobActive = false

    var onPlaybackFinished: (() -> Unit)? = null
    var voices: List<VoiceInfo> = VoiceInfo.FALLBACK
        private set

    init {
        player.onChunkStarted = { index, total ->
            _state.update {
                it.copy(
                    phase = ReaderPhase.PLAYING,
                    status = "Speaking ${index + 1} of $total",
                    error = null,
                )
            }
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
        }
    }

    fun setOverlayRunning(running: Boolean) {
        _state.update { it.copy(overlayRunning = running) }
    }

    fun setCaptureReady(ready: Boolean) {
        _state.update { it.copy(captureReady = ready) }
    }

    fun setAutoNext(enabled: Boolean) {
        settingsRepository.update { it.copy(autoTurnPage = enabled) }
        _state.update { it.copy(autoNext = enabled) }
    }

    fun toggleCard() {
        _state.update { it.copy(showCard = !it.showCard) }
    }

    fun setShowCard(show: Boolean) {
        _state.update { it.copy(showCard = show) }
    }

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
        scope.launch { translateAndSpeak(text, rememberPage = false) }
    }

    suspend fun translateAndSpeak(original: String, rememberPage: Boolean): Boolean {
        val cleaned = TextChunker.normalize(original)
        if (cleaned.isBlank()) {
            fail("No readable text was found on this page.")
            return false
        }
        val fingerprint = TextChunker.fingerprint(cleaned)
        if (rememberPage && fingerprint.isNotBlank() && fingerprint == lastOriginalFingerprint) {
            fail("This page matches the previous page, so reading stopped.")
            return false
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
                originalText = cleaned,
                translatedText = "",
                showCard = settings.showTranslationOverlay || it.showCard,
                error = null,
            )
        }

        return try {
            val translated = withContext(Dispatchers.IO) {
                api.translate(
                    token = authSession.getValidAccessToken(),
                    model = settings.translationModel,
                    pageText = cleaned,
                    sourceLanguage = settings.sourceLanguage,
                    targetLanguage = settings.targetLanguage,
                    previousContext = previousPageEnding.ifBlank { null },
                    allowResponsesFallback = settings.authMode == AuthMode.OAUTH,
                )
            }
            if (rememberPage) {
                lastOriginalFingerprint = fingerprint
                previousPageEnding = TextChunker.lastSentences(cleaned, 2)
            }
            speakTranslated(translated, cleaned, rememberPage = false)
            true
        } catch (error: Exception) {
            fail(error.message ?: "Translation failed.")
            false
        }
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
        _state.update {
            it.copy(phase = ReaderPhase.IDLE, status = "Stopped", error = null)
        }
    }

    fun resetPageMemory() {
        lastOriginalFingerprint = ""
        previousPageEnding = ""
    }

    fun isBusy(): Boolean {
        val phase = _state.value.phase
        return sessionJobActive || phase == ReaderPhase.CAPTURING ||
            phase == ReaderPhase.TRANSLATING || phase == ReaderPhase.SYNTHESIZING ||
            phase == ReaderPhase.PLAYING || phase == ReaderPhase.PAUSED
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
                showCard = settings.showTranslationOverlay || it.showCard,
            )
        }
        val language = LanguageCatalog.ttsLanguageFor(settings.targetLanguage)
        player.play(chunks) { chunk ->
            api.synthesize(
                token = runBlocking { authSession.getValidAccessToken() },
                text = chunk,
                voiceId = settings.voiceId,
                language = language,
                speed = settings.speechSpeed,
            )
        }
        if (rememberPage) {
            lastOriginalFingerprint = TextChunker.fingerprint(original)
        }
    }
}
