package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.capture.PageOverlapDeduper
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.PageTurnGesture
import com.grokbookreader.app.data.ReaderSettings
import com.grokbookreader.app.playback.PrefetchTrigger
import com.grokbookreader.app.translation.ReadingContext
import com.grokbookreader.app.translation.TranslationPrompt
import org.junit.Test

class PageTurnAndPrefetchTest {
    @Test
    fun settingsDefaultsMatchPageTurningSpec() {
        val settings = AppSettings()
        assertThat(settings.pageTurnGesture).isEqualTo(PageTurnGesture.SWIPE_LEFT)
        assertThat(settings.pageTurnDelayMs).isEqualTo(1100L)
        assertThat(settings.prefetchNextPage).isTrue()
        assertThat(settings.earlyTurnLeadSeconds).isEqualTo(6)
        assertThat(PageTurnGesture.SWIPE_LEFT.label).isEqualTo("Swipe Left")
        assertThat(PageTurnGesture.TAP_RIGHT_EDGE.label).isEqualTo("Tap Right Edge")
        assertThat(PageTurnGesture.SCROLL_DOWN.label).isEqualTo("Scroll Down")
        assertThat(PageTurnGesture.SWIPE_RIGHT.label).isEqualTo("Swipe Right")
        assertThat(PageTurnGesture.TAP_LEFT_EDGE.label).isEqualTo("Tap Left Edge")
    }

    @Test
    fun settingsSanitizePersistedRangesAndUnknownGesture() {
        val sanitized = ReaderSettings.sanitize(
            AppSettings(
                pageTurnDelayMs = 40L,
                earlyTurnLeadSeconds = 99,
            ),
        )
        assertThat(sanitized.pageTurnDelayMs).isEqualTo(300L)
        assertThat(sanitized.earlyTurnLeadSeconds).isEqualTo(15)
        assertThat(ReaderSettings.sanitizeDelayMs(1140L)).isEqualTo(1100L)
        assertThat(ReaderSettings.sanitizeDelayMs(3600L)).isEqualTo(3000L)
        assertThat(PageTurnGesture.fromStored("SCROLL_DOWN")).isEqualTo(PageTurnGesture.SCROLL_DOWN)
        assertThat(PageTurnGesture.fromStored("not-a-gesture")).isEqualTo(PageTurnGesture.SWIPE_LEFT)
        assertThat(PageTurnGesture.fromStored(null)).isEqualTo(PageTurnGesture.SWIPE_LEFT)
    }

    @Test
    fun pageTurnGesturesStayInsideUsableScreen() {
        val swipe = PageTurnGesture.SWIPE_LEFT.spec(1080, 1920, 60, 80)
        assertThat(swipe.startX).isGreaterThan(swipe.endX)
        assertThat(swipe.durationMs).isEqualTo(280L)
        assertThat(swipe.startY).isAtLeast(68f)
        assertThat(swipe.startY).isAtMost(1832f)

        val tap = PageTurnGesture.TAP_RIGHT_EDGE.spec(1080, 1920, 60, 80)
        assertThat(tap.startX).isEqualTo(tap.endX)
        assertThat(tap.durationMs).isEqualTo(60L)
        assertThat(tap.startX).isGreaterThan(900f)

        val scroll = PageTurnGesture.SCROLL_DOWN.spec(1080, 1920, 60, 80)
        assertThat(scroll.startY).isGreaterThan(scroll.endY)
        assertThat(scroll.durationMs).isEqualTo(350L)

        val rtl = PageTurnGesture.SWIPE_RIGHT.spec(1080, 1920, 60, 80)
        assertThat(rtl.startX).isLessThan(rtl.endX)
    }

    @Test
    fun overlapDeduperStripsRepeatedPrefixAndDetectsIdenticalPages() {
        val previous = """
            The harbor lights came on one by one.
            She folded the letter and waited.
            The last train had already left.
        """.trimIndent()
        val overlapping = """
            She folded the letter and waited.
            The last train had already left.
            Morning arrived without a sound.
        """.trimIndent()
        val overlap = PageOverlapDeduper.analyze(previous, overlapping)
        assertThat(overlap.identical).isFalse()
        assertThat(overlap.strippedOverlap).isTrue()
        assertThat(overlap.text).contains("Morning arrived without a sound.")
        assertThat(overlap.text).doesNotContain("She folded the letter and waited.")

        val identical = PageOverlapDeduper.analyze(previous, previous)
        assertThat(identical.identical).isTrue()

        val fresh = PageOverlapDeduper.analyze(previous, "A completely new page of the novel begins here.")
        assertThat(fresh.identical).isFalse()
        assertThat(fresh.strippedOverlap).isFalse()
        assertThat(fresh.text).contains("completely new page")
    }

