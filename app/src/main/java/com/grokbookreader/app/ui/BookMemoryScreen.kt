package com.grokbookreader.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry

@Composable
fun BookMemoryScreen(repository: BookMemoryRepository, store: BookPageStore) {
    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    val active = snapshot.activeProfile()
    var cacheTick by remember { mutableStateOf(0) }
    var viewingUnassigned by remember { mutableStateOf(false) }
    val unassignedSummary = store.getStorageSummary(BookPageStore.UNASSIGNED_BOOK_ID)
    var rename by remember(active?.id, active?.title) { mutableStateOf(active?.title.orEmpty()) }
    var tone by remember(active?.id, active?.toneAndStyle) { mutableStateOf(active?.toneAndStyle.orEmpty()) }
    var summary by remember(active?.id, active?.rollingSummary) { mutableStateOf(active?.rollingSummary.orEmpty()) }
    var sourceTerm by remember { mutableStateOf("") }
    var targetTerm by remember { mutableStateOf("") }
    var termNote by remember { mutableStateOf("") }
    var characterName by remember { mutableStateOf("") }
    var characterTarget by remember { mutableStateOf("") }
    var addressStyle by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Book Memory", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Book profiles keep glossary terms, character names, forms of address, and tone consistent across a whole book. Turn memory off for articles or casual browsing. The glossary cap is set in Settings.",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            onClick = { repository.setActive(null) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (snapshot.activeBookProfileId == null) "Off (No Book Memory) · selected" else "Off (No Book Memory)")
        }
        Button(
            onClick = { repository.createAndActivate() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("+ New Book")
        }

        snapshot.profiles.forEach { profile ->
            val storage = store.getStorageSummary(profile.id)
            ProfileCard(
                profile = profile,
                active = profile.id == snapshot.activeBookProfileId && !viewingUnassigned,
                storageLabel = storage.label(),
                onSelect = {
                    viewingUnassigned = false
                    repository.setActive(profile.id)
                },
                onDelete = {
                    repository.delete(profile.id)
                    cacheTick++
                },
                onClear = { repository.clearMemory(profile.id) },
            )
        }

        if (unassignedSummary.pageCount > 0) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (viewingUnassigned) "No Book (Unassigned) · selected" else "No Book (Unassigned)",
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(unassignedSummary.label())
                    Button(onClick = { viewingUnassigned = true }) {
                        Text(if (viewingUnassigned) "Selected" else "View saved pages")
                    }
                }
            }
        }

        val savedBookId = when {
            viewingUnassigned -> BookPageStore.UNASSIGNED_BOOK_ID
            active != null -> active.id
            else -> null
        }
        if (savedBookId != null) {
            SavedPagesSection(
                bookId = savedBookId,
                store = store,
                refreshTick = cacheTick,
                onChanged = { cacheTick++ },
            )
        }

        if (active != null) {
            Text("Active book", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = rename,
                onValueChange = { rename = it },
                label = { Text("Book name") },
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { repository.rename(active.id, rename) }) { Text("Rename") }

            OutlinedTextField(
                value = tone,
                onValueChange = { tone = it },
                label = { Text("Tone and style") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
            OutlinedTextField(
                value = summary,
                onValueChange = { summary = it },
                label = { Text("Rolling summary") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
            )
            Button(
                onClick = {
                    repository.mutate(active.id) { current ->
                        current.copy(
                            toneAndStyle = tone.trim(),
                            rollingSummary = summary.trim(),
                            toneLocked = tone.isNotBlank(),
                            summaryLocked = summary.isNotBlank(),
                        )
                    }
                },
            ) { Text("Save tone and summary") }

            Text("Glossary", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            active.glossary.forEach { entry ->
                GlossaryEditor(
                    entry = entry,
                    onSave = { updated ->
                        repository.mutate(active.id) { current ->
                            current.copy(
                                glossary = current.glossary.map { existing ->
                                    if (existing.sourceTerm.equals(entry.sourceTerm, ignoreCase = true)) updated else existing
                                },
                            )
                        }
                    },
                    onDelete = {
                        repository.mutate(active.id) { current ->
                            current.copy(
                                glossary = current.glossary.filterNot {
                                    it.sourceTerm.equals(entry.sourceTerm, ignoreCase = true)
                                },
                            )
                        }
                    },
                )
            }
            OutlinedTextField(sourceTerm, { sourceTerm = it }, label = { Text("Source term") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(targetTerm, { targetTerm = it }, label = { Text("Locked translation") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(termNote, { termNote = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = {
                    if (sourceTerm.isNotBlank() && targetTerm.isNotBlank()) {
                        val entry = GlossaryEntry(sourceTerm.trim(), targetTerm.trim(), termNote.trim(), userEdited = true)
                        repository.mutate(active.id) { current ->
                            val without = current.glossary.filterNot { it.sourceTerm.equals(entry.sourceTerm, ignoreCase = true) }
                            current.copy(glossary = without + entry)
                        }
                        sourceTerm = ""
                        targetTerm = ""
                        termNote = ""
                    }
                },
            ) { Text("Add glossary term") }

            Text("Characters and address", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            active.charactersAndAddress.forEach { note ->
                CharacterEditor(
                    note = note,
                    onSave = { updated ->
                        repository.mutate(active.id) { current ->
                            current.copy(
                                charactersAndAddress = current.charactersAndAddress.map { existing ->
                                    if (existing.name.equals(note.name, ignoreCase = true)) updated else existing
                                },
                            )
                        }
                    },
                    onDelete = {
                        repository.mutate(active.id) { current ->
                            current.copy(
                                charactersAndAddress = current.charactersAndAddress.filterNot {
                                    it.name.equals(note.name, ignoreCase = true)
                                },
                            )
                        }
                    },
                )
            }
            OutlinedTextField(characterName, { characterName = it }, label = { Text("Character name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(characterTarget, { characterTarget = it }, label = { Text("Target-language name") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(addressStyle, { addressStyle = it }, label = { Text("Address style") }, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = {
                    if (characterName.isNotBlank()) {
                        val note = CharacterNote(
                            name = characterName.trim(),
                            targetName = characterTarget.trim().ifBlank { characterName.trim() },
                            addressStyle = addressStyle.trim(),
                            userEdited = true,
                        )
                        repository.mutate(active.id) { current ->
                            val without = current.charactersAndAddress.filterNot { it.name.equals(note.name, ignoreCase = true) }
                            current.copy(charactersAndAddress = without + note)
                        }
                        characterName = ""
                        characterTarget = ""
                        addressStyle = ""
                    }
                },
            ) { Text("Add character") }
        }
    }
}

@Composable
private fun ProfileCard(
    profile: BookProfile,
    active: Boolean,
    storageLabel: String,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = if (active) "${profile.title} · active" else profile.title,
                fontWeight = FontWeight.SemiBold,
            )
            Text("${profile.pagesProcessed} pages · ${profile.glossary.size} terms · ${profile.charactersAndAddress.size} characters")
            Text(storageLabel, color = MaterialTheme.colorScheme.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onSelect) { Text(if (active) "Selected" else "Use") }
                OutlinedButton(onClick = onClear) { Text("Clear memory") }
                OutlinedButton(onClick = onDelete) { Text("Delete") }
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
    var target by remember(entry.sourceTerm, entry.targetTerm) { mutableStateOf(entry.targetTerm) }
    var note by remember(entry.sourceTerm, entry.note) { mutableStateOf(entry.note) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(entry.sourceTerm, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(target, { target = it }, label = { Text("Locked translation") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(note, { note = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onSave(entry.copy(targetTerm = target.trim(), note = note.trim(), userEdited = true)) }) {
                    Text("Save")
                }
                OutlinedButton(onClick = onDelete) { Text("Delete") }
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
    var targetName by remember(note.name, note.targetName) { mutableStateOf(note.targetName) }
    var address by remember(note.name, note.addressStyle) { mutableStateOf(note.addressStyle) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(note.name, fontWeight = FontWeight.SemiBold)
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
            }
        }
    }
}
