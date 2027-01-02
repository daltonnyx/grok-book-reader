package com.grokbookreader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.grokbookreader.app.auth.AuthMode
import com.grokbookreader.app.auth.DeviceLoginState
import com.grokbookreader.app.data.AppSettings
import com.grokbookreader.app.data.CaptureMode
import com.grokbookreader.app.data.ComicOcrScript
import com.grokbookreader.app.data.ComicReadingDirection
import com.grokbookreader.app.data.PageTurnGesture
import com.grokbookreader.app.data.ReaderMode
import com.grokbookreader.app.data.ReaderSettings
import com.grokbookreader.app.data.VoiceInfo
import com.grokbookreader.app.util.LanguageCatalog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    apiKey: String,
    settings: AppSettings,
    voices: List<VoiceInfo>,
    liveModels: List<String>,
    status: String?,
    oauthSignedIn: Boolean,
    oauthLoginState: DeviceLoginState,
    onApiKeyChange: (String) -> Unit,
    onSettingsChange: ((AppSettings) -> AppSettings) -> Unit,
    onTestConnection: () -> Unit,
    onPreviewVoice: () -> Unit,
    onRefreshVoices: () -> Unit,
    onStartOAuthLogin: () -> Unit,
    onCancelOAuthLogin: () -> Unit,
    onSignOutOAuth: () -> Unit,
    onCheckOAuthNow: () -> Unit,
    onSelectRegion: () -> Unit,
    onResetRegion: () -> Unit,
    savedPagesLabel: String,
    onClearSavedAudio: () -> Unit,
    onClearAllSavedPages: () -> Unit,
) {
    var keyVisible by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var confirmClearAudio by remember { mutableStateOf(false) }
    var confirmClearPages by remember { mutableStateOf(false) }
    val models = (LanguageCatalog.translationModels + liveModels).distinct()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        DropdownField(
            label = "Authentication Mode",
            value = when (settings.authMode) {
                AuthMode.OAUTH -> "Grok OAuth (Device Code)"
                AuthMode.API_KEY -> "API Key"
            },
            options = listOf(
                "Grok OAuth (Device Code)" to AuthMode.OAUTH.name,
                "API Key" to AuthMode.API_KEY.name,
            ),
            onSelect = { name -> onSettingsChange { it.copy(authMode = AuthMode.valueOf(name)) } },
        )

        if (settings.authMode == AuthMode.OAUTH) {
            OAuthSignInCard(
                state = oauthLoginState,
                signedIn = oauthSignedIn,
                onStartLogin = onStartOAuthLogin,
                onCancel = onCancelOAuthLogin,
                onSignOut = onSignOutOAuth,
                onCheckNow = onCheckOAuthNow,
            )
            OutlinedButton(onClick = { showAdvanced = !showAdvanced }) {
                Text(if (showAdvanced) "Hide advanced OAuth" else "Advanced OAuth")
            }
            if (showAdvanced) {
                OutlinedTextField(
                    value = settings.oauthClientId,
                    onValueChange = { value -> onSettingsChange { it.copy(oauthClientId = value) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("OAuth client_id override") },
                    singleLine = true,
                    supportingText = { Text("Leave the default unless xAI issued a different client.") },
                )
            }
        } else {
            OutlinedTextField(
                value = apiKey,
                onValueChange = onApiKeyChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("xAI API key") },
                visualTransformation = if (keyVisible) androidx.compose.ui.text.input.VisualTransformation.None else PasswordVisualTransformation(),
                singleLine = true,
                supportingText = { Text("Stored only on this device. Never hardcoded.") },
            )
            OutlinedButton(onClick = { keyVisible = !keyVisible }) {
                Text(if (keyVisible) "Hide key" else "Show key")
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onTestConnection) { Text("Test Connection") }
        }
        if (!status.isNullOrBlank()) {
            Text(status, color = MaterialTheme.colorScheme.primary)
        }

        DropdownField(
            label = "Source language",
            value = LanguageCatalog.sourceLanguages.firstOrNull { it.code == settings.sourceLanguage }?.label
                ?: settings.sourceLanguage,
            options = LanguageCatalog.sourceLanguages.map { it.label to it.code },
            onSelect = { code -> onSettingsChange { it.copy(sourceLanguage = code) } },
        )
        DropdownField(
            label = "Target language",
            value = LanguageCatalog.targetLanguages.firstOrNull { it.code == settings.targetLanguage }?.label
                ?: settings.targetLanguage,
            options = LanguageCatalog.targetLanguages.map { it.label to it.code },
            onSelect = { code -> onSettingsChange { it.copy(targetLanguage = code) } },
        )
        DropdownField(
            label = "Translation model",
            value = settings.translationModel,
            options = models.map { it to it },
            onSelect = { model -> onSettingsChange { it.copy(translationModel = model) } },
        )
        OutlinedTextField(
            value = settings.translationModel,
            onValueChange = { value -> onSettingsChange { it.copy(translationModel = value) } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Custom model id") },
            singleLine = true,
        )
        val reasoningLevels = com.grokbookreader.app.network.ReasoningEffort.supportedLevels(settings.translationModel)
        if (reasoningLevels.isNotEmpty()) {
            val selectedModel = settings.translationModel
            DropdownField(
                label = "Reasoning effort",
                value = com.grokbookreader.app.network.ReasoningEffort.effective(selectedModel, settings.reasoningEfforts).orEmpty(),
                options = reasoningLevels.map { it to it },
                onSelect = { effort ->
                    onSettingsChange {
                        it.copy(reasoningEfforts = com.grokbookreader.app.network.ReasoningEffort.withChoice(it.reasoningEfforts, selectedModel, effort))
                    }
                },
            )
        }
        ToggleRow(
            label = "Auto-fix pronouns",
            checked = settings.autoFixPronouns,
            subtitle = "Rewrite pronouns after translation using relationships and seniority. Off = keep Grok's pronouns.",
        ) { checked -> onSettingsChange { it.copy(autoFixPronouns = checked) } }
        ToggleRow(
            label = "Auto-fix names",
            checked = settings.autoFixNames,
            subtitle = "Correct character names after translation only when that name is written in the same bubble. Off = keep Grok's names.",
        ) { checked -> onSettingsChange { it.copy(autoFixNames = checked) } }
        ToggleRow(
            label = "Debug overlay",
            checked = settings.debugOverlay,
            subtitle = "Draw OCR line boxes, bubble group unions, detected bubble regions, inscribed rectangles, and the placement path of each stamp.",
        ) { checked -> onSettingsChange { it.copy(debugOverlay = checked) } }
        ToggleRow(
            label = "Tap bubble to peek",
            checked = settings.tapBubbleToPeek,
            subtitle = "Tap a translated bubble to make it see-through and show the original, then tap again to show the translation. Touches outside bubbles still reach the reader.",
        ) { checked -> onSettingsChange { it.copy(tapBubbleToPeek = checked) } }
        Text("Voice", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        val pickerVoices = (voices + VoiceInfo.FALLBACK.filter { fallback ->
            voices.none { it.voiceId.equals(fallback.voiceId, ignoreCase = true) }
        }).distinctBy { it.voiceId.lowercase() }
        val activeVoice = settings.effectiveVoiceId()
        DropdownField(
            label = "Grok voice",
            value = pickerVoices.firstOrNull { it.voiceId.equals(activeVoice, ignoreCase = true) }
                ?.let { voiceLabel(it) } ?: activeVoice,
            options = pickerVoices.map { voiceLabel(it) to it.voiceId },
            onSelect = { id ->
                val custom = pickerVoices.firstOrNull { it.voiceId == id }?.isCustom == true
                onSettingsChange {
                    if (custom) it.copy(customVoiceId = id) else it.copy(voiceId = id, customVoiceId = "")
                }
            },
        )
        Text(
            "Tip: orion is made for audiobooks and narration.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = settings.customVoiceId,
            onValueChange = { value -> onSettingsChange { it.copy(customVoiceId = value.trim()) } },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Custom voice ID") },
            singleLine = true,
            supportingText = {
                Text("Paste a cloned voice ID from the xAI console. When set, it overrides the built-in voice.")
            },
        )
        if (settings.customVoiceId.isNotBlank()) {
            OutlinedButton(onClick = { onSettingsChange { it.copy(customVoiceId = "") } }) {
                Text("Use built-in voice")
            }
        }
        ToggleRow(
            label = "Read numbers & symbols naturally",
            checked = settings.textNormalization,
            subtitle = "Read numbers, dates, abbreviations and symbols as spoken words",
        ) { checked -> onSettingsChange { it.copy(textNormalization = checked) } }
        ToggleRow(
            label = "Use book pronunciations",
            checked = settings.useBookPronunciations,
            subtitle = "Use the current book's saved pronunciations for names and terms",
        ) { checked -> onSettingsChange { it.copy(useBookPronunciations = checked) } }
        DropdownField(
            label = "Audio quality",
            value = settings.audioQuality.label,
            options = com.grokbookreader.app.data.AudioQuality.entries.map { it.label to it.name },
            onSelect = { name ->
                onSettingsChange { it.copy(audioQuality = com.grokbookreader.app.data.AudioQuality.valueOf(name)) }
            },
        )
        ToggleRow(
            label = "Natural pauses",
            checked = settings.naturalPauses,
            subtitle = "Pause between paragraphs and around dialogue",
        ) { checked -> onSettingsChange { it.copy(naturalPauses = checked) } }
        ToggleRow(
            label = "Use scene context",
            checked = settings.useSceneContext,
            subtitle = "On by default. Lets the current scene's mood and formality guide pronouns and tone.",
        ) { checked -> onSettingsChange { it.copy(useSceneContext = checked) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onPreviewVoice) { Text("Preview Voice") }
            OutlinedButton(onClick = onRefreshVoices) { Text("Refresh voices") }
        }

        Text("Speech speed: ${"%.1f".format(settings.speechSpeed)}x", fontWeight = FontWeight.SemiBold)
        Slider(
            value = settings.speechSpeed,
            onValueChange = { speed -> onSettingsChange { it.copy(speechSpeed = speed) } },
            valueRange = 0.7f..1.5f,
            steps = 7,
        )

        DropdownField(
            label = "Capture mode",
            value = when (settings.captureMode) {
                CaptureMode.AUTO -> "Auto"
                CaptureMode.OCR_ONLY -> "OCR Only"
                CaptureMode.ACCESSIBILITY_ONLY -> "Accessibility Only"
            },
            options = listOf(
                "Auto" to CaptureMode.AUTO.name,
                "OCR Only" to CaptureMode.OCR_ONLY.name,
                "Accessibility Only" to CaptureMode.ACCESSIBILITY_ONLY.name,
            ),
            onSelect = { name -> onSettingsChange { it.copy(captureMode = CaptureMode.valueOf(name)) } },
        )

        Text("Book change detection", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        ToggleRow(
            label = "Detect book changes",
            checked = settings.detectBookChanges,
            subtitle = "Notice when the reader app, its title, or the page content looks like a different book, and ask whether to switch",
        ) { checked ->
            onSettingsChange { it.copy(detectBookChanges = checked) }
        }
        ToggleRow(
            label = "Auto-switch to remembered books",
            checked = settings.autoSwitchRememberedBooks && settings.detectBookChanges,
            subtitle = "Switch automatically when this app and title were confirmed for a saved book before (with Undo)",
        ) { checked ->
            onSettingsChange { it.copy(autoSwitchRememberedBooks = checked) }
        }

        ToggleRow("Show original text on card", settings.showOriginalText) { checked ->
            onSettingsChange { it.copy(showOriginalText = checked) }
        }
        ToggleRow(
            label = "Summarize code & un-speakable blocks",
            checked = settings.summarizeUnspeakableBlocks,
            subtitle = "Summarize code, tables, logs, and other blocks that should not be read aloud verbatim",
        ) { checked ->
            onSettingsChange { it.copy(summarizeUnspeakableBlocks = checked) }
        }

        Text("Comic / Manga Overlay", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Stamp translated text over speech bubbles in comics, manga, manhwa, and manhua. Comic mode does not read the page aloud.",
            style = MaterialTheme.typography.bodyMedium,
        )
        DropdownField(
            label = "Reader mode",
            value = when (settings.readerMode) {
                ReaderMode.AUDIO -> "Audio"
                ReaderMode.COMIC_OVERLAY -> "Comic overlay"
            },
            options = listOf(
                "Audio" to ReaderMode.AUDIO.name,
                "Comic overlay" to ReaderMode.COMIC_OVERLAY.name,
            ),
            onSelect = { name -> onSettingsChange { it.copy(readerMode = ReaderMode.valueOf(name)) } },
        )
        ToggleRow(
            label = "Send page screenshot to Grok Vision",
            checked = settings.comicUseVisionContext,
            subtitle = "On by default. Helps Grok fix OCR mistakes and see who is speaking.",
        ) { checked ->
            onSettingsChange { it.copy(comicUseVisionContext = checked) }
        }
        DropdownField(
            label = "Comic reading direction",
            value = when (settings.comicReadingDirection) {
                ComicReadingDirection.AUTO -> "Auto"
                ComicReadingDirection.RTL -> "Right to left"
                ComicReadingDirection.LTR -> "Left to right"
            },
            options = listOf(
                "Auto" to ComicReadingDirection.AUTO.name,
                "Right to left" to ComicReadingDirection.RTL.name,
                "Left to right" to ComicReadingDirection.LTR.name,
            ),
            onSelect = { name ->
                onSettingsChange { it.copy(comicReadingDirection = ComicReadingDirection.valueOf(name)) }
            },
        )
        DropdownField(
            label = "Comic OCR script",
            value = when (settings.comicOcrScript) {
                ComicOcrScript.AUTO -> "Auto"
                ComicOcrScript.LATIN -> "Latin"
                ComicOcrScript.JAPANESE -> "Japanese"
                ComicOcrScript.CHINESE -> "Chinese"
                ComicOcrScript.KOREAN -> "Korean"
            },
            options = listOf(
                "Auto" to ComicOcrScript.AUTO.name,
                "Latin" to ComicOcrScript.LATIN.name,
                "Japanese" to ComicOcrScript.JAPANESE.name,
                "Chinese" to ComicOcrScript.CHINESE.name,
                "Korean" to ComicOcrScript.KOREAN.name,
            ),
            onSelect = { name -> onSettingsChange { it.copy(comicOcrScript = ComicOcrScript.valueOf(name)) } },
        )
        ToggleRow(
            label = "Translate automatically after a page turn",
            checked = settings.comicAutoTranslateOnPageTurn,
            subtitle = "Clear the old stamps when the page changes, then stamp the new page once it settles.",
        ) { checked ->
            onSettingsChange { it.copy(comicAutoTranslateOnPageTurn = checked) }
        }
        Text(
            "Bubble background opacity: ${(settings.comicBubbleOpacity * 100).toInt()}%",
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Lower opacity lets more of the original art show through. Translated text stays fully solid.",
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(
            value = settings.comicBubbleOpacity,
            onValueChange = { value ->
                onSettingsChange { it.copy(comicBubbleOpacity = ReaderSettings.sanitizeComicBubbleOpacity(value)) }
            },
            valueRange = ReaderSettings.MIN_COMIC_BUBBLE_OPACITY..ReaderSettings.MAX_COMIC_BUBBLE_OPACITY,
            steps = 13,
        )

        Text("Page Turning", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Choose how Auto-next turns the page, how long to wait for the new page to settle, and whether to prefetch the next page before the current audio finishes.",
            style = MaterialTheme.typography.bodyMedium,
        )
        ToggleRow("Auto-turn page", settings.autoTurnPage) { checked ->
            onSettingsChange { it.copy(autoTurnPage = checked) }
        }
        ToggleRow(
            label = "Continue on manual page turn",
            checked = settings.detectManualPageTurn,
            subtitle = "When Auto-next is off, detect when you turn the page and keep reading",
        ) { checked ->
            onSettingsChange { it.copy(detectManualPageTurn = checked) }
        }
        DropdownField(
            label = "Page-turn gesture",
            value = settings.pageTurnGesture.label,
            options = PageTurnGesture.entries.map { it.label to it.name },
            onSelect = { name -> onSettingsChange { it.copy(pageTurnGesture = PageTurnGesture.fromStored(name)) } },
        )
        Text(
            "Settle timeout: ${"%.1f".format(settings.pageTurnDelayMs / 1000f)}s",
            fontWeight = FontWeight.SemiBold,
        )
        Slider(
            value = settings.pageTurnDelayMs.toFloat(),
            onValueChange = { value ->
                onSettingsChange { it.copy(pageTurnDelayMs = ReaderSettings.sanitizeDelayMs(value.toLong())) }
            },
            valueRange = ReaderSettings.MIN_PAGE_TURN_DELAY_MS.toFloat()..ReaderSettings.MAX_PAGE_TURN_DELAY_MS.toFloat(),
            steps = 26,
        )
        ToggleRow("Prefetch next page early", settings.prefetchNextPage) { checked ->
            onSettingsChange { it.copy(prefetchNextPage = checked) }
        }
        if (settings.prefetchNextPage) {
            ToggleRow(
                label = "Return to current page after prefetch",
                checked = settings.returnToPageAfterPrefetch,
                subtitle = "Turns back right after capturing the next page, then flips forward when it starts reading",
            ) { checked ->
                onSettingsChange { it.copy(returnToPageAfterPrefetch = checked) }
            }
        }
        Text(
            "Early prefetch lead time: ${settings.earlyTurnLeadSeconds}s",
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "${ReaderSettings.MIN_EARLY_TURN_LEAD_SECONDS}–${ReaderSettings.MAX_EARLY_TURN_LEAD_SECONDS}s. Default is ${ReaderSettings.DEFAULT_EARLY_TURN_LEAD_SECONDS}s.",
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(
            value = settings.earlyTurnLeadSeconds.toFloat(),
            onValueChange = { value ->
                onSettingsChange {
                    it.copy(earlyTurnLeadSeconds = ReaderSettings.sanitizeLeadSeconds(value.toInt()))
                }
            },
            valueRange = ReaderSettings.MIN_EARLY_TURN_LEAD_SECONDS.toFloat()..ReaderSettings.MAX_EARLY_TURN_LEAD_SECONDS.toFloat(),
            steps = 24,
        )

        Text("Book Memory", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Max glossary terms per book: ${settings.maxGlossaryTerms}",
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Lower values keep prompts tighter. User-edited terms are kept first when the cap is reached.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = settings.maxGlossaryTerms.toFloat(),
            onValueChange = { value ->
                onSettingsChange { it.copy(maxGlossaryTerms = ReaderSettings.sanitizeMaxGlossaryTerms(value.toInt())) }
            },
            valueRange = ReaderSettings.MIN_MAX_GLOSSARY_TERMS.toFloat()..ReaderSettings.MAX_MAX_GLOSSARY_TERMS.toFloat(),
            steps = 17,
        )
        Text(
            "Max relationships per book: " + settings.maxRelationships,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Character pairs with their forms of address. User-edited pairs are kept first when the cap is reached.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = settings.maxRelationships.toFloat(),
            onValueChange = { value ->
                onSettingsChange { it.copy(maxRelationships = ReaderSettings.sanitizeMaxRelationships(value.toInt())) }
            },
            valueRange = ReaderSettings.MIN_MAX_RELATIONSHIPS.toFloat()..ReaderSettings.MAX_MAX_RELATIONSHIPS.toFloat(),
            steps = 9,
        )
        Text(
            "Max Book Memory prompt length: ${settings.maxMemoryPromptChars} characters",
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            "Caps the glossary, character, tone, and summary block injected into each translation prompt.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = settings.maxMemoryPromptChars.toFloat(),
            onValueChange = { value ->
                onSettingsChange {
                    it.copy(maxMemoryPromptChars = ReaderSettings.sanitizeMaxMemoryPromptChars(value.toInt()))
                }
            },
            valueRange = ReaderSettings.MIN_MAX_MEMORY_PROMPT_CHARS.toFloat()..ReaderSettings.MAX_MAX_MEMORY_PROMPT_CHARS.toFloat(),
            steps = 7,
        )

        Text("Saved Pages & Audio", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Saved translations and speech stay on this device so a re-read can play without calling Grok again.",
            style = MaterialTheme.typography.bodyMedium,
        )
        ToggleRow(
            label = "Save translations & audio per book",
            checked = settings.saveBookPageCache,
            subtitle = "Keep each finished page's translation and MP3 audio in that book's folder",
        ) { checked ->
            onSettingsChange { it.copy(saveBookPageCache = checked) }
        }
        ToggleRow(
            label = "Reuse saved pages on re-read",
            checked = settings.useBookPageCache,
            subtitle = "Play a matching saved page instead of translating and synthesizing it again",
        ) { checked ->
            onSettingsChange { it.copy(useBookPageCache = checked) }
        }
        Text(savedPagesLabel, color = MaterialTheme.colorScheme.primary)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { confirmClearAudio = true }) { Text("Clear saved audio") }
            OutlinedButton(onClick = { confirmClearPages = true }) { Text("Clear all saved pages") }
        }
        if (confirmClearAudio) {
            AlertDialog(
                onDismissRequest = { confirmClearAudio = false },
                title = { Text("Clear saved audio?") },
                text = { Text("This removes saved MP3 files and keeps the translated text.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmClearAudio = false
                            onClearSavedAudio()
                        },
                    ) { Text("Clear audio") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClearAudio = false }) { Text("Cancel") }
                },
            )
        }
        if (confirmClearPages) {
            AlertDialog(
                onDismissRequest = { confirmClearPages = false },
                title = { Text("Clear all saved pages?") },
                text = { Text("This deletes every saved translation and audio file for all books.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmClearPages = false
                            onClearAllSavedPages()
                        },
                    ) { Text("Clear all") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClearPages = false }) { Text("Cancel") }
                },
            )
        }

        Text("Reading Region", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Limit reading to the book text and ignore status bars, headers, page numbers, and footer controls. Open your book, then tap Region on the floating bar or Select Region below.",
            style = MaterialTheme.typography.bodyMedium,
        )
        ToggleRow("Use custom reading region", settings.useCustomRegion) { checked ->
            onSettingsChange { it.copy(useCustomRegion = checked) }
        }
        Text(
            text = if (settings.useCustomRegion) {
                settings.readingRegion().summaryPercent()
            } else {
                "Full page"
            },
            color = MaterialTheme.colorScheme.primary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSelectRegion) { Text("Select Region") }
            OutlinedButton(onClick = onResetRegion) { Text("Reset to Full Page") }
        }
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    subtitle: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DropdownField(
    label: String,
    value: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier
                .menuAnchor()
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (title, id) ->
                DropdownMenuItem(
                    text = { Text(title) },
                    onClick = {
                        onSelect(id)
                        expanded = false
                    },
                )
            }
        }
    }
}

private fun voiceLabel(voice: VoiceInfo): String {
    val base = voice.name + " (" + voice.voiceId + ")"
    return when {
        voice.isCustom -> base + " — custom"
        voice.voiceId.equals("orion", ignoreCase = true) -> base + " — audiobooks"
        else -> base
    }
}
