package com.grokbookreader.app.data

data class VoiceInfo(
    val voiceId: String,
    val name: String,
    val language: String = "multilingual",
    val gender: String? = null,
    val isCustom: Boolean = false,
) {
    companion object {
        val FALLBACK: List<VoiceInfo> = listOf(
            VoiceInfo("eve", "Eve", gender = "female"),
            VoiceInfo("ara", "Ara", gender = "female"),
            VoiceInfo("leo", "Leo", gender = "male"),
            VoiceInfo("rex", "Rex", gender = "male"),
            VoiceInfo("sal", "Sal", gender = "male"),
            VoiceInfo("aurora", "Aurora", gender = "female"),
            VoiceInfo("luna", "Luna", gender = "female"),
            VoiceInfo("orion", "Orion", gender = "male"),
            VoiceInfo("atlas", "Atlas", gender = "male"),
            VoiceInfo("celeste", "Celeste", gender = "female"),
        )
    }
}
