package com.grokbookreader.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookMemoryUpdate
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.GlossaryRewriteApplier
import com.grokbookreader.app.memory.RewritePreviewItem
import kotlinx.coroutines.launch

private enum class BookSection(val label: String) {
    OVERVIEW("Overview"),
    GLOSSARY("Glossary & Cast"),
    PAGES("Saved Pages"),
}

private enum class CastPane(val label: String) {
    GLOSSARY("Glossary"),
    CAST("Characters"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookMemoryScreen(
    repository: BookMemoryRepository,
    store: BookPageStore,
    glossaryCap: Int,
    onRewrite: suspend (
        profile: BookProfile,
        glossary: List<GlossaryEntry>,
        characters: List<CharacterNote>,
        instruction: String,
    ) -> BookMemoryUpdate,
) {
    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    var cacheTick by remember { mutableStateOf(0) }
    var selectedId by remember {
        mutableStateOf(
            snapshot.activeBookProfileId
                ?: snapshot.profiles.firstOrNull()?.id
                ?: BookPageStore.UNASSIGNED_BOOK_ID,
        )
    }
    var section by remember { mutableStateOf(BookSection.OVERVIEW) }
    var renameOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }
    val unassigned = store.getStorageSummary(BookPageStore.UNASSIGNED_BOOK_ID)
    val selectionValid = snapshot.profiles.any { it.id == selectedId } ||
        (selectedId == BookPageStore.UNASSIGNED_BOOK_ID && (unassigned.pageCount > 0 || snapshot.profiles.isEmpty()))
    val resolvedId = if (selectionValid) {
        selectedId
    } else {
        snapshot.activeBookProfileId
            ?: snapshot.profiles.firstOrNull()?.id
            ?: BookPageStore.UNASSIGNED_BOOK_ID
    }
    val viewingUnassigned = resolvedId == BookPageStore.UNASSIGNED_BOOK_ID
    val selected = snapshot.profiles.firstOrNull { it.id == resolvedId }
    val storage = store.getStorageSummary(resolvedId)
    val sections = if (viewingUnassigned || selected == null) listOf(BookSection.PAGES) else BookSection.entries
    val visibleSection = if (viewingUnassigned || selected == null) BookSection.PAGES else section

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Books", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        BookSelectorBar(
            profiles = snapshot.profiles,
            selectedId = resolvedId,
            activeId = snapshot.activeBookProfileId,
            showUnassigned = unassigned.pageCount > 0,
            title = when {
                viewingUnassigned -> "No Book (Unassigned)"
                selected != null -> selected.title
                else -> "No book yet"
            },
            active = selected != null && selected.id == snapshot.activeBookProfileId,
            storageLabel = storage.label(),
            onSelect = { id ->
                selectedId = id
                if (id != BookPageStore.UNASSIGNED_BOOK_ID) {
                    repository.setActive(id)
                    section = BookSection.OVERVIEW
                }
            },
            onCreate = {
                val created = repository.createAndActivate()
                selectedId = created.id
                section = BookSection.OVERVIEW
            },
            onRename = { renameOpen = true },
            onDelete = { deleteOpen = true },
            canEdit = selected != null,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            sections.forEachIndexed { index, item ->
                SegmentedButton(
                    selected = visibleSection == item,
                    onClick = { section = item },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = sections.size),
                    label = { Text(item.label, maxLines = 1) },
                )
            }
        }
        HorizontalDivider()
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (visibleSection) {
                BookSection.OVERVIEW -> if (selected != null) {
                    OverviewPane(
                        profile = selected,
                        active = selected.id == snapshot.activeBookProfileId,
                        storageLabel = storage.label(),
                        glossaryCap = glossaryCap,
                        onUse = { repository.setActive(selected.id) },
                        onTurnOff = { repository.setActive(null) },
                        onSaveTone = { tone, summaryText ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    toneAndStyle = tone,
                                    rollingSummary = summaryText,
                                    toneLocked = tone.isNotBlank(),
                                    summaryLocked = summaryText.isNotBlank(),
                                )
                            }
                        },
                        onSaveRule = { rule ->
                            repository.mutate(selected.id) { current ->
                                current.copy(customTranslationRule = rule)
                            }
                        },
                        onClearMemory = { repository.clearMemory(selected.id) },
                    )
                }
                BookSection.GLOSSARY -> if (selected != null) {
                    GlossaryCastPane(
                        profile = selected,
                        glossaryCap = glossaryCap,
                        onRewrite = onRewrite,
                        onApplyRewrite = { items, instruction, saveRule ->
                            repository.mutate(selected.id) { current ->
                                val rewritten = GlossaryRewriteApplier.applyPreview(current, items)
                                if (saveRule) {
                                    rewritten.copy(customTranslationRule = instruction.trim())
                                } else {
                                    rewritten
                                }
                            }
                        },
                        onSaveGlossary = { updated ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    glossary = current.glossary.map { existing ->
                                        if (existing.sourceTerm.equals(updated.sourceTerm, ignoreCase = true)) {
                                            updated
                                        } else {
                                            existing
                                        }
                                    },
                                )
                            }
                        },
                        onDeleteGlossary = { source ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    glossary = current.glossary.filterNot {
                                        it.sourceTerm.equals(source, ignoreCase = true)
                                    },
                                )
                            }
                        },
                        onAddGlossary = { entry ->
                            repository.mutate(selected.id) { current ->
                                val without = current.glossary.filterNot {
                                    it.sourceTerm.equals(entry.sourceTerm, ignoreCase = true)
                                }
                                current.copy(glossary = without + entry)
                            }
                        },
                        onSaveCharacter = { updated ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    charactersAndAddress = current.charactersAndAddress.map { existing ->
                                        if (existing.name.equals(updated.name, ignoreCase = true)) updated else existing
                                    },
                                )
                            }
                        },
                        onDeleteCharacter = { name ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    charactersAndAddress = current.charactersAndAddress.filterNot {
                                        it.name.equals(name, ignoreCase = true)
                                    },
                                )
                            }
                        },
                        onAddCharacter = { note ->
                            repository.mutate(selected.id) { current ->
                                val without = current.charactersAndAddress.filterNot {
                                    it.name.equals(note.name, ignoreCase = true)
                                }
                                current.copy(charactersAndAddress = without + note)
                            }
                        },
                    )
                }
                BookSection.PAGES -> SavedPagesSection(
                    bookId = resolvedId,
                    store = store,
                    refreshTick = cacheTick,
                    onChanged = { cacheTick++ },
                )
            }
        }
    }

    if (renameOpen && selected != null) {
        var draft by remember(selected.id, selected.title) { mutableStateOf(selected.title) }
        AlertDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text("Rename book") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = { Text("Book name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        repository.rename(selected.id, draft)
                        renameOpen = false
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameOpen = false }) { Text("Cancel") } },
        )
    }
    if (deleteOpen && selected != null) {
        AlertDialog(
            onDismissRequest = { deleteOpen = false },
            title = { Text("Delete ${selected.title}?") },
            text = { Text("This removes the book profile and its saved pages and audio.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        repository.delete(selected.id)
                        selectedId = snapshot.profiles.firstOrNull { it.id != selected.id }?.id
                            ?: BookPageStore.UNASSIGNED_BOOK_ID
                        deleteOpen = false
                        cacheTick++
                    },
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteOpen = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun BookSelectorBar(
    profiles: List<BookProfile>,
    selectedId: String,
    activeId: String?,
    showUnassigned: Boolean,
    title: String,
    active: Boolean,
    storageLabel: String,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    canEdit: Boolean,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(storageLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                if (active) {
                    Text("Active", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                }
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                profiles.forEach { profile ->
                    FilterChip(
                        selected = profile.id == selectedId,
                        onClick = { onSelect(profile.id) },
                        label = {
                            Text(
                                if (profile.id == activeId) "${profile.title} · Active" else profile.title,
                                maxLines = 1,
                            )
                        },
                    )
                }
                if (showUnassigned) {
                    FilterChip(
                        selected = selectedId == BookPageStore.UNASSIGNED_BOOK_ID,
                        onClick = { onSelect(BookPageStore.UNASSIGNED_BOOK_ID) },
                        label = { Text("No Book (Unassigned)") },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onCreate) { Text("+ New Book") }
                if (canEdit) {
                    OutlinedButton(onClick = onRename) { Text("Rename") }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                }
            }
        }
    }
}

@Composable
private fun OverviewPane(
    profile: BookProfile,
    active: Boolean,
    storageLabel: String,
    glossaryCap: Int,
    onUse: () -> Unit,
    onTurnOff: () -> Unit,
    onSaveTone: (String, String) -> Unit,
    onSaveRule: (String) -> Unit,
    onClearMemory: () -> Unit,
) {
    var tone by remember(profile.id, profile.toneAndStyle) { mutableStateOf(profile.toneAndStyle) }
    var summary by remember(profile.id, profile.rollingSummary) { mutableStateOf(profile.rollingSummary) }
    var rule by remember(profile.id, profile.customTranslationRule) { mutableStateOf(profile.customTranslationRule) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (active) "Memory is on for this book" else "Memory is off",
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onUse, enabled = !active) { Text(if (active) "Active" else "Use this book") }
                        OutlinedButton(onClick = onTurnOff, enabled = active) { Text("Turn memory off") }
                    }
                    Text("${profile.pagesProcessed} pages read · ${profile.glossary.size} / $glossaryCap glossary · ${profile.charactersAndAddress.size} characters")
                    Text(storageLabel, color = MaterialTheme.colorScheme.primary)
                    OutlinedButton(onClick = onClearMemory) { Text("Clear memory") }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tone & Style", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = tone,
                        onValueChange = { tone = it },
                        label = { Text("Tone and style") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                    Text("Rolling Summary", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = summary,
                        onValueChange = { summary = it },
                        label = { Text("Rolling summary") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 3,
                    )
                    Button(onClick = { onSaveTone(tone.trim(), summary.trim()) }) { Text("Save tone and summary") }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Translation Rule / Domain Guide", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = rule,
                        onValueChange = { rule = it },
                        label = { Text("Rule for future pages") },
                        placeholder = { Text("Use consistent names and domain terms for this book") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                    Button(onClick = { onSaveRule(rule.trim()) }) { Text("Save translation rule") }
                }
            }
        }
    }
}

@Composable
private fun GlossaryCastPane(
    profile: BookProfile,
    glossaryCap: Int,
    onRewrite: suspend (
        profile: BookProfile,
        glossary: List<GlossaryEntry>,
        characters: List<CharacterNote>,
        instruction: String,
    ) -> BookMemoryUpdate,
    onApplyRewrite: (List<RewritePreviewItem>, String, Boolean) -> Unit,
    onSaveGlossary: (GlossaryEntry) -> Unit,
    onDeleteGlossary: (String) -> Unit,
    onAddGlossary: (GlossaryEntry) -> Unit,
    onSaveCharacter: (CharacterNote) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onAddCharacter: (CharacterNote) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pane by remember(profile.id) { mutableStateOf(CastPane.GLOSSARY) }
    var sourceTerm by remember(profile.id) { mutableStateOf("") }
    var targetTerm by remember(profile.id) { mutableStateOf("") }
    var termNote by remember(profile.id) { mutableStateOf("") }
    var characterName by remember(profile.id) { mutableStateOf("") }
    var characterTarget by remember(profile.id) { mutableStateOf("") }
    var addressStyle by remember(profile.id) { mutableStateOf("") }
    var selectedGlossary by remember(profile.id) { mutableStateOf(setOf<String>()) }
    var selectedCharacters by remember(profile.id) { mutableStateOf(setOf<String>()) }
    var editingGlossary by remember(profile.id) { mutableStateOf<String?>(null) }
    var editingCharacter by remember(profile.id) { mutableStateOf<String?>(null) }
    var rewriteOpen by remember(profile.id) { mutableStateOf(false) }
    var instruction by remember(profile.id) { mutableStateOf("") }
    var saveRule by remember(profile.id) { mutableStateOf(false) }
    var rewriting by remember(profile.id) { mutableStateOf(false) }
    var rewriteError by remember(profile.id) { mutableStateOf<String?>(null) }
    var preview by remember(profile.id) { mutableStateOf<List<RewritePreviewItem>?>(null) }
    val selectedCount = selectedGlossary.size + selectedCharacters.size
    val hasSelectableItems = profile.glossary.isNotEmpty() || profile.charactersAndAddress.isNotEmpty()
    val allItemsSelected = hasSelectableItems &&
        profile.glossary.all { it.sourceTerm in selectedGlossary } &&
        profile.charactersAndAddress.all { it.name in selectedCharacters }
    val glossaryAllSelected = profile.glossary.isNotEmpty() &&
        profile.glossary.all { it.sourceTerm in selectedGlossary }
    val charactersAllSelected = profile.charactersAndAddress.isNotEmpty() &&
        profile.charactersAndAddress.all { it.name in selectedCharacters }

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasSelectableItems) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = {
                                if (allItemsSelected) {
                                    selectedGlossary = emptySet()
                                    selectedCharacters = emptySet()
                                } else {
                                    selectedGlossary = profile.glossary.map { it.sourceTerm }.toSet()
                                    selectedCharacters = profile.charactersAndAddress.map { it.name }.toSet()
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (allItemsSelected) "Deselect all" else "Select all", maxLines = 1)
                        }
                        if (selectedCount > 0) {
                            Button(
                                onClick = {
                                    rewriteError = null
                                    preview = null
                                    rewriteOpen = true
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Rewrite selected ($selectedCount)", maxLines = 1)
                            }
                        }
                    }
                    if (selectedCount > 0) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("$selectedCount selected", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                            if (selectedCount == 1) {
                                OutlinedButton(
                                    onClick = {
                                        editingGlossary = selectedGlossary.singleOrNull()
                                        editingCharacter = selectedCharacters.singleOrNull()
                                        if (editingGlossary != null) pane = CastPane.GLOSSARY
                                        if (editingCharacter != null) pane = CastPane.CAST
                                    },
                                ) { Text("Edit") }
                            }
                        }
                    }
                }
            }
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CastPane.entries.forEach { item ->
                        FilterChip(
                            selected = pane == item,
                            onClick = { pane = item },
                            label = { Text(item.label) },
                        )
                    }
                }
            }
            if (pane == CastPane.GLOSSARY) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Glossary · ${profile.glossary.size} / $glossaryCap",
                            modifier = Modifier.weight(1f),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (profile.glossary.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    selectedGlossary = if (glossaryAllSelected) {
                                        emptySet()
                                    } else {
                                        profile.glossary.map { it.sourceTerm }.toSet()
                                    }
                                },
                            ) {
                                Text(if (glossaryAllSelected) "Clear" else "Select all", maxLines = 1)
                            }
                        }
                    }
                }
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(sourceTerm, { sourceTerm = it }, label = { Text("Source term") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(targetTerm, { targetTerm = it }, label = { Text("Locked translation") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(termNote, { termNote = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            Button(
                                onClick = {
                                    if (sourceTerm.isNotBlank() && targetTerm.isNotBlank()) {
                                        onAddGlossary(GlossaryEntry(sourceTerm.trim(), targetTerm.trim(), termNote.trim(), userEdited = true))
                                        sourceTerm = ""
                                        targetTerm = ""
                                        termNote = ""
                                    }
                                },
                            ) { Text("Add glossary term") }
                        }
                    }
                }
                items(profile.glossary, key = { "g-${it.sourceTerm}" }) { entry ->
                    GlossaryEditor(
                        entry = entry,
                        selected = entry.sourceTerm in selectedGlossary,
                        expanded = editingGlossary == entry.sourceTerm,
                        onSelectedChange = { checked ->
                            selectedGlossary = if (checked) selectedGlossary + entry.sourceTerm else selectedGlossary - entry.sourceTerm
                        },
                        onExpandedChange = { open -> editingGlossary = if (open) entry.sourceTerm else null },
                        onSave = onSaveGlossary,
                        onDelete = { onDeleteGlossary(entry.sourceTerm) },
                    )
                }
            } else {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Characters & Address · ${profile.charactersAndAddress.size}",
                            modifier = Modifier.weight(1f),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (profile.charactersAndAddress.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    selectedCharacters = if (charactersAllSelected) {
                                        emptySet()
                                    } else {
                                        profile.charactersAndAddress.map { it.name }.toSet()
                                    }
                                },
                            ) {
                                Text(if (charactersAllSelected) "Clear" else "Select all", maxLines = 1)
                            }
                        }
                    }
                }
                item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(characterName, { characterName = it }, label = { Text("Character name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(characterTarget, { characterTarget = it }, label = { Text("Target-language name") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            OutlinedTextField(addressStyle, { addressStyle = it }, label = { Text("Address style") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                            Button(
                                onClick = {
                                    if (characterName.isNotBlank()) {
                                        onAddCharacter(
                                            CharacterNote(
                                                name = characterName.trim(),
                                                targetName = characterTarget.trim().ifBlank { characterName.trim() },
                                                addressStyle = addressStyle.trim(),
                                                userEdited = true,
                                            ),
                                        )
                                        characterName = ""
                                        characterTarget = ""
                                        addressStyle = ""
                                    }
                                },
                            ) { Text("Add character") }
                        }
                    }
                }
                items(profile.charactersAndAddress, key = { "c-${it.name}" }) { note ->
                    CharacterEditor(
                        note = note,
                        selected = note.name in selectedCharacters,
                        expanded = editingCharacter == note.name,
                        onSelectedChange = { checked ->
                            selectedCharacters = if (checked) selectedCharacters + note.name else selectedCharacters - note.name
                        },
                        onExpandedChange = { open -> editingCharacter = if (open) note.name else null },
                        onSave = onSaveCharacter,
                        onDelete = { onDeleteCharacter(note.name) },
                    )
                }
            }
        }
    }

    if (rewriteOpen) {
        AlertDialog(
            onDismissRequest = { if (!rewriting) rewriteOpen = false },
            title = { Text(if (preview == null) "Rewrite selected" else "Preview & Apply") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (preview == null) {
                        OutlinedTextField(
                            value = instruction,
                            onValueChange = { instruction = it },
                            label = { Text("Instruction") },
                            placeholder = {
                                Text("Use consistent names for this book, or keep standard acronyms in the source language")
                            },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = saveRule, onCheckedChange = { saveRule = it })
                            Text("Also save this instruction as the book's translation rule for future pages")
                        }
                    } else {
                        preview.orEmpty().forEachIndexed { index, item ->
                            Text("${item.sourceLabel}: ${item.oldPrimary} → ${item.newPrimary}", fontWeight = FontWeight.SemiBold)
                            OutlinedTextField(
                                value = item.newPrimary,
                                onValueChange = { value ->
                                    preview = preview.orEmpty().mapIndexed { itemIndex, current ->
                                        if (itemIndex == index) current.copy(newPrimary = value) else current
                                    }
                                },
                                label = { Text(if (item.glossary) "Translation" else "Target-language name") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = item.newSecondary,
                                onValueChange = { value ->
                                    preview = preview.orEmpty().mapIndexed { itemIndex, current ->
                                        if (itemIndex == index) current.copy(newSecondary = value) else current
                                    }
                                },
                                label = { Text(if (item.glossary) "Note" else "Address style") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (preview.orEmpty().isEmpty()) {
                            Text("Grok did not return changes for the selected items.")
                        }
                    }
                    if (!rewriteError.isNullOrBlank()) {
                        Text(rewriteError.orEmpty(), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                if (preview == null) {
                    TextButton(
                        enabled = !rewriting && instruction.isNotBlank(),
                        onClick = {
                            rewriting = true
                            rewriteError = null
                            scope.launch {
                                try {
                                    val update = onRewrite(
                                        profile,
                                        profile.glossary.filter { it.sourceTerm in selectedGlossary },
                                        profile.charactersAndAddress.filter { it.name in selectedCharacters },
                                        instruction,
                                    )
                                    val nextPreview = GlossaryRewriteApplier.preview(
                                        profile = profile,
                                        selectedGlossary = selectedGlossary,
                                        selectedCharacters = selectedCharacters,
                                        update = update,
                                    )
                                    if (nextPreview.isEmpty()) {
                                        rewriteError = "Grok did not return changes for the selected items."
                                    } else {
                                        preview = nextPreview
                                    }
                                } catch (error: Exception) {
                                    rewriteError = error.message?.ifBlank { null } ?: "Could not rewrite the selected items."
                                } finally {
                                    rewriting = false
                                }
                            }
                        },
                    ) { Text(if (rewriting) "Rewriting…" else "Rewrite") }
                } else {
                    TextButton(
                        enabled = preview.orEmpty().isNotEmpty(),
                        onClick = {
                            onApplyRewrite(preview.orEmpty(), instruction, saveRule)
                            rewriteOpen = false
                            preview = null
                            instruction = ""
                            saveRule = false
                            selectedGlossary = emptySet()
                            selectedCharacters = emptySet()
                        },
                    ) { Text("Apply") }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !rewriting,
                    onClick = {
                        if (preview != null) {
                            preview = null
                        } else {
                            rewriteOpen = false
                        }
                    },
                ) { Text(if (preview != null) "Back" else "Cancel") }
            },
        )
    }
}

@Composable
private fun GlossaryEditor(
    entry: GlossaryEntry,
    selected: Boolean,
    expanded: Boolean,
    onSelectedChange: (Boolean) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    onSave: (GlossaryEntry) -> Unit,
    onDelete: () -> Unit,
) {
    var target by remember(entry.sourceTerm, entry.targetTerm) { mutableStateOf(entry.targetTerm) }
    var note by remember(entry.sourceTerm, entry.note) { mutableStateOf(entry.note) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = selected, onCheckedChange = onSelectedChange)
                Column(Modifier.weight(1f)) {
                    Text("${entry.sourceTerm} → ${entry.targetTerm}", fontWeight = FontWeight.SemiBold)
                    if (entry.userEdited) {
                        Text("Locked", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    if (entry.seenCount > 1) {
                        Text(
                            "seen ${entry.seenCount}×",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (entry.note.isNotBlank() && !expanded) {
                Text(entry.note, style = MaterialTheme.typography.bodySmall)
            }
            if (expanded) {
                OutlinedTextField(target, { target = it }, label = { Text("Locked translation") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(note, { note = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        onSave(entry.copy(targetTerm = target.trim(), note = note.trim(), userEdited = true))
                        onExpandedChange(false)
                    }) { Text("Save") }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                    TextButton(onClick = { onExpandedChange(false) }) { Text("Close") }
                }
            } else {
                TextButton(onClick = { onExpandedChange(true) }) { Text("Edit") }
            }
        }
    }
}

@Composable
private fun CharacterEditor(
    note: CharacterNote,
    selected: Boolean,
    expanded: Boolean,
    onSelectedChange: (Boolean) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    onSave: (CharacterNote) -> Unit,
    onDelete: () -> Unit,
) {
    var targetName by remember(note.name, note.targetName) { mutableStateOf(note.targetName) }
    var address by remember(note.name, note.addressStyle) { mutableStateOf(note.addressStyle) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = selected, onCheckedChange = onSelectedChange)
                Column(Modifier.weight(1f)) {
                    Text(note.name, fontWeight = FontWeight.SemiBold)
                    Text(
                        listOf(note.targetName, note.addressStyle).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (note.userEdited) {
                        Text("Locked", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (expanded) {
                OutlinedTextField(targetName, { targetName = it }, label = { Text("Target-language name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(address, { address = it }, label = { Text("Address style") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            onSave(
                                note.copy(
                                    targetName = targetName.trim().ifBlank { note.name },
                                    addressStyle = address.trim(),
                                    userEdited = true,
                                ),
                            )
                            onExpandedChange(false)
                        },
                    ) { Text("Save") }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                    TextButton(onClick = { onExpandedChange(false) }) { Text("Close") }
                }
            } else {
                TextButton(onClick = { onExpandedChange(true) }) { Text("Edit") }
            }
        }
    }
}
