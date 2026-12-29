package com.grokbookreader.app.util

data class LanguageOption(
    val code: String,
    val label: String,
    val ttsCode: String = code,
)

object LanguageCatalog {
    val sourceLanguages: List<LanguageOption> = listOf(
        LanguageOption("auto", "Auto detect"),
        LanguageOption("en", "English"),
        LanguageOption("vi", "Vietnamese"),
        LanguageOption("zh", "Chinese"),
        LanguageOption("ja", "Japanese"),
        LanguageOption("ko", "Korean"),
        LanguageOption("fr", "French"),
        LanguageOption("de", "German"),
        LanguageOption("es", "Spanish"),
        LanguageOption("pt", "Portuguese"),
        LanguageOption("ru", "Russian"),
        LanguageOption("it", "Italian"),
        LanguageOption("id", "Indonesian"),
        LanguageOption("hi", "Hindi"),
        LanguageOption("bn", "Bengali"),
        LanguageOption("tr", "Turkish"),
        LanguageOption("ar", "Arabic"),
    )

    val targetLanguages: List<LanguageOption> = listOf(
        LanguageOption("vi", "Vietnamese", "vi"),
        LanguageOption("en", "English", "en"),
        LanguageOption("auto", "Auto", "auto"),
        LanguageOption("zh", "Chinese", "zh"),
        LanguageOption("ja", "Japanese", "ja"),
        LanguageOption("ko", "Korean", "ko"),
        LanguageOption("fr", "French", "fr"),
        LanguageOption("de", "German", "de"),
        LanguageOption("es-ES", "Spanish (Spain)", "es-ES"),
        LanguageOption("es-MX", "Spanish (Mexico)", "es-MX"),
        LanguageOption("pt-BR", "Portuguese (Brazil)", "pt-BR"),
        LanguageOption("pt-PT", "Portuguese (Portugal)", "pt-PT"),
        LanguageOption("ru", "Russian", "ru"),
        LanguageOption("it", "Italian", "it"),
        LanguageOption("id", "Indonesian", "id"),
        LanguageOption("hi", "Hindi", "hi"),
        LanguageOption("bn", "Bengali", "bn"),
        LanguageOption("tr", "Turkish", "tr"),
        LanguageOption("ar-EG", "Arabic (Egypt)", "ar-EG"),
        LanguageOption("ar-SA", "Arabic (Saudi Arabia)", "ar-SA"),
        LanguageOption("ar-AE", "Arabic (UAE)", "ar-AE"),
    )

    val translationModels: List<String> = listOf(
        "grok-4.20-non-reasoning",
        "grok-4.20-0309-non-reasoning",
        "grok-4.3",
        "grok-4.5",
        "grok-4.6",
        "grok-4.7",
    )

    fun labelForTarget(code: String): String =
        targetLanguages.firstOrNull { it.code == code }?.label ?: code

    fun ttsLanguageFor(code: String): String =
        targetLanguages.firstOrNull { it.code == code }?.ttsCode ?: code

    fun languageName(code: String): String = when (code) {
        "auto" -> "the detected source language"
        "en" -> "English"
        "vi" -> "Vietnamese"
        "zh" -> "Chinese"
        "ja" -> "Japanese"
        "ko" -> "Korean"
        "fr" -> "French"
        "de" -> "German"
        "es", "es-ES", "es-MX" -> "Spanish"
        "pt", "pt-BR", "pt-PT" -> "Portuguese"
        "ru" -> "Russian"
        "it" -> "Italian"
        "id" -> "Indonesian"
        "hi" -> "Hindi"
        "bn" -> "Bengali"
        "tr" -> "Turkish"
        "ar", "ar-EG", "ar-SA", "ar-AE" -> "Arabic"
        else -> code
    }
}
