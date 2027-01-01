package com.grokbookreader.app.comic

import org.json.JSONObject

/**
 * v65: incremental parser for the comic translation JSON while it streams in.
 * Feed decoded text (already joined from SSE deltas); each call returns the bubble items
 * whose objects have just been completed. Safe across arbitrary chunk boundaries.
 */
class ComicStreamParser {
    private val buffer = StringBuilder()
    private var scan = 0
    private var arrayStart = -1
    private var arrayDone = false
    private var depth = 0
    private var inString = false
    private var escaped = false
    private var objectStart = -1
    private var started = false
    val completed = mutableListOf<JSONObject>()

    val text: String get() = buffer.toString()

    /** Appends [chunk] and returns newly completed bubble item objects. */
    fun append(chunk: String): List<JSONObject> {
        buffer.append(chunk)
        val fresh = mutableListOf<JSONObject>()
        if (arrayDone) return fresh
        if (arrayStart < 0) {
            val idx = findBubblesArray(buffer)
            if (idx < 0) return fresh
            arrayStart = idx
            scan = idx + 1
        }
        while (scan < buffer.length) {
            val c = buffer[scan]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == '"') {
                    inString = false
                }
                scan++
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) objectStart = scan
                    depth++
                    started = true
                }
                '[' -> if (started || depth > 0) depth++
                '}' -> {
                    depth--
                    if (depth == 0 && objectStart >= 0) {
                        val raw = buffer.substring(objectStart, scan + 1)
                        runCatching { JSONObject(raw) }.getOrNull()?.let {
                            completed += it
                            fresh += it
                        }
                        objectStart = -1
                    }
                }
                ']' -> {
                    if (depth == 0) {
                        arrayDone = true
                        scan++
                        return fresh
                    }
                    depth--
                }
            }
            scan++
        }
        return fresh
    }

    /** Index of the '[' that opens the top-level "bubbles" (or "translations") array, or -1. */
    private fun findBubblesArray(sb: StringBuilder): Int {
        for (key in listOf("\"bubbles\"", "\"translations\"")) {
            var from = 0
            while (true) {
                val k = sb.indexOf(key, from)
                if (k < 0) break
                var i = k + key.length
                while (i < sb.length && sb[i].isWhitespace()) i++
                if (i < sb.length && sb[i] == ':') {
                    i++
                    while (i < sb.length && sb[i].isWhitespace()) i++
                    if (i < sb.length) return if (sb[i] == '[') i else -1
                }
                from = k + key.length
            }
        }
        return -1
    }

    companion object {
        /** Extracts the content delta from one SSE "data:" payload of a chat completion chunk. */
        fun chatDelta(data: String): String? {
            val t = data.trim()
            if (t.isEmpty() || t == "[DONE]") return null
            val obj = runCatching { JSONObject(t) }.getOrNull() ?: return null
            val choices = obj.optJSONArray("choices") ?: return null
            val first = choices.optJSONObject(0) ?: return null
            val delta = first.optJSONObject("delta") ?: return null
            if (!delta.has("content") || delta.isNull("content")) return null
            return delta.optString("content").takeIf { it.isNotEmpty() }
        }
    }
}
