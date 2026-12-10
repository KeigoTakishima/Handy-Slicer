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
    onBackground = Color(0xFFE4E7EC),
    onSurface = Color(0xFFE4E7EC),
    // neutral containers (the Material defaults are tinted purple); used by the CAD screens' cards and tiles
    surfaceContainerLowest = Color(0xFF151618),
    surfaceContainerLow = Color(0xFF1D1E21),
    surfaceContainer = Color(0xFF232428),
    surfaceContainerHigh = Color(0xFF2A2C30),
    surfaceContainerHighest = Color(0xFF323439),
    outline = Color(0xFF8A8F98),
    outlineVariant = Color(0xFF3A3D44),
)

@Composable
fun HandySlicerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, content = content)
}
