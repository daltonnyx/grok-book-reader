package com.grokbookreader.app.usage

import org.json.JSONObject

data class TokenUsage(
    val inputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val outputTokens: Long = 0,
) {
    val totalTokens: Long
        get() = inputTokens + cachedTokens + outputTokens
}

object XaiUsageParser {
    fun parseChatCompletions(body: String): TokenUsage = parse(body) { usage ->
        TokenUsage(
            inputTokens = usage.optLong("prompt_tokens", 0L).coerceAtLeast(0L),
            cachedTokens = cachedTokens(usage, "prompt_tokens_details"),
            outputTokens = usage.optLong("completion_tokens", 0L).coerceAtLeast(0L),
        )
    }

    fun parseResponses(body: String): TokenUsage = parse(body) { usage ->
        TokenUsage(
            inputTokens = usage.optLong("input_tokens", 0L).coerceAtLeast(0L),
            cachedTokens = cachedTokens(usage, "input_tokens_details"),
            outputTokens = usage.optLong("output_tokens", 0L).coerceAtLeast(0L),
        )
    }

    private fun parse(body: String, reader: (JSONObject) -> TokenUsage): TokenUsage {
        if (body.isBlank()) return TokenUsage()
        return runCatching {
            val usage = JSONObject(body).optJSONObject("usage") ?: return TokenUsage()
            reader(usage)
        }.getOrDefault(TokenUsage())
    }

    private fun cachedTokens(usage: JSONObject, detailsKey: String): Long {
        val details = usage.optJSONObject(detailsKey) ?: return 0L
        return details.optLong("cached_tokens", 0L).coerceAtLeast(0L)
    }
}
