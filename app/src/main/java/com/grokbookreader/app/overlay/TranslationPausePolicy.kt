package com.grokbookreader.app.overlay

object TranslationPausePolicy {
    fun allowsPageTurnContinue(paused: Boolean): Boolean = !paused

    fun allowsComicRetranslate(paused: Boolean, autoTranslateEnabled: Boolean): Boolean =
        !paused && autoTranslateEnabled

    fun resumeShouldResumePlayback(comicMode: Boolean, playbackPaused: Boolean): Boolean =
        !comicMode && playbackPaused

    fun resumeShouldRestorePageWatch(
        comicMode: Boolean,
        playbackPaused: Boolean,
        watchEnabled: Boolean,
    ): Boolean = !comicMode && !playbackPaused && watchEnabled

    fun resumeShouldTranslateComic(comicMode: Boolean, hasStamps: Boolean): Boolean =
        comicMode && !hasStamps
}
