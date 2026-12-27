package app.vela.ui.map

import app.vela.core.model.TravelMode
import app.vela.ui.AppTune

/*
 * How often the map asks Google, as the fleet runs it: calibration `tuning` dials (SPEC 11) read
 * through [AppTune], so an adb property overrides the signed bundle on one phone. Each is clamped
 * so a bad push can neither stop the feature nor flood Google, and a value that is not a finite
 * number is the compiled default. Every reader takes the lookup as a parameter for the tests.
 */

/** A dial lookup: key and compiled default in, value out. [AppTune.value] in the app. */
typealias TuneRead = (String, Double) -> Double

private fun TuneRead.dial(key: String, def: Double): Double = this(key, def).takeIf { it.isFinite() } ?: def

private fun TuneRead.switch(key: String, def: Boolean): Boolean = dial(key, if (def) 1.0 else 0.0) >= 0.5

/** When the map asks for Google's places (`MapViewModel.maybeLoadAmbientPois`, SPEC 5.4). */
object AmbientDials {
    const val MIN_ZOOM = 14.0
    const val MOVE_M = 180.0
    const val ZOOM_DELTA = 0.8
    const val SETTLE_MS = 300L
    const val BOTH_SETTLE_MS = 1_500L
    const val FRESH_MS = 3 * 60_000L

    /** Below this zoom no fan-out runs and the dots clear. Dial `ambientMinZoom`, 13 to 17. */
    fun minZoom(t: TuneRead = AppTune::value): Double = t.dial("ambientMinZoom", MIN_ZOOM).coerceIn(13.0, 17.0)

    /** A pan this far re-asks. Dial `ambientMoveM`, 50 to 2000. */
    fun moveM(t: TuneRead = AppTune::value): Double = t.dial("ambientMoveM", MOVE_M).coerceIn(50.0, 2000.0)

    /** A zoom change this large re-asks. Dial `ambientZoomDelta`, 0.3 to 3. */
    fun zoomDelta(t: TuneRead = AppTune::value): Double = t.dial("ambientZoomDelta", ZOOM_DELTA).coerceIn(0.3, 3.0)

    /** The wait after a settle before the fan-out. Dial `ambientSettleMs`, 100 to 3000. */
    fun settleMs(t: TuneRead = AppTune::value): Long = t.dial("ambientSettleMs", SETTLE_MS.toDouble()).coerceIn(100.0, 3000.0).toLong()

    /** The same in Both mode, where the open layer already draws. Dial `ambientBothSettleMs`, 300 to 5000. */
    fun bothSettleMs(t: TuneRead = AppTune::value): Long = t.dial("ambientBothSettleMs", BOTH_SETTLE_MS.toDouble()).coerceIn(300.0, 5000.0).toLong()

    /** A fetch this recent that covers the view is served with no new ask. Dial `ambientFreshSec`, 0 to 1800. */
    fun freshMs(t: TuneRead = AppTune::value): Long = (t.dial("ambientFreshSec", FRESH_MS / 1000.0).coerceIn(0.0, 1800.0) * 1000).toLong()

    /** The four-neighbor warm-up on an unmetered network. Dial `ambientPrefetch`, 0 turns it off. */
    fun prefetch(t: TuneRead = AppTune::value): Boolean = t.switch("ambientPrefetch", true)

    /** No fan-out while nothing of the map can be seen ([AmbientHold]). Dial `ambientHoldHidden`, 0 turns it off. */
    fun holdHidden(t: TuneRead = AppTune::value): Boolean = t.switch("ambientHoldHidden", true)
}

/** Search-as-you-type (`MapViewModel.onQueryChange`, SPEC 5.6). */
object SuggestDials {
    const val DEBOUNCE_MS = 320L
    const val MIN_CHARS = 2
    const val DRAG_MIN = 10.0

    /** Google's autocomplete is asked once typing pauses this long. Dial `suggestDebounceMs`, 150 to 1500. */
    fun debounceMs(t: TuneRead = AppTune::value): Long = t.dial("suggestDebounceMs", DEBOUNCE_MS.toDouble()).coerceIn(150.0, 1500.0).toLong()

