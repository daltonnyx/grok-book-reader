package com.grokbookreader.app.playback

enum class ReaderPhase {
    IDLE,
    CAPTURING,
    TRANSLATING,
    SYNTHESIZING,
    PLAYING,
    PAUSED,
    ERROR,
    WATCHING_FOR_NEXT_PAGE,
}

data class ReaderUiState(
    val phase: ReaderPhase = ReaderPhase.IDLE,
    val status: String = "Ready",
    val originalText: String = "",
    val translatedText: String = "",
    val showCard: Boolean = false,
    val overlayRunning: Boolean = false,
    val autoNext: Boolean = false,
    val captureReady: Boolean = false,
    val error: String? = null,
    /** v60: compact label of the current scene, empty when unknown or scene context is off. */
    val sceneLabel: String = "",
)
