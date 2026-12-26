package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.playback.CarryOverSession
import com.grokbookreader.app.playback.ManualPageTurnDetector
import com.grokbookreader.app.translation.TrailingSentenceSplitter
import org.junit.Test

class TrailingSentenceCarryOverTest {
    @Test
    fun completePageIsNotDeferred() {
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "She closed the book and went to sleep.",
        )
        assertThat(split.completeText).isEqualTo("She closed the book and went to sleep.")
        assertThat(split.deferredFragment).isEmpty()
    }

    @Test
    fun midSentenceBreakDefersOnlyTheTrailingFragment() {
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "The harbor lights came on. She folded the letter and",
        )
        assertThat(split.completeText).isEqualTo("The harbor lights came on.")
        assertThat(split.deferredFragment).isEqualTo("She folded the letter and")
    }

    @Test
    fun closingQuotesCountAsTerminalPunctuation() {
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "He stopped at the door and said, \"Wait.\"",
        )
        assertThat(split.completeText).isEqualTo("He stopped at the door and said, \"Wait.\"")
        assertThat(split.deferredFragment).isEmpty()

        val unfinished = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "He stopped at the door. Then he said, \"Wait",
        )
        assertThat(unfinished.completeText).isEqualTo("He stopped at the door.")
        assertThat(unfinished.deferredFragment).isEqualTo("Then he said, \"Wait")
    }

    @Test
    fun abbreviationsAreNotTreatedAsSentenceBoundaries() {
        val split = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "They met Mr. Darcy at the gate. Dr. Smith arrived later and",
        )
        assertThat(split.completeText).isEqualTo("They met Mr. Darcy at the gate.")
        assertThat(split.deferredFragment).isEqualTo("Dr. Smith arrived later and")
    }

    @Test
    fun paragraphBreaksCountAsSentenceBoundaries() {
        val heading = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "Chapter 5\n\nHe walked down the hall and opened",
        )
        assertThat(heading.completeText).isEqualTo("Chapter 5")
        assertThat(heading.deferredFragment).isEqualTo("He walked down the hall and opened")

        val windowsBreak = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "Chapter 5\r\n\r\nHe walked down the hall and opened",
        )
        assertThat(windowsBreak.completeText).isEqualTo("Chapter 5")
        assertThat(windowsBreak.deferredFragment).isEqualTo("He walked down the hall and opened")

        val laterPunctuation = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "Paragraph one without period\n\nParagraph two with a sentence. And an unfinished",
        )
        assertThat(laterPunctuation.completeText)
            .isEqualTo("Paragraph one without period\n\nParagraph two with a sentence.")
        assertThat(laterPunctuation.deferredFragment).isEqualTo("And an unfinished")

        val unfinishedParagraph = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "Paragraph one without period\n\nParagraph two without period",
        )
        assertThat(unfinishedParagraph.completeText).isEqualTo("Paragraph one without period")
        assertThat(unfinishedParagraph.deferredFragment).isEqualTo("Paragraph two without period")
    }

    @Test
    fun titleOrSingleIncompleteSentenceIsReadInFull() {
        val title = TrailingSentenceSplitter.splitIncompleteTrailingSentence("Chapter One")
        assertThat(title.completeText).isEqualTo("Chapter One")
        assertThat(title.deferredFragment).isEmpty()

        val wholePage = TrailingSentenceSplitter.splitIncompleteTrailingSentence(
            "It was a bright cold day in April and the clocks were striking thirteen",
        )
        assertThat(wholePage.completeText)
            .isEqualTo("It was a bright cold day in April and the clocks were striking thirteen")
        assertThat(wholePage.deferredFragment).isEmpty()
    }

    @Test
    fun hyphenatedWordBreakJoinsWithoutSpace() {
        assertThat(TrailingSentenceSplitter.joinCarryOver("some-", "thing happened next."))
            .isEqualTo("something happened next.")
        assertThat(TrailingSentenceSplitter.joinCarryOver("She folded the letter and", "waited by the door."))
            .isEqualTo("She folded the letter and waited by the door.")
    }

    @Test
    fun identicalNextPageFlushesPendingCarryOverBeforeStopping() {
        val first = CarryOverSession().prepareManualRead(
            raw = "The harbor lights came on. She folded the letter and",
            deferTrailingSentence = true,
        )
        assertThat(first.speakText).isEqualTo("The harbor lights came on.")
        assertThat(first.session.pendingCarryOverFragment).isEqualTo("She folded the letter and")

        val end = first.session.prepareContinuation(
            "The harbor lights came on. She folded the letter and",
        )
        assertThat(end.endOfBook).isTrue()
        assertThat(end.flushCarryOver).isTrue()
        assertThat(end.speakText).isEqualTo("She folded the letter and")
    }

    @Test
    fun trailingSentenceIsDeferredWhenAutoNextOrManualDetectionIsOn() {
        val autoNextOnly = ManualPageTurnDetector.shouldDeferTrailingSentence(
            autoNext = true,
            detectManualPageTurn = false,
        )
        val manualOnly = ManualPageTurnDetector.shouldDeferTrailingSentence(
            autoNext = false,
            detectManualPageTurn = true,
        )
        val bothOff = ManualPageTurnDetector.shouldDeferTrailingSentence(
            autoNext = false,
            detectManualPageTurn = false,
        )
        assertThat(autoNextOnly).isTrue()
        assertThat(manualOnly).isTrue()
        assertThat(bothOff).isFalse()

        val deferred = CarryOverSession().prepareManualRead(
            raw = "The harbor lights came on. She folded the letter and",
            deferTrailingSentence = manualOnly,
        )
        assertThat(deferred.speakText).isEqualTo("The harbor lights came on.")
        assertThat(deferred.session.pendingCarryOverFragment).isEqualTo("She folded the letter and")

        val prepared = CarryOverSession().prepareManualRead(
            raw = "The harbor lights came on. She folded the letter and",
            deferTrailingSentence = bothOff,
        )
        assertThat(prepared.speakText)
            .isEqualTo("The harbor lights came on. She folded the letter and")
        assertThat(prepared.session.pendingCarryOverFragment).isEmpty()
    }

    @Test
    fun stopAndFreshManualReadClearPendingCarryOver() {
        val session = CarryOverSession().prepareManualRead(
            raw = "The harbor lights came on. She folded the letter and",
            deferTrailingSentence = true,
        ).session
        assertThat(session.pendingCarryOverFragment).isNotEmpty()
        assertThat(session.clear().pendingCarryOverFragment).isEmpty()
        assertThat(session.clearCarryOver().pendingCarryOverFragment).isEmpty()

        val fresh = session.clear().prepareManualRead(
            raw = "A new page starts here.",
            deferTrailingSentence = true,
        )
        assertThat(fresh.session.pendingCarryOverFragment).isEmpty()
        assertThat(fresh.speakText).isEqualTo("A new page starts here.")
    }

    @Test
    fun continuationPrependsCarryOverThenSplitsAgain() {
        val first = CarryOverSession().prepareManualRead(
            raw = "The harbor lights came on. She folded the letter and",
            deferTrailingSentence = true,
        )
        val next = first.session.prepareContinuation(
            "waited by the door. Morning arrived without a sound and",
        )
        assertThat(next.endOfBook).isFalse()
        assertThat(next.speakText).isEqualTo("She folded the letter and waited by the door.")
        assertThat(next.session.pendingCarryOverFragment).isEqualTo("Morning arrived without a sound and")
    }
}