    /** ...and only from this many characters. Dial `suggestMinChars`, 2 to 5. Matches in the
     *  phone's own history and lists start at 2 whatever it says. */
    fun minChars(t: TuneRead = AppTune::value): Int = t.dial("suggestMinChars", MIN_CHARS.toDouble()).toInt().coerceIn(2, 5)

    /** Suggestions look around the user, not the view the map was left at ([SuggestFrom]). Dial
     *  `suggestFromYou`, 0 looks around the view. */
    fun fromYou(t: TuneRead = AppTune::value): Boolean = t.switch("suggestFromYou", true)

    /** A submitted street and number with no street word ("Nehruova 51") asks the autocomplete for the
     *  house. Dial `houseByName`, 0 turns it off. */
    fun houseByName(t: TuneRead = AppTune::value): Boolean = t.switch("houseByName", true)

    /** The window's height around the user. Dial `suggestAroundKm`, 2 to 100 km. */
    fun aroundM(t: TuneRead = AppTune::value): Double = t.dial("suggestAroundKm", SuggestFrom.AROUND_YOU_M / 1000).coerceIn(2.0, 100.0) * 1000

    /** A recent place farther than this lists under a nearer branch of its chain
     *  ([app.vela.core.search.FarHistory]). Dial `suggestPastFarKm`, 0 (off) to 200 km. */
    fun pastFarKm(t: TuneRead = AppTune::value): Double = t.dial("suggestPastFarKm", app.vela.core.search.FarHistory.FAR_KM).coerceIn(0.0, 200.0)

    /** ...unless the user dragged the map there this recently. Dial `suggestDragMin`, 0 to 120 minutes. */
    fun dragMs(t: TuneRead = AppTune::value): Long = (t.dial("suggestDragMin", DRAG_MIN).coerceIn(0.0, 120.0) * 60_000).toLong()
}

/** The other travel modes' times fetched when directions open (`MapViewModel.prefetchModeEtas`). */
object ModeEtaDials {
    /** Dials `modeEtaDrive`, `modeEtaWalk`, `modeEtaBike`, `modeEtaTransit`, each on by default. */
    fun key(mode: TravelMode): String = when (mode) {
        TravelMode.DRIVE -> "modeEtaDrive"
        TravelMode.WALK -> "modeEtaWalk"
        TravelMode.BICYCLE -> "modeEtaBike"
        TravelMode.TRANSIT -> "modeEtaTransit"
    }

    fun on(mode: TravelMode, t: TuneRead = AppTune::value): Boolean = t.switch(key(mode), true)
}

/** How long a place's answers are kept before a reopen asks again (SPEC 3.7). Each 1 minute to 24 hours. */
object PlaceCacheDials {
    private fun TuneRead.ageMs(key: String, defMs: Long): Long = (dial(key, defMs / 1000.0).coerceIn(60.0, 86_400.0) * 1000).toLong()

    /** Dial `photosCacheSec`. */
    fun photosMs(t: TuneRead = AppTune::value): Long = t.ageMs("photosCacheSec", MapViewModel.PHOTOS_CACHE_MS)

    /** Dial `reviewsCacheSec`. */
    fun reviewsMs(t: TuneRead = AppTune::value): Long = t.ageMs("reviewsCacheSec", MapViewModel.REVIEWS_CACHE_MS)

    /** Dial `detailsCacheSec`. */
    fun detailsMs(t: TuneRead = AppTune::value): Long = t.ageMs("detailsCacheSec", MapViewModel.DETAILS_CACHE_MS)
}

/** A Takeout import's lookups (`MapViewModel.importTakeoutCsv`, SPEC 5.7). */
object TakeoutDials {
    /** The gap between two lookups. Dial `takeoutGapMs`, 250 to 5000. */
    fun gapMs(t: TuneRead = AppTune::value): Long = t.dial("takeoutGapMs", MapViewModel.TAKEOUT_LOOKUP_GAP_MS.toDouble()).coerceIn(250.0, 5000.0).toLong()
}
