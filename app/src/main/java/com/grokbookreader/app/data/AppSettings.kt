package com.grokbookreader.app.data

enum class CaptureMode {
    AUTO,
    OCR_ONLY,
    ACCESSIBILITY_ONLY,
}

data class AppSettings(
    val sourceLanguage: String = "en",
    val targetLanguage: String = "vi",
    val translationModel: String = "grok-4.20-non-reasoning",
    val voiceId: String = "eve",
    val speechSpeed: Float = 1.0f,
    val captureMode: CaptureMode = CaptureMode.AUTO,
    val autoTurnPage: Boolean = false,
    val showTranslationOverlay: Boolean = true,
    val showOriginalText: Boolean = false,
)
