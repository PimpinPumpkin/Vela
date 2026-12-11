package app.vela.car

/**
 * The one size rule for what Vela draws over the car map: the arrow, the road pill, the speed
 * badge and limit sign, the result pins and the destination, the preview's time bubbles, the
 * light and stop-sign glyphs, the corridor dots, the route shields and the credit. Each size in
 * this package is written for a scale of 1 and drawn at [of] times it.
 *
 * The scale follows the host surface's density, as the host's own cards and buttons do: a host
 * that lends a 120 dpi surface draws its cards three quarters the size it draws them at 160 dpi,
 * and the overlays follow. A screen narrower than [MIN_SHORT_DP] dp on its short side takes them
 * smaller in proportion, so they never take more of it than of an 800 by 480 screen at 160 dpi.
 * The route line, its turn arrows and the basemap are drawn in surface pixels at every size (the
 * map's pixel ratio is 1).
 *
 * The arrow and the speed badge and limit sign, the two things read at a glance, take [glance]:
 * the same scale with a floor, so a low-density surface does not shrink them past easy reading.
 */
internal object CarScale {
    /** The scale at 160 dpi. The road pill and the limit sign come out near Google's car screen
     *  there (a 25 px pill, a 42 by 46 px sign at 160 dpi). */
    const val UNIT = 0.6f

    /** The short side, in dp, under which the overlays shrink with the screen. */
    const val MIN_SHORT_DP = 480f

    /** The least scale, so the pill's text stays readable on a host that shrinks its map's density. */
    const val MIN = 0.4f
    const val MAX = 1.5f

    /** The floor [glance] takes by default (dial `carGlanceMin`): the scale at 160 dpi, so the arrow
     *  and the sign are never smaller than on a 160 dpi screen of the same size in pixels. */
    const val GLANCE_MIN = UNIT

    /** The scale on a [widthPx] by [heightPx] surface at [dpi]; a dpi of 0 or less reads as 160. */
    fun of(widthPx: Int, heightPx: Int, dpi: Int): Float = at(widthPx, heightPx, density(dpi))

    /**
     * The scale for the arrow and the speed badge and limit sign: [of] as for a surface at [least]
     * over [UNIT] times 160 dpi where the surface's own density is lower (160 dpi for the default
     * [GLANCE_MIN]). The short side shrinks them as in [of], so they never take more of the screen
     * than of an 800 by 480 screen at 160 dpi. With [least] at [UNIT] or under, a surface at 160 dpi
     * or more keeps [of]. A [least] of 0 or less is no floor.
     */
    fun glance(widthPx: Int, heightPx: Int, dpi: Int, least: Float): Float {
        val density = density(dpi)
        return at(widthPx, heightPx, if (least > 0f) maxOf(density, least / UNIT) else density)
    }

    private fun density(dpi: Int): Float = (if (dpi > 0) dpi else 160) / 160f

    private fun at(widthPx: Int, heightPx: Int, density: Float): Float {
        val shortDp = minOf(widthPx, heightPx).coerceAtLeast(1) / density
        val fit = (shortDp / MIN_SHORT_DP).coerceAtMost(1f)
        return (UNIT * density * fit).coerceIn(MIN, MAX)
    }
}
