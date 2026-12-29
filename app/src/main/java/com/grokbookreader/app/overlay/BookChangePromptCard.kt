package com.grokbookreader.app.overlay

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.grokbookreader.app.memory.BookChangeBanner
import com.grokbookreader.app.memory.BookChangePrompt

private val CardColor = Color(0xF21B2F3B)
private val GoldText = Color(0xFFE0A100)
private val LightText = Color(0xFFF4EFE4)
private val MutedText = Color(0xFFD5E4EA)
private val ChipColor = Color(0x33FFFFFF)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BookChangePromptCard(
    prompt: BookChangePrompt,
    bookTitles: Map<String, String>,
    onSwitch: (String) -> Unit,
    onNewBook: () -> Unit,
    onChoose: () -> Unit,
    onKeep: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = CardColor,
        shadowElevation = 6.dp,
        modifier = Modifier.widthIn(max = 300.dp),
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Looks like a different book",
                color = GoldText,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            val detected = prompt.detectedTitle
            val detail = when {
                !detected.isNullOrBlank() -> "Now reading: " + detected
                prompt.reason == BookChangePrompt.Reason.CONTENT -> "Recent pages don't match this book's characters or terms."
                prompt.reason == BookChangePrompt.Reason.APP -> "A different reader app is in front."
                else -> null
            }
            if (detail != null) {
                Text(
                    text = detail,
                    color = MutedText,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                prompt.candidateIds.forEach { id ->
                    val title = bookTitles[id] ?: return@forEach
                    PromptChip("Switch to " + title, highlight = true) { onSwitch(id) }
                }
                PromptChip("New book", highlight = prompt.candidateIds.isEmpty(), onClick = onNewBook)
                if (prompt.showChoose) PromptChip("Choose…", onClick = onChoose)
                PromptChip("Keep current", onClick = onKeep)
            }
        }
    }
}

@Composable
fun BookChangeBannerCard(
    banner: BookChangeBanner,
    onUndo: () -> Unit,
    liveTitle: String? = null,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = CardColor,
        shadowElevation = 6.dp,
        modifier = Modifier.widthIn(max = 300.dp),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f, fill = false).widthIn(max = 230.dp)) {
                Text(
                    text = if (banner.isRename) "Renamed to “" + (liveTitle ?: banner.bookTitle) + "”"
                    else "Switched to " + (liveTitle ?: banner.bookTitle),
                    color = LightText,
                    fontSize = 12.sp,
                    maxLines = if (banner.isRename) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (banner.note != null) {
                    Text(
                        text = banner.note,
                        color = MutedText,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            PromptChip("Undo", highlight = true, onClick = onUndo)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun BookRenameChip(
    suggestion: com.grokbookreader.app.memory.BookRenameSuggestion,
    onRename: (com.grokbookreader.app.memory.BookRenameSuggestion) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0x33E0A100),
        modifier = modifier.then(
            Modifier.combinedRenameClick(
                onClick = { onRename(suggestion) },
                onLongClick = {
                    android.widget.Toast.makeText(context, suggestion.title, android.widget.Toast.LENGTH_LONG).show()
                },
            ),
        ),
    ) {
        Text(
            text = "Rename to “" + suggestion.title + "”",
            color = GoldText,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Modifier.combinedRenameClick(onClick: () -> Unit, onLongClick: () -> Unit): Modifier =
    this.combinedClickable(
        onClickLabel = "Rename current book",
        onLongClickLabel = "Show full title",
        onLongClick = onLongClick,
        onClick = onClick,
    )


@Composable
private fun PromptChip(label: String, highlight: Boolean = false, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (highlight) Color(0x55E0A100) else ChipColor,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = if (highlight) GoldText else LightText,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .widthIn(max = 220.dp)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}
