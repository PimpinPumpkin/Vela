package app.vela.core.data

/**
 * Routing preferences the app sets and the engine reads. Kept as a plain holder rather than
 * threaded through every directions() caller (the chooser, the nav session's reroutes and
 * rechecks, the car app) because a preference is a fact about the user, not about one request.
 */
object RoutingPrefs {
    /** Bike mode routes for safety over speed (issue #401): the offline engine's bicycle profile
     *  where a region is downloaded, else the open Valhalla router told to stay off busy roads.
     *  Off = the plain fastest bike route from OSRM. Default on, like Google's bike routing. */
    @Volatile var bikeSafe: Boolean = true

    /** The route chooser's sticky avoid toggles (drive only). The NAV SESSION reads these for its
     *  own fetches (reroutes, rechecks, added stops, route naming): they used to call directions()
     *  with the defaults, so a reroute on a drive planned with Avoid tolls could put the tolls
     *  straight back (found 2026-09-16). MapViewModel keeps them in step with the prefs. */
    @Volatile var avoidTolls: Boolean = false

    /** Avoid tolls for this trip only: the toll warning's "Avoid tolls this trip" (issue #909).
     *  The drive's own fetches avoid tolls; the saved toggle ([avoidTolls], `avoid_tolls`) is left
     *  as it is. Cleared by the next trip the chooser plans and by [app.vela.core.nav.NavSession.stop]. */
    @Volatile var tripAvoidTolls: Boolean = false

    /** Whether a drive starting on [route] avoids tolls for this trip: the toll warning's choice
     *  ([chipAvoid] with [chipTrip]), or a route the chooser marked as having none
     *  ([app.vela.core.model.TollNote.NO_TOLLS], the "No tolls" row). Without it the drive's first
     *  recheck asked with tolls allowed and offered the tolled route as faster. */
    fun tripAvoidsTolls(chipAvoid: Boolean, chipTrip: Boolean, route: app.vela.core.model.Route): Boolean =
        (chipAvoid && chipTrip) || route.tolls == app.vela.core.model.TollNote.NO_TOLLS

    @Volatile var avoidHighways: Boolean = false
    @Volatile var avoidFerries: Boolean = false

    /** This drive's own choices from the step list's Drive options (issue #1121) while "Remember
     *  for next time" is off: null follows the saved toggle. [tripCameras] stands for the app's
     *  "Avoid cameras" switch, which the app reads. [clearTrip] ends them with the drive. */
    @Volatile var tripTolls: Boolean? = null
    @Volatile var tripHighways: Boolean? = null
    @Volatile var tripFerries: Boolean? = null
    @Volatile var tripCameras: Boolean? = null
    @Volatile var tripEvadePolice: Boolean? = null

    /** What a fetch for the current drive uses: this drive's choice, else the saved toggle or
     *  "Avoid tolls this trip". */
    val avoidTollsNow: Boolean get() = tripTolls ?: (avoidTolls || tripAvoidTolls)
    val avoidHighwaysNow: Boolean get() = tripHighways ?: avoidHighways
    val avoidFerriesNow: Boolean get() = tripFerries ?: avoidFerries

    /** The drive ended: its own avoid choices go with it. */
    fun clearTrip() {
        tripAvoidTolls = false
        tripTolls = null
        tripHighways = null
        tripFerries = null
        tripCameras = null
        tripEvadePolice = null
    }

    /** False: directions skip Google (open router only, no live traffic). Set per trip by the app. */
    @Volatile var googleTraffic: Boolean = true

    /** The least saving, in minutes, a faster route is offered for (issue #1029): Settings' "Only when
     *  it saves at least" while "Take faster routes automatically" is on, else 0 (any). Mirrored from
     *  `ui/FasterRouteAuto`. */
    @Volatile var fasterMinMinutes: Int = 0

    /** "Still offer smaller savings": an offer under [fasterMinMinutes] is still made, and dismissed
     *  when left unanswered. Off (the default), it is not made. */
    @Volatile var fasterOfferSmaller: Boolean = false

    /** Whether a faster route that saves [savingSeconds] is offered. It is judged in the whole minutes
     *  the offer card prints (rounded half up), so a card that would read "3 min" meets 3. */
    fun offersFaster(savingSeconds: Double): Boolean =
        fasterMinMinutes <= 0 || fasterOfferSmaller || Math.round(savingSeconds / 60.0) >= fasterMinMinutes
}
