package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * The mode tabs answer at once (SPEC 4.9, "Switching the travel mode"): what a mode of the trip on screen was last answered with is kept, and so are the routes
 * the other modes' times are asked with, so a tap shows content and line in the frame of the tap. Main thread only.
 */

/** The trip an answer belongs to: the ends as asked, the stops, the avoids, and [rest] (chosen time, transit filters, Google and traffic on or off, safe bike). */
internal data class TripKey(
    val origin: LatLng, val dest: LatLng, val stops: List<LatLng>,
    val tolls: Boolean, val highways: Boolean, val ferries: Boolean, val rest: String,
) {
    val options: String get() = "$tolls|$highways|$ferries|$rest"

    /** The same trip although "your location" moved a few steps between two asks. */
    fun sameAs(o: TripKey): Boolean = options == o.options && stops.size == o.stops.size &&
        stops.indices.all { stops[it].distanceTo(o.stops[it]) <= SAME_END_M } &&
        dest.distanceTo(o.dest) <= SAME_END_M && origin.distanceTo(o.origin) <= SAME_START_M

    private companion object {
        const val SAME_END_M = 30.0
        const val SAME_START_M = 50.0
    }
}

/** One mode's answer: the routes with their steps, the picked one and the camera counts, or the transit list. */
internal class KeptAnswer(
    val routes: List<Route> = emptyList(),
    val active: Route? = null,
    val flock: List<Int> = emptyList(),
    val transit: List<TransitItinerary> = emptyList(),
    val preview: TransitItinerary? = null,
    /** When it was fetched. */
    val atMs: Long,
    /** False: left before the fetch had finished, so it stands only while the rest is fetched. */
    val whole: Boolean = true,
    /** It has been on the screen (else it was asked ahead, and the saved routes have not been offered beside it). */
    val seen: Boolean = false,
)

/** The answers of the last [TRIPS] trips, emptied on a change of options or time. */
internal class KeptRoutes(private val now: () -> Long) {
    private class Trip(val key: TripKey) {
        val modes = HashMap<TravelMode, KeptAnswer>()
    }

    private val trips = ArrayList<Trip>() // the newest last

    /** The trip being planned: only a trip opened here keeps anything. */
    fun open(key: TripKey) {
        val at = trips.indexOfFirst { it.key.sameAs(key) }
        if (at >= 0) { trips.add(trips.removeAt(at)); return }
        if (trips.isNotEmpty() && trips.last().key.options != key.options) trips.clear()
        trips.add(Trip(key))
        while (trips.size > TRIPS) trips.removeAt(0)
    }

    /** An answer that was asked for [key]: dropped when that trip is no longer kept; an unfinished one never replaces a whole one. */
    fun put(key: TripKey, mode: TravelMode, answer: KeptAnswer) {
        val trip = trips.firstOrNull { it.key.sameAs(key) } ?: return
        // The lines and steps of a trip across a continent are tens of MB each mode: they are asked for again, never held twice.
        if (answer.routes.any { it.distanceMeters >= FAR_M }) return
        if (!answer.whole && get(key, mode)?.whole == true) return
        trip.modes[mode] = answer
    }

    fun get(key: TripKey, mode: TravelMode): KeptAnswer? =
        trips.firstOrNull { it.key.sameAs(key) }?.modes?.get(mode)?.takeIf { now() - it.atMs <= KEEP_MS }

    fun clear() = trips.clear()

    companion object {
        const val TRIPS = 2
        const val FAR_M = 500_000.0
        /** Older than this, an answer is not shown at all. */
        const val KEEP_MS = 15 * 60_000L
        /** Older than this, a drive or a transit list is shown and asked again under it. */
        const val STALE_MS = 2 * 60_000L
    }
}

/** The other modes' routes, asked before their tab is tapped: once per trip and mode, joined by a tap while the request is out. */
internal class ModeAhead(
    private val scope: CoroutineScope,
    private val ask: suspend (TripKey, TravelMode) -> List<Route>,
    private val landed: (TripKey, TravelMode, List<Route>) -> Unit,
) {
    private class Ask(val trip: TripKey, val mode: TravelMode, val full: Deferred<List<Route>>)

    private val asks = ArrayList<Ask>() // under way, and those that came back with nothing: not asked a second time

    fun find(trip: TripKey, mode: TravelMode): Deferred<List<Route>>? =
        asks.lastOrNull { it.mode == mode && it.trip.sameAs(trip) && !it.full.isCancelled }?.full

    fun get(trip: TripKey, mode: TravelMode): Deferred<List<Route>> {
        find(trip, mode)?.let { return it }
        lateinit var a: Ask
        a = Ask(
            trip, mode,
            scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                val got = try {
                    ask(trip, mode)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    asks.remove(a)
                    return@async emptyList()
                }
                if (got.isNotEmpty()) { asks.remove(a); landed(trip, mode, got) }
                got
            },
        )
        asks.add(a)
        while (asks.size > MAX_ASKS) asks.removeAt(0).full.cancel()
        a.full.start()
        return a.full
    }

    fun cancelOthers(keep: TripKey) {
        val stale = asks.filter { it.trip.options != keep.options }
        asks.removeAll(stale.toSet())
        stale.forEach { it.full.cancel() }
    }

    fun cancelAll() {
        val out = asks.toList()
        asks.clear()
        out.forEach { it.full.cancel() }
    }

    private companion object { const val MAX_ASKS = 8 }
}

/** The modes whose whole routes are asked before their tab is tapped. [drive]: a drive asked ahead is the drive a tap would plan (no parked car, not moving, Google on). */
internal fun modesAskedAhead(except: TravelMode, has: (TravelMode) -> Boolean, lowData: Boolean, offline: Boolean, navigating: Boolean, drive: Boolean): List<TravelMode> =
    if (lowData || offline || navigating) emptyList()
    else listOf(TravelMode.WALK, TravelMode.BICYCLE, TravelMode.DRIVE).filter { it != except && (it != TravelMode.DRIVE || drive) && !has(it) }

/** Whether an answer asked for [asked] and [mode] may be put on a screen that shows [shown] under [screenMode]. */
internal fun mayLand(asked: TripKey, shown: TripKey?, mode: TravelMode, screenMode: TravelMode, open: Boolean, navigating: Boolean): Boolean =
    open && !navigating && mode == screenMode && shown?.sameAs(asked) == true

/** No minute and no 100 m differs: a fresh answer changes nothing the sheet or the map says. */
internal fun sameFigures(a: List<Route>, b: List<Route>): Boolean {
    fun figures(r: Route) = ((r.durationInTrafficSeconds ?: r.durationSeconds) / 60.0).roundToLong() to (r.distanceMeters / 100.0).roundToLong()
    return a.size == b.size && a.indices.all { figures(a[it]) == figures(b[it]) }
}
