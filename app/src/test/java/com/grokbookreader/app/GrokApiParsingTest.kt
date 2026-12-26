package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.network.GrokApiClient
import org.junit.Test

class GrokApiParsingTest {
    @Test
    fun parseChatContentReadsAssistantMessage() {
        val body = """
            {"choices":[{"message":{"role":"assistant","content":"Xin chào thế giới."}}]}
        """.trimIndent()
        assertThat(GrokApiClient.parseChatContent(body)).isEqualTo("Xin chào thế giới.")
    }

    @Test
    fun parseVoicesReadsCatalog() {
        val body = """
            {"voices":[{"voice_id":"eve","name":"Eve","language":"multilingual","gender":"female"}]}
        """.trimIndent()
        val voices = GrokApiClient.parseVoices(body)
        assertThat(voices).hasSize(1)
        assertThat(voices[0].voiceId).isEqualTo("eve")
        assertThat(voices[0].name).isEqualTo("Eve")
    }

    @Test
    fun parseModelIdsReadsOpenAiStyleList() {
        val body = """
            {"data":[{"id":"grok-4.20-non-reasoning"},{"id":"grok-4.7"}]}
        """.trimIndent()
        assertThat(GrokApiClient.parseModelIds(body))
            .containsExactly("grok-4.20-non-reasoning", "grok-4.7")
            .inOrder()
    }

    @Test
    fun parseResponsesContentReadsOutputText() {
        val body = """
            {"output":[{"type":"message","content":[{"type":"output_text","text":"Xin chào."}]}]}
        """.trimIndent()
        assertThat(GrokApiClient.parseResponsesContent(body)).isEqualTo("Xin chào.")
    }
}
