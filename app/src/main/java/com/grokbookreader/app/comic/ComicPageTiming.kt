package com.grokbookreader.app.comic

import android.os.SystemClock
import android.util.Log

/** v65: per-stage timing for one comic page, from capture to the last stamp. */
class ComicPageTiming(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {
    private val start = clock()
    private var captureEnd = -1L
    private var ocrEnd = -1L
    private var requestSent = -1L
    private var firstByte = -1L
    private var firstStamp = -1L
    private var lastStamp = -1L
    private var end = -1L
    /** v68: true only when content deltas were actually received from the stream. */
    var streamed: Boolean = false
    var streamDeltas: Int = 0
    var fallbackReason: String? = null
    var ocrDetail: String = ""
    var visionEncodeMs: Long = -1
    var artDetectMs: Long = -1
    var groupMs: Long = -1
    var regionMs: Long = -1
    var cacheLookupMs: Long = -1
    var visionWaitMs: Long = -1

    @Synchronized fun noteStreamOutcome(deltas: Int, reason: String?) {
        streamDeltas = deltas
        streamed = deltas > 0
        if (reason != null) fallbackReason = reason
    }
    var cached: Boolean = false
    var mandatoryGlossary: String? = null
    var artFrameDetail: String? = null

    private fun since(t: Long): Long = if (t < 0) -1 else t - start

    @Synchronized fun markCaptureEnd() { captureEnd = clock() }
    @Synchronized fun markOcrEnd() { ocrEnd = clock() }
    @Synchronized fun markRequestSent() { if (requestSent < 0) requestSent = clock() }
    @Synchronized fun markFirstByte() { if (firstByte < 0) firstByte = clock() }
    @Synchronized fun markStamp() {
        val now = clock()
        if (firstStamp < 0) firstStamp = now
        lastStamp = now
    }
    @Synchronized fun markEnd() { if (end < 0) end = clock() }

    private fun fmt(v: Long): String = if (v < 0) "-" else v.toString() + " ms"

    @Synchronized fun summary(): String = buildString {
        append("Comic timing: capture ").append(fmt(since(captureEnd)))
        append(", OCR done ").append(fmt(since(ocrEnd)))
        append(", request sent ").append(fmt(since(requestSent)))
        append(", first byte ").append(fmt(since(firstByte)))
        if (requestSent >= 0 && firstByte >= 0) append(" (sent→first byte ").append(firstByte - requestSent).append(" ms)")
        append(", first bubble stamped ").append(fmt(since(firstStamp)))
        append(", last bubble stamped ").append(fmt(since(lastStamp)))
        append(", total ").append(fmt(since(end)))
        if (cached) append(" (cached)")
        if (ocrDetail.isNotBlank()) append(" [OCR: ").append(ocrDetail).append("]")
        val sub = buildList {
            if (artDetectMs >= 0) add("art " + artDetectMs + " ms")
            if (groupMs >= 0) add("group " + groupMs + " ms")
            if (regionMs >= 0) add("region " + regionMs + " ms")
            if (cacheLookupMs >= 0) add("cache " + cacheLookupMs + " ms")
            if (visionWaitMs >= 0) add("visionWait " + visionWaitMs + " ms")
        }
        if (sub.isNotEmpty()) append(" [prep: ").append(sub.joinToString(", ")).append("]")
        if (visionEncodeMs >= 0) append(" [vision encode ").append(visionEncodeMs).append(" ms, parallel with OCR]")
        if (streamed) append(" (streamed")
        if (streamed && streamDeltas > 0) append(", ").append(streamDeltas).append(" deltas")
        if (streamed) append(")")
        artFrameDetail?.let { append(" [").append(it).append("]") }
        mandatoryGlossary?.let { append(" [mandatory glossary: ").append(it).append("]") }
        fallbackReason?.let { append(" (fallback: ").append(it).append(")") }
    }

    fun publish() {
        markEnd()
        val text = summary()
        latest = text
        Log.i("ComicTiming", text)
    }

    companion object {
        @Volatile
        var latest: String = "No comic page timed yet."
    }
}
