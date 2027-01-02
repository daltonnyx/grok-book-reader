package com.grokbookreader.app.overlay

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.grokbookreader.app.memory.BookMemorySnapshot
import com.grokbookreader.app.playback.ReaderEngine
import com.grokbookreader.app.playback.ReaderPhase

private val BarColor = Color(0xB312232E)
private val Gold = Color(0xFFE0A100)
private val IconIdle = Color(0xFFF4EFE4)
private val ErrorTint = Color(0xFFFF8A80)

@Composable
fun FloatingReaderOverlay(
    engine: ReaderEngine,
    showOriginal: Boolean,
    customRegionActive: Boolean,
    onDrag: (Float, Float) -> Unit,
    onReadPage: () -> Unit,
    onSelectRegion: () -> Unit,
    onMinimizedChanged: (Boolean) -> Unit,
    onClose: () -> Unit,
    bookMemory: BookMemorySnapshot,
    onSelectBookProfile: (String?) -> Unit,
    onCreateBookProfile: () -> Unit,
    onRetranslatePage: (() -> Unit)? = null,
    debugEnabled: Boolean = false,
    comicMode: Boolean = false,
    comicPeeking: Boolean = false,
    translationPaused: Boolean = false,
    onToggleComicMode: () -> Unit = {},
    onPeekOriginal: () -> Unit = {},
    onToggleTranslationPause: () -> Unit = {},
    onReadingPlayPause: () -> Unit = {},
    onBarSizeChanged: () -> Unit = {},
    onContentWidthChanged: (Int) -> Unit = {},
    bookChangePrompt: com.grokbookreader.app.memory.BookChangePrompt? = null,
    bookChangeBanner: com.grokbookreader.app.memory.BookChangeBanner? = null,
    onBookChangeSwitch: (String) -> Unit = {},
    onBookChangeNewBook: () -> Unit = {},
    onBookChangeKeep: () -> Unit = {},
    onBookChangeUndo: () -> Unit = {},
    detectedBookTitle: com.grokbookreader.app.memory.DetectedBookTitle? = null,
    detectedBookPackage: String? = null,
    onBookSwitcherVisibilityChanged: (Boolean) -> Unit = {},
    onRenameToDetectedTitle: (com.grokbookreader.app.memory.BookRenameSuggestion) -> Unit = {},
) {
    val state by engine.state.collectAsStateWithLifecycle()
    val debugGlossary by engine.debugGlossary.collectAsStateWithLifecycle()
    val debugNameChanges by engine.debugNameChanges.collectAsStateWithLifecycle()
    val activeProfile = bookMemory.activeProfile()
    var chrome by remember { mutableStateOf(OverlayChromeState()) }
    val measuredContentWidth = remember { intArrayOf(0) }
    LaunchedEffect(comicMode, activeProfile?.title, translationPaused, bookChangePrompt?.id, bookChangeBanner?.id) {
        if (measuredContentWidth[0] > 0) onContentWidthChanged(measuredContentWidth[0])
        onBarSizeChanged()
    }
    val switcherVisibilityCallback by rememberUpdatedState(onBookSwitcherVisibilityChanged)
    val switcherVisible = chrome.bookSwitcherOpen && !chrome.minimized
    LaunchedEffect(switcherVisible) { switcherVisibilityCallback(switcherVisible) }
    val renameSuggestion = com.grokbookreader.app.memory.DetectedBookRename.suggestion(
        bookMemory, detectedBookTitle, detectedBookPackage,
    )
    val loading = OverlayChrome.isLoading(state.phase)
    val playing = state.phase == ReaderPhase.PLAYING
    val paused = state.phase == ReaderPhase.PAUSED
    val watching = state.phase == ReaderPhase.WATCHING_FOR_NEXT_PAGE

    fun updateChrome(next: OverlayChromeState) {
        val minimizedChanged = next.minimized != chrome.minimized
        chrome = next
        if (minimizedChanged) onMinimizedChanged(next.minimized)
        engine.setShowCard(next.transcriptOpen)
    }

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxOverlayWidth = OverlayChrome.maxOverlayWidthDp(screenWidthDp).dp
    val currentWidthCallback by rememberUpdatedState(onContentWidthChanged)
    val measureWindow = Modifier
        // Also publish after placement, including the very first composition/layout.
        .onGloballyPositioned {
            val desired = measuredContentWidth[0]
            if (desired > 0) currentWidthCallback(desired)
        }
        .layout { measurable, constraints ->
        // Measure independently of the current Android window, which starts at an initial width.
        val placeable = measurable.measure(
            constraints.copy(minWidth = 0, maxWidth = maxOverlayWidth.roundToPx().coerceAtLeast(1)),
        )
        val desired = placeable.width
        if (measuredContentWidth[0] != desired) {
            measuredContentWidth[0] = desired
            currentWidthCallback(desired)
        }
        val width = desired.coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) { placeable.placeRelative(0, 0) }
    }

    if (chrome.minimized) {
        Box(modifier = measureWindow) {
            MinimizedReaderPill(
                loading = loading,
                playing = playing,
                error = state.phase == ReaderPhase.ERROR,
                onDrag = onDrag,
                onExpand = { updateChrome(chrome.expand()) },
            )
        }
        return
    }

    Column(
        modifier = measureWindow
            .widthIn(max = maxOverlayWidth)
            .onSizeChanged { onBarSizeChanged() }
            .padding(2.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = BarColor,
            shadowElevation = 6.dp,
        ) {
            val scrollControls = OverlayChrome.barNeedsHorizontalScroll(screenWidthDp, comicMode)
            Row(
                modifier = Modifier
                    .widthIn(max = (maxOverlayWidth - 4.dp).coerceAtLeast(1.dp))
                    .height(42.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
              Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .then(if (scrollControls) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
              ) {
                Box(
                    modifier = Modifier
                        .requiredSize(28.dp)
                        .pointerInput(Unit) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                onDrag(dragAmount.x, dragAmount.y)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.DragHandle,
                        contentDescription = "Drag reader bar",
                        tint = Color(0x99F4EFE4),
                        modifier = Modifier.size(16.dp),
                    )
                }
                CompactIconButton(
                    onClick = onToggleComicMode,
                    contentDescription = if (comicMode) "Switch to audio mode" else "Switch to comic overlay",
                    tint = if (comicMode) Gold else IconIdle,
                    icon = if (comicMode) Icons.Default.AutoStories else Icons.Default.RecordVoiceOver,
                )
                if (!comicMode) {
                    val showPause = OverlayChrome.readingShowsPause(
                        phase = state.phase,
                        manualPaused = translationPaused,
                        autoPausedForContext = false,
                    )
                    CompactIconButton(
                        onClick = onReadingPlayPause,
                        onLongClick = onRetranslatePage,
                        contentDescription = when {
                            !translationPaused && loading -> "Pause reading"
                            showPause -> "Pause"
                            translationPaused || paused -> "Resume"
                            else -> "Read"
                        },
                    ) {
                        if (loading && !translationPaused) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Gold,
                            )
                        } else {
                            Icon(
                                imageVector = if (showPause) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = Gold,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                } else {
                    CompactIconButton(
                        onClick = onToggleTranslationPause,
                        contentDescription = if (translationPaused) "Resume translation" else "Pause translation",
                        tint = if (translationPaused) Gold else IconIdle,
                        icon = if (translationPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    )
                    CompactIconButton(
                        onLongClick = onRetranslatePage,
                        onClick = {
                            when {
                                // translationPaused is the effective paused state (manual or auto-paused
                                // because the reader app/activity was left). Resume via readPage(), which
                                // clears both pauses and re-locks onto the current foreground app.
                                translationPaused -> onReadPage()
                                comicMode && OverlayChrome.playButtonReadsPage(state.phase) -> onReadPage()
                                playing || paused -> engine.pauseOrResume()
                                OverlayChrome.playButtonReadsPage(state.phase) -> onReadPage()
                            }
                        },
                        contentDescription = when {
                            loading && comicMode -> "Translating comic page"
                            loading -> "Reading"
                            comicMode -> "Translate comic page"
                            playing -> "Pause"
                            paused -> "Resume"
                            else -> "Read"
                        },
                    ) {
                        if (loading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Gold,
                            )
                        } else {
                            Icon(
                                imageVector = when {
                                    comicMode -> Icons.Default.Translate
                                    playing -> Icons.Default.Pause
                                    else -> Icons.Default.PlayArrow
                                },
                                contentDescription = null,
                                tint = Gold,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
                if (comicMode) {
                    CompactIconButton(
                        onClick = onPeekOriginal,
                        contentDescription = if (comicPeeking) "Show translations" else "Peek original",
                        tint = if (comicPeeking) Gold else IconIdle,
                        icon = if (comicPeeking) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    )
                } else {
                    CompactIconButton(
                        onClick = { engine.stop() },
                        contentDescription = "Stop",
                        tint = if (playing || paused || loading || watching) IconIdle else Color(0x99F4EFE4),
                        icon = Icons.Default.Stop,
                    )
                    CompactIconButton(
                        onClick = { engine.setAutoNext(!state.autoNext) },
                        contentDescription = if (state.autoNext) "Auto-next on" else "Auto-next off",
                        tint = if (state.autoNext) Gold else IconIdle,
                        icon = Icons.Default.SkipNext,
                    )
                }
                CompactIconButton(
                    onClick = onSelectRegion,
                    contentDescription = "Region",
                    tint = if (customRegionActive) Gold else IconIdle,
                    icon = Icons.Default.Crop,
                )
                CompactIconButton(
                    onClick = { updateChrome(chrome.toggleBookSwitcher()) },
                    contentDescription = if (activeProfile == null) "Book memory off" else "Book memory ${activeProfile.title}",
                    tint = if (activeProfile != null || chrome.bookSwitcherOpen) Gold else Color(0x99F4EFE4),
                    icon = Icons.Default.MenuBook,
                )
                val bookLabel = OverlayChrome.bookBarLabel(activeProfile?.title)
                Text(
                    text = bookLabel,
                    color = if (activeProfile != null) Gold else IconIdle,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .then(
                            if (scrollControls) {
                                Modifier.widthIn(max = OverlayChrome.BAR_MIN_TITLE_DP.dp)
                            } else {
                                Modifier.weight(1f, fill = false)
                            },
                        )
                        .clickable { updateChrome(chrome.toggleBookSwitcher()) }
                        .padding(horizontal = 4.dp, vertical = 8.dp)
                        .semantics { contentDescription = "Active book $bookLabel" },
                )
                CompactIconButton(
                    onClick = { updateChrome(chrome.toggleTranscript()) },
                    contentDescription = "Transcript",
                    tint = if (chrome.transcriptOpen) Gold else IconIdle,
                    icon = Icons.Default.Subtitles,
                )
                CompactIconButton(
                    onClick = { updateChrome(chrome.minimize()) },
                    contentDescription = "Minimize reader bar",
                    icon = Icons.Default.ChevronRight,
                )
              }
                CompactIconButton(
                    onClick = {
                        updateChrome(chrome.dismiss())
                        onClose()
                    },
                    contentDescription = "Close overlay",
                    icon = Icons.Default.Close,
                )
            }
        }

        val comicStatus = comicMode &&
            state.phase == ReaderPhase.IDLE &&
            state.status.isNotBlank() &&
            state.status != "Ready" &&
            state.status != "Stopped"
        if (translationPaused || OverlayChrome.showStatusBadge(state.phase) || comicStatus) {
            StatusBadge(
                text = when {
                    translationPaused -> "Paused"
                    state.phase == ReaderPhase.ERROR -> state.error ?: state.status
                    else -> state.status
                },
                error = !translationPaused && state.phase == ReaderPhase.ERROR,
            )
        }

        if (debugEnabled) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = Color(0xE612232E),
                modifier = Modifier.widthIn(max = 280.dp),
            ) {
                Column(
                    modifier = Modifier
                        .heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "Debug: mandatory glossary for this page",
                        color = Gold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (debugGlossary.isEmpty()) {
                        Text(text = "None", color = Color(0xFFD5E4EA), fontSize = 11.sp)
                    } else {
                        debugGlossary.forEach { entry ->
                            Text(text = entry, color = Color(0xFFD5E4EA), fontSize = 11.sp)
                        }
                    }
                    Text(
                        text = "Debug: name/pronoun changes",
                        color = Gold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (debugNameChanges.isEmpty()) {
                        Text(text = "None", color = Color(0xFFD5E4EA), fontSize = 11.sp)
                    } else {
                        debugNameChanges.forEach { entry ->
                            Text(text = entry, color = Color(0xFFD5E4EA), fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        if (bookChangePrompt != null && !chrome.minimized) {
            BookChangePromptCard(
                prompt = bookChangePrompt,
                bookTitles = bookMemory.profiles.associate { it.id to it.title },
                onSwitch = onBookChangeSwitch,
                onNewBook = onBookChangeNewBook,
                onChoose = { updateChrome(chrome.copy(bookSwitcherOpen = true, transcriptOpen = false)) },
                onKeep = onBookChangeKeep,
            )
        }
        if (bookChangeBanner != null && !chrome.minimized && (bookChangePrompt == null || bookChangeBanner.isRename)) {
            BookChangeBannerCard(
                banner = bookChangeBanner,
                onUndo = onBookChangeUndo,
                liveTitle = bookMemory.profiles.firstOrNull { it.id == bookChangeBanner.bookId }?.title,
            )
        }

        if (chrome.bookSwitcherOpen) {
            BookProfileSwitcherCard(
                snapshot = bookMemory,
                onSelect = onSelectBookProfile,
                onCreate = onCreateBookProfile,
                onClose = { updateChrome(chrome.closeBookSwitcher()) },
                renameSuggestion = renameSuggestion,
                onRename = onRenameToDetectedTitle,
                sceneLabel = state.sceneLabel,
            )
        }

        if (chrome.transcriptOpen) {
            TranscriptCard(
                translatedText = state.translatedText,
                originalText = state.originalText,
                showOriginal = showOriginal,
                profileLabel = activeProfile?.title ?: "Book memory off",
                status = when {
                    watching -> state.status
                    state.status.contains("(cached)") -> state.status
                    else -> null
                },
                onClose = { updateChrome(chrome.closeTranscript()) },
                sceneLabel = state.sceneLabel,
            )
        }
    }
}

@Composable
private fun MinimizedReaderPill(
    loading: Boolean,
    playing: Boolean,
    error: Boolean,
    onDrag: (Float, Float) -> Unit,
    onExpand: () -> Unit,
) {
    val pulse = rememberInfiniteTransition(label = "pill-pulse")
    val alpha by pulse.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 700, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pill-alpha",
    )
    val ring = when {
        error -> ErrorTint
        playing || loading -> Gold
        else -> Color(0x66F4EFE4)
    }
    Box(
        modifier = Modifier
            .padding(2.dp)
            .size(38.dp)
            .background(BarColor, CircleShape)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                }
            }
            .clickable(onClick = onExpand)
            .semantics { contentDescription = "Expand reader bar" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(Color.Transparent, CircleShape)
                .padding(2.dp),
        )
        Icon(
            imageVector = Icons.Default.MenuBook,
            contentDescription = null,
            tint = ring,
            modifier = Modifier
                .size(18.dp)
                .alpha(if (loading || playing) alpha else 1f),
        )
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun CompactIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    icon: ImageVector? = null,
    tint: Color = IconIdle,
    onLongClick: (() -> Unit)? = null,
    content: (@Composable () -> Unit)? = null,
) {
    if (onLongClick != null) {
        val view = androidx.compose.ui.platform.LocalView.current
        val gesture = remember { com.grokbookreader.app.playback.TranslatePressGesture() }
        Box(
            modifier = Modifier
                .requiredSize(28.dp)
                .clip(CircleShape)
                .pointerInput(gesture) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                            if (event.changes.any { it.pressed && !it.previousPressed }) {
                                gesture.onDown()
                            }
                        }
                    }
                }
                .combinedClickable(
                    role = androidx.compose.ui.semantics.Role.Button,
                    onLongClickLabel = "Retranslate current page",
                    onLongClick = {
                        gesture.onLongPress {
                            // Haptics first, while the bar is still visible. Nothing runs before this fires.
                            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            onLongClick()
                        }
                    },
                    onClick = { gesture.onClick(onClick) },
                )
                .semantics { this.contentDescription = contentDescription },
            contentAlignment = Alignment.Center,
        ) {
            CompactIconContent(icon, contentDescription, tint, content)
        }
        return
    }
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .requiredSize(28.dp)
            .semantics { this.contentDescription = contentDescription },
    ) {
        CompactIconContent(icon, contentDescription, tint, content)
    }
}

@Composable
private fun CompactIconContent(
    icon: ImageVector?,
    contentDescription: String,
    tint: Color,
    content: (@Composable () -> Unit)?,
) {
    if (content != null) {
        content()
    } else if (icon != null) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun StatusBadge(text: String, error: Boolean) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xCC12232E),
    ) {
        Text(
            text = text,
            color = if (error) ErrorTint else Color(0xFFD5E4EA),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = 240.dp)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
internal fun BookProfileSwitcherCard(
    snapshot: BookMemorySnapshot,
    onSelect: (String?) -> Unit,
    onCreate: () -> Unit,
    onClose: () -> Unit,
    renameSuggestion: com.grokbookreader.app.memory.BookRenameSuggestion? = null,
    onRename: (com.grokbookreader.app.memory.BookRenameSuggestion) -> Unit = {},
    sceneLabel: String = "",
) {
    val active = snapshot.activeProfile()
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xCC12232E),
        shadowElevation = 6.dp,
        modifier = Modifier.widthIn(max = 280.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (active == null) {
                        "Book memory off"
                    } else {
                        "${active.title} · ${active.glossary.size} terms"
                    },
                    color = Gold,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close book switcher",
                        tint = IconIdle,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (sceneLabel.isNotBlank()) {
                Text(
                    text = "Scene: $sceneLabel",
                    color = Color(0xFFD5E4EA),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(end = 8.dp, bottom = 4.dp),
                )
            }
            if (active != null && renameSuggestion != null && renameSuggestion.bookId == active.id) {
                // Share the existing line with the page count to keep the modal compact.
                Row(
                    modifier = Modifier.padding(end = 8.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "${active.pagesProcessed} pages learned",
                        color = Color(0xFFD5E4EA),
                        fontSize = 12.sp,
                        maxLines = 1,
                    )
                    BookRenameChip(
                        suggestion = renameSuggestion,
                        onRename = onRename,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                if (renameSuggestion.duplicate) {
                    Text(
                        text = "Another saved book has this name",
                        color = Color(0xFFD5E4EA),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(end = 8.dp, bottom = 6.dp),
                    )
                }
            } else if (active != null) {
                Text(
                    text = "${active.pagesProcessed} pages learned",
                    color = Color(0xFFD5E4EA),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 8.dp, bottom = 6.dp),
                )
            }
            Column(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .heightIn(max = 200.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BookSwitcherRow(
                    label = "Off (No Book Memory)",
                    selected = active == null,
                    onClick = { onSelect(null) },
                )
                snapshot.profiles.forEach { profile ->
                    BookSwitcherRow(
                        label = "${profile.title} · ${profile.glossary.size} terms",
                        selected = profile.id == snapshot.activeBookProfileId,
                        onClick = { onSelect(profile.id) },
                    )
                }
                BookSwitcherRow(
                    label = "+ New Book",
                    selected = false,
                    onClick = onCreate,
                )
            }
        }
    }
}

@Composable
private fun BookSwitcherRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = label,
        color = if (selected) Gold else Color.White,
        fontSize = 13.sp,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
    )
}

@Composable
private fun TranscriptCard(
    translatedText: String,
    originalText: String,
    showOriginal: Boolean,
    profileLabel: String,
    status: String?,
    onClose: () -> Unit,
    sceneLabel: String = "",
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color(0xCC12232E),
        shadowElevation = 6.dp,
        modifier = Modifier.widthIn(max = 280.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Transcript",
                        color = Gold,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    )
                    Text(
                        text = profileLabel,
                        color = Color(0xFFD5E4EA),
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (sceneLabel.isNotBlank()) {
                        Text(
                            text = "Scene: $sceneLabel",
                            color = Color(0xFFD5E4EA),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!status.isNullOrBlank()) {
                        Text(
                            text = status,
                            color = Color(0xFFD5E4EA),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(onClick = onClose, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close transcript",
                        tint = IconIdle,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .heightIn(max = 200.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = translatedText.ifBlank { "Translation will appear here." },
                    color = Color.White,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )
                if (showOriginal && originalText.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = originalText,
                        color = Color(0xFFD5E4EA),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            }
        }
    }
}
