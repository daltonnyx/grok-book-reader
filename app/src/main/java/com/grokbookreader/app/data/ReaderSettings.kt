package com.grokbookreader.app.data

object ReaderSettings {
    const val MIN_PAGE_TURN_DELAY_MS = 300L
    const val MAX_PAGE_TURN_DELAY_MS = 3000L
    const val PAGE_TURN_DELAY_STEP_MS = 100L
    const val DEFAULT_PAGE_TURN_DELAY_MS = 1100L
    const val MIN_EARLY_TURN_LEAD_SECONDS = 0
    const val MAX_EARLY_TURN_LEAD_SECONDS = 15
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

    fun sanitizeMaxMemoryPromptChars(value: Int): Int {
        val clamped = value.coerceIn(MIN_MAX_MEMORY_PROMPT_CHARS, MAX_MAX_MEMORY_PROMPT_CHARS)
        val stepped = ((clamped + MAX_MEMORY_PROMPT_CHARS_STEP / 2) / MAX_MEMORY_PROMPT_CHARS_STEP) * MAX_MEMORY_PROMPT_CHARS_STEP
        return stepped.coerceIn(MIN_MAX_MEMORY_PROMPT_CHARS, MAX_MAX_MEMORY_PROMPT_CHARS)
    }

    fun sanitize(settings: AppSettings): AppSettings = settings.copy(
        pageTurnDelayMs = sanitizeDelayMs(settings.pageTurnDelayMs),
        earlyTurnLeadSeconds = sanitizeLeadSeconds(settings.earlyTurnLeadSeconds),
        speechSpeed = settings.speechSpeed.coerceIn(0.7f, 1.5f),
        maxGlossaryTerms = sanitizeMaxGlossaryTerms(settings.maxGlossaryTerms),
        maxMemoryPromptChars = sanitizeMaxMemoryPromptChars(settings.maxMemoryPromptChars),
    )
}
