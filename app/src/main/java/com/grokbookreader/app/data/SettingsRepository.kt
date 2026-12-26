package com.grokbookreader.app.data

import android.content.Context
import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.auth.XaiOAuthClient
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
        val next = transform(_settings.value)
        persist(next)
        _settings.value = next
    }

    private fun read(): AppSettings {
        val mode = runCatching {
            CaptureMode.valueOf(prefs.getString(KEY_CAPTURE, CaptureMode.AUTO.name) ?: CaptureMode.AUTO.name)
        }.getOrDefault(CaptureMode.AUTO)
        val authMode = runCatching {
            AuthMode.valueOf(prefs.getString(KEY_AUTH_MODE, AuthMode.OAUTH.name) ?: AuthMode.OAUTH.name)
        }.getOrDefault(AuthMode.OAUTH)
        return AppSettings(
            sourceLanguage = prefs.getString(KEY_SOURCE, "en") ?: "en",
            targetLanguage = prefs.getString(KEY_TARGET, "vi") ?: "vi",
            translationModel = prefs.getString(KEY_MODEL, "grok-4.20-non-reasoning") ?: "grok-4.20-non-reasoning",
            voiceId = prefs.getString(KEY_VOICE, "eve") ?: "eve",
            speechSpeed = prefs.getFloat(KEY_SPEED, 1.0f).coerceIn(0.7f, 1.5f),
            captureMode = mode,
            autoTurnPage = prefs.getBoolean(KEY_AUTO_NEXT, false),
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
        )
    }

    private fun persist(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_SOURCE, settings.sourceLanguage)
            .putString(KEY_TARGET, settings.targetLanguage)
            .putString(KEY_MODEL, settings.translationModel)
            .putString(KEY_VOICE, settings.voiceId)
            .putFloat(KEY_SPEED, settings.speechSpeed.coerceIn(0.7f, 1.5f))
            .putString(KEY_CAPTURE, settings.captureMode.name)
            .putBoolean(KEY_AUTO_NEXT, settings.autoTurnPage)
            .putBoolean(KEY_SHOW_OVERLAY, settings.showTranslationOverlay)
            .putBoolean(KEY_SHOW_ORIGINAL, settings.showOriginalText)
            .putString(KEY_AUTH_MODE, settings.authMode.name)
            .putString(KEY_CLIENT_ID, settings.oauthClientId.ifBlank { XaiOAuthClient.DEFAULT_CLIENT_ID })
            .putBoolean(KEY_USE_REGION, settings.useCustomRegion)
            .putFloat(KEY_REGION_LEFT, settings.regionLeft)
            .putFloat(KEY_REGION_TOP, settings.regionTop)
            .putFloat(KEY_REGION_RIGHT, settings.regionRight)
            .putFloat(KEY_REGION_BOTTOM, settings.regionBottom)
            .apply()
    }

    companion object {
        private const val PREFS = "grok_reader_settings"
        private const val KEY_SOURCE = "source_language"
        private const val KEY_TARGET = "target_language"
        private const val KEY_MODEL = "translation_model"
        private const val KEY_VOICE = "voice_id"
        private const val KEY_SPEED = "speech_speed"
        private const val KEY_CAPTURE = "capture_mode"
        private const val KEY_AUTO_NEXT = "auto_turn_page"
        private const val KEY_SHOW_OVERLAY = "show_translation_overlay"
        private const val KEY_SHOW_ORIGINAL = "show_original_text"
        private const val KEY_AUTH_MODE = "auth_mode"
        private const val KEY_CLIENT_ID = "oauth_client_id"
        private const val KEY_USE_REGION = "use_custom_region"
        private const val KEY_REGION_LEFT = "region_left"
        private const val KEY_REGION_TOP = "region_top"
        private const val KEY_REGION_RIGHT = "region_right"
        private const val KEY_REGION_BOTTOM = "region_bottom"
    }
}
