package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.usage.InMemoryUsageStatsPersistence
import com.grokbookreader.app.usage.TokenUsage
import com.grokbookreader.app.usage.UsageStatsIds
import com.grokbookreader.app.usage.UsageStatsRepository
import com.grokbookreader.app.usage.XaiPricing
import com.grokbookreader.app.usage.XaiUsageParser
import org.junit.Test

class UsageStatsTest {
    @Test
    fun pricingUsesUncachedCachedAndOutputRatesForKnownModelsAndTts() {
        val input = 1_000_000L
        val cached = 400_000L
        val output = 200_000L

        val standard = XaiPricing.llmCostUsd("grok-4.20-non-reasoning", input, cached, output)
        assertThat(standard).isWithin(1e-9).of(0.6 * 1.25 + 0.4 * 0.20 + 0.2 * 2.50)

        val premium = XaiPricing.llmCostUsd("grok-4.7", input, cached, output)
        assertThat(premium).isWithin(1e-9).of(0.6 * 2.00 + 0.4 * 0.50 + 0.2 * 6.00)

        val fast = XaiPricing.llmCostUsd("grok-4-1-fast", input, cached, output)
        assertThat(fast).isWithin(1e-9).of(0.6 * 0.20 + 0.4 * 0.05 + 0.2 * 0.50)

        val fallback = XaiPricing.llmCostUsd("unknown-model", input, cached, output)
        assertThat(fallback).isWithin(1e-9).of(standard)

        assertThat(XaiPricing.ttsCostUsd(1_000_000L)).isWithin(1e-9).of(15.00)
        assertThat(XaiPricing.ttsCostUsd(2_000L)).isWithin(1e-9).of(0.03)

        val overCached = XaiPricing.llmCostUsd("grok-4.3", 100, 250, 0)
        assertThat(overCached).isWithin(1e-12).of(250 / 1_000_000.0 * 0.20)
    }

    @Test
    fun usageParserReadsChatCompletionsResponsesAndMissingUsage() {
        val chat = XaiUsageParser.parseChatCompletions(
            """
            {"choices":[],"usage":{"prompt_tokens":1200,"completion_tokens":340,"prompt_tokens_details":{"cached_tokens":200}}}
            """.trimIndent(),
        )
        assertThat(chat.inputTokens).isEqualTo(1200)
        assertThat(chat.cachedTokens).isEqualTo(200)
        assertThat(chat.outputTokens).isEqualTo(340)

        val responses = XaiUsageParser.parseResponses(
            """
            {"output_text":"Hi","usage":{"input_tokens":800,"output_tokens":90,"input_tokens_details":{"cached_tokens":50}}}
            """.trimIndent(),
        )
        assertThat(responses.inputTokens).isEqualTo(800)
        assertThat(responses.cachedTokens).isEqualTo(50)
        assertThat(responses.outputTokens).isEqualTo(90)

        assertThat(XaiUsageParser.parseChatCompletions("""{"choices":[]}""")).isEqualTo(TokenUsage())
        assertThat(XaiUsageParser.parseResponses("not-json")).isEqualTo(TokenUsage())
        assertThat(XaiUsageParser.parseChatCompletions("")).isEqualTo(TokenUsage())
    }

    @Test
    fun repositoryAccumulatesPerBookUnassignedTotalsAndResets() {
        val persistence = InMemoryUsageStatsPersistence()
        var now = 10L
        val repository = UsageStatsRepository(persistence, clock = { now })

        repository.recordTranslation(
            bookProfileId = "book-1",
            bookTitle = "Harbor",
            model = "grok-4.20-non-reasoning",
            usage = TokenUsage(inputTokens = 1_000_000, cachedTokens = 0, outputTokens = 0),
        )
        repository.recordMemory(
            bookProfileId = "book-1",
            bookTitle = "Harbor",
            model = "grok-4.7",
            usage = TokenUsage(inputTokens = 500_000, cachedTokens = 100_000, outputTokens = 50_000),
        )
        repository.recordTts("book-1", "Harbor", 2_000)
        repository.recordPageRead("book-1", "Harbor")

        now = 20L
        repository.recordTranslation(
            bookProfileId = null,
            bookTitle = null,
            model = "grok-4-1-fast",
            usage = TokenUsage(inputTokens = 1_000_000, cachedTokens = 0, outputTokens = 0),
        )
        repository.recordPageRead(null, null)

        val harbor = repository.current().books.first { it.bookProfileId == "book-1" }
        assertThat(harbor.bookTitle).isEqualTo("Harbor")
        assertThat(harbor.pagesRead).isEqualTo(1)
        assertThat(harbor.translationInputTokens).isEqualTo(1_000_000)
        assertThat(harbor.translationCostUsd).isWithin(1e-9).of(1.25)
        assertThat(harbor.memoryCostUsd).isWithin(1e-9).of(0.4 * 2.00 + 0.1 * 0.50 + 0.05 * 6.00)
        assertThat(harbor.ttsCharacters).isEqualTo(2_000)
        assertThat(harbor.ttsCostUsd).isWithin(1e-9).of(0.03)

        val unassigned = repository.current().books.first { it.bookProfileId == UsageStatsIds.UNASSIGNED }
        assertThat(unassigned.bookTitle).isEqualTo(UsageStatsIds.UNASSIGNED_TITLE)
        assertThat(unassigned.pagesRead).isEqualTo(1)
        assertThat(unassigned.translationCostUsd).isWithin(1e-9).of(0.20)

        val total = repository.current().grandTotal()
        assertThat(total.pagesRead).isEqualTo(2)
        assertThat(total.translationInputTokens).isEqualTo(2_000_000)
        assertThat(total.memoryInputTokens).isEqualTo(500_000)
        assertThat(total.ttsCharacters).isEqualTo(2_000)
        assertThat(total.totalCostUsd).isWithin(1e-9).of(harbor.totalCostUsd + unassigned.totalCostUsd)

        val reloaded = UsageStatsRepository(persistence, clock = { 30L })
        assertThat(reloaded.current().books).hasSize(2)
        assertThat(reloaded.current().grandTotal().pagesRead).isEqualTo(2)

        reloaded.resetBook("book-1")
        assertThat(reloaded.current().books.map { it.bookProfileId }).containsExactly(UsageStatsIds.UNASSIGNED)

        reloaded.resetAll()
        assertThat(reloaded.current().books).isEmpty()
        assertThat(reloaded.current().grandTotal().totalCostUsd).isEqualTo(0.0)
    }
}
