package com.luxophone.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LuxophoneDarkColorScheme = darkColorScheme(
    primary = Color(0xFFFFC857),
    onPrimary = Color(0xFF1A1400),
    secondary = Color(0xFF4FD1C5),
    onSecondary = Color(0xFF00201E),
    background = Color(0xFF0E1116),
    onBackground = Color(0xFFEDF2F7),
    surface = Color(0xFF171C24),
    onSurface = Color(0xFFEDF2F7),
    surfaceVariant = Color(0xFF212834),
    onSurfaceVariant = Color(0xFFA0AEC0),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2D0000)
)

@Composable
fun LuxophoneTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LuxophoneDarkColorScheme,
        content = content
    )
}
