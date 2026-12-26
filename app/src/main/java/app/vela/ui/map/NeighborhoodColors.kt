package app.vela.ui.map

/**
 * Neighborhood names on the browse map: OpenMapTiles `place` points of class suburb, quarter or neighbourhood
 * (the schema's spelling), drawn as small spaced capitals across a city. Constants and a palette lookup; the
 * layers are made in MapNameLayers.
 */
internal object NeighborhoodColors {
    /** Which themed look the map currently wears. CLASSIC_LIGHT shares the light ink. */
    enum class Palette { LIGHT, DARK, AMOLED, CLASSIC_LIGHT, CLASSIC_DARK }

    /** Two layers because suburbs show from [SUBURB_MIN], quarters and neighborhoods from [QUARTER_MIN]. The third
     *  draws the second's names a zoom earlier, from merged tiles ([app.vela.offline.HoodTiles]). */
    const val SUBURB_LAYER = "vela-neighborhood-suburb"
    const val QUARTER_LAYER = "vela-neighborhood-quarter"
    const val AHEAD_LAYER = "vela-neighborhood-hood"
    val LAYERS = listOf(SUBURB_LAYER, QUARTER_LAYER, AHEAD_LAYER)

    /** OpenMapTiles `place` classes drawn here, in the schema's own spelling. */
    const val CLASS_SUBURB = "suburb"
    const val CLASS_QUARTER = "quarter"
    const val CLASS_NEIGHBOURHOOD = "neighbourhood"

    /** By day the ink of the city names. */
    const val TEXT_LIGHT = "#2F3034"
    const val TEXT_DARK = "#B5BFCD"
    const val TEXT_AMOLED = "#ABB2BD"
    const val TEXT_CLASSIC_DARK = "#ABB2BD"

    /** The label halo in the Modern palettes, the land color in the others. */
    const val HALO_LIGHT = LabelPolicy.HALO_INK_LIGHT
    const val HALO_DARK = LabelPolicy.HALO_INK_DARK
    const val HALO_AMOLED = "#000000"
    const val HALO_CLASSIC_LIGHT = "#f2f1ee"
    const val HALO_CLASSIC_DARK = "#2b2f36"

    const val SUBURB_MIN = 10.5f
    const val QUARTER_MIN = 11f
    const val MAX = 15.5f

    /** Letter spacing in em. */
    const val LETTER_SPACING = MapTypography.NEIGHBORHOOD_TRACKING_EM

    /** The text ink for [palette]. */
    fun text(palette: Palette): String = when (palette) {
        Palette.LIGHT, Palette.CLASSIC_LIGHT -> TEXT_LIGHT
        Palette.DARK -> TEXT_DARK
        Palette.AMOLED -> TEXT_AMOLED
        Palette.CLASSIC_DARK -> TEXT_CLASSIC_DARK
    }

    /** The land halo for [palette]. */
    fun halo(palette: Palette): String = when (palette) {
        Palette.LIGHT -> HALO_LIGHT
        Palette.DARK -> HALO_DARK
        Palette.AMOLED -> HALO_AMOLED
        Palette.CLASSIC_LIGHT -> HALO_CLASSIC_LIGHT
        Palette.CLASSIC_DARK -> HALO_CLASSIC_DARK
    }

    /** Map the current theme flags to a palette. */
    fun palette(dark: Boolean, amoled: Boolean, classic: Boolean): Palette = when {
        amoled -> Palette.AMOLED
        dark && classic -> Palette.CLASSIC_DARK
        dark -> Palette.DARK
        classic -> Palette.CLASSIC_LIGHT
        else -> Palette.LIGHT
    }
}
