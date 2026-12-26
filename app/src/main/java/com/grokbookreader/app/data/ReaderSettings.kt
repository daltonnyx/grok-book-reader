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

    fun storedBoolean(value: Boolean?, default: Boolean): Boolean = value ?: default

    fun sanitizeDelayMs(value: Long): Long {
        val clamped = value.coerceIn(MIN_PAGE_TURN_DELAY_MS, MAX_PAGE_TURN_DELAY_MS)
        val stepped = ((clamped + PAGE_TURN_DELAY_STEP_MS / 2) / PAGE_TURN_DELAY_STEP_MS) * PAGE_TURN_DELAY_STEP_MS
        return stepped.coerceIn(MIN_PAGE_TURN_DELAY_MS, MAX_PAGE_TURN_DELAY_MS)
    }

    fun sanitizeLeadSeconds(value: Int): Int =
        value.coerceIn(MIN_EARLY_TURN_LEAD_SECONDS, MAX_EARLY_TURN_LEAD_SECONDS)

    fun sanitize(settings: AppSettings): AppSettings = settings.copy(
        pageTurnDelayMs = sanitizeDelayMs(settings.pageTurnDelayMs),
        earlyTurnLeadSeconds = sanitizeLeadSeconds(settings.earlyTurnLeadSeconds),
        speechSpeed = settings.speechSpeed.coerceIn(0.7f, 1.5f),
    )
}
