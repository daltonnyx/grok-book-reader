package com.grokbookreader.app.usage

data class LlmRates(
    val uncachedInputPerMillion: Double,
    val cachedInputPerMillion: Double,
    val outputPerMillion: Double,
)

object XaiPricing {
    const val TTS_USD_PER_MILLION_CHARACTERS = 15.00

    private val standardRates = LlmRates(1.25, 0.20, 2.50)
    private val premiumRates = LlmRates(2.00, 0.50, 6.00)
    private val fastRates = LlmRates(0.20, 0.05, 0.50)

    fun ratesFor(model: String): LlmRates {
        val id = model.trim().lowercase()
        return when {
            id.contains("fast") -> fastRates
            id.startsWith("grok-4.5") || id.startsWith("grok-4.6") || id.startsWith("grok-4.7") -> premiumRates
            id.startsWith("grok-4.20") || id.startsWith("grok-4.3") -> standardRates
            else -> standardRates
        }
    }

    fun llmCostUsd(
        model: String,
        inputTokens: Long,
        cachedTokens: Long,
        outputTokens: Long,
    ): Double {
        val rates = ratesFor(model)
        val cached = cachedTokens.coerceAtLeast(0L)
        val uncached = (inputTokens - cached).coerceAtLeast(0L)
        val output = outputTokens.coerceAtLeast(0L)
        return uncached / 1_000_000.0 * rates.uncachedInputPerMillion +
            cached / 1_000_000.0 * rates.cachedInputPerMillion +
            output / 1_000_000.0 * rates.outputPerMillion
    }

    fun ttsCostUsd(characters: Long): Double =
        characters.coerceAtLeast(0L) / 1_000_000.0 * TTS_USD_PER_MILLION_CHARACTERS
}
