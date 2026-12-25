package de.fotocarft.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Neutral greys, so the interface does not tint how the photo's colours look.
private val colors = darkColorScheme(
    primary = Color(0xFFE8A33D),
    onPrimary = Color(0xFF221500),
    background = Color(0xFF17181A),
    onBackground = Color(0xFFE6E6E6),
    secondaryContainer = Color(0xFF3A3B3F),
    surface = Color(0xFF222326),
    onSurface = Color(0xFFE6E6E6),
    surfaceVariant = Color(0xFF3A3B3F),
    onSurfaceVariant = Color(0xFFB4B5B9),
    surfaceContainer = Color(0xFF2A2B2F),
    surfaceContainerHigh = Color(0xFF2F3034),
)

@Composable
fun FotoCarftTheme(content: @Composable () -> Unit) = MaterialTheme(colorScheme = colors, content = content)
