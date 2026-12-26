package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.playback.CarryOverSession
import com.grokbookreader.app.translation.TranslationPrompt
import com.grokbookreader.app.translation.UnspeakableBlockDetector
import org.junit.Test

class UnspeakableBlockTest {
    private val python = """
        def retry(times, backoff):
            for attempt in range(times):
                if attempt > 0:
                    sleep(backoff)
                call_service()
    """.trimIndent()

    private val prose = "The harbor lights came on while Mara folded the letter and waited by the door."

    @Test
    fun summarizeSettingDefaultsOn() {
        assertThat(AppSettings().summarizeUnspeakableBlocks).isTrue()
    }

    @Test
    fun detectsCodeTablesLogsAndStackTracesButNotInlineProse() {
        assertThat(UnspeakableBlockDetector.isEntirelyUnspeakable(python)).isTrue()
        assertThat(
            UnspeakableBlockDetector.isEntirelyUnspeakable(
                """
                name,score,city
                Mara,12,Lisbon
                Jonas,9,Porto
                """.trimIndent(),
            ),
        ).isTrue()
        assertThat(
            UnspeakableBlockDetector.isEntirelyUnspeakable(
                """
                2026-12-26 14:02:11 ERROR request failed
                2026-12-26 14:02:12 WARN retrying upload
                2026-12-26 14:02:13 INFO upload recovered
                """.trimIndent(),
            ),
        ).isTrue()
        assertThat(
            UnspeakableBlockDetector.isEntirelyUnspeakable(
                """
                Traceback (most recent call last):
                  File "reader.py", line 18, in <module>
                    raise RuntimeError("page missing")
                RuntimeError: page missing
                """.trimIndent(),
            ),
        ).isTrue()
        assertThat(
            UnspeakableBlockDetector.isEntirelyUnspeakable(
                """
                ${'$'} ./gradlew assembleDebug
                ${'$'} adb install app-debug.apk
                """.trimIndent(),
            ),
        ).isTrue()

        val inline = "Please call `retry()` with a backoff before you open the next chapter."
        val segmentation = UnspeakableBlockDetector.segment(inline)
        assertThat(segmentation.entirelyUnspeakable).isFalse()
        assertThat(segmentation.endsWithUnspeakable).isFalse()
        assertThat(segmentation.proseText).contains("retry()")
    }

    @Test
    fun samePageProseCodeProseIsSegmentedInOrder() {
        val page = """
            $prose

            $python

            Morning arrived without a sound and the boats leaned on the mud.
        """.trimIndent()
        val segmentation = UnspeakableBlockDetector.segment(page)
        assertThat(segmentation.segments.map { it.kind.name }).containsExactly("PROSE", "UNSPEAKABLE", "PROSE").inOrder()
        assertThat(segmentation.startsWithUnspeakable).isFalse()
        assertThat(segmentation.endsWithUnspeakable).isFalse()
        assertThat(segmentation.entirelyUnspeakable).isFalse()

        val prepared = CarryOverSession().prepareManualRead(
            raw = page,
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = false,
        )
        assertThat(prepared.speakText).contains(UnspeakableBlockDetector.OPEN_MARKER)
        assertThat(prepared.speakText).contains("def retry")
        assertThat(prepared.speakText).contains("Morning arrived")
        assertThat(prepared.session.pendingUnspeakableBlock).isEmpty()
        assertThat(prepared.waitForNextPage).isFalse()
    }

    @Test
    fun trailingCodeIsDeferredSeparatelyFromProseSentenceCarryOver() {
        val page = """
            $prose

            $python
        """.trimIndent()
        val prepared = CarryOverSession().prepareManualRead(
            raw = page,
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = false,
        )
        assertThat(prepared.speakText).isEqualTo(prose)
        assertThat(prepared.speakText).doesNotContain("def retry")
        assertThat(prepared.session.pendingUnspeakableBlock).contains("def retry")
        assertThat(prepared.session.pendingCarryOverFragment).isEmpty()
        assertThat(prepared.waitForNextPage).isFalse()

        val unfinishedProse = CarryOverSession().prepareManualRead(
            raw = "The harbor lights came on. She folded the letter and",
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
        )
        assertThat(unfinishedProse.session.pendingCarryOverFragment).isEqualTo("She folded the letter and")
        assertThat(unfinishedProse.session.pendingUnspeakableBlock).isEmpty()
    }

