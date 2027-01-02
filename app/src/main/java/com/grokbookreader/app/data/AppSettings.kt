package com.grokbookreader.app.data

import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.auth.XaiOAuthClient
import com.grokbookreader.app.capture.ReadingRegion

enum class CaptureMode {
    AUTO,
    OCR_ONLY,
    ACCESSIBILITY_ONLY,
}

enum class ReaderMode {
    AUDIO,
    COMIC_OVERLAY,
}

enum class ComicReadingDirection {
    AUTO,
    RTL,
    LTR,
}

enum class ComicOcrScript {
    AUTO,
    LATIN,
    JAPANESE,
    CHINESE,
    KOREAN,
}

data class AppSettings(
    val sourceLanguage: String = "en",
    val targetLanguage: String = "vi",
    val translationModel: String = "grok-4.20-non-reasoning",
    val voiceId: String = "eve",
    val speechSpeed: Float = 1.0f,
    val captureMode: CaptureMode = CaptureMode.AUTO,
    val autoTurnPage: Boolean = false,
    val detectManualPageTurn: Boolean = true,
    val summarizeUnspeakableBlocks: Boolean = true,
    val saveBookPageCache: Boolean = true,
    val useBookPageCache: Boolean = true,
    val showTranslationOverlay: Boolean = true,
    val showOriginalText: Boolean = false,
    val authMode: AuthMode = AuthMode.OAUTH,
    val oauthClientId: String = XaiOAuthClient.DEFAULT_CLIENT_ID,
    val useCustomRegion: Boolean = false,
    val regionLeft: Float = 0.06f,
    val regionTop: Float = 0.10f,
    val regionRight: Float = 0.94f,
    val regionBottom: Float = 0.90f,
    val pageTurnGesture: PageTurnGesture = PageTurnGesture.SWIPE_LEFT,
    val pageTurnDelayMs: Long = ReaderSettings.DEFAULT_PAGE_TURN_DELAY_MS,
    val prefetchNextPage: Boolean = true,
    val returnToPageAfterPrefetch: Boolean = ReaderSettings.DEFAULT_RETURN_TO_PAGE_AFTER_PREFETCH,
    val earlyTurnLeadSeconds: Int = ReaderSettings.DEFAULT_EARLY_TURN_LEAD_SECONDS,
    val maxGlossaryTerms: Int = ReaderSettings.DEFAULT_MAX_GLOSSARY_TERMS,
    val maxMemoryPromptChars: Int = ReaderSettings.DEFAULT_MAX_MEMORY_PROMPT_CHARS,
    val maxRelationships: Int = ReaderSettings.DEFAULT_MAX_RELATIONSHIPS,
    val readerMode: ReaderMode = ReaderMode.AUDIO,
    val comicUseVisionContext: Boolean = true,
    val comicReadingDirection: ComicReadingDirection = ComicReadingDirection.AUTO,
    val comicOcrScript: ComicOcrScript = ComicOcrScript.AUTO,
    val comicAutoTranslateOnPageTurn: Boolean = true,
    val comicBubbleOpacity: Float = ReaderSettings.DEFAULT_COMIC_BUBBLE_OPACITY,
    val detectBookChanges: Boolean = true,
    val autoSwitchRememberedBooks: Boolean = true,
    val reasoningEfforts: Map<String, String> = emptyMap(),
    val customVoiceId: String = "",
    val textNormalization: Boolean = true,
    val useBookPronunciations: Boolean = true,
    val audioQuality: AudioQuality = AudioQuality.HIGH,
    val naturalPauses: Boolean = true,
    /** v60: ask for and use the current scene (setting, mood, formality). */
    val useSceneContext: Boolean = true,
    /** v73: model and page-batch size for the low-priority background metadata/memory job. */
    val backgroundMetadataModel: String = "grok-4.20-non-reasoning",
    val backgroundBatchSize: Int = 3,
    /** v74: local post-translation pronoun rewrites. Off by default, including upgrades. */
    val autoFixPronouns: Boolean = false,
    /** v80: local name guards after comic/book translation. On by default. */
    val autoFixNames: Boolean = true,
    /** v75: draw OCR lines, group unions, bubble regions and placement path. */
    val debugOverlay: Boolean = false,
    /** v84: tapping a translated stamp toggles it between shown and see-through. */
    val tapBubbleToPeek: Boolean = true,
) {
    fun effectiveVoiceId(): String = customVoiceId.trim().ifBlank { voiceId }

    fun resolvedComicOcrScript(): ComicOcrScript {
        if (comicOcrScript != ComicOcrScript.AUTO) return comicOcrScript
        return when (sourceLanguage.lowercase()) {
            "ja" -> ComicOcrScript.JAPANESE
            "zh" -> ComicOcrScript.CHINESE
            "ko" -> ComicOcrScript.KOREAN
            else -> ComicOcrScript.LATIN
        }
    }

    fun comicReadsRightToLeft(): Boolean = when (comicReadingDirection) {
        ComicReadingDirection.RTL -> true
        ComicReadingDirection.LTR -> false
        ComicReadingDirection.AUTO -> sourceLanguage.equals("ja", ignoreCase = true)
    }

    fun readingRegion(): ReadingRegion =
        ReadingRegion(regionLeft, regionTop, regionRight, regionBottom).sanitized()

    fun withRegion(region: ReadingRegion, enabled: Boolean = true): AppSettings {
        val safe = region.sanitized()
        return copy(
            useCustomRegion = enabled,
            regionLeft = safe.left,
            regionTop = safe.top,
            regionRight = safe.right,
            regionBottom = safe.bottom,
        )
    }

    fun resetReadingRegion(): AppSettings = copy(
        useCustomRegion = false,
        regionLeft = 0f,
        regionTop = 0f,
        regionRight = 1f,
        regionBottom = 1f,
    )
}
