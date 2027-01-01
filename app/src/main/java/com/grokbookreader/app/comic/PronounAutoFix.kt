package com.grokbookreader.app.comic

import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterGraph
import com.grokbookreader.app.memory.CharacterGraphGuard

/** v74: single gate for every local post-translation pronoun rewrite. */
object PronounAutoFix {
    fun apply(
        enabled: Boolean,
        translation: String,
        speaker: String,
        listener: String,
        confidence: Double?,
        profile: BookProfile?,
        graph: CharacterGraph?,
        targetLanguage: String,
        intimateScene: Boolean = false,
    ): ComicConsistency.Fix {
        if (!enabled) return ComicConsistency.Fix(translation, emptyList())
        val edgeFix = graph?.let {
            CharacterGraphGuard.applyEdgePronouns(
                translation = translation,
                speakerRef = speaker,
                listenerRef = listener,
                graph = it,
                targetLanguage = targetLanguage,
            )
        }
        if (edgeFix != null) return ComicConsistency.Fix(edgeFix.text, edgeFix.notes)
        return ComicConsistency.fixPronouns(
            translation,
            speaker,
            listener,
            confidence,
            profile,
            targetLanguage,
            intimateScene = intimateScene,
        )
    }
}
