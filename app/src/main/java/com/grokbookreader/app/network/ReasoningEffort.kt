package com.grokbookreader.app.network

import org.json.JSONObject

/** v57: reasoning effort supported by each known model. Unknown models get no parameter. */
object ReasoningEffort {
    data class Support(val levels: List<String>, val default: String)

    private val models = linkedMapOf(
        "grok-4.3" to Support(listOf("none", "low", "medium", "high", "xhigh"), "none"),
        "grok-4.5" to Support(listOf("low", "medium", "high"), "low"),
        "grok-4.6" to Support(listOf("low", "medium", "high", "xhigh"), "low"),
        "grok-4.7" to Support(listOf("low", "medium", "high", "xhigh"), "low"),
    )

    fun supportedLevels(model: String): List<String> = models[model]?.levels ?: emptyList()

    fun effective(model: String, saved: Map<String, String>): String? {
        val support = models[model] ?: return null
        return saved[model]?.takeIf { it in support.levels } ?: support.default
    }

    fun withChoice(saved: Map<String, String>, model: String, effort: String): Map<String, String> =
        if (effort in supportedLevels(model)) saved + (model to effort) else saved

    fun encode(saved: Map<String, String>): String =
        JSONObject().also { json -> saved.forEach { (model, effort) -> json.put(model, effort) } }.toString()

    fun decode(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { model ->
                    val effort = json.optString(model)
                    if (effort in supportedLevels(model)) put(model, effort)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun isReasoningError(status: Int, body: String): Boolean {
        if (status != 400) return false
        val text = body.lowercase()
        return text.contains("reasoning") || text.contains("effort")
    }
}
