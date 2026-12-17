package app.vela.ui.map

/**
 * The three level colors of the zoomed-out safety layer, in ONE place (pale yellow, orange, deep purple: they separate by
 * lightness as well as hue, checked under deuteranopia and protanopia). The map fills, the legend swatches and the tests all
 * read these, so a revised ramp is a three-line change here.
 */
object SafetyPalette {
    const val LOW = "#FFE27A"
    const val MODERATE = "#E8710A"
    const val HIGH = "#7A1B6D"

    /** The text and shield color of a comparison row far above its area's average ("3 times the average"): a deep orange, never the red of an absolute High. At least 4.5:1 on the info card in the light theme. */
    const val MUCH_HIGHER_LIGHT = "#B84600"
    const val MUCH_HIGHER_DARK = "#FF8A3D"
}
