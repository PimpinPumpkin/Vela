package app.vela.core.safety

/**
 * How a comparison headline ("Twice the US average") reads against the area's own average, as one of four looks. The cut points are the
 * wording's own ([SafetyPageModels.comparisonText]: "Below" under 0.85, "About" to 1.2, "Above" and "Twice" to 2.5, "N times" from 2.5), so the
 * color never contradicts the words. A comparison is never drawn with the red of an absolute "High crime".
 */
enum class RelativeBand {
    LOWER, ABOUT, HIGHER, MUCH_HIGHER;

    companion object {
        /** Under this ratio the words read "Below" or lower. */
        const val LOWER_BELOW = 0.85

        /** From [LOWER_BELOW] up to this ratio the words read "About". */
        const val ABOUT_BELOW = 1.2

        /** From [ABOUT_BELOW] up to this ratio the words read "Above" or "Twice"; from here "N times". */
        const val HIGHER_BELOW = 2.5

        fun of(ratio: Double): RelativeBand = when {
            ratio < LOWER_BELOW -> LOWER
            ratio < ABOUT_BELOW -> ABOUT
            ratio < HIGHER_BELOW -> HIGHER
            else -> MUCH_HIGHER
        }
    }
}
