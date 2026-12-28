package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.overlay.TranslationPausePolicy
import org.junit.Test

class TranslationPausePolicyTest {
    @Test
    fun pausingSuppressesPageTurnContinueAndComicRetranslate() {
        assertThat(TranslationPausePolicy.allowsPageTurnContinue(paused = true)).isFalse()
        assertThat(TranslationPausePolicy.allowsComicRetranslate(paused = true, autoTranslateEnabled = true)).isFalse()
    }

    @Test
    fun resumingReenablesContinuePlaybackAndComicTranslate() {
        assertThat(TranslationPausePolicy.allowsPageTurnContinue(paused = false)).isTrue()
        assertThat(TranslationPausePolicy.allowsComicRetranslate(paused = false, autoTranslateEnabled = true)).isTrue()
        assertThat(TranslationPausePolicy.resumeShouldResumePlayback(comicMode = false, playbackPaused = true)).isTrue()
        assertThat(TranslationPausePolicy.resumeShouldTranslateComic(comicMode = true, hasStamps = false)).isTrue()
        assertThat(TranslationPausePolicy.resumeShouldTranslateComic(comicMode = true, hasStamps = true)).isFalse()
        assertThat(
            TranslationPausePolicy.resumeShouldRestorePageWatch(
                comicMode = false,
                playbackPaused = true,
                watchEnabled = true,
            ),
        ).isFalse()
    }
}
