package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicAutoTurnFilter
import com.grokbookreader.app.overlay.ForegroundWindow
import com.grokbookreader.app.overlay.ReaderContextDecision
import com.grokbookreader.app.overlay.ReaderLock
import com.grokbookreader.app.overlay.ReaderResumePolicy
import com.grokbookreader.app.overlay.ReaderScreenGuard
import org.junit.Test

class ReaderResumePolicyTest {
    private val own = "com.grokbookreader.app"
    private val reader = "com.example.manga"
    private val launcher = "com.google.android.apps.nexuslauncher"
    private val viewer = "com.example.manga.ReaderActivity"
    private val lock = ReaderLock(reader, viewer)

    @Test
    fun leavingReaderAppMakesOverlayEffectivelyPaused() {
        val home = ReaderScreenGuard.trackWindowState(
            ForegroundWindow(reader, viewer), launcher, "com.google.android.apps.nexuslauncher.NexusLauncherActivity", own,
        )
        val decision = ReaderScreenGuard.decide(lock, home, own)
        assertThat(decision).isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
        val autoPaused = decision == ReaderContextDecision.OUT_OF_CONTEXT
        assertThat(ReaderResumePolicy.effectivelyPaused(userPaused = false, autoPausedForContext = autoPaused)).isTrue()
        // Screen off also auto-pauses.
        assertThat(ReaderScreenGuard.decide(lock, ForegroundWindow(reader, viewer), own, screenOff = true))
            .isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
    }

    @Test
    fun playToggleWhileAutoPausedResumesInsteadOfManuallyPausing() {
        assertThat(ReaderResumePolicy.pauseToggleAction(userPaused = false, autoPausedForContext = true))
            .isEqualTo(ReaderResumePolicy.PauseToggleAction.RESUME)
        assertThat(ReaderResumePolicy.pauseToggleAction(userPaused = true, autoPausedForContext = false))
            .isEqualTo(ReaderResumePolicy.PauseToggleAction.RESUME)
        assertThat(ReaderResumePolicy.pauseToggleAction(userPaused = true, autoPausedForContext = true))
            .isEqualTo(ReaderResumePolicy.PauseToggleAction.RESUME)
        assertThat(ReaderResumePolicy.pauseToggleAction(userPaused = false, autoPausedForContext = false))
            .isEqualTo(ReaderResumePolicy.PauseToggleAction.PAUSE)
    }

    @Test
    fun playTapRelocksToLiveForegroundWhenTrackedWindowIsStale() {
        // Tracked still says launcher (reopen from recents delivered no window-state event),
        // but the live active window is the reader again.
        val stale = ForegroundWindow(launcher, "com.google.android.apps.nexuslauncher.NexusLauncherActivity")
        val reconciled = ReaderResumePolicy.reconcileWithLive(stale, reader, own)
        assertThat(reconciled).isEqualTo(ForegroundWindow(reader, null))
        val newLock = ReaderScreenGuard.lockFrom(reconciled, own)
        assertThat(newLock).isEqualTo(ReaderLock(reader, null))
        assertThat(ReaderScreenGuard.decide(newLock, ForegroundWindow(reader, viewer), own))
            .isEqualTo(ReaderContextDecision.IN_CONTEXT)
        // After resume both flags are cleared -> not effectively paused.
        assertThat(ReaderResumePolicy.effectivelyPaused(userPaused = false, autoPausedForContext = false)).isFalse()
    }

    @Test
    fun liveForegroundIgnoredForSystemUiOwnAppAndUnknown() {
        val tracked = ForegroundWindow(reader, viewer)
        assertThat(ReaderResumePolicy.reconcileWithLive(tracked, "com.android.systemui", own)).isEqualTo(tracked)
        assertThat(ReaderResumePolicy.reconcileWithLive(tracked, own, own)).isEqualTo(tracked)
        assertThat(ReaderResumePolicy.reconcileWithLive(tracked, null, own)).isEqualTo(tracked)
        assertThat(ReaderResumePolicy.reconcileWithLive(tracked, reader, own)).isEqualTo(tracked)
        assertThat(ReaderResumePolicy.reconcileWithLive(tracked, launcher, own)).isEqualTo(ForegroundWindow(launcher, null))
    }