    @Test
    fun readingContextKeepsTailMidSentenceAndPromptInstructions() {
        val original = "A".repeat(520) + " He opened the door and"
        val translated = "B".repeat(520) + " Anh mở cửa và"
        val context = ReadingContext().advance(original, translated)
        assertThat(context.previousOriginalTail.length).isAtMost(ReadingContext.TAIL_CHARS)
        assertThat(context.previousTranslatedTail.length).isAtMost(ReadingContext.TAIL_CHARS)
        assertThat(context.endedMidSentence).isTrue()
        assertThat(context.unfinishedSnippet).contains("He opened the door and")

        val finished = ReadingContext().advance("She closed the book.", "Cô ấy đóng sách.")
        assertThat(finished.endedMidSentence).isFalse()

        val prompt = TranslationPrompt.userPrompt(
            pageText = "walked into the quiet room.",
            sourceLanguage = "en",
            targetLanguage = "vi",
            previousContext = null,
            readingContext = context,
        )
        assertThat(prompt).contains("Do not translate or repeat this excerpt")
        assertThat(prompt).contains("Translate ONLY the new page text")
        assertThat(prompt).contains("Never repeat, restate, or re-translate")
        assertThat(prompt).doesNotContain("ended mid-sentence")
        assertThat(prompt).doesNotContain("Continue that unfinished sentence")
        assertThat(prompt).contains("walked into the quiet room.")
        assertThat(TranslationPrompt.systemPrompt("vi")).contains("tôi/anh/em/hắn/cô/ông")
        assertThat(TranslationPrompt.systemPrompt("vi")).contains("Never repeat, restate, or re-translate")
    }

    @Test
    fun prefetchTriggerHonorsLeadTimeSingleShotAndCancellationGuard() {
        assertThat(
            PrefetchTrigger.shouldStart(
                autoNext = true,
                prefetchEnabled = true,
                alreadyTriggered = false,
                remainingMs = 5_500L,
                leadSeconds = 6,
                playing = true,
            ),
        ).isTrue()
        assertThat(
            PrefetchTrigger.shouldStart(
                autoNext = true,
                prefetchEnabled = true,
                alreadyTriggered = false,
                remainingMs = 8_000L,
                leadSeconds = 6,
                playing = true,
            ),
        ).isFalse()

        val first = PrefetchTrigger.evaluate(
            autoNext = true,
            prefetchEnabled = true,
            alreadyTriggered = false,
            remainingMs = 4_000L,
            leadSeconds = 6,
            playing = true,
        )
        assertThat(first.shouldStart).isTrue()
        assertThat(first.alreadyTriggered).isTrue()

        val second = PrefetchTrigger.evaluate(
            autoNext = true,
            prefetchEnabled = true,
            alreadyTriggered = first.alreadyTriggered,
            remainingMs = 2_000L,
            leadSeconds = 6,
            playing = true,
        )
        assertThat(second.shouldStart).isFalse()

        assertThat(
            PrefetchTrigger.shouldStart(
                autoNext = false,
                prefetchEnabled = true,
                alreadyTriggered = false,
                remainingMs = 1_000L,
                leadSeconds = 6,
                playing = true,
            ),
        ).isFalse()
        assertThat(
            PrefetchTrigger.shouldStart(
                autoNext = true,
                prefetchEnabled = true,
                alreadyTriggered = false,
                remainingMs = 1_000L,
                leadSeconds = 6,
                playing = false,
            ),
        ).isFalse()

        val remaining = PrefetchTrigger.remainingMs(
            currentRemainingMs = 1_200L,
            remainingChunkTexts = listOf("Next sentence continues here."),
            knownDurationsMs = listOf(2_000L),
            speed = 1.0f,
        )
        assertThat(remaining).isEqualTo(3_200L)
    }
}
