package app.vela.core.data.transit

import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitMode

/** Orders planner itineraries by the chooser's route preference (Google's numbering: 2 fewer
 *  transfers, 3 less walking; anything else keeps the planner's order). Stable, so ties keep it. */
object TransitOrder {
    fun byPreference(trips: List<TransitItinerary>, pref: Int): List<TransitItinerary> = when (pref) {
        2 -> trips.sortedBy { t -> t.steps.count { it.line != null } }
        3 -> trips.sortedBy { t -> t.steps.filter { it.line == null }.sumOf { minutesOf(it.durationText) } }
        else -> trips
    }

    /**
     * The order under "Best route". Google's web reply and the open planner list trips by departure, so a bus of 1 hr 8 that
     * leaves first stood over a train of 39 min that arrives first. Here whoever arrives first leads, with [CHANGE_MIN]
     * minutes added for each change of vehicle and [WALK_WEIGHT] of a minute for each minute on foot. A trip that has left at
     * [fromSec] stands last. With [arriveBy] the latest departure leads. When a trip has no times the order stays as it came.
     */
    fun best(trips: List<TransitItinerary>, fromSec: Long, arriveBy: Boolean = false): List<TransitItinerary> {
        if (trips.size < 2 || trips.any { it.departureEpochSec == null || it.arrivalEpochSec == null }) return trips
        fun cost(t: TransitItinerary): Double {
            val rides = t.steps.count { it.line != null }
            val walk = t.steps.filter { it.line == null }.sumOf { minutesOf(it.durationText) }
            val time = if (arriveBy) -t.departureEpochSec!! / 60.0 else t.arrivalEpochSec!! / 60.0
            val gone = !arriveBy && t.departureEpochSec!! < fromSec - GONE_S
            return time + CHANGE_MIN * (rides - 1).coerceAtLeast(0) + WALK_WEIGHT * walk + if (gone) 1e6 else 0.0
        }
        return trips.sortedBy(::cost)
    }

    // Fitted to the ten rows of two lists Google Maps showed on 2026-12-22 (Davis to Sacramento, King's Cross to the
    // Tower): they give the order of every row.
    private const val CHANGE_MIN = 3.0
    private const val WALK_WEIGHT = 0.5

    /** A trip still counts as ahead this long after its departure. */
    private const val GONE_S = 90L

    /** Google answered with walking only: no line in its feed serves the trip. The open planner
     *  may still have one (Niš's suburban lines are in its feed and not in Google's, #809). */
    fun walkOnly(trips: List<TransitItinerary>): Boolean = trips.isNotEmpty() && trips.all { !rides(it) }

    /** The open planner's itineraries that ride something, ordered by [pref], ahead of Google's
     *  [walk]; [walk] alone when the planner has none. */
    fun ridesBeforeWalk(walk: List<TransitItinerary>, planned: List<TransitItinerary>, pref: Int): List<TransitItinerary> {
        val rides = planned.filter(::rides)
        return if (rides.isEmpty()) walk else byPreference(rides, pref) + walk
    }

    private fun rides(t: TransitItinerary) = t.lines.isNotEmpty() || t.steps.any { it.mode != TransitMode.WALK }

    /** "1 hr 5 min" / "7 min" / "2 h" -> minutes; 0 when unreadable. */
    internal fun minutesOf(text: String?): Int {
        if (text == null) return 0
        val h = Regex("""(\d+)\s*h""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val m = Regex("""(\d+)\s*min""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return h * 60 + m
    }
}
