package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.playback.ManualPageTurnDetector
import org.junit.Test

class ManualPageTurnTest {
    @Test
    fun detectManualPageTurnDefaultsOnAndHonorsStoredValue() {
        assertThat(AppSettings().detectManualPageTurn).isTrue()
        assertThat(ManualPageTurnDetector.storedDetectManualPageTurn(null)).isTrue()
        assertThat(ManualPageTurnDetector.storedDetectManualPageTurn(true)).isTrue()
        assertThat(ManualPageTurnDetector.storedDetectManualPageTurn(false)).isFalse()
        val stored = mutableMapOf<String, Boolean>()
        assertThat(ManualPageTurnDetector.storedDetectManualPageTurn(stored["detect_manual_page_turn"])).isTrue()
        stored["detect_manual_page_turn"] = false
        assertThat(ManualPageTurnDetector.storedDetectManualPageTurn(stored["detect_manual_page_turn"])).isFalse()
        stored["detect_manual_page_turn"] = true
        assertThat(ManualPageTurnDetector.storedDetectManualPageTurn(stored["detect_manual_page_turn"])).isTrue()
        assertThat(ManualPageTurnDetector.shouldWatch(autoNext = false, detectManualPageTurn = true)).isTrue()
        assertThat(ManualPageTurnDetector.shouldWatch(autoNext = true, detectManualPageTurn = true)).isFalse()
        assertThat(ManualPageTurnDetector.shouldWatch(autoNext = false, detectManualPageTurn = false)).isFalse()
    }

    @Test
    fun meaningfullyDifferentPageIgnoresJitterAndDetectsRealTurns() {
        val page = "The harbor lights came on while Mara folded the letter and waited by the door."
        assertThat(ManualPageTurnDetector.isMeaningfullyDifferentPage(page, page)).isFalse()
        assertThat(ManualPageTurnDetector.isMeaningfullyDifferentPage(page, "  the harbor lights came on while mara folded the letter and waited by the door. ")).isFalse()
        assertThat(
            ManualPageTurnDetector.isMeaningfullyDifferentPage(
                page,
                "The harbor lights came on while Mara folded the letter and waited by the door!",
            ),
        ).isFalse()
        assertThat(
            ManualPageTurnDetector.isMeaningfullyDifferentPage(
                page,
                "The harbor lights came on while Mara folded the letter and waited by the door. 12:41",
            ),
        ).isFalse()
        assertThat(ManualPageTurnDetector.isMeaningfullyDifferentPage(page, "")).isFalse()
        assertThat(ManualPageTurnDetector.isMeaningfullyDifferentPage(page, "   ")).isFalse()
        assertThat(
            ManualPageTurnDetector.isMeaningfullyDifferentPage(
                page,
                "Morning arrived without a sound. The tide had gone out and the boats leaned on the mud.",
            ),
        ).isTrue()
        assertThat(
            ManualPageTurnDetector.isMeaningfullyDifferentPage(
                "She folded the letter and waited by the door. The harbor lights came on.",
                "The harbor lights came on. Morning arrived without a sound and the boats leaned on the mud.",
            ),
        ).isTrue()
    }
}
