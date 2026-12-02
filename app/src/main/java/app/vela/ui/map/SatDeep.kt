package app.vela.ui.map

/**
 * Satellite imagery past where Esri's own tiles stop (issues #244 and #1018), as
 * [MapUiState.satDeep]: 0 none known, 20 to 22 Esri's deepest native level where it goes past the
 * base's z19, and -17 to -19 Google's imagery past Esri's deepest level (17 to 19).
 *
 * Past its deepest level Esri does not answer 404: it serves a gray "Map data not yet available"
 * tile. Rural imagery often ends at 17 or 18, so the base drew that tile for a zoom or two before
 * the cover started at 18.6. The base asks for level T+1 from zoom T+0.5, so the cover has to be
 * opaque by then.
 */
internal object SatDeep {
    /** The base imagery source's max zoom (`ensureSatellite`). */
    const val BASE_MAX = 19

    /** Where the cross-fade over Esri's own deeper tiles runs (a different capture program). */
    const val DEEP_FADE_FROM = 18.6f
    const val DEEP_FADE_TO = 19.6f

    /** [MapUiState.satDeep] for Esri's deepest native level [top] at the view. */
    fun of(top: Int): Int = if (top > BASE_MAX) top else -top.coerceIn(17, BASE_MAX)

    /** What the map draws over the base for [satDeep]. With Google off, a Google cover becomes
     *  Esri's own deepest level stretched, or nothing at 19, where the base stretches its own. */
    fun forStyle(satDeep: Int, googleFree: Boolean): Int = when {
        satDeep >= 0 || !googleFree -> satDeep
        -satDeep < BASE_MAX -> -satDeep
        else -> 0
    }

    /** The zoom the cover for [deep] (a [forStyle] value, not 0) starts to show, and the zoom it
     *  is opaque by. Esri's own last level stretched is the base's pixels, so it shows at once. */
    fun fade(deep: Int): Pair<Float, Float> = when {
        deep < 0 && -deep >= BASE_MAX -> DEEP_FADE_FROM to DEEP_FADE_TO
        deep < 0 -> (-deep - 0.4f) to (-deep + 0.5f)
        deep < BASE_MAX -> (deep + 0.4f) to (deep + 0.4f)
        else -> DEEP_FADE_FROM to DEEP_FADE_TO
    }
}
