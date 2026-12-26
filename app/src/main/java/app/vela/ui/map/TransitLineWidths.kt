package app.vela.ui.map

/**
 * Width rules of the colored rail lines, as measured on Google's transit layer (its zoom 14, 15, 16 = ours 13, 14, 15): every line one stroke of the same width, lines
 * on one track side by side, each at full width in its own casing, the casings touching.
 */
internal object TransitLineWidths {
    /** (zoom, stroke width in dp): 1.8, 2.0 and 2.4 dp at zoom 13, 14 and 15; the ends are from Google's tiles. */
    val BAND_STOPS: List<Pair<Float, Float>> = listOf(
        8f to 1.0f, 11f to 1.0f, 13f to 1.8f, 14f to 2.0f, 15f to 2.4f, 17f to 2.5f,
    )

    fun bandDp(zoom: Float): Float {
        val s = BAND_STOPS
        if (zoom <= s.first().first) return s.first().second
        if (zoom >= s.last().first) return s.last().second
        val i = s.indexOfLast { it.first <= zoom }
        val (z0, w0) = s[i]
        val (z1, w1) = s[i + 1]
        return w0 + (w1 - w0) * (zoom - z0) / (z1 - z0)
    }

    /** The casing on each side of a stroke, in dp: 1.1 from zoom 13 (measured), thinner far out (not measured). */
    fun casingDp(zoom: Float): Float = 0.5f + 0.6f * ((zoom - 11f) / 2f).coerceIn(0f, 1f)

    /** Center to center of two lines side by side: 4.0, 4.2 and 4.6 dp at zoom 13, 14 and 15 (Google 4.0, 4.2, 4.7). */
    fun stepDp(zoom: Float): Float = bandDp(zoom) + 2 * casingDp(zoom)
}
