package com.rustprint.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1B5E8A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD0E7FA),
    onPrimaryContainer = Color(0xFF001E31),
    secondary = Color(0xFF4F616E),
    onSecondary = Color.White,
    error = Color(0xFFBA1A1A),
    background = Color(0xFFF7F9FC),
    surface = Color(0xFFFFFFFF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9ACBF8),
    onPrimary = Color(0xFF003351),
    primaryContainer = Color(0xFF004A73),
    onPrimaryContainer = Color(0xFFD0E7FA),
    secondary = Color(0xFFB7C9D8),
    onSecondary = Color(0xFF21323F),
    error = Color(0xFFFFB4AB),
    background = Color(0xFF111418),
    surface = Color(0xFF191D23),
)

@Composable
fun RustPrintTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}
