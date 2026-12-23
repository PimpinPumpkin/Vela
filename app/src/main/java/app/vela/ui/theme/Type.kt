package app.vela.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.roundToInt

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

/** Letter spacing of [Typography.labelLarge], the words in chips and buttons: the one style that keeps some in Google Sans. */
internal val LABEL_TRACKING = 0.1.sp

/** Google Sans' own line, as parts of the letter size (its hhea table, the same in all four files). */
private const val TEXT_ASCENT = 0.966f
private const val TEXT_DESCENT = 0.286f

/**
 * The line box that puts a centered label where an Android TextView has it. TextView centers in whole pixels rounded DOWN,
 * Compose rounds a half UP, so a font line that differs from its line box by an even number of pixels stood 1 px low in every
 * button of even height. A box that differs by an odd number lands on TextView's pixel in a container of any height.
 */
internal fun viewLineBoxPx(sizePx: Float, lineHeightPx: Float): Int {
    val line = (sizePx * TEXT_ASCENT).roundToInt() + (sizePx * TEXT_DESCENT).roundToInt()
    val box = ceil(lineHeightPx).toInt()
    return if (box > line && (box - line) % 2 == 0) box + 1 else box
}

private fun TextStyle.centeredAsView(density: Density?): TextStyle {
    if (density == null) return this
    return with(density) {
        val now = lineHeight.toPx()
        val box = viewLineBoxPx(fontSize.toPx(), now)
        // A tenth under the whole number: Compose rounds a line height up, and sp back to px may land a hair above it.
        if (box == ceil(now).toInt()) this@centeredAsView else copy(lineHeight = (box - 0.1f).toSp())
    }
}

/**
 * The type scale in [family], or the platform font when null (issue #252: a user can point Vela at
 * a font file of their own - see [app.vela.ui.AppFont]). Applying the family here means one place
 * decides it, rather than every composable that sets a style having to remember.
 *
 * Display, headline and large title sizes take [displayFamily], the cut Google Sans has for them.
 * [ownSpacing] drops Material's added letter spacing (up to 0.5 sp a letter, made for Roboto): Google
 * Sans is spaced for its size already, and a line of it ran 7 percent too wide with the extra.
 *
 * With a [density] the styles of buttons, chips and tabs center as Android's TextView does ([viewLineBoxPx]). Only for
 * Google Sans: another font's line is not known here.
 */
fun velaTypography(
    family: FontFamily? = null,
    displayFamily: FontFamily? = family,
    ownSpacing: Boolean = false,
    density: Density? = null,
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
            titleLarge = titleLarge.d(), titleMedium = titleMedium.f(), titleSmall = titleSmall.f().centeredAsView(density),
            bodyLarge = bodyLarge.f(), bodyMedium = bodyMedium.f(), bodySmall = bodySmall.f(),
            labelLarge = labelLarge.f().let { if (ownSpacing) it.copy(letterSpacing = LABEL_TRACKING) else it }.centeredAsView(density),
            labelMedium = labelMedium.f().centeredAsView(density), labelSmall = labelSmall.f(),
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
