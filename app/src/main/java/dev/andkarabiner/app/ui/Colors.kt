package dev.andkarabiner.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Ink = Color(0xFF332A50) // the icon's background
private val Lavender = Color(0xFFCFC4F2)
private val PaleLavender = Color(0xFFE6E0F8)
private val Violet = Color(0xFF4B4070)

/** The phone's own colours, with every accent (buttons, switches, selected tab, links) in the icon's colour. */
@Composable
fun appColors(): ColorScheme {
    val context = LocalContext.current
    return if (isSystemInDarkTheme()) {
        // The icon's colour would vanish on a dark background, so accents use a light shade of it.
        dynamicDarkColorScheme(context).copy(
            primary = Lavender, onPrimary = Ink, primaryContainer = Violet, onPrimaryContainer = PaleLavender,
            secondary = Lavender, onSecondary = Ink, secondaryContainer = Violet, onSecondaryContainer = PaleLavender,
            inversePrimary = Ink, surfaceTint = Lavender,
        )
    } else {
        dynamicLightColorScheme(context).copy(
            primary = Ink, onPrimary = Color.White, primaryContainer = PaleLavender, onPrimaryContainer = Ink,
            secondary = Ink, onSecondary = Color.White, secondaryContainer = PaleLavender, onSecondaryContainer = Ink,
            inversePrimary = Lavender, surfaceTint = Ink,
        )
    }
}
