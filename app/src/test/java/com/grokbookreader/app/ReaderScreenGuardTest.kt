package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.comic.ComicTranslationPrompt
import com.grokbookreader.app.overlay.ForegroundWindow
import com.grokbookreader.app.overlay.ReaderContextDecision
import com.grokbookreader.app.overlay.ReaderLock
import com.grokbookreader.app.overlay.ReaderScreenGuard
import com.grokbookreader.app.overlay.UiTreeNode
import org.junit.Test

class ReaderScreenGuardTest {
    private val own = "com.grokbookreader.app"
    private val reader = "com.example.manga"
    private val viewer = "com.example.manga.ReaderActivity"
    private val library = "com.example.manga.MainActivity"

    private fun track(prev: ForegroundWindow, pkg: String?, cls: String?) =
        ReaderScreenGuard.trackWindowState(prev, pkg, cls, own)

    // ------------------------------------------------------------ foreground tracking

    @Test
    fun tracksForegroundPackageAndActivity() {
        val start = ForegroundWindow(null, null)
        val inReader = track(start, reader, viewer)
        assertThat(inReader).isEqualTo(ForegroundWindow(reader, viewer))
        val home = track(inReader, "com.google.android.apps.nexuslauncher", "com.google.android.apps.nexuslauncher.NexusLauncherActivity")
        assertThat(home.packageName).isEqualTo("com.google.android.apps.nexuslauncher")
    }

    @Test
    fun ignoresOwnSystemUiAndroidAndKeyboardWindows() {
        val inReader = ForegroundWindow(reader, viewer)
        assertThat(track(inReader, own, "com.grokbookreader.app.MainActivity")).isEqualTo(inReader)
        assertThat(track(inReader, "com.android.systemui", "android.widget.FrameLayout")).isEqualTo(inReader)
        assertThat(track(inReader, "android", "android.app.AlertDialog")).isEqualTo(inReader)
        assertThat(track(inReader, "com.google.android.inputmethod.latin", "android.inputmethodservice.SoftInputWindow")).isEqualTo(inReader)
        assertThat(track(inReader, "com.samsung.android.honeyboard", "android.inputmethodservice.SoftInputWindow")).isEqualTo(inReader)
    }

    @Test
    fun transientDialogsPopupsAndToolbarsDoNotBreakActivityLock() {
        val inReader = ForegroundWindow(reader, viewer)
        listOf(
            "android.app.AlertDialog",
            "android.widget.PopupWindow",
            "android.widget.Toast",
            "com.google.android.material.bottomsheet.BottomSheetDialog",
            "androidx.appcompat.app.AlertDialog",
            "android.widget.FrameLayout",
            "android.widget.LinearLayout",
            "android.widget.RelativeLayout",
        ).forEach { cls ->
            assertThat(track(inReader, reader, cls)).isEqualTo(inReader)
            assertThat(ReaderScreenGuard.isTransientWindowClass(cls)).isTrue()
        }
        assertThat(ReaderScreenGuard.isTransientWindowClass(viewer)).isFalse()
    }

    @Test
    fun transientWindowFromAnotherAppStillRecordsPackageChange() {
        val inReader = ForegroundWindow(reader, viewer)
        val other = track(inReader, "com.other.launcher", "android.widget.FrameLayout")
        assertThat(other.packageName).isEqualTo("com.other.launcher")
        assertThat(ReaderScreenGuard.decide(ReaderLock(reader, viewer), other, own)).isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
    }

    // ------------------------------------------------------------ layer 1: leaving the app

    @Test
    fun leavingTargetAppIsOutOfContextAndReturningIsInContext() {
        val lock = ReaderLock(reader, viewer)
        val home = ForegroundWindow("com.android.launcher", "com.android.launcher.Launcher")
        assertThat(ReaderScreenGuard.decide(lock, home, own)).isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
        assertThat(ReaderScreenGuard.blocksAuto(lock, home, own, screenOff = false)).isTrue()
        val back = ForegroundWindow(reader, viewer)
        assertThat(ReaderScreenGuard.decide(lock, back, own)).isEqualTo(ReaderContextDecision.IN_CONTEXT)
    }

    @Test
    fun screenOffIsAlwaysOutOfContext() {
        val lock = ReaderLock(reader, viewer)
        assertThat(ReaderScreenGuard.decide(lock, ForegroundWindow(reader, viewer), own, screenOff = true))
            .isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
    }

    @Test
    fun systemUiEventDoesNotCountAsLeaving() {
        val lock = ReaderLock(reader, viewer)
        assertThat(ReaderScreenGuard.decide(lock, ForegroundWindow("com.android.systemui", null), own))
            .isEqualTo(ReaderContextDecision.IGNORE)
    }

