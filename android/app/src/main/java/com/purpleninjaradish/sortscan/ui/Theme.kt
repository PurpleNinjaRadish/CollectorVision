package com.purpleninjaradish.sortscan.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val colors = darkColorScheme(
    primary = Color(0xFF6EC1E4),
    onPrimary = Color(0xFF00222E),
    primaryContainer = Color(0xFF1E3A4A),
    onPrimaryContainer = Color(0xFFCDEBF7),
    secondary = Color(0xFFF2C14E),
    onSecondary = Color(0xFF2A1E00),
    secondaryContainer = Color(0xFF3D3118),
    onSecondaryContainer = Color(0xFFFBE6B5),
    background = Color(0xFF101418),
    onBackground = Color(0xFFE2E6EA),
    surface = Color(0xFF161B20),
    onSurface = Color(0xFFE2E6EA),
    surfaceVariant = Color(0xFF242B32),
    onSurfaceVariant = Color(0xFFBFC7CF),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
)

@Composable
fun SortScanTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