    @Test
    fun reopeningLockedReaderResumesAndRetranslatesWhenStampsWereCleared() {
        val reopened = ReaderScreenGuard.trackWindowState(ForegroundWindow(launcher, null), reader, viewer, own)
        assertThat(ReaderScreenGuard.decide(lock, reopened, own)).isEqualTo(ReaderContextDecision.IN_CONTEXT)
        // Reopen reported only as a layout class (single-activity / DecorView): activity unknown -> in context.
        val layoutOnly = ReaderScreenGuard.trackWindowState(ForegroundWindow(launcher, null), reader, "android.widget.FrameLayout", own)
        assertThat(ReaderScreenGuard.decide(lock, layoutOnly, own)).isEqualTo(ReaderContextDecision.IN_CONTEXT)
        // Null class name behaves the same.
        val nullClass = ReaderScreenGuard.trackWindowState(ForegroundWindow(launcher, null), reader, null, own)
        assertThat(ReaderScreenGuard.decide(lock, nullClass, own)).isEqualTo(ReaderContextDecision.IN_CONTEXT)

        assertThat(
            ReaderResumePolicy.shouldRetranslateComicOnReturn(
                comicSessionActive = true, autoTranslateEnabled = true, userPaused = false, stampsVisible = false,
            ),
        ).isTrue()
    }

    @Test
    fun reopeningRespectsManualPauseAndLibraryActivity() {
        assertThat(
            ReaderResumePolicy.shouldRetranslateComicOnReturn(
                comicSessionActive = true, autoTranslateEnabled = true, userPaused = true, stampsVisible = false,
            ),
        ).isFalse()
        // Manual pause stays visible as paused even after auto pause clears.
        assertThat(ReaderResumePolicy.effectivelyPaused(userPaused = true, autoPausedForContext = false)).isTrue()
        // Reopened onto the library activity: stays out of context (visibly paused).
        val library = ForegroundWindow(reader, "com.example.manga.MainActivity")
        assertThat(ReaderScreenGuard.decide(lock, library, own)).isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
        // Stamps still visible or auto-translate off: no forced re-translate.
        assertThat(
            ReaderResumePolicy.shouldRetranslateComicOnReturn(
                comicSessionActive = true, autoTranslateEnabled = true, userPaused = false, stampsVisible = true,
            ),
        ).isFalse()
        assertThat(
            ReaderResumePolicy.shouldRetranslateComicOnReturn(
                comicSessionActive = true, autoTranslateEnabled = false, userPaused = false, stampsVisible = false,
            ),
        ).isFalse()
    }

    @Test
    fun pageTurnRightAfterPlayOrAutoResumeSchedulesRetranslate() {
        // After resume: session active, target re-locked to reader, cooldown reset (0), not paused.
        val decision = ComicAutoTurnFilter.decide(
            sessionActive = true,
            eventPackage = reader,
            ownPackage = own,
            targetPackage = reader,
            scrollOrWindowChange = true,
            captureInFlight = false,
            nowMs = 10_000L,
            lastStampMutationMs = 0L,
            autoTranslateEnabled = true,
            paused = false,
        )
        assertThat(decision.ignore).isFalse()
        assertThat(decision.scheduleRetranslate).isTrue()
    }

    @Test
    fun pageTurnIgnoredIfTargetWasRelockedToStaleLauncher() {
        // The v44 failure mode: re-locking to a stale launcher package makes reader page turns ignored.
        val decision = ComicAutoTurnFilter.decide(
            sessionActive = true,
            eventPackage = reader,
            ownPackage = own,
            targetPackage = launcher,
            scrollOrWindowChange = true,
            captureInFlight = false,
            nowMs = 10_000L,
            lastStampMutationMs = 0L,
            autoTranslateEnabled = true,
            paused = false,
        )
        assertThat(decision.ignore).isTrue()
    }
}