    @Test
    fun manualUserPauseIsNeverAutoResumed() {
        // Returning to the reader clears only the automatic pause.
        assertThat(ReaderScreenGuard.autoTranslationAllowed(userPaused = true, autoPausedForContext = false, screenOff = false)).isFalse()
        assertThat(ReaderScreenGuard.autoTranslationAllowed(userPaused = false, autoPausedForContext = true, screenOff = false)).isFalse()
        assertThat(ReaderScreenGuard.autoTranslationAllowed(userPaused = false, autoPausedForContext = false, screenOff = true)).isFalse()
        assertThat(ReaderScreenGuard.autoTranslationAllowed(userPaused = false, autoPausedForContext = false, screenOff = false)).isTrue()
    }

    @Test
    fun noLockMeansNoGating() {
        assertThat(ReaderScreenGuard.decide(null, ForegroundWindow("com.other", "x.Y"), own)).isEqualTo(ReaderContextDecision.IGNORE)
    }

    // ------------------------------------------------------------ layer 2: activity lock

    @Test
    fun realActivityChangeInsideSameAppIsOutOfContext() {
        val lock = ReaderLock(reader, viewer)
        listOf(library, "com.example.manga.MangaDetailsActivity", "com.example.manga.SettingsActivity").forEach { activity ->
            assertThat(ReaderScreenGuard.decide(lock, ForegroundWindow(reader, activity), own))
                .isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
        }
        assertThat(ReaderScreenGuard.decide(lock, ForegroundWindow(reader, viewer), own))
            .isEqualTo(ReaderContextDecision.IN_CONTEXT)
    }

    @Test
    fun unknownActivityOrUnlockedActivityDoesNotPause() {
        assertThat(ReaderScreenGuard.decide(ReaderLock(reader, viewer), ForegroundWindow(reader, null), own))
            .isEqualTo(ReaderContextDecision.IN_CONTEXT)
        assertThat(ReaderScreenGuard.decide(ReaderLock(reader, null), ForegroundWindow(reader, library), own))
            .isEqualTo(ReaderContextDecision.IN_CONTEXT)
        // Single-activity apps keep the same class; UI heuristic handles those.
        assertThat(ReaderScreenGuard.decide(ReaderLock(reader, viewer), ForegroundWindow(reader, "android.widget.FrameLayout"), own))
            .isEqualTo(ReaderContextDecision.IN_CONTEXT)
    }

    @Test
    fun explicitManualTapRelocksToNewPackageAndActivity() {
        val oldLock = ReaderLock(reader, viewer)
        val newApp = ForegroundWindow("org.other.reader", "org.other.reader.BookActivity")
        assertThat(ReaderScreenGuard.decide(oldLock, newApp, own)).isEqualTo(ReaderContextDecision.OUT_OF_CONTEXT)
        val newLock = ReaderScreenGuard.lockFrom(newApp, own)
        assertThat(newLock).isEqualTo(ReaderLock("org.other.reader", "org.other.reader.BookActivity"))
        assertThat(ReaderScreenGuard.decide(newLock, newApp, own)).isEqualTo(ReaderContextDecision.IN_CONTEXT)
        // Cannot lock onto our own overlay app or system UI.
        assertThat(ReaderScreenGuard.lockFrom(ForegroundWindow(own, "com.grokbookreader.app.MainActivity"), own)).isNull()
        assertThat(ReaderScreenGuard.lockFrom(ForegroundWindow("com.android.systemui", null), own)).isNull()
        // Transient class is not stored as the locked activity.
        assertThat(ReaderScreenGuard.lockFrom(ForegroundWindow(reader, "android.app.AlertDialog"), own))
            .isEqualTo(ReaderLock(reader, null))
    }

    // ------------------------------------------------------------ layer 2: UI chrome heuristic

    private fun node(cls: String, text: String = "", clickable: Boolean = false) =
        UiTreeNode(className = cls, text = text, clickable = clickable)

    @Test
    fun libraryChapterListWithRecyclerViewIsDetected() {
        val nodes = mutableListOf(
            node("androidx.recyclerview.widget.RecyclerView"),
            node("com.google.android.material.bottomnavigation.BottomNavigationView"),
        )
        listOf("Library", "Updates", "History", "Browse", "More", "Chapter 12", "Chapter 11").forEach {
            nodes += node("android.widget.TextView", it, clickable = true)
        }
        assertThat(ReaderScreenGuard.isComicLibraryOrMenuScreen(nodes)).isTrue()
    }

    @Test
    fun composeDenseClickableListIsDetectedWithoutRecyclerView() {
        val nodes = (1..12).map { node("android.view.View", "Manga title $it", clickable = true) }
        assertThat(ReaderScreenGuard.isComicLibraryOrMenuScreen(nodes)).isTrue()
    }

    @Test
    fun comicViewerCanvasIsAllowed() {
        val nodes = listOf(
            node("android.view.View"),
            node("android.widget.ImageView"),
            node("android.widget.TextView", "12"),
        )
        assertThat(ReaderScreenGuard.isComicLibraryOrMenuScreen(nodes)).isFalse()
        assertThat(ReaderScreenGuard.isComicLibraryOrMenuScreen(emptyList())).isFalse()
    }

