package app.vela.ui.theme

import android.content.Context
import androidx.compose.material3.Typography
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp

/**
 * The Material 3 type scale, bumped ~12% across the board — every Vela UI element
 * (place sheet, search rows, directions panel, nav banners, settings) reads a
 * notch bigger / more legible than stock M3, which felt cramped on the map.
 * Map labels are unaffected (those come from the basemap style, not here).
 */
private const val SCALE = 1.12f

/**
 * "Smaller text" (Settings > Appearance, off by default): the Material sizes as they are, without the 12%, and without the space
 * Material adds between letters. Body text is then 16 sp and a sheet's title 22 sp, the sizes and the spacing Google Maps has.
 */
object SmallerText {
    val on = mutableStateOf(false)

    fun init(context: Context) { on.value = prefs(context).getBoolean(KEY, false) }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "smaller_text"
}

private fun TextStyle.scaled(): TextStyle = copy(
    fontSize = if (fontSize.isSpecified) fontSize * SCALE else fontSize,
    lineHeight = if (lineHeight.isSpecified) lineHeight * SCALE else lineHeight,
)

/**
 * The type scale in [family], or the platform font when null (issue #252: a user can point Vela at
 * a font file of their own - see [app.vela.ui.AppFont]). Applying the family here means one place
 * decides it, rather than every composable that sets a style having to remember.
 */
fun velaTypography(family: androidx.compose.ui.text.font.FontFamily? = null, smaller: Boolean = false): Typography {
    fun TextStyle.f(): TextStyle = if (family == null) this else copy(fontFamily = family)
    return (if (smaller) SmallerTypography else VelaTypography).run {
        copy(
            displayLarge = displayLarge.f(), displayMedium = displayMedium.f(), displaySmall = displaySmall.f(),
            headlineLarge = headlineLarge.f(), headlineMedium = headlineMedium.f(), headlineSmall = headlineSmall.f(),
            titleLarge = titleLarge.f(), titleMedium = titleMedium.f(), titleSmall = titleSmall.f(),
            bodyLarge = bodyLarge.f(), bodyMedium = bodyMedium.f(), bodySmall = bodySmall.f(),
            labelLarge = labelLarge.f(), labelMedium = labelMedium.f(), labelSmall = labelSmall.f(),
        )
    }
}

val VelaTypography: Typography = typography { it.scaled() }

private val SmallerTypography: Typography = typography { it.copy(letterSpacing = if (it.letterSpacing.value > 0f) 0.sp else it.letterSpacing) }

private fun typography(f: (TextStyle) -> TextStyle): Typography = Typography().run {
    copy(
        displayLarge = f(displayLarge),
        displayMedium = f(displayMedium),
        displaySmall = f(displaySmall),
        headlineLarge = f(headlineLarge),
        headlineMedium = f(headlineMedium),
        headlineSmall = f(headlineSmall),
        titleLarge = f(titleLarge),
        titleMedium = f(titleMedium),
        titleSmall = f(titleSmall),
        bodyLarge = f(bodyLarge),
        bodyMedium = f(bodyMedium),
        bodySmall = f(bodySmall),
        labelLarge = f(labelLarge),
        labelMedium = f(labelMedium),
        labelSmall = f(labelSmall),
    )
}
