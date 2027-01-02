package com.grokbookreader.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.cache.BookPageStore
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookMemoryUpdate
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.BookMemoryLimits
import com.grokbookreader.app.memory.AddressFormCheck
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.RelationshipEntry
import com.grokbookreader.app.memory.RelationshipRules
import com.grokbookreader.app.memory.GlossaryRewriteApplier
import com.grokbookreader.app.memory.RewritePreviewItem
import kotlinx.coroutines.launch

private enum class BookSection(val label: String) {
    OVERVIEW("Overview"),
    GLOSSARY("Glossary"),
    PAGES("Pages"),
}

@Composable
fun BookMemoryScreen(
    repository: BookMemoryRepository,
    store: BookPageStore,
    glossaryCap: Int,
    targetLanguage: String = "vi",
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
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        BookSelectorBar(
            profiles = snapshot.profiles,
            selectedId = resolvedId,
            activeId = snapshot.activeBookProfileId,
            showUnassigned = unassigned.pageCount > 0,
            unassignedPages = unassigned.pageCount,
            title = when {
                viewingUnassigned -> "No Book (Unassigned)"
                selected != null -> selected.title
                else -> "No book yet"
            },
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
        BookTabStrip(
            sections = sections,
            selected = visibleSection,
            onSelect = { section = it },
        )
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp)) {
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
                                current.copy(
                                    customTranslationRule = rule,
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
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
                        targetLanguage = targetLanguage,
                        onRewrite = onRewrite,
                        onApplyRewrite = { items, instruction, saveRule ->
                            repository.mutate(selected.id) { current ->
                                val rewritten = GlossaryRewriteApplier.applyPreview(current, items)
                                val withRule = if (saveRule) {
                                    rewritten.copy(customTranslationRule = instruction.trim())
                                } else {
                                    rewritten
                                }
                                withRule.copy(userGlossaryRevision = current.userGlossaryRevision + 1)
                            }
                        },
                        onSaveGlossary = { updated ->
                            repository.mutate(selected.id) { current ->
                                val now = System.currentTimeMillis()
                                current.copy(
                                    glossary = current.glossary.map { existing ->
                                        if (existing.sourceTerm.equals(updated.sourceTerm, ignoreCase = true)) {
                                            updated.copy(userEdited = true, updatedAtMs = now, copyRepair = "")
                                        } else {
                                            existing
                                        }
                                    },
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
                            }
                        },
                        onDeleteGlossary = { source ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    glossary = current.glossary.filterNot {
                                        it.sourceTerm.equals(source, ignoreCase = true)
                                    },
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
                            }
                        },
                        onAddGlossary = { entry ->
                            repository.mutate(selected.id) { current ->
                                val page = current.pagesProcessed
                                val stamped = entry.copy(
                                    userEdited = true,
                                    updatedAtMs = System.currentTimeMillis(),
                                    firstSeenPage = page,
                                    lastSeenPage = page,
                                )
                                val without = current.glossary.filterNot {
                                    it.sourceTerm.equals(stamped.sourceTerm, ignoreCase = true)
                                }
                                current.copy(
                                    glossary = listOf(stamped) + without,
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
                            }
                        },
                        onSaveCharacter = { updated ->
                            repository.mutate(selected.id) { current ->
                                val now = System.currentTimeMillis()
                                current.copy(
                                    charactersAndAddress = current.charactersAndAddress.map { existing ->
                                        if (existing.name.equals(updated.name, ignoreCase = true)) {
                                            updated.copy(userEdited = true, updatedAtMs = now)
                                        } else {
                                            existing
                                        }
                                    },
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
                            }
                        },
                        onDeleteCharacter = { name ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    charactersAndAddress = current.charactersAndAddress.filterNot {
                                        it.name.equals(name, ignoreCase = true)
                                    },
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
                            }
                        },
                        onSaveRelationship = { original, updated ->
                            repository.mutate(selected.id) { current ->
                                val now = System.currentTimeMillis()
                                val stamped = updated.copy(userEdited = true, updatedAtMs = now)
                                val key = RelationshipRules.pairKey(original.from, original.to)
                                val without = current.relationships.filterNot {
                                    it.key() == key || it.key() == stamped.key()
                                }
                                current.copy(
                                    relationships = without + stamped,
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
                            }
                        },
                        onDeleteRelationship = { rel ->
                            repository.mutate(selected.id) { current ->
                                current.copy(
                                    relationships = current.relationships.filterNot { it.key() == rel.key() },
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
                            }
                        },
                        onAddCharacter = { note ->
                            repository.mutate(selected.id) { current ->
                                val stamped = note.copy(
                                    userEdited = true,
                                    updatedAtMs = System.currentTimeMillis(),
                                )
                                val without = current.charactersAndAddress.filterNot {
                                    it.name.equals(stamped.name, ignoreCase = true)
                                }
                                current.copy(
                                    charactersAndAddress = listOf(stamped) + without,
                                    userGlossaryRevision = current.userGlossaryRevision + 1,
                                )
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
    unassignedPages: Int,
    title: String,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    canEdit: Boolean,
) {
    var bookMenuOpen by remember { mutableStateOf(false) }
    var overflowOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(Modifier.weight(1f)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { bookMenuOpen = true }
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Icon(
                    Icons.Default.ArrowDropDown,
                    contentDescription = "Switch book",
                    modifier = Modifier.size(22.dp),
                )
            }
            DropdownMenu(
                expanded = bookMenuOpen,
                onDismissRequest = { bookMenuOpen = false },
            ) {
                if (profiles.isEmpty() && !showUnassigned) {
                    DropdownMenuItem(
                        text = { Text("No books yet") },
                        onClick = { bookMenuOpen = false },
                    )
                }
                profiles.forEach { profile ->
                    val pages = if (profile.pagesProcessed == 1) "1 page" else "${profile.pagesProcessed} pages"
                    val terms = if (profile.glossary.size == 1) "1 term" else "${profile.glossary.size} terms"
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(profile.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    buildString {
                                        append(pages)
                                        append(" · ")
                                        append(terms)
                                        if (profile.id == activeId) append(" · Active")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        trailingIcon = {
                            if (profile.id == selectedId) {
                                Icon(Icons.Default.Check, contentDescription = "Selected")
                            }
                        },
                        onClick = {
                            onSelect(profile.id)
                            bookMenuOpen = false
                        },
                    )
                }
                if (showUnassigned) {
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text("No Book (Unassigned)")
                                Text(
                                    if (unassignedPages == 1) "1 saved page" else "$unassignedPages saved pages",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        trailingIcon = {
                            if (selectedId == BookPageStore.UNASSIGNED_BOOK_ID) {
                                Icon(Icons.Default.Check, contentDescription = "Selected")
                            }
                        },
                        onClick = {
                            onSelect(BookPageStore.UNASSIGNED_BOOK_ID)
                            bookMenuOpen = false
                        },
                    )
                }
            }
        }
        IconButton(onClick = onCreate, modifier = Modifier.size(44.dp)) {
            Icon(Icons.Default.Add, contentDescription = "New book")
        }
        if (canEdit) {
            Box {
                IconButton(onClick = { overflowOpen = true }, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = "Book actions")
                }
                DropdownMenu(expanded = overflowOpen, onDismissRequest = { overflowOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        onClick = {
                            overflowOpen = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete") },
                        onClick = {
                            overflowOpen = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun BookTabStrip(
    sections: List<BookSection>,
    selected: BookSection,
    onSelect: (BookSection) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        sections.forEach { item ->
            val active = item == selected
            TextButton(
                onClick = { onSelect(item) },
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
            ) {
                Text(
                    item.label,
                    maxLines = 1,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    color = if (active) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }
    }
    HorizontalDivider()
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
        contentPadding = PaddingValues(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (active) "Memory is on for this book" else "Memory is off",
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "${profile.pagesProcessed} pages read · ${profile.glossary.size} / $glossaryCap glossary · ${profile.charactersAndAddress.size} characters",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(storageLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onUse,
                            enabled = !active,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text(if (active) "Active" else "Use this book") }
                        OutlinedButton(
                            onClick = onTurnOff,
                            enabled = active,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) { Text("Turn memory off") }
                    }
                    TextButton(onClick = onClearMemory, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp)) {
                        Text("Clear memory")
                    }
                }
            }
        }
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
    targetLanguage: String = "vi",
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
    onSaveRelationship: (RelationshipEntry, RelationshipEntry) -> Unit = { _, _ -> },
    onDeleteRelationship: (RelationshipEntry) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var sourceTerm by remember(profile.id) { mutableStateOf("") }
    var targetTerm by remember(profile.id) { mutableStateOf("") }
    var termNote by remember(profile.id) { mutableStateOf("") }
    var termPronunciation by remember(profile.id) { mutableStateOf("") }
    var characterName by remember(profile.id) { mutableStateOf("") }
    var characterTarget by remember(profile.id) { mutableStateOf("") }
    var addressStyle by remember(profile.id) { mutableStateOf("") }
    var selectedGlossary by remember(profile.id) { mutableStateOf(setOf<String>()) }
    var selectedCharacters by remember(profile.id) { mutableStateOf(setOf<String>()) }
    var editingGlossary by remember(profile.id) { mutableStateOf<String?>(null) }
    var editingCharacter by remember(profile.id) { mutableStateOf<String?>(null) }
    var editingRelationship by remember(profile.id) { mutableStateOf<String?>(null) }
    var addingRelationship by remember(profile.id) { mutableStateOf(false) }
    var rewriteOpen by remember(profile.id) { mutableStateOf(false) }
    var instruction by remember(profile.id) { mutableStateOf("") }
    var saveRule by remember(profile.id) { mutableStateOf(false) }
    var rewriting by remember(profile.id) { mutableStateOf(false) }
    var rewriteError by remember(profile.id) { mutableStateOf<String?>(null) }
    var preview by remember(profile.id) { mutableStateOf<List<RewritePreviewItem>?>(null) }
    val selectedCount = selectedGlossary.size + selectedCharacters.size
    val glossaryAllSelected = profile.glossary.isNotEmpty() &&
        profile.glossary.all { it.sourceTerm in selectedGlossary }
    val charactersAllSelected = profile.charactersAndAddress.isNotEmpty() &&
        profile.charactersAndAddress.all { it.name in selectedCharacters }

    var glossarySection by remember(profile.id) { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = glossarySection == 0,
                onClick = { glossarySection = 0 },
                label = { Text("Terms (" + profile.glossary.size + ")") },
            )
            FilterChip(
                selected = glossarySection == 1,
                onClick = { glossarySection = 1 },
                label = { Text("Characters (" + profile.charactersAndAddress.size + ")") },
            )
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          if (glossarySection == 0) {
            item {
                SectionHeader(
                    title = "Terms (${profile.glossary.size} / $glossaryCap)",
                    showSelect = profile.glossary.isNotEmpty(),
                    allSelected = glossaryAllSelected,
                    onToggleAll = {
                        selectedGlossary = if (glossaryAllSelected) {
                            emptySet()
                        } else {
                            profile.glossary.map { it.sourceTerm }.toSet()
                        }
                    },
                )
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(sourceTerm, { sourceTerm = it }, label = { Text("Source term") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        OutlinedTextField(targetTerm, { targetTerm = it }, label = { Text("Locked translation") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        OutlinedTextField(termNote, { termNote = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                        PronunciationField(termPronunciation) { termPronunciation = it }
                        Button(
                            onClick = {
                                if (sourceTerm.isNotBlank() && targetTerm.isNotBlank()) {
                                    onAddGlossary(
                                        GlossaryEntry(
                                            sourceTerm.trim(), targetTerm.trim(), termNote.trim(), userEdited = true,
                                            pronunciation = termPronunciation.trim(),
                                            pronunciationUserEdited = termPronunciation.isNotBlank(),
                                        ),
                                    )
                                    sourceTerm = ""
                                    targetTerm = ""
                                    termNote = ""
                                    termPronunciation = ""
                                }
                            },
                        ) { Text("Add glossary term") }
                    }
                }
            }
            items(BookMemoryPrompt.alphabeticalGlossary(profile.glossary), key = { "g-${it.sourceTerm}" }) { entry ->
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
          }
          if (glossarySection == 1) {
            item {
                SectionHeader(
                    title = "Characters (${profile.charactersAndAddress.size})",
                    showSelect = profile.charactersAndAddress.isNotEmpty(),
                    allSelected = charactersAllSelected,
                    onToggleAll = {
                        selectedCharacters = if (charactersAllSelected) {
                            emptySet()
                        } else {
                            profile.charactersAndAddress.map { it.name }.toSet()
                        }
                    },
                )
            }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
            items(BookMemoryPrompt.alphabeticalCharacters(profile.charactersAndAddress), key = { "c-${it.name}" }) { note ->
                val charRels = profile.relationships.filter {
                    it.from.equals(note.name, ignoreCase = true) || it.to.equals(note.name, ignoreCase = true)
                }
                val mergeCandidates = profile.charactersAndAddress.map { it.name }.filterNot { it.equals(note.name, ignoreCase = true) }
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
                    relationships = charRels,
                    mergeCandidates = mergeCandidates,
                    onMergeIntoThis = { otherName ->
                        val other = profile.charactersAndAddress.firstOrNull { it.name.equals(otherName, ignoreCase = true) }
                        if (other != null) {
                            val mergedAliases = (note.aliases + other.name + other.aliases)
                                .map { it.trim() }
                                .filter { it.isNotEmpty() && !it.equals(note.name, ignoreCase = true) }
                                .distinctBy { it.lowercase() }
                            onSaveCharacter(note.copy(aliases = mergedAliases, userEdited = true))
                            onDeleteCharacter(other.name)
                        }
                    },
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Relationships (" + profile.relationships.size + ")",
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    TextButton(
                        onClick = { addingRelationship = !addingRelationship },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    ) { Text(if (addingRelationship) "Close" else "+ Add", maxLines = 1) }
                }
            }
            if (addingRelationship) {
                item {
                    RelationshipEditor(
                        entry = RelationshipEntry(from = "", to = ""),
                        characters = profile.charactersAndAddress.map { it.name },
                        isNew = true,
                        onSave = { updated ->
                            onSaveRelationship(updated, updated)
                            addingRelationship = false
                        },
                        onDelete = null,
                    )
                }
            }
            items(RelationshipRules.alphabetical(profile.relationships), key = { "r-" + it.key() }) { rel ->
                RelationshipRow(
                    entry = rel,
                    characters = profile.charactersAndAddress.map { it.name },
                    targetLanguage = targetLanguage,
                    expanded = editingRelationship == rel.key(),
                    onExpandedChange = { open -> editingRelationship = if (open) rel.key() else null },
                    onSave = { updated ->
                        onSaveRelationship(rel, updated)
                        editingRelationship = null
                    },
                    onDelete = {
                        onDeleteRelationship(rel)
                        editingRelationship = null
                    },
                )
            }
          }
        }
        if (selectedCount > 0) {
            Surface(
                tonalElevation = 2.dp,
                shadowElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "$selectedCount selected",
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    TextButton(
                        onClick = {
                            rewriteError = null
                            preview = null
                            rewriteOpen = true
                        },
                    ) { Text("Rewrite") }
                    TextButton(
                        onClick = {
                            selectedGlossary = emptySet()
                            selectedCharacters = emptySet()
                        },
                    ) { Text("Clear") }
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
private fun SectionHeader(
    title: String,
    showSelect: Boolean,
    allSelected: Boolean,
    onToggleAll: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (showSelect) {
            TextButton(
                onClick = onToggleAll,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            ) {
                Text(if (allSelected) "Clear" else "All", maxLines = 1)
            }
        }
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
    var pronunciation by remember(entry.sourceTerm, entry.pronunciation) { mutableStateOf(entry.pronunciation) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = selected, onCheckedChange = onSelectedChange)
                Column(Modifier.weight(1f)) {
                    Text("${entry.sourceTerm} → ${entry.targetTerm}", fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = buildList {
                        if (entry.userEdited) add("Locked")
                        // v85: copied-term repair status.
                        if (!entry.userEdited && entry.copyRepair == com.grokbookreader.app.memory.GlossaryCopyGuard.STATUS_AUTO_FIXED) add("auto-fixed")
                        if (!entry.userEdited && entry.copyRepair == com.grokbookreader.app.memory.GlossaryCopyGuard.STATUS_NEEDS_TRANSLATION) add("needs translation")
                        if (entry.seenCount > 1) add("seen ${entry.seenCount}×")
                    }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                TextButton(
                    onClick = { onExpandedChange(!expanded) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text(if (expanded) "Close" else "Edit") }
            }
            if (entry.note.isNotBlank() && !expanded) {
                Text(entry.note, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 12.dp))
            }
            if (expanded) {
                OutlinedTextField(target, { target = it }, label = { Text("Locked translation") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(note, { note = it }, label = { Text("Note") }, modifier = Modifier.fillMaxWidth())
                PronunciationField(pronunciation) { pronunciation = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val changed = pronunciation.trim() != entry.pronunciation
                        val targetChanged = !target.trim().equals(entry.targetTerm, ignoreCase = true)
                        onSave(
                            entry.copy(
                                targetTerm = target.trim(),
                                note = note.trim(),
                                userEdited = true,
                                copyRepair = "",
                                pronunciation = if (targetChanged && !changed) "" else pronunciation.trim(),
                                pronunciationUserEdited = if (changed) true else if (targetChanged) false else entry.pronunciationUserEdited,
                            ),
                        )
                        onExpandedChange(false)
                    }) { Text("Save") }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                }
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
    relationships: List<RelationshipEntry> = emptyList(),
    mergeCandidates: List<String> = emptyList(),
    onMergeIntoThis: (String) -> Unit = {},
) {
    var targetName by remember(note.name, note.targetName) { mutableStateOf(note.targetName) }
    var address by remember(note.name, note.addressStyle) { mutableStateOf(note.addressStyle) }
    var aliasesText by remember(note.name, note.aliases) { mutableStateOf(note.aliases.joinToString(", ")) }
    var appearance by remember(note.name, note.appearance) { mutableStateOf(note.appearance) }
    var pronunciation by remember(note.name, note.pronunciation) { mutableStateOf(note.pronunciation) }
    var showMergePicker by remember(note.name) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = selected, onCheckedChange = onSelectedChange)
                Column(Modifier.weight(1f)) {
                    Text(note.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOf(note.targetName, note.addressStyle, note.appearance.takeIf { it.isNotBlank() }?.let { "looks: " + it }.orEmpty())
                            .filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (note.userEdited) {
                        Text("Locked", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                TextButton(
                    onClick = { onExpandedChange(!expanded) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text(if (expanded) "Close" else "Edit") }
            }
            if (expanded) {
                OutlinedTextField(targetName, { targetName = it }, label = { Text("Target-language name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(aliasesText, { aliasesText = it }, label = { Text("Aliases (comma-separated source forms)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(address, { address = it }, label = { Text("Address style") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    appearance,
                    { appearance = it.take(BookMemoryLimits.MAX_APPEARANCE_CHARS) },
                    label = { Text("Appearance (comic)") },
                    placeholder = { Text("e.g. spiky blond hair, orange jacket") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                PronunciationField(pronunciation) { pronunciation = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            val changed = pronunciation.trim() != note.pronunciation
                            val nextName = targetName.trim().ifBlank { note.name }
                            val targetChanged = !nextName.equals(note.targetName, ignoreCase = true)
                            onSave(
                                note.copy(
                                    pronunciation = if (targetChanged && !changed) "" else pronunciation.trim(),
                                    pronunciationUserEdited = if (changed) true else if (targetChanged) false else note.pronunciationUserEdited,
                                    targetName = targetName.trim().ifBlank { note.name },
                                    addressStyle = address.trim(),
                                    aliases = aliasesText.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() },
                                    appearance = appearance.trim().take(BookMemoryLimits.MAX_APPEARANCE_CHARS),
                                    userEdited = true,
                                ),
                            )
                            onExpandedChange(false)
                        },
                    ) { Text("Save") }
                    if (mergeCandidates.isNotEmpty()) {
                        OutlinedButton(onClick = { showMergePicker = !showMergePicker }) { Text("Merge") }
                    }
                    OutlinedButton(onClick = onDelete) { Text("Delete") }
                }
                if (showMergePicker && mergeCandidates.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Merge another character into " + note.name + ":", style = MaterialTheme.typography.bodySmall)
                        mergeCandidates.forEach { candidate ->
                            TextButton(onClick = {
                                onMergeIntoThis(candidate)
                                showMergePicker = false
                            }) { Text("Merge " + candidate + " → " + note.name) }
                        }
                    }
                }
                if (relationships.isNotEmpty()) {
                    Text("Relationships:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    relationships.forEach { rel ->
                        val forms = listOf(rel.fromSelf, rel.fromCallsTo).filter { it.isNotBlank() }.joinToString(" / ")
                        val summary = listOf(rel.relation, forms, rel.ageOrStatus).filter { it.isNotBlank() }.joinToString(" · ")
                        Text(
                            rel.from + " → " + rel.to + (if (summary.isNotBlank()) ": " + summary else ""),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}


@Composable
internal fun RelationshipRow(
    entry: RelationshipEntry,
    characters: List<String>,
    targetLanguage: String = "vi",
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSave: (RelationshipEntry) -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        entry.from + " → " + entry.to + if (entry.relation.isNotBlank()) " · " + entry.relation else "",
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val forms = listOfNotNull(
                        entry.ageOrStatus.takeIf { it.isNotBlank() },
                        entry.fromSelf.takeIf { it.isNotBlank() }?.let { "self “" + it + "”" },
                        entry.fromCallsTo.takeIf { it.isNotBlank() }?.let { "calls “" + it + "”" },
                        entry.since.takeIf { it.isNotBlank() },
                    ).joinToString(" · ")
                    if (forms.isNotBlank()) {
                        Text(forms, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    val conflict = AddressFormCheck.conflict(entry, targetLanguage)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (entry.userEdited) {
                            Text("Locked", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        if (conflict != null) {
                            Text(
                                conflict + " — tap to fix",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.clickable { onExpandedChange(true) },
                            )
                        } else if (entry.hasUnconfirmedForms()) {
                            Text("unconfirmed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                TextButton(
                    onClick = { onExpandedChange(!expanded) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) { Text(if (expanded) "Close" else "Edit") }
            }
            if (expanded) {
                RelationshipEditor(entry, characters, isNew = false, onSave = onSave, onDelete = onDelete)
            }
        }
    }
}

@Composable
internal fun RelationshipEditor(
    entry: RelationshipEntry,
    characters: List<String>,
    isNew: Boolean,
    onSave: (RelationshipEntry) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var from by remember(entry.key(), isNew) { mutableStateOf(entry.from) }
    var to by remember(entry.key(), isNew) { mutableStateOf(entry.to) }
    var relation by remember(entry.key(), isNew) { mutableStateOf(entry.relation) }
    var age by remember(entry.key(), isNew) { mutableStateOf(entry.ageOrStatus) }
    var self by remember(entry.key(), isNew) { mutableStateOf(entry.fromSelf) }
    var calls by remember(entry.key(), isNew) { mutableStateOf(entry.fromCallsTo) }
    val content: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                CharacterPicker("From", from, characters, Modifier.weight(1f)) { from = it }
                Text("→")
                CharacterPicker("To", to, characters, Modifier.weight(1f)) { to = it }
            }
            OutlinedTextField(relation, { relation = it }, label = { Text("Relation") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(age, { age = it }, label = { Text("Age / status") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(self, { self = it }, label = { Text("Self (I/me)") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(calls, { calls = it }, label = { Text("Calls them (you)") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Text(
                "Self = I/me when talking to them · Calls them = you. Only from direct dialogue.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = from.isNotBlank() && to.isNotBlank() && !from.trim().equals(to.trim(), ignoreCase = true),
                    onClick = {
                        onSave(
                            entry.copy(
                                from = from.trim(),
                                to = to.trim(),
                                relation = relation.trim(),
                                ageOrStatus = age.trim(),
                                fromSelf = self.trim(),
                                fromCallsTo = calls.trim(),
                                userEdited = true,
                                formsConfirmed = true,
                            ),
                        )
                    },
                ) { Text(if (isNew) "Add" else "Save") }
                if (onDelete != null) OutlinedButton(onClick = onDelete) { Text("Delete") }
            }
        }
    }
    if (isNew) Card(Modifier.fillMaxWidth()) { Box(Modifier.padding(10.dp)) { content() } } else content()
}

@Composable
private fun CharacterPicker(
    label: String,
    value: String,
    characters: List<String>,
    modifier: Modifier = Modifier,
    onChange: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            trailingIcon = {
                if (characters.isNotEmpty()) {
                    IconButton(onClick = { open = true }) {
                        Icon(Icons.Default.ArrowDropDown, contentDescription = "Pick " + label)
                    }
                }
            },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            characters.sortedBy { it.lowercase() }.forEach { name ->
                DropdownMenuItem(text = { Text(name) }, onClick = {
                    onChange(name)
                    open = false
                })
            }
        }
    }
}

@Composable
private fun PronunciationField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(BookMemoryLimits.MAX_PRONUNCIATION_CHARS)) },
        label = { Text("Pronunciation (optional)") },
        placeholder = { Text("Respelling or /IPA/") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}
