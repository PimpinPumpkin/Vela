package app.vela.ui.place

import androidx.compose.ui.MotionDurationScale

/**
 * Sheet motion timing table (SPEC 10.1), one place for every measured constant.
 *
 * Source: screen recordings of Google Maps against Vela on one phone at animation scale 1.0, with the clips'
 * frames read directly, and a 90 fps recording of the place sheet's X close over the map. A sheet that a recording
 * shows as a cut (the frame after the tap already shows the finished state, no frame in between) is 0 ms; the 140 to
 * 400 ms "slides" a curve detector reports for the list and place swaps are the photo rows fading in underneath, not
 * the sheet moving. The place sheet over the bare map is the one close that slides.
 */
internal object SheetTiming {
    /** The place sheet rises from the bottom edge to its detent in 300 ms, on the emphasized decelerate curve (0.05, 0.7, 0.1, 1). */
    const val ENTER_MS = 300
    val ENTER_EASING = androidx.compose.animation.core.CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** The place sheet's X or Back over the bare map: the sheet slides down off the bottom edge in 180 ms (a 90 fps recording). */
    const val CLOSE_MS = 180

    /** A results list that stands alone (X, Back, the search bar's X): gone in 0 to 33 ms, 1 to 3 frames. */
    const val CLOSE_STANDALONE_MS = 0

    /** X or Back from a place opened out of a results list: the list is on screen again within 1 to 2 frames. */
    const val CLOSE_TO_LIST_MS = 0

    /**
     * The close's progress curve, cubic-bezier(0.05, 0.85, 0.95, 1). The recording puts the sheet's top edge at 24% of
     * its travel after 10 ms, 60% after 45 ms, 76% after 66 ms, 87% after 120 ms and 93% after 155 ms: about 70% in the
     * first 60 ms, then a slow tail. Material's emphasized decelerate (0.05, 0.7, 0.1, 1) reaches 89% at 60 ms and is
     * 11 to 17 percent of the travel ahead of the recording from 60 ms on, so it is not used here.
     */
    val CLOSE_EASING = androidx.compose.animation.core.CubicBezierEasing(0.05f, 0.85f, 0.95f, 1f)

    /** Fraction of the close's travel done [ms] after its first moving frame. */
    fun closeProgress(ms: Float): Float = CLOSE_EASING.transform((ms / CLOSE_MS).coerceIn(0f, 1f))

    /** The place sheet's close duration: [CLOSE_MS] over the bare map, a cut when a results list is held underneath. */
    fun placeCloseMs(listUnderneath: Boolean): Int = if (listUnderneath) CLOSE_TO_LIST_MS else CLOSE_MS

    /** A results row opens its place: the frame after the tap already shows the place at its full detent. */
    const val HANDOFF_MS = 0

    /** A POI tap, a result tap and a pin tap (0 to 83 ms measured): the sheet is at its height within about 3 frames. */
    const val PLACE_ENTER_MS = 50

    /** A fling down: the settle of a carrying throw lasts at most this long, 357 and 356 ms, ease-out quad. */
    const val SETTLE_MAX_MS = 357

    /** The shortest settle of a carrying throw (keeps a throw that starts a few dp from the detent from jumping). */
    const val SETTLE_MIN_MS = 100

    /** A drag to full, then release: 33 and 66 ms after the finger lifts, for a release this close to the detent. */
    const val NEAR_SETTLE_MS = 50
    const val NEAR_SETTLE_DP = 24f

    /** Close duration for the results sheet, or a place that closes to a list. [listUnderneath] = the place was opened from a results list that is still held. */
    fun closeMs(listUnderneath: Boolean): Int = if (listUnderneath) CLOSE_TO_LIST_MS else CLOSE_STANDALONE_MS

    /**
     * The settle time of a throw that carries to its detent: an ease-out quad starts at 2 * distance / duration, so
     * the duration that continues the finger's own speed is 2 * distance / speed, held to the measured 357 ms ceiling.
     */
    fun settleMs(distanceDp: Float, speedDpPerSec: Float): Int {
        val d = kotlin.math.abs(distanceDp)
        val v = kotlin.math.abs(speedDpPerSec)
        if (v < 1f) return SETTLE_MAX_MS
        return (2000f * d / v).toInt().coerceIn(SETTLE_MIN_MS, SETTLE_MAX_MS)
    }

    /** The ride time of a carrying throw: [NEAR_SETTLE_MS] when the detent is within [NEAR_SETTLE_DP], else [settleMs]. */
    fun rideMs(distanceDp: Float, speedDpPerSec: Float): Int =
        if (isNearRelease(distanceDp)) NEAR_SETTLE_MS else settleMs(distanceDp, speedDpPerSec)

    /** True when a release lands within [NEAR_SETTLE_DP] of its detent: it settles in [NEAR_SETTLE_MS], not on the spring. */
    fun isNearRelease(distanceDp: Float): Boolean = kotlin.math.abs(distanceDp) <= NEAR_SETTLE_DP

    // A place opened from a FULL-height results list (a 120 fps recording of Google Maps, three opens and three closes): one place sheet travels over the list, which stays composed. The half-height list keeps HANDOFF_MS above.

    /** The place sheet rises from below the bottom edge to its detent: 160 ms (three opens read 160, 200 and 180). */
    const val LIST_OPEN_MS = 160

    /** Emphasized decelerate (0.05, 0.7, 0.1, 1): 65% of the travel after 16% of the time, 94% after 47%, matching the recording within 3%. */
    val LIST_OPEN_EASING = androidx.compose.animation.core.CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /** The sheet drops off the bottom edge in 120 ms (three closes read 130, 110 and 110): steps of 7 to 12% of the height per 8.3 ms frame, near linear. */
    const val LIST_CLOSE_MS = 120
    val LIST_CLOSE_EASING = androidx.compose.animation.core.LinearEasing

    /** The list underneath sinks this fraction of the screen height while the sheet covers it (70 px to 79 px of 643), and returns on the close. */
    const val LIST_DRIFT_FRACTION = 0.014f

    /** On the close the list comes back dimmed (rows at about half strength) and brightens to full over this long. */
    const val LIST_DIM_ALPHA = 0.5f
    const val LIST_DIM_FADE_MS = 150

    /** True when the results card is at its expanded (full-height) detent, the only list this motion is measured for. */
    fun isFullList(expanded: Boolean, collapsed: Boolean, landscape: Boolean): Boolean = expanded && !collapsed && !landscape
}

/**
 * Google's sheet motions do not follow the system animator scale (the closes, the list handoff and the fling within 20
 * percent between 0.5 and 1.0), so Vela's sheet animations run in this context: Compose scales every Animatable by the
 * coroutine's [MotionDurationScale], and this one pins it at 1. Add it to a sheet's scope with
 * `rememberCoroutineScope { SheetMotion.Fixed }` or wrap an effect body in `withContext(SheetMotion.Fixed)`.
 */
internal object SheetMotion {
    val Fixed: MotionDurationScale = object : MotionDurationScale {
        override val scaleFactor: Float get() = 1f
    }
}
