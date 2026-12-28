package app.vela.ui.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import app.vela.ui.theme.wallpaperColorsInUse

/** The filled button and the tonal ones beside it, on a place's page and on a result's card. With the wallpaper's colors on
 *  (Settings > Appearance) they take the theme's own pairs. */
internal object TealButtons {
    @Composable fun primary(dark: Boolean): Color = if (wallpaperColorsInUse()) MaterialTheme.colorScheme.primary else if (dark) Color(0xFF58B9CA) else Color(0xFF007B8B)
    @Composable fun onPrimary(dark: Boolean): Color = if (wallpaperColorsInUse()) MaterialTheme.colorScheme.onPrimary else if (dark) Color(0xFF002025) else Color.White
    @Composable fun tonal(dark: Boolean): Color = if (wallpaperColorsInUse()) MaterialTheme.colorScheme.secondaryContainer else if (dark) Color(0xFF00363E) else Color(0xFFD3F7FF)
    @Composable fun onTonal(dark: Boolean): Color = if (wallpaperColorsInUse()) MaterialTheme.colorScheme.onSecondaryContainer else if (dark) Color(0xFF9FEFFF) else Color(0xFF014F5A)
}
