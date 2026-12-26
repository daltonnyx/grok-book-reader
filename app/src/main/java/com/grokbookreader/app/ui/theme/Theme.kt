package com.grokbookreader.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Navy = Color(0xFF12232E)
private val Teal = Color(0xFF1B3A4B)
private val Amber = Color(0xFFE0A100)
private val Paper = Color(0xFFF7F1E3)
private val Ink = Color(0xFF1A1A1A)

private val LightColors = lightColorScheme(
    primary = Teal,
    onPrimary = Color.White,
    secondary = Amber,
    onSecondary = Navy,
    background = Paper,
    onBackground = Ink,
    surface = Color(0xFFFFFBF3),
    onSurface = Ink,
    surfaceVariant = Color(0xFFE7DCC4),
    onSurfaceVariant = Color(0xFF3E4A50),
)

private val DarkColors = darkColorScheme(
    primary = Amber,
    onPrimary = Navy,
    secondary = Color(0xFF8FCBD9),
    onSecondary = Navy,
    background = Navy,
    onBackground = Color(0xFFF4EFE4),
    surface = Teal,
    onSurface = Color(0xFFF4EFE4),
    surfaceVariant = Color(0xFF244656),
    onSurfaceVariant = Color(0xFFD5E4EA),
)

@Composable
fun GrokBookReaderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content,
    )
}
