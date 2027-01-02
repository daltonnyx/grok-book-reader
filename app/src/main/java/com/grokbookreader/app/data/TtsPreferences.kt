package com.grokbookreader.app.data

import android.content.SharedPreferences

enum class AudioQuality(val sampleRate: Int, val bitRate: Int, val label: String) {
    STANDARD(24000, 128000, "Standard (24 kHz)"),
    HIGH(44100, 192000, "High (44.1 kHz)"),
}

/** New v58 speech preferences. Missing values mean an upgrade from an older version. */
object TtsPreferences {
    private const val CUSTOM_VOICE = "custom_voice_id"
    private const val NORMALIZATION = "tts_text_normalization"
    private const val PRONUNCIATIONS = "tts_book_pronunciations"
    private const val QUALITY = "tts_audio_quality"
    private const val PAUSES = "tts_natural_pauses"
    private const val SCENE = "use_scene_context"
    private const val AUTO_FIX_PRONOUNS = "auto_fix_pronouns_v74"
    private const val AUTO_FIX_NAMES = "auto_fix_names_v80"
    private const val DEBUG_OVERLAY = "debug_overlay_v75"
    private const val TAP_BUBBLE_TO_PEEK = "tap_bubble_to_peek_v84"

    fun read(prefs: SharedPreferences, base: AppSettings): AppSettings = ReaderSettings.sanitize(
        base.copy(
            voiceId = prefs.getString("voice_id", "eve") ?: "eve",
            customVoiceId = (prefs.getString(CUSTOM_VOICE, "") ?: "").trim(),
            textNormalization = prefs.getBoolean(NORMALIZATION, true),
            useBookPronunciations = prefs.getBoolean(PRONUNCIATIONS, true),
            audioQuality = runCatching {
                AudioQuality.valueOf(prefs.getString(QUALITY, AudioQuality.HIGH.name) ?: AudioQuality.HIGH.name)
            }.getOrDefault(AudioQuality.HIGH),
            naturalPauses = prefs.getBoolean(PAUSES, true),
            useSceneContext = prefs.getBoolean(SCENE, true),
            autoFixPronouns = prefs.getBoolean(AUTO_FIX_PRONOUNS, false),
            autoFixNames = prefs.getBoolean(AUTO_FIX_NAMES, true),
            debugOverlay = prefs.getBoolean(DEBUG_OVERLAY, false),
            tapBubbleToPeek = prefs.getBoolean(TAP_BUBBLE_TO_PEEK, true),
        ),
    )

    fun write(editor: SharedPreferences.Editor, settings: AppSettings): SharedPreferences.Editor =
        editor
            .putString(CUSTOM_VOICE, settings.customVoiceId.trim())
            .putBoolean(NORMALIZATION, settings.textNormalization)
            .putBoolean(PRONUNCIATIONS, settings.useBookPronunciations)
            .putString(QUALITY, settings.audioQuality.name)
            .putBoolean(PAUSES, settings.naturalPauses)
            .putBoolean(SCENE, settings.useSceneContext)
            .putBoolean(AUTO_FIX_PRONOUNS, settings.autoFixPronouns)
            .putBoolean(AUTO_FIX_NAMES, settings.autoFixNames)
            .putBoolean(DEBUG_OVERLAY, settings.debugOverlay)
            .putBoolean(TAP_BUBBLE_TO_PEEK, settings.tapBubbleToPeek)
}
