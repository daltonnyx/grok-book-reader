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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry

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
                        onClearMemory = { repository.clearMemory(selected.id) },
                    )
                }
                BookSection.GLOSSARY -> if (selected != null) {
                    GlossaryCastPane(
                        profile = selected,
                        glossaryCap = glossaryCap,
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
    onClearMemory: () -> Unit,
) {
    var tone by remember(profile.id, profile.toneAndStyle) { mutableStateOf(profile.toneAndStyle) }
    var summary by remember(profile.id, profile.rollingSummary) { mutableStateOf(profile.rollingSummary) }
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
    }
}

@Composable
private fun GlossaryCastPane(
    profile: BookProfile,
    glossaryCap: Int,
    onSaveGlossary: (GlossaryEntry) -> Unit,
    onDeleteGlossary: (String) -> Unit,
    onAddGlossary: (GlossaryEntry) -> Unit,
    onSaveCharacter: (CharacterNote) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onAddCharacter: (CharacterNote) -> Unit,
) {
    var pane by remember { mutableStateOf(CastPane.GLOSSARY) }
    var sourceTerm by remember { mutableStateOf("") }
    var targetTerm by remember { mutableStateOf("") }
    var termNote by remember { mutableStateOf("") }
    var characterName by remember { mutableStateOf("") }
    var characterTarget by remember { mutableStateOf("") }
    var addressStyle by remember { mutableStateOf("") }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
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
                Text(
                    "${profile.glossary.size} / $glossaryCap",
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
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
                GlossaryEditor(entry, onSaveGlossary) { onDeleteGlossary(entry.sourceTerm) }
            }
        } else {
            item {
                Text(
                    "${profile.charactersAndAddress.size} characters",
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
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
                CharacterEditor(note, onSaveCharacter) { onDeleteCharacter(note.name) }
            }
        }
    }
}

@Composable
private fun GlossaryEditor(
    entry: GlossaryEntry,
    onSave: (GlossaryEntry) -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember(entry.sourceTerm) { mutableStateOf(false) }
    var target by remember(entry.sourceTerm, entry.targetTerm) { mutableStateOf(entry.targetTerm) }
    var note by remember(entry.sourceTerm, entry.note) { mutableStateOf(entry.note) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${entry.sourceTerm} → ${entry.targetTerm}", fontWeight = FontWeight.SemiBold)
            if (entry.seenCount > 1) {
                Text(
                    "seen ${entry.seenCount}×",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (entry.note.isNotBlank() && !expanded) {
                Text(entry.note, style = MaterialTheme.typography.bodySmall)
            }
            if (expanded) {
                OutlinedTextField(target, { target = it }, label = { Text("Locked translation") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(note, { note = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onSave(entry.copy(targetTerm = target.trim(), note = note.trim(), userEdited = true)) }) {
                        Text("Save")
                    }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                    TextButton(onClick = { expanded = false }) { Text("Close") }
                }
            } else {
                TextButton(onClick = { expanded = true }) { Text("Edit") }
            }
        }
    }
}

@Composable
private fun CharacterEditor(
    note: CharacterNote,
    onSave: (CharacterNote) -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember(note.name) { mutableStateOf(false) }
    var targetName by remember(note.name, note.targetName) { mutableStateOf(note.targetName) }
    var address by remember(note.name, note.addressStyle) { mutableStateOf(note.addressStyle) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(note.name, fontWeight = FontWeight.SemiBold)
            Text(
                listOf(note.targetName, note.addressStyle).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
            )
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
                        },
                    ) { Text("Save") }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                    TextButton(onClick = { expanded = false }) { Text("Close") }
                }
            } else {
                TextButton(onClick = { expanded = true }) { Text("Edit") }
            }
        }
    }
}
