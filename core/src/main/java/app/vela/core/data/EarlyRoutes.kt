package app.vela.core.data

import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Routes to show while a planned drive is still being finished (SPEC 4.13).
 *
 * A drive can be drawn once Google has answered: its line and its live time are what the chooser
 * shows in the end whenever the open router went another way. The work after that (each turn's
 * name, the lanes, the turn bans) grows with the trip, and the chooser stayed empty for all of
 * it. The caller puts a [Sink] in the coroutine context of its `directions` call, and the data
 * source hands it Google's routes, tagged provisional, when the full answer is not back
 * [graceMs] after them. A provisional route is named when it is picked or started, so an early
 * route is never driven on Google's short steps.
 *
 * A context element and not a parameter, so `MapDataSource` stays as it is. A caller without a
 * sink (reroutes, the car screen) gets nothing early.
 */
object EarlyRoutes {
    /** How long after Google's answer the full one may still land without an early list: a short
     *  trip is done inside it and is drawn once, not twice. */
    const val GRACE_MS = 600L

    /** From this length on Google's routes show the moment they are in. */
    const val LONG_TRIP_M = 100_000.0

    /** The wait before [google] is shown. */
    fun graceMs(google: List<Route>): Long =
        if ((google.firstOrNull()?.distanceMeters ?: 0.0) >= LONG_TRIP_M) 0L else GRACE_MS

    class Sink(val onEarly: (List<Route>) -> Unit) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<Sink>
    }

    /** Google's routes fit to show early: each with a real line and a time, tagged provisional,
     *  fastest first by the time the chooser shows. Empty when none qualifies. */
    fun pick(google: List<Route>): List<Route> =
        google.filter { it.polyline.size >= 5 && it.durationSeconds > 0.0 }
            .map { it.copy(provisional = true, source = RouteSource.GOOGLE_PROVISIONAL) }
            .sortedBy { it.durationInTrafficSeconds ?: it.durationSeconds }
}
