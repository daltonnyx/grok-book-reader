package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.capture.PageOverlapDeduper
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.PageTurnDirection
import com.grokbookreader.app.data.PageTurnGesture
import com.grokbookreader.app.data.ReaderSettings
import com.grokbookreader.app.playback.CarryOverSplit
import com.grokbookreader.app.playback.ForwardFlipPlan
import com.grokbookreader.app.playback.ForwardTurnTiming
import com.grokbookreader.app.playback.PrefetchReturn
import com.grokbookreader.app.playback.PrefetchTrigger
import com.grokbookreader.app.playback.PrefetchedPage
import com.grokbookreader.app.translation.TextChunker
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
        assertThat(settings.returnToPageAfterPrefetch).isTrue()
        assertThat(ReaderSettings.DEFAULT_RETURN_TO_PAGE_AFTER_PREFETCH).isTrue()
        assertThat(ReaderSettings.storedBoolean(null, ReaderSettings.DEFAULT_RETURN_TO_PAGE_AFTER_PREFETCH)).isTrue()
        assertThat(ReaderSettings.storedBoolean(false, ReaderSettings.DEFAULT_RETURN_TO_PAGE_AFTER_PREFETCH)).isFalse()
        assertThat(
            ReaderSettings.sanitize(AppSettings(returnToPageAfterPrefetch = false)).returnToPageAfterPrefetch,
        ).isFalse()
        assertThat(settings.earlyTurnLeadSeconds).isEqualTo(6)
        assertThat(settings.detectManualPageTurn).isTrue()
        assertThat(settings.summarizeUnspeakableBlocks).isTrue()
        assertThat(settings.saveBookPageCache).isTrue()
        assertThat(settings.useBookPageCache).isTrue()
        assertThat(settings.maxGlossaryTerms).isEqualTo(100)
        assertThat(settings.maxMemoryPromptChars).isEqualTo(5000)
        assertThat(ReaderSettings.sanitizeMaxGlossaryTerms(7)).isEqualTo(10)
        assertThat(ReaderSettings.sanitizeMaxGlossaryTerms(33)).isEqualTo(35)
        assertThat(ReaderSettings.sanitizeMaxGlossaryTerms(80)).isEqualTo(80)
        assertThat(ReaderSettings.sanitizeMaxGlossaryTerms(140)).isEqualTo(100)
        assertThat(ReaderSettings.sanitizeMaxMemoryPromptChars(200)).isEqualTo(1000)
        assertThat(ReaderSettings.sanitizeMaxMemoryPromptChars(2600)).isEqualTo(2500)
        assertThat(ReaderSettings.sanitizeMaxMemoryPromptChars(9000)).isEqualTo(5000)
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
        assertThat(sanitized.earlyTurnLeadSeconds).isEqualTo(25)
        assertThat(ReaderSettings.sanitizeLeadSeconds(25)).isEqualTo(25)
        assertThat(ReaderSettings.sanitize(AppSettings(earlyTurnLeadSeconds = 25)).earlyTurnLeadSeconds).isEqualTo(25)
        assertThat(ReaderSettings.sanitizeLeadSeconds(26)).isEqualTo(25)
        assertThat(ReaderSettings.MAX_EARLY_TURN_LEAD_SECONDS * 1000).isEqualTo(25_000)
        assertThat(
            PrefetchTrigger.shouldStart(
                autoNext = true,
                prefetchEnabled = true,
                alreadyTriggered = false,
                remainingMs = 25_000L,
                leadSeconds = 25,
                playing = true,
            ),
        ).isTrue()
        assertThat(ReaderSettings.sanitizeDelayMs(1140L)).isEqualTo(1100L)
        assertThat(ReaderSettings.sanitizeDelayMs(3600L)).isEqualTo(3000L)
        assertThat(PageTurnGesture.fromStored("SCROLL_DOWN")).isEqualTo(PageTurnGesture.SCROLL_DOWN)
        assertThat(PageTurnGesture.fromStored("not-a-gesture")).isEqualTo(PageTurnGesture.SWIPE_LEFT)
        assertThat(PageTurnGesture.fromStored(null)).isEqualTo(PageTurnGesture.SWIPE_LEFT)
    }

    @Test
    fun earlyPrefetchLeadAcceptsTwentyFiveSecondsAndClampsAbove() {
        assertThat(ReaderSettings.DEFAULT_EARLY_TURN_LEAD_SECONDS).isEqualTo(6)
        assertThat(ReaderSettings.MAX_EARLY_TURN_LEAD_SECONDS).isEqualTo(25)
        assertThat(ReaderSettings.sanitizeLeadSeconds(25)).isEqualTo(25)
        assertThat(ReaderSettings.sanitize(AppSettings(earlyTurnLeadSeconds = 25)).earlyTurnLeadSeconds).isEqualTo(25)
        assertThat(ReaderSettings.MAX_EARLY_TURN_LEAD_SECONDS * 1000).isEqualTo(25_000)
        assertThat(ReaderSettings.sanitizeLeadSeconds(26)).isEqualTo(25)
        assertThat(ReaderSettings.sanitize(AppSettings(earlyTurnLeadSeconds = 40)).earlyTurnLeadSeconds).isEqualTo(25)
        assertThat(
            PrefetchTrigger.shouldStart(
                autoNext = true,
                prefetchEnabled = true,
                alreadyTriggered = false,
                remainingMs = 25_000L,
                leadSeconds = ReaderSettings.sanitizeLeadSeconds(25),
                playing = true,
            ),
        ).isTrue()
        assertThat(
            PrefetchTrigger.shouldStart(
                autoNext = true,
                prefetchEnabled = true,
                alreadyTriggered = false,
                remainingMs = 25_001L,
                leadSeconds = 25,
                playing = true,
            ),
        ).isFalse()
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
        assertThat(TranslationPrompt.systemPrompt("vi")).contains("pronouns, honorifics, and forms of address")
        assertThat(TranslationPrompt.systemPrompt("vi")).contains("Vietnamese")
        assertThat(TranslationPrompt.systemPrompt("fr")).contains("French")
        assertThat(TranslationPrompt.systemPrompt("fr")).doesNotContain("tôi/anh/em/hắn/cô/ông")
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

    @Test
    fun inverseGesturesMirrorEveryForwardPageTurn() {
        assertThat(PageTurnGesture.SWIPE_LEFT.inverse()).isEqualTo(PageTurnGesture.SWIPE_RIGHT)
        assertThat(PageTurnGesture.SWIPE_RIGHT.inverse()).isEqualTo(PageTurnGesture.SWIPE_LEFT)
        assertThat(PageTurnGesture.TAP_RIGHT_EDGE.inverse()).isEqualTo(PageTurnGesture.TAP_LEFT_EDGE)
        assertThat(PageTurnGesture.TAP_LEFT_EDGE.inverse()).isEqualTo(PageTurnGesture.TAP_RIGHT_EDGE)
        assertThat(PageTurnGesture.SCROLL_DOWN.inverse()).isNull()

        val swipeLeftBack = PageTurnGesture.SWIPE_LEFT.spec(1000, 2000, 0, 0, PageTurnDirection.BACKWARD)
        assertThat(swipeLeftBack.startX).isEqualTo(140f)
        assertThat(swipeLeftBack.endX).isEqualTo(860f)
        assertThat(swipeLeftBack.startY).isEqualTo(1040f)
        assertThat(swipeLeftBack.durationMs).isEqualTo(280L)

        val swipeRightBack = PageTurnGesture.SWIPE_RIGHT.spec(1000, 2000, 0, 0, PageTurnDirection.BACKWARD)
        assertThat(swipeRightBack.startX).isEqualTo(860f)
        assertThat(swipeRightBack.endX).isEqualTo(140f)
        assertThat(swipeRightBack.durationMs).isEqualTo(280L)

        val tapRightBack = PageTurnGesture.TAP_RIGHT_EDGE.spec(1000, 2000, 0, 0, PageTurnDirection.BACKWARD)
        assertThat(tapRightBack.startX).isEqualTo(80f)
        assertThat(tapRightBack.endX).isEqualTo(80f)
        assertThat(tapRightBack.startY).isEqualTo(1000f)
        assertThat(tapRightBack.durationMs).isEqualTo(60L)

        val tapLeftBack = PageTurnGesture.TAP_LEFT_EDGE.spec(1000, 2000, 0, 0, PageTurnDirection.BACKWARD)
        assertThat(tapLeftBack.startX).isEqualTo(920f)
        assertThat(tapLeftBack.endX).isEqualTo(920f)
        assertThat(tapLeftBack.durationMs).isEqualTo(60L)

        val scrollBack = PageTurnGesture.SCROLL_DOWN.spec(1000, 2000, 0, 0, PageTurnDirection.BACKWARD)
        assertThat(scrollBack.startX).isEqualTo(500f)
        assertThat(scrollBack.startY).isEqualTo(500f)
        assertThat(scrollBack.endY).isEqualTo(1500f)
        assertThat(scrollBack.durationMs).isEqualTo(350L)
        assertThat(scrollBack.startY).isLessThan(scrollBack.endY)
    }

    @Test
    fun prefetchedPageReturnsOnlyForANewPageWhenTheOptionIsOn() {
        assertThat(PrefetchReturn.shouldReturnToPreviousPage(returnEnabled = true, nextPageIdentical = false)).isTrue()
        assertThat(PrefetchReturn.shouldReturnToPreviousPage(returnEnabled = true, nextPageIdentical = true)).isFalse()
        assertThat(PrefetchReturn.shouldReturnToPreviousPage(returnEnabled = false, nextPageIdentical = false)).isFalse()

        val returned = PrefetchReturn.returnedToPreviousPage(
            returnEnabled = true,
            nextPageIdentical = false,
            returnGestureSucceeded = true,
        )
        val identical = PrefetchReturn.returnedToPreviousPage(
            returnEnabled = true,
            nextPageIdentical = true,
            returnGestureSucceeded = true,
        )
        val disabled = PrefetchReturn.returnedToPreviousPage(
            returnEnabled = false,
            nextPageIdentical = false,
            returnGestureSucceeded = true,
        )
        assertThat(returned).isTrue()
        assertThat(identical).isFalse()
        assertThat(disabled).isFalse()

        val page = PrefetchedPage(
            originalText = "Next page",
            translatedText = "Trang sau",
            chunks = listOf("Trang sau"),
            audio = emptyList(),
            returnedToPreviousPage = returned,
        )
        assertThat(page.returnedToPreviousPage).isTrue()
        assertThat(PrefetchReturn.shouldTurnForwardWhenPlaybackStarts(page)).isTrue()
        assertThat(
            PrefetchReturn.shouldTurnForwardWhenPlaybackStarts(page.copy(returnedToPreviousPage = identical)),
        ).isFalse()
        assertThat(
            PrefetchReturn.shouldTurnForwardWhenPlaybackStarts(page.copy(returnedToPreviousPage = disabled)),
        ).isFalse()
        assertThat(PrefetchedPage("a", "b", emptyList(), emptyList()).returnedToPreviousPage).isFalse()
        assertThat(PrefetchedPage("a", "b", emptyList(), emptyList()).hasCarriedOverSentence).isFalse()
        assertThat(PrefetchedPage("a", "b", emptyList(), emptyList()).carryOverSplitRatio).isEqualTo(0f)
    }

    @Test
    fun carryOverSplitRatioUsesFragmentAndContinuationLengths() {
        val shortFragment = "a".repeat(12)
        val longContinuation = "b".repeat(87) + ". Later sentence."
        assertThat(CarryOverSplit.ratio(shortFragment, longContinuation)).isWithin(0.001f).of(0.12f)

        val balancedFragment = "c".repeat(25)
        val balancedContinuation = "d".repeat(24) + "."
        assertThat(CarryOverSplit.ratio(balancedFragment, balancedContinuation)).isWithin(0.001f).of(0.5f)

        val longFragment = "e".repeat(88)
        val shortContinuation = "f".repeat(11) + "."
        assertThat(CarryOverSplit.ratio(longFragment, shortContinuation)).isWithin(0.001f).of(0.88f)

        val paragraphContinuation = "down the hall and opened the door\n\nThe next paragraph starts here."
        val paragraphFragment = "He walked"
        val expected = paragraphFragment.length.toFloat() /
            (paragraphFragment.length + "down the hall and opened the door".length).toFloat()
        assertThat(CarryOverSplit.ratio(paragraphFragment, paragraphContinuation)).isWithin(0.001f).of(expected)
        assertThat(CarryOverSplit.continuationPrefix(paragraphContinuation))
            .isEqualTo("down the hall and opened the door")

        assertThat(CarryOverSplit.ratio("", "waited by the door.")).isEqualTo(0f)
        assertThat(CarryOverSplit.ratio("She folded the letter and", "")).isEqualTo(1f)
    }

    @Test
    fun forwardFlipPlanCoversImmediateMidSentenceAndChunkEnd() {
        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = false,
                hasCarriedOverSentence = true,
                carryOverSplitRatio = 0.5f,
                chunk0DurationMs = 4_000L,
            ),
        ).isEqualTo(ForwardFlipPlan.NONE)

        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = false,
                carryOverSplitRatio = 0f,
                chunk0DurationMs = 4_000L,
            ),
        ).isEqualTo(ForwardFlipPlan.IMMEDIATE)
        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
                carryOverSplitRatio = 0.12f,
                chunk0DurationMs = 4_000L,
            ),
        ).isEqualTo(ForwardFlipPlan.IMMEDIATE)

        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
                carryOverSplitRatio = 0.15f,
                chunk0DurationMs = 4_000L,
            ),
        ).isEqualTo(ForwardFlipPlan.AT_POSITION_MS(600L))
        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
                carryOverSplitRatio = 0.5f,
                chunk0DurationMs = 4_000L,
            ),
        ).isEqualTo(ForwardFlipPlan.AT_POSITION_MS(2_000L))
        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
                carryOverSplitRatio = 0.85f,
                chunk0DurationMs = 4_000L,
            ),
        ).isEqualTo(ForwardFlipPlan.AT_POSITION_MS(3_400L))

        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
                carryOverSplitRatio = 0.88f,
                chunk0DurationMs = 4_000L,
            ),
        ).isEqualTo(ForwardFlipPlan.ON_CHUNK_END)
        assertThat(
            PrefetchReturn.computeForwardFlipPlan(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
                carryOverSplitRatio = 0.5f,
                chunk0DurationMs = 0L,
            ),
        ).isEqualTo(ForwardFlipPlan.ON_CHUNK_END)
    }

    @Test
    fun isolateFirstSentenceAsChunkZeroForCrossPagePlayback() {
        val multi = TextChunker.chunkTranslatedTextForPlayback(
            "Cô ấy gấp lá thư lại. Buổi sáng đến mà không một tiếng động. Căn phòng vẫn yên.",
            isolateFirstSentence = true,
        )
        assertThat(multi.first()).isEqualTo("Cô ấy gấp lá thư lại.")
        assertThat(multi.drop(1).joinToString(" ")).contains("Buổi sáng đến")
        assertThat(multi.size).isAtLeast(2)

        val single = TextChunker.chunkTranslatedTextForPlayback(
            "Cô ấy gấp lá thư lại và chờ bên cửa.",
            isolateFirstSentence = true,
        )
        assertThat(single).containsExactly("Cô ấy gấp lá thư lại và chờ bên cửa.")

        val quoted = TextChunker.chunkTranslatedTextForPlayback(
            "Anh ấy nói, \"Đợi đã.\" Rồi cô ấy bước đi.",
            isolateFirstSentence = true,
        )
        assertThat(quoted.first()).isEqualTo("Anh ấy nói, \"Đợi đã.\"")
        assertThat(quoted.drop(1).joinToString(" ")).contains("Rồi cô ấy bước đi.")

        val abbreviated = TextChunker.chunkTranslatedTextForPlayback(
            "Dr. Harris mở cửa. Căn phòng tối om.",
            isolateFirstSentence = true,
        )
        assertThat(abbreviated.first()).isEqualTo("Dr. Harris mở cửa.")
        assertThat(abbreviated.drop(1).joinToString(" ")).contains("Căn phòng tối om.")

        val normal = TextChunker.chunkTranslatedTextForPlayback(
            "Cô ấy gấp lá thư lại. Buổi sáng đến.",
            isolateFirstSentence = false,
        )
        assertThat(normal).isEqualTo(TextChunker.chunk("Cô ấy gấp lá thư lại. Buổi sáng đến."))

        val paragraphFirst = TextChunker.chunkTranslatedTextForPlayback(
            "Chương 5\n\nAnh bước xuống hành lang và mở cửa.",
            isolateFirstSentence = true,
        )
        assertThat(paragraphFirst.first()).isEqualTo("Chương 5")
        assertThat(paragraphFirst.drop(1).joinToString(" ")).contains("Anh bước xuống hành lang")

        val punctuationBeforeParagraph = TextChunker.chunkTranslatedTextForPlayback(
            "Anh bước vào phòng. Rồi anh ngồi xuống.\n\nĐoạn tiếp theo.",
            isolateFirstSentence = true,
        )
        assertThat(punctuationBeforeParagraph.first()).isEqualTo("Anh bước vào phòng.")
        assertThat(punctuationBeforeParagraph.drop(1).joinToString(" ")).contains("Rồi anh ngồi xuống.")
    }

    @Test
    fun forwardTurnWaitsForCarriedSentenceAndCancelsOnStop() {
        assertThat(
            PrefetchReturn.forwardTurnTiming(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = false,
            ),
        ).isEqualTo(ForwardTurnTiming.IMMEDIATE)
        assertThat(
            PrefetchReturn.forwardTurnTiming(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
            ),
        ).isEqualTo(ForwardTurnTiming.AFTER_FIRST_CHUNK)
        assertThat(
            PrefetchReturn.forwardTurnTiming(
                returnedToPreviousPage = false,
                hasCarriedOverSentence = true,
            ),
        ).isEqualTo(ForwardTurnTiming.NONE)
        assertThat(
            PrefetchReturn.forwardTurnTiming(
                returnedToPreviousPage = true,
                hasCarriedOverSentence = true,
                canceled = true,
            ),
        ).isEqualTo(ForwardTurnTiming.NONE)

        assertThat(
            PrefetchReturn.shouldTurnForwardAfterChunk(
                timing = ForwardTurnTiming.AFTER_FIRST_CHUNK,
                finishedChunkIndex = 0,
                alreadyFired = false,
                canceled = false,
            ),
        ).isTrue()
        assertThat(
            PrefetchReturn.shouldTurnForwardAfterChunk(
                timing = ForwardTurnTiming.AFTER_FIRST_CHUNK,
                finishedChunkIndex = 1,
                alreadyFired = false,
                canceled = false,
            ),
        ).isFalse()
        assertThat(
            PrefetchReturn.shouldTurnForwardAfterChunk(
                timing = ForwardTurnTiming.AFTER_FIRST_CHUNK,
                finishedChunkIndex = 0,
                alreadyFired = true,
                canceled = false,
            ),
        ).isFalse()
        assertThat(
            PrefetchReturn.shouldTurnForwardAfterChunk(
                timing = ForwardTurnTiming.AFTER_FIRST_CHUNK,
                finishedChunkIndex = 0,
                alreadyFired = false,
                canceled = true,
            ),
        ).isFalse()
        assertThat(
            PrefetchReturn.shouldTurnForwardAfterChunk(
                timing = ForwardTurnTiming.IMMEDIATE,
                finishedChunkIndex = 0,
                alreadyFired = false,
                canceled = false,
            ),
        ).isFalse()
    }
}
