package app.vela.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

/**
 * The Material 3 type scale, bumped ~12% across the board — every Vela UI element
 * (place sheet, search rows, directions panel, nav banners, settings) reads a
 * notch bigger / more legible than stock M3, which felt cramped on the map.
 * Map labels are unaffected (those come from the basemap style, not here).
 */
private const val SCALE = 1.12f

private fun TextStyle.scaled(): TextStyle = copy(
    fontSize = if (fontSize.isSpecified) fontSize * SCALE else fontSize,
    lineHeight = if (lineHeight.isSpecified) lineHeight * SCALE else lineHeight,
)

/**
 * The type scale in [family], or the platform font when null (issue #252: a user can point Vela at
 * a font file of their own - see [app.vela.ui.AppFont]). Applying the family here means one place
 * decides it, rather than every composable that sets a style having to remember.
 *
 * Display, headline and large title sizes take [displayFamily], the cut Google Sans has for them.
 * [ownSpacing] drops Material's added letter spacing (up to 0.5 sp a letter, made for Roboto): Google
 * Sans is spaced for its size already, and a line of it ran 7 percent too wide with the extra.
 */
fun velaTypography(
    family: FontFamily? = null,
    displayFamily: FontFamily? = family,
    ownSpacing: Boolean = false,
): Typography {
    fun TextStyle.of(f: FontFamily?): TextStyle {
        val styled = if (f == null) this else copy(fontFamily = f)
        return if (ownSpacing) styled.copy(letterSpacing = 0.sp) else styled
    }
    fun TextStyle.f() = of(family)
    fun TextStyle.d() = of(displayFamily)
    return VelaTypography.run {
        copy(
            displayLarge = displayLarge.d(), displayMedium = displayMedium.d(), displaySmall = displaySmall.d(),
            headlineLarge = headlineLarge.d(), headlineMedium = headlineMedium.d(), headlineSmall = headlineSmall.d(),
            titleLarge = titleLarge.d(), titleMedium = titleMedium.f(), titleSmall = titleSmall.f(),
            bodyLarge = bodyLarge.f(), bodyMedium = bodyMedium.f(), bodySmall = bodySmall.f(),
            labelLarge = labelLarge.f(), labelMedium = labelMedium.f(), labelSmall = labelSmall.f(),
        )
    }
}

val VelaTypography: Typography = Typography().run {
    copy(
        displayLarge = displayLarge.scaled(),
        displayMedium = displayMedium.scaled(),
        displaySmall = displaySmall.scaled(),
        headlineLarge = headlineLarge.scaled(),
        headlineMedium = headlineMedium.scaled(),
        headlineSmall = headlineSmall.scaled(),
        titleLarge = titleLarge.scaled(),
        titleMedium = titleMedium.scaled(),
        titleSmall = titleSmall.scaled(),
        bodyLarge = bodyLarge.scaled(),
        bodyMedium = bodyMedium.scaled(),
        bodySmall = bodySmall.scaled(),
        labelLarge = labelLarge.scaled(),
        labelMedium = labelMedium.scaled(),
        labelSmall = labelSmall.scaled(),
    )
}
