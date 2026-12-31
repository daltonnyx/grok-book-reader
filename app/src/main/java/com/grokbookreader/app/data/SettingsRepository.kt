package com.grokbookreader.app.data

import android.content.Context
import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.auth.XaiOAuthClient
import com.grokbookreader.app.playback.ManualPageTurnDetector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    val credentials = SecureCredentialStore(context)
    val apiKeyStore = credentials

    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun current(): AppSettings = _settings.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = ReaderSettings.sanitize(transform(_settings.value))
        persist(next)
        _settings.value = next
    }

    private fun read(): AppSettings = TtsPreferences.read(prefs, readBase())

    private fun readBase(): AppSettings {
        val mode = runCatching {
            CaptureMode.valueOf(prefs.getString(KEY_CAPTURE, CaptureMode.AUTO.name) ?: CaptureMode.AUTO.name)
        }.getOrDefault(CaptureMode.AUTO)
        val authMode = runCatching {
            AuthMode.valueOf(prefs.getString(KEY_AUTH_MODE, AuthMode.OAUTH.name) ?: AuthMode.OAUTH.name)
        }.getOrDefault(AuthMode.OAUTH)
        return ReaderSettings.sanitize(AppSettings(
            sourceLanguage = prefs.getString(KEY_SOURCE, "en") ?: "en",
            targetLanguage = prefs.getString(KEY_TARGET, "vi") ?: "vi",
            translationModel = prefs.getString(KEY_MODEL, "grok-4.20-non-reasoning") ?: "grok-4.20-non-reasoning",
            reasoningEfforts = com.grokbookreader.app.network.ReasoningEffort.decode(prefs.getString(KEY_REASONING_EFFORTS, null)),
            voiceId = prefs.getString(KEY_VOICE, "eve") ?: "eve",
            speechSpeed = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(0.7f, 1.5f),
            captureMode = mode,
            autoTurnPage = prefs.getBoolean(KEY_AUTO_NEXT, false),
            detectManualPageTurn = ManualPageTurnDetector.storedDetectManualPageTurn(
                if (prefs.contains(KEY_DETECT_MANUAL_PAGE_TURN)) {
                    prefs.getBoolean(KEY_DETECT_MANUAL_PAGE_TURN, true)
                } else {
                    null
                },
            ),
            summarizeUnspeakableBlocks = if (prefs.contains(KEY_SUMMARIZE_UNSPEAKABLE)) {
                prefs.getBoolean(KEY_SUMMARIZE_UNSPEAKABLE, true)
            } else {
                true
            },
            saveBookPageCache = prefs.getBoolean(KEY_SAVE_BOOK_PAGE_CACHE, true),
            useBookPageCache = prefs.getBoolean(KEY_USE_BOOK_PAGE_CACHE, true),
            showTranslationOverlay = prefs.getBoolean(KEY_SHOW_OVERLAY, true),
            showOriginalText = prefs.getBoolean(KEY_SHOW_ORIGINAL, false),
            authMode = authMode,
            oauthClientId = prefs.getString(KEY_CLIENT_ID, XaiOAuthClient.DEFAULT_CLIENT_ID)
                ?: XaiOAuthClient.DEFAULT_CLIENT_ID,
            useCustomRegion = prefs.getBoolean(KEY_USE_REGION, false),
            regionLeft = prefs.getFloat(KEY_REGION_LEFT, 0.06f),
            regionTop = prefs.getFloat(KEY_REGION_TOP, 0.10f),
            regionRight = prefs.getFloat(KEY_REGION_RIGHT, 0.94f),
            regionBottom = prefs.getFloat(KEY_REGION_BOTTOM, 0.90f),
            pageTurnGesture = PageTurnGesture.fromStored(prefs.getString(KEY_PAGE_TURN_GESTURE, PageTurnGesture.SWIPE_LEFT.name)),
            pageTurnDelayMs = prefs.getLong(KEY_PAGE_TURN_DELAY, ReaderSettings.DEFAULT_PAGE_TURN_DELAY_MS),
            prefetchNextPage = prefs.getBoolean(KEY_PREFETCH_NEXT, true),
            returnToPageAfterPrefetch = prefs.getBoolean(
                KEY_RETURN_TO_PAGE_AFTER_PREFETCH,
                ReaderSettings.DEFAULT_RETURN_TO_PAGE_AFTER_PREFETCH,
            ),
            earlyTurnLeadSeconds = prefs.getInt(KEY_EARLY_TURN_LEAD, ReaderSettings.DEFAULT_EARLY_TURN_LEAD_SECONDS),
            maxGlossaryTerms = prefs.getInt(KEY_MAX_GLOSSARY_TERMS, ReaderSettings.DEFAULT_MAX_GLOSSARY_TERMS),
            maxMemoryPromptChars = prefs.getInt(
                KEY_MAX_MEMORY_PROMPT_CHARS,
                ReaderSettings.DEFAULT_MAX_MEMORY_PROMPT_CHARS,
            ),
            maxRelationships = prefs.getInt(KEY_MAX_RELATIONSHIPS, ReaderSettings.DEFAULT_MAX_RELATIONSHIPS),
            readerMode = enumOrDefault(prefs.getString(KEY_READER_MODE, null), ReaderMode.AUDIO),
            comicUseVisionContext = if (prefs.contains(KEY_COMIC_VISION)) {
                prefs.getBoolean(KEY_COMIC_VISION, true)
            } else {
                true
            },
            comicReadingDirection = enumOrDefault(
                prefs.getString(KEY_COMIC_DIRECTION, null),
                ComicReadingDirection.AUTO,
            ),
            comicOcrScript = enumOrDefault(prefs.getString(KEY_COMIC_OCR_SCRIPT, null), ComicOcrScript.AUTO),
            comicAutoTranslateOnPageTurn = if (prefs.contains(KEY_COMIC_AUTO_TRANSLATE)) {
                prefs.getBoolean(KEY_COMIC_AUTO_TRANSLATE, true)
            } else {
                true
            },
            detectBookChanges = prefs.getBoolean(KEY_DETECT_BOOK_CHANGES, true),
            autoSwitchRememberedBooks = prefs.getBoolean(KEY_AUTO_SWITCH_REMEMBERED_BOOKS, true),
            comicBubbleOpacity = if (prefs.contains(KEY_COMIC_BUBBLE_OPACITY)) {
                prefs.getFloat(KEY_COMIC_BUBBLE_OPACITY, ReaderSettings.DEFAULT_COMIC_BUBBLE_OPACITY)
            } else {
                ReaderSettings.DEFAULT_COMIC_BUBBLE_OPACITY
            },
        ))
    }

    private fun persist(settings: AppSettings) {
        val safe = ReaderSettings.sanitize(settings)
        prefs.edit()
            .putString(KEY_SOURCE, safe.sourceLanguage)
            .putString(KEY_TARGET, safe.targetLanguage)
            .putString(KEY_MODEL, safe.translationModel)
            .putString(KEY_REASONING_EFFORTS, com.grokbookreader.app.network.ReasoningEffort.encode(safe.reasoningEfforts))
            .putString(KEY_VOICE, safe.voiceId)
            .putFloat(KEY_SPEED, safe.speechSpeed)
            .putString(KEY_CAPTURE, safe.captureMode.name)
            .putBoolean(KEY_AUTO_NEXT, safe.autoTurnPage)
            .putBoolean(KEY_DETECT_MANUAL_PAGE_TURN, safe.detectManualPageTurn)
            .putBoolean(KEY_SUMMARIZE_UNSPEAKABLE, safe.summarizeUnspeakableBlocks)
            .putBoolean(KEY_SAVE_BOOK_PAGE_CACHE, safe.saveBookPageCache)
            .putBoolean(KEY_USE_BOOK_PAGE_CACHE, safe.useBookPageCache)
            .putBoolean(KEY_SHOW_OVERLAY, safe.showTranslationOverlay)
            .putBoolean(KEY_SHOW_ORIGINAL, safe.showOriginalText)
            .putString(KEY_AUTH_MODE, safe.authMode.name)
            .putString(KEY_CLIENT_ID, safe.oauthClientId.ifBlank { XaiOAuthClient.DEFAULT_CLIENT_ID })
            .putBoolean(KEY_USE_REGION, safe.useCustomRegion)
            .putFloat(KEY_REGION_LEFT, safe.regionLeft)
            .putFloat(KEY_REGION_TOP, safe.regionTop)
            .putFloat(KEY_REGION_RIGHT, safe.regionRight)
            .putFloat(KEY_REGION_BOTTOM, safe.regionBottom)
            .putString(KEY_PAGE_TURN_GESTURE, safe.pageTurnGesture.name)
            .putLong(KEY_PAGE_TURN_DELAY, safe.pageTurnDelayMs)
            .putBoolean(KEY_PREFETCH_NEXT, safe.prefetchNextPage)
            .putBoolean(KEY_RETURN_TO_PAGE_AFTER_PREFETCH, safe.returnToPageAfterPrefetch)
            .putInt(KEY_EARLY_TURN_LEAD, safe.earlyTurnLeadSeconds)
            .putInt(KEY_MAX_GLOSSARY_TERMS, safe.maxGlossaryTerms)
            .putInt(KEY_MAX_MEMORY_PROMPT_CHARS, safe.maxMemoryPromptChars)
            .putInt(KEY_MAX_RELATIONSHIPS, safe.maxRelationships)
            .putString(KEY_READER_MODE, safe.readerMode.name)
            .putBoolean(KEY_COMIC_VISION, safe.comicUseVisionContext)
            .putString(KEY_COMIC_DIRECTION, safe.comicReadingDirection.name)
            .putString(KEY_COMIC_OCR_SCRIPT, safe.comicOcrScript.name)
            .putBoolean(KEY_COMIC_AUTO_TRANSLATE, safe.comicAutoTranslateOnPageTurn)
            .putFloat(KEY_COMIC_BUBBLE_OPACITY, safe.comicBubbleOpacity)
            .putBoolean(KEY_DETECT_BOOK_CHANGES, safe.detectBookChanges)
            .putBoolean(KEY_AUTO_SWITCH_REMEMBERED_BOOKS, safe.autoSwitchRememberedBooks)
            .let { TtsPreferences.write(it, safe) }
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return runCatching { java.lang.Enum.valueOf(T::class.java, raw) }.getOrDefault(fallback)
    }

    companion object {
        private const val PREFS = "grok_reader_settings"
        private const val KEY_SOURCE = "source_language"
        private const val KEY_TARGET = "target_language"
        private const val KEY_MODEL = "translation_model"
        private const val KEY_REASONING_EFFORTS = "reasoning_efforts_by_model"
        private const val KEY_VOICE = "voice_id"
        private const val KEY_SPEED = "speech_speed"
        private const val KEY_CAPTURE = "capture_mode"
        private const val KEY_AUTO_NEXT = "auto_turn_page"
        private const val KEY_DETECT_MANUAL_PAGE_TURN = "detect_manual_page_turn"
        private const val KEY_SUMMARIZE_UNSPEAKABLE = "summarize_unspeakable_blocks"
        private const val KEY_SAVE_BOOK_PAGE_CACHE = "save_book_page_cache"
        private const val KEY_USE_BOOK_PAGE_CACHE = "use_book_page_cache"
        private const val KEY_SHOW_OVERLAY = "show_translation_overlay"
        private const val KEY_SHOW_ORIGINAL = "show_original_text"
        private const val KEY_AUTH_MODE = "auth_mode"
        private const val KEY_CLIENT_ID = "oauth_client_id"
        private const val KEY_USE_REGION = "use_custom_region"
        private const val KEY_REGION_LEFT = "region_left"
        private const val KEY_REGION_TOP = "region_top"
        private const val KEY_REGION_RIGHT = "region_right"
        private const val KEY_REGION_BOTTOM = "region_bottom"
        private const val KEY_PAGE_TURN_GESTURE = "page_turn_gesture"
        private const val KEY_PAGE_TURN_DELAY = "page_turn_delay_ms"
        private const val KEY_PREFETCH_NEXT = "prefetch_next_page"
        private const val KEY_RETURN_TO_PAGE_AFTER_PREFETCH = "return_to_page_after_prefetch"
        private const val KEY_EARLY_TURN_LEAD = "early_turn_lead_seconds"
        private const val KEY_MAX_GLOSSARY_TERMS = "max_glossary_terms"
        private const val KEY_MAX_MEMORY_PROMPT_CHARS = "max_memory_prompt_chars"
        private const val KEY_MAX_RELATIONSHIPS = "max_relationships"
        private const val KEY_READER_MODE = "reader_mode"
        private const val KEY_COMIC_VISION = "comic_use_vision_context"
        private const val KEY_COMIC_DIRECTION = "comic_reading_direction"
        private const val KEY_COMIC_OCR_SCRIPT = "comic_ocr_script"
        private const val KEY_COMIC_AUTO_TRANSLATE = "comic_auto_translate_on_page_turn"
        private const val KEY_COMIC_BUBBLE_OPACITY = "comic_bubble_opacity"
        private const val KEY_DETECT_BOOK_CHANGES = "detect_book_changes"
        private const val KEY_AUTO_SWITCH_REMEMBERED_BOOKS = "auto_switch_remembered_books"
    }
}