    @Test
    fun readerToolbarWithFewButtonsIsAllowed() {
        val nodes = listOf(
            node("android.widget.FrameLayout"),
            node("android.widget.ImageButton", "Back", clickable = true),
            node("android.widget.ImageButton", "Settings", clickable = true),
            node("android.widget.ImageButton", "Chapters", clickable = true),
            node("android.widget.TextView", "3 / 20"),
        )
        assertThat(ReaderScreenGuard.isComicLibraryOrMenuScreen(nodes)).isFalse()
    }

    @Test
    fun screenWithLongBodyTextIsNotTreatedAsMenu() {
        val nodes = mutableListOf(node("androidx.recyclerview.widget.RecyclerView"))
        (1..8).forEach { nodes += node("android.widget.TextView", "Item $it", clickable = true) }
        nodes += node("android.widget.TextView", "It was a bright cold day in April, and the clocks were striking thirteen.")
        assertThat(ReaderScreenGuard.isComicLibraryOrMenuScreen(nodes)).isFalse()
    }

    // ------------------------------------------------------------ layer 3: interstitial text

    @Test
    fun readingModeChapterTransitionAndMenusAreSkipped() {
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText("Next chapter\nPrevious chapter\nComments")).isTrue()
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText("Library\nUpdates\nHistory\nBrowse\nMore")).isTrue()
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText("Chapter 12\n12 / 340\n45%")).isTrue()
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText("")).isTrue()
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText("End of chapter")).isTrue()
    }

    @Test
    fun readingModeProsePagesAreAllowed() {
        val prose = """
            Chapter 3
            It was a bright cold day in April, and the clocks were striking thirteen.
            Winston Smith, his chin nuzzled into his breast in an effort to escape the vile wind, slipped quickly through the glass doors.
            12
        """.trimIndent()
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText(prose)).isFalse()
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText("\"Where are you going?\" she asked.\n\"Home,\" he said.")).isFalse()
        // Short dialogue lines that are real sentences stay readable.
        assertThat(ReaderScreenGuard.isReadingUiOrInterstitialText("Run!\nNo, wait.")).isFalse()
    }

    @Test
    fun comicOcrWithOnlyTinyUiTokensIsDetected() {
        assertThat(ReaderScreenGuard.isComicOcrUiTokensOnly(emptyList())).isTrue()
        assertThat(ReaderScreenGuard.isComicOcrUiTokensOnly(listOf("12/34"))).isTrue()
        assertThat(ReaderScreenGuard.isComicOcrUiTokensOnly(listOf("Ch. 42", "Next chapter"))).isTrue()
        assertThat(ReaderScreenGuard.isComicOcrUiTokensOnly(listOf("What are you doing here?"))).isFalse()
        assertThat(ReaderScreenGuard.isComicOcrUiTokensOnly(listOf("Hi!", "Wait"))).isFalse()
        assertThat(ReaderScreenGuard.isComicOcrUiTokensOnly(listOf("12", "Hello", "World"))).isFalse()
    }

    // ------------------------------------------------------------ layer 3: non_comic_screen parsing

    @Test
    fun parsesNonComicScreenFlagAndDropsAnyUiTranslations() {
        val result = ComicTranslationPrompt.parseResult(
            "{\"bubbles\":[{\"id\":1,\"translation\":\"Next chapter\"}],\"extra\":[],\"non_comic_screen\":true}",
        )
        assertThat(result.nonComicScreen).isTrue()
        assertThat(result.translations).isEmpty()
        assertThat(result.extraBubbles).isEmpty()
    }

    @Test
    fun parsesTranslationsKeyFormOfNonComicScreen() {
        val result = ComicTranslationPrompt.parseResult("{\"translations\": [], \"extra\": [], \"non_comic_screen\": true}")
        assertThat(result.nonComicScreen).isTrue()
        assertThat(result.translations).isEmpty()
    }

    @Test
    fun missingNonComicScreenFlagIsBackwardCompatible() {
        val result = ComicTranslationPrompt.parseResult("{\"bubbles\":[{\"id\":1,\"translation\":\"Hello\"}]}")
        assertThat(result.nonComicScreen).isFalse()
        assertThat(result.translations[1]).isEqualTo("Hello")
        val explicitFalse = ComicTranslationPrompt.parseResult(
            "{\"bubbles\":[{\"id\":2,\"translation\":\"Hi\"}],\"non_comic_screen\":false}",
        )
        assertThat(explicitFalse.nonComicScreen).isFalse()
        assertThat(explicitFalse.translations[2]).isEqualTo("Hi")
    }

    @Test
    fun visionPromptInstructsModelToFlagNonComicScreens() {
        val system = ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = true)
        assertThat(system).contains("non_comic_screen")
        assertThat(system).contains("chapter-transition")
        val user = ComicTranslationPrompt.userPrompt(emptyList(), "ja", "vi", null, hasVisionImage = true)
        assertThat(user).contains("non_comic_screen")
        val textOnly = ComicTranslationPrompt.systemPrompt("vi", hasVisionImage = false)
        assertThat(textOnly).doesNotContain("non_comic_screen")
    }
}
