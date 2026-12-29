package com.grokbookreader.app.data

object ReaderSettings {
    const val MIN_PAGE_TURN_DELAY_MS = 300L
    const val MAX_PAGE_TURN_DELAY_MS = 3000L
    const val PAGE_TURN_DELAY_STEP_MS = 100L
    const val DEFAULT_PAGE_TURN_DELAY_MS = 1100L
    const val MIN_EARLY_TURN_LEAD_SECONDS = 0
    const val MAX_EARLY_TURN_LEAD_SECONDS = 25
    const val DEFAULT_EARLY_TURN_LEAD_SECONDS = 6
    const val DEFAULT_RETURN_TO_PAGE_AFTER_PREFETCH = true
    const val MIN_MAX_GLOSSARY_TERMS = 10
    const val MAX_MAX_GLOSSARY_TERMS = 100
    const val MAX_GLOSSARY_TERMS_STEP = 5
    const val DEFAULT_MAX_GLOSSARY_TERMS = 100
    const val MIN_MAX_MEMORY_PROMPT_CHARS = 1000
    const val MAX_MAX_MEMORY_PROMPT_CHARS = 5000
    const val MAX_MEMORY_PROMPT_CHARS_STEP = 500
    const val DEFAULT_MAX_MEMORY_PROMPT_CHARS = 5000
    const val MIN_MAX_RELATIONSHIPS = 10
    const val MAX_MAX_RELATIONSHIPS = 60
    const val MAX_RELATIONSHIPS_STEP = 5
    const val DEFAULT_MAX_RELATIONSHIPS = 60
    const val MIN_COMIC_BUBBLE_OPACITY = 0.30f
    const val MAX_COMIC_BUBBLE_OPACITY = 1.0f
    const val DEFAULT_COMIC_BUBBLE_OPACITY = 1.0f
    const val COMIC_BUBBLE_OPACITY_STEP = 0.05f

    fun storedBoolean(value: Boolean?, default: Boolean): Boolean = value ?: default

    fun sanitizeDelayMs(value: Long): Long {
        val clamped = value.coerceIn(MIN_PAGE_TURN_DELAY_MS, MAX_PAGE_TURN_DELAY_MS)
        val stepped = ((clamped + PAGE_TURN_DELAY_STEP_MS / 2) / PAGE_TURN_DELAY_STEP_MS) * PAGE_TURN_DELAY_STEP_MS
        return stepped.coerceIn(MIN_PAGE_TURN_DELAY_MS, MAX_PAGE_TURN_DELAY_MS)
    }

    fun sanitizeLeadSeconds(value: Int): Int =
        value.coerceIn(MIN_EARLY_TURN_LEAD_SECONDS, MAX_EARLY_TURN_LEAD_SECONDS)

    fun sanitizeMaxGlossaryTerms(value: Int): Int {
        val clamped = value.coerceIn(MIN_MAX_GLOSSARY_TERMS, MAX_MAX_GLOSSARY_TERMS)
        val stepped = ((clamped + MAX_GLOSSARY_TERMS_STEP / 2) / MAX_GLOSSARY_TERMS_STEP) * MAX_GLOSSARY_TERMS_STEP
        return stepped.coerceIn(MIN_MAX_GLOSSARY_TERMS, MAX_MAX_GLOSSARY_TERMS)
    }

    fun sanitizeMaxRelationships(value: Int): Int {
        val clamped = value.coerceIn(MIN_MAX_RELATIONSHIPS, MAX_MAX_RELATIONSHIPS)
        val stepped = ((clamped + MAX_RELATIONSHIPS_STEP / 2) / MAX_RELATIONSHIPS_STEP) * MAX_RELATIONSHIPS_STEP
        return stepped.coerceIn(MIN_MAX_RELATIONSHIPS, MAX_MAX_RELATIONSHIPS)
    }

    fun sanitizeMaxMemoryPromptChars(value: Int): Int {
        val clamped = value.coerceIn(MIN_MAX_MEMORY_PROMPT_CHARS, MAX_MAX_MEMORY_PROMPT_CHARS)
        val stepped = ((clamped + MAX_MEMORY_PROMPT_CHARS_STEP / 2) / MAX_MEMORY_PROMPT_CHARS_STEP) * MAX_MEMORY_PROMPT_CHARS_STEP
        return stepped.coerceIn(MIN_MAX_MEMORY_PROMPT_CHARS, MAX_MAX_MEMORY_PROMPT_CHARS)
    }

    fun sanitizeComicBubbleOpacity(value: Float): Float {
        val clamped = value.coerceIn(MIN_COMIC_BUBBLE_OPACITY, MAX_COMIC_BUBBLE_OPACITY)
        val stepped = kotlin.math.round(clamped / COMIC_BUBBLE_OPACITY_STEP) * COMIC_BUBBLE_OPACITY_STEP
        return stepped.coerceIn(MIN_COMIC_BUBBLE_OPACITY, MAX_COMIC_BUBBLE_OPACITY)
    }

    fun comicBubbleBackgroundAlpha(opacity: Float): Int {
        val safe = opacity.coerceIn(MIN_COMIC_BUBBLE_OPACITY, MAX_COMIC_BUBBLE_OPACITY)
        return kotlin.math.round(safe * 255f).toInt().coerceIn(0, 255)
    }

    fun sanitize(settings: AppSettings): AppSettings = settings.copy(
        pageTurnDelayMs = sanitizeDelayMs(settings.pageTurnDelayMs),
        earlyTurnLeadSeconds = sanitizeLeadSeconds(settings.earlyTurnLeadSeconds),
        speechSpeed = settings.speechSpeed.coerceIn(0.7f, 1.5f),
        maxGlossaryTerms = sanitizeMaxGlossaryTerms(settings.maxGlossaryTerms),
        maxMemoryPromptChars = sanitizeMaxMemoryPromptChars(settings.maxMemoryPromptChars),
        maxRelationships = sanitizeMaxRelationships(settings.maxRelationships),
        comicBubbleOpacity = sanitizeComicBubbleOpacity(settings.comicBubbleOpacity),
    )
}
