package com.grokbookreader.app.comic

import com.grokbookreader.app.playback.ManualPageTurnDetector
import java.security.MessageDigest

data class ComicAutoTurnDecision(
    val ignore: Boolean,
    val clearStampsImmediately: Boolean,
    val scheduleRetranslate: Boolean,
)

object ComicAutoTurnFilter {
    const val COOLDOWN_MS = 1_000L

    fun isIgnoredPackage(eventPackage: String?, ownPackage: String): Boolean {
        if (eventPackage.isNullOrBlank()) return true
        if (eventPackage == ownPackage) return true
        if (eventPackage == "com.android.systemui") return true
        if (eventPackage == "android") return true
        return false
    }

    fun decide(
        sessionActive: Boolean,
        eventPackage: String?,
        ownPackage: String,
        targetPackage: String?,
        scrollOrWindowChange: Boolean,
        captureInFlight: Boolean,
        nowMs: Long,
        lastStampMutationMs: Long,
        autoTranslateEnabled: Boolean,
        paused: Boolean = false,
        replaceInFlight: Boolean = false,
        debouncePending: Boolean = false,
        userScroll: Boolean = false,
    ): ComicAutoTurnDecision {
        if (!sessionActive) return ignored()
        if (isIgnoredPackage(eventPackage, ownPackage)) return ignored()
        if (targetPackage.isNullOrBlank() || eventPackage != targetPackage) return ignored()
        if (captureInFlight && !replaceInFlight) return ignored()
        if (lastStampMutationMs > 0L && nowMs - lastStampMutationMs < COOLDOWN_MS) {
            // Keep suppressing noisy window changes after showing stamps, but never drop a swipe
            // that interrupts processing or another swipe during the settle window.
            val interruptible = replaceInFlight && (userScroll || captureInFlight || debouncePending)
            if (!interruptible) return ignored()
        }
        if (!scrollOrWindowChange) return ignored()
        return ComicAutoTurnDecision(
            ignore = false,
            clearStampsImmediately = true,
            scheduleRetranslate = autoTranslateEnabled && !paused,
        )
    }

    fun pageFingerprint(bubbles: List<ComicBubble>): String {
        val normalized = bubbles.joinToString("\n") { bubble ->
            bubble.sourceText.trim().lowercase().replace(Regex("\\s+"), " ")
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { byte -> "%02x".format(byte) }
    }

    fun isSamePage(
        previousFingerprint: String,
        nextFingerprint: String,
        previousText: String,
        nextText: String,
    ): Boolean {
        if (previousFingerprint.isNotBlank() && previousFingerprint == nextFingerprint) return true
        if (previousText.isBlank() || nextText.isBlank()) return false
        return !ManualPageTurnDetector.isMeaningfullyDifferentPage(previousText, nextText)
    }

    private fun ignored() = ComicAutoTurnDecision(
        ignore = true,
        clearStampsImmediately = false,
        scheduleRetranslate = false,
    )
}
