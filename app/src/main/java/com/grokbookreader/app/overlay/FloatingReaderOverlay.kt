package com.grokbookreader.app.overlay

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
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
    comicMode: Boolean = false,
    comicPeeking: Boolean = false,
    translationPaused: Boolean = false,
    onToggleComicMode: () -> Unit = {},
    onPeekOriginal: () -> Unit = {},
    onToggleTranslationPause: () -> Unit = {},
    onReadingPlayPause: () -> Unit = {},
    onBarSizeChanged: () -> Unit = {},
) {
    val state by engine.state.collectAsStateWithLifecycle()
    val activeProfile = bookMemory.activeProfile()
    var chrome by remember { mutableStateOf(OverlayChromeState()) }
    LaunchedEffect(comicMode, activeProfile?.title) {
        onBarSizeChanged()
    }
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

    if (chrome.minimized) {
        MinimizedReaderPill(
            loading = loading,
            playing = playing,
            error = state.phase == ReaderPhase.ERROR,
            onDrag = onDrag,
            onExpand = { updateChrome(chrome.expand()) },
        )
        return
    }

    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val maxOverlayWidth = OverlayChrome.maxOverlayWidthDp(screenWidthDp).dp
    Column(
        modifier = Modifier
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
            OverlayControlBar(
                maxWidth = (maxOverlayWidth - 4.dp).coerceAtLeast(1.dp),
                onSizeChanged = onBarSizeChanged,
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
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
                        .layoutId(BOOK_LABEL_ID)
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

        if (chrome.bookSwitcherOpen) {
            BookProfileSwitcherCard(
                snapshot = bookMemory,
                onSelect = onSelectBookProfile,
                onCreate = onCreateBookProfile,
                onClose = { updateChrome(chrome.closeBookSwitcher()) },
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

private const val BOOK_LABEL_ID = "book-label"

/**
 * Wraps the controls to their measured content width, capped to the screen.
 * Buttons are measured first; the book title takes whatever width remains and ellipsizes if needed.
 */
@Composable
private fun OverlayControlBar(
    maxWidth: Dp,
    onSizeChanged: () -> Unit,
    content: @Composable () -> Unit,
) {
    val lastWidth = remember { intArrayOf(-1) }
    Layout(
        content = content,
        modifier = Modifier
            .wrapContentWidth(align = Alignment.Start, unbounded = true)
            .height(42.dp)
            .padding(horizontal = 4.dp),
    ) { measurables, constraints ->
        val limit = maxWidth.roundToPx().minus(8.dp.roundToPx()).coerceAtLeast(1)
        val height = if (constraints.hasBoundedHeight) constraints.maxHeight else 42.dp.roundToPx()
        val buttonIndices = measurables.indices.filter { measurables[it].layoutId != BOOK_LABEL_ID }
        val desiredButtons = buttonIndices.sumOf { measurables[it].maxIntrinsicWidth(height) }
        val placeables = arrayOfNulls<Placeable>(measurables.size)

        // Only on an exceptionally narrow screen, shrink the buttons evenly so every one stays visible.
        val shrink = desiredButtons > limit && desiredButtons > 0
        for (i in buttonIndices) {
            val m = measurables[i]
            val natural = m.maxIntrinsicWidth(height)
            val c = if (shrink) {
                val w = (natural.toLong() * limit / desiredButtons).toInt()
                Constraints(minWidth = w, maxWidth = w, minHeight = 0, maxHeight = height)
            } else {
                Constraints(minWidth = 0, maxWidth = limit, minHeight = 0, maxHeight = height)
            }
            placeables[i] = m.measure(c)
        }
        val buttonsWidth = buttonIndices.sumOf { placeables[it]!!.width }
        for (i in measurables.indices) {
            if (measurables[i].layoutId == BOOK_LABEL_ID) {
                val remaining = (limit - buttonsWidth).coerceAtLeast(0)
                val natural = measurables[i].maxIntrinsicWidth(height)
                val w = OverlayChrome.bookLabelWidthPx(limit, buttonsWidth, natural)
                placeables[i] = measurables[i].measure(
                    Constraints(minWidth = 0, maxWidth = maxOf(w, 0).coerceAtMost(remaining), maxHeight = height),
                )
            }
        }
        val total = placeables.sumOf { it?.width ?: 0 }.coerceAtMost(limit)
        if (lastWidth[0] != total) {
            lastWidth[0] = total
            onSizeChanged()
        }
        layout(total, height) {
            var x = 0
            placeables.forEach { pl ->
                if (pl != null) {
                    pl.placeRelative(x, (height - pl.height) / 2)
                    x += pl.width
                }
            }
        }
    }
}

@Composable
private fun CompactIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    icon: ImageVector? = null,
    tint: Color = IconIdle,
    content: (@Composable () -> Unit)? = null,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(28.dp)
            .semantics { this.contentDescription = contentDescription },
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
private fun BookProfileSwitcherCard(
    snapshot: BookMemorySnapshot,
    onSelect: (String?) -> Unit,
    onCreate: () -> Unit,
    onClose: () -> Unit,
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
            if (active != null) {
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
