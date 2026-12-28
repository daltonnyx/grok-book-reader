package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicAutoTurnFilter
import com.grokbookreader.app.comic.ComicBubble
import com.grokbookreader.app.comic.ComicRect
import org.junit.Test

class ComicAutoTurnFilterTest {
    private val own = "com.grokbookreader.app"
    private val reader = "com.example.manga"

    @Test
    fun ignoresSystemUiOwnPackageOtherAppsAndInactiveSession() {
        assertThat(decide(eventPackage = "com.android.systemui").ignore).isTrue()
        assertThat(decide(eventPackage = own).ignore).isTrue()
        assertThat(decide(eventPackage = "android").ignore).isTrue()
        assertThat(decide(eventPackage = null).ignore).isTrue()
        assertThat(decide(eventPackage = "com.other.reader").ignore).isTrue()
        assertThat(decide(sessionActive = false).ignore).isTrue()
    }

    @Test
    fun ignoresCooldownInFlightAndContentTicks() {
        assertThat(decide(captureInFlight = true).ignore).isTrue()
        assertThat(decide(nowMs = 1_500L, lastStampMutationMs = 1_000L).ignore).isTrue()
        assertThat(decide(scrollOrWindowChange = false).ignore).isTrue()
        assertThat(decide(scrollOrWindowChange = false).clearStampsImmediately).isFalse()
    }

    @Test
    fun clearsImmediatelyOnTargetScrollOrWindowChange() {
        val decision = decide(nowMs = 3_000L, lastStampMutationMs = 1_000L)
        assertThat(decision.ignore).isFalse()
        assertThat(decision.clearStampsImmediately).isTrue()
        assertThat(decision.scheduleRetranslate).isTrue()
    }

    @Test
    fun pausedScrollClearsStampsWithoutRetranslating() {
        val pausedScroll = decide(paused = true, scrollOrWindowChange = true, nowMs = 3_000L, lastStampMutationMs = 1_000L)
        assertThat(pausedScroll.ignore).isFalse()
        assertThat(pausedScroll.clearStampsImmediately).isTrue()
        assertThat(pausedScroll.scheduleRetranslate).isFalse()

        val pausedTick = decide(paused = true, scrollOrWindowChange = false)
        assertThat(pausedTick.ignore).isTrue()
        assertThat(pausedTick.clearStampsImmediately).isFalse()
        assertThat(pausedTick.scheduleRetranslate).isFalse()
    }

    @Test
    fun skipsRetranslatingAnUnchangedPageFingerprint() {
        val bubbles = listOf(ComicBubble(1, "Hello there", ComicRect(0, 0, 40, 20)))
        val fingerprint = ComicAutoTurnFilter.pageFingerprint(bubbles)
        assertThat(
            ComicAutoTurnFilter.isSamePage(
                previousFingerprint = fingerprint,
                nextFingerprint = fingerprint,
                previousText = "Hello there",
                nextText = "Hello there",
            ),
        ).isTrue()
        assertThat(
            ComicAutoTurnFilter.isSamePage(
                previousFingerprint = fingerprint,
                nextFingerprint = ComicAutoTurnFilter.pageFingerprint(
                    listOf(ComicBubble(1, "A completely different page of dialogue", ComicRect(0, 0, 40, 20))),
                ),
                previousText = "Hello there",
                nextText = "A completely different page of dialogue",
            ),
        ).isFalse()
    }

    private fun decide(
        sessionActive: Boolean = true,
        eventPackage: String? = reader,
        scrollOrWindowChange: Boolean = true,
        captureInFlight: Boolean = false,
        nowMs: Long = 5_000L,
        lastStampMutationMs: Long = 0L,
        paused: Boolean = false,
    ) = ComicAutoTurnFilter.decide(
        sessionActive = sessionActive,
        eventPackage = eventPackage,
        ownPackage = own,
        targetPackage = reader,
        scrollOrWindowChange = scrollOrWindowChange,
        captureInFlight = captureInFlight,
        nowMs = nowMs,
        lastStampMutationMs = lastStampMutationMs,
        autoTranslateEnabled = true,
        paused = paused,
    )
}