    @Test
    fun multiPageCodeWaitsThenResumesProseWithOneSummaryBlock() {
        val pageN = CarryOverSession().prepareManualRead(
            raw = "$prose\n\n$python",
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        val pageN1 = pageN.session.prepareContinuation(
            raw = """
                def recover(page):
                    if page is None:
                        return False
                    return True
            """.trimIndent(),
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertThat(pageN1.needsMorePages).isTrue()
        assertThat(pageN1.speakText).isEmpty()
        assertThat(pageN1.session.pendingUnspeakableBlock).contains("def recover")
        assertThat(pageN1.session.unspeakableSpanPages).isEqualTo(2)

        val pageN2 = pageN1.session.prepareContinuation(
            raw = """
                return call_service()

                Morning arrived without a sound and the boats leaned on the mud.
            """.trimIndent(),
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertThat(pageN2.needsMorePages).isFalse()
        assertThat(pageN2.speakText).contains(UnspeakableBlockDetector.OPEN_MARKER)
        assertThat(pageN2.speakText).contains("def retry")
        assertThat(pageN2.speakText).contains("def recover")
        assertThat(pageN2.speakText).contains("Morning arrived")
        assertThat(pageN2.session.pendingUnspeakableBlock).isEmpty()
    }

    @Test
    fun codeEndingAtPageBoundaryFlushesBeforeNextPageProse() {
        val first = CarryOverSession().prepareManualRead(
            raw = "$prose\n\n$python",
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
        )
        val next = first.session.prepareContinuation(
            raw = "Morning arrived without a sound and the boats leaned on the mud.",
            summarizeUnspeakable = true,
            deferUnspeakable = true,
        )
        assertThat(next.speakText).contains(UnspeakableBlockDetector.OPEN_MARKER)
        assertThat(next.speakText).contains("def retry")
        assertThat(next.speakText).contains("Morning arrived")
        assertThat(next.speakText.indexOf(UnspeakableBlockDetector.OPEN_MARKER))
            .isLessThan(next.speakText.indexOf("Morning arrived"))
        assertThat(next.session.pendingUnspeakableBlock).isEmpty()
    }

    @Test
    fun safetyCapAndEndOfBookFlushPendingCode() {
        var session = CarryOverSession().prepareManualRead(
            raw = python,
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        ).session
        assertThat(session.pendingUnspeakableBlock).isNotEmpty()

        repeat(3) { index ->
            val next = session.prepareContinuation(
                raw = "def step$index():\n    return $index\n    # continued block line",
                summarizeUnspeakable = true,
                deferUnspeakable = true,
                autoAdvanceUnspeakable = true,
            )
            assertThat(next.needsMorePages).isTrue()
            session = next.session
        }
        val capped = session.prepareContinuation(
            raw = "def final_step():\n    return 9\n    # last captured line",
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = true,
        )
        assertThat(capped.session.unspeakableSpanPages).isEqualTo(0)
        assertThat(capped.speakText).contains(UnspeakableBlockDetector.OPEN_MARKER)
        assertThat(capped.needsMorePages).isFalse()

        val waiting = CarryOverSession().prepareManualRead(
            raw = python,
            deferTrailingSentence = true,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
            autoAdvanceUnspeakable = false,
        )
        assertThat(waiting.waitForNextPage).isTrue()
        val ended = waiting.session.prepareContinuation(
            raw = python,
            summarizeUnspeakable = true,
            deferUnspeakable = true,
        )
        assertThat(ended.endOfBook).isTrue()
        assertThat(ended.flushCarryOver).isTrue()
        assertThat(ended.speakText).contains("def retry")
    }

    @Test
    fun disabledSettingKeepsVerbatimPageText() {
        val page = "$prose\n\n$python"
        val prepared = CarryOverSession().prepareManualRead(
            raw = page,
            deferTrailingSentence = false,
            summarizeUnspeakable = false,
        )
        assertThat(prepared.speakText).contains("def retry")
        assertThat(prepared.speakText).doesNotContain(UnspeakableBlockDetector.OPEN_MARKER)
        assertThat(prepared.session.pendingUnspeakableBlock).isEmpty()
    }

    @Test
    fun bothContinuationOptionsOffSummarizesCurrentCodeImmediately() {
        val prepared = CarryOverSession().prepareManualRead(
            raw = python,
            deferTrailingSentence = false,
            summarizeUnspeakable = true,
            deferUnspeakable = false,
            autoAdvanceUnspeakable = false,
        )
        assertThat(prepared.speakText).contains(UnspeakableBlockDetector.OPEN_MARKER)
        assertThat(prepared.waitForNextPage).isFalse()
        assertThat(prepared.needsMorePages).isFalse()
        assertThat(prepared.session.pendingUnspeakableBlock).isEmpty()
    }

    @Test
    fun translationPromptSummarizesMarkedBlocksInTheTargetLanguage() {
        val page = UnspeakableBlockDetector.wrapCompleteBlock(python)
        val prompt = TranslationPrompt.userPrompt(
            pageText = page,
            sourceLanguage = "en",
            targetLanguage = "fr",
            previousContext = null,
        )
        assertThat(prompt).contains("summarized")
        assertThat(prompt).contains("French")
        assertThat(prompt).contains(UnspeakableBlockDetector.OPEN_MARKER)
        assertThat(prompt).contains("not read verbatim")
    }
}
