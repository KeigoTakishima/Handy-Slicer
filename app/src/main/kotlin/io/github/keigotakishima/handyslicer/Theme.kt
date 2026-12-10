package io.github.keigotakishima.handyslicer

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Colors = darkColorScheme(
    primary = Color(0xFF3FD873),
    onPrimary = Color(0xFF00210C),
    primaryContainer = Color(0xFF00522A),
    onPrimaryContainer = Color(0xFF9DF5B4),
    secondaryContainer = Color(0xFF2F4A38),
    onSecondaryContainer = Color(0xFFCCE8D3),
    background = Color(0xFF1B1C1F),
    surface = Color(0xFF1F2023),
    surfaceVariant = Color(0xFF2C2E33),
    onSurfaceVariant = Color(0xFFB8BCC4),
)

@Composable
fun HandySlicerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
