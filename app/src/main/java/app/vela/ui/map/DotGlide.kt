package app.vela.ui.map

/**
 * The location dot's way to a new fix while no frame loop draws it (the map is not following), as Google's: a short step goes at a steady
 * pace, a longer one is slow at both ends, and a step wider than the screen is there at once. Nothing is guessed ahead of a fix.
 */
internal object DotGlide {
    const val NEAR_DP = 100.0
    const val NEAR_MS = 500
    const val MID_MS = 1000

    /** The time of a step of [stepDp] on a map whose shorter side is [sideDp]; 0 = no glide. */
    fun ms(stepDp: Double, sideDp: Double): Int = if (stepDp < NEAR_DP) NEAR_MS else if (stepDp < sideDp) MID_MS else 0

    /** The share of the way at share [t] of a step's time [ms]. */
    fun progress(t: Double, ms: Int): Double = if (ms == NEAR_MS) t else 0.5 - kotlin.math.cos(Math.PI * t) / 2.0

    /** [to], or the same meridian a full turn away, whichever is the shorter way from [from]. */
    fun nearLng(to: Double, from: Double): Double = from + ((to - from + 540.0) % 360.0 - 180.0)
}
