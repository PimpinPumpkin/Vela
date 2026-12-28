package app.vela.core.data.transit

import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitStep
import app.vela.core.model.distanceTo
import kotlin.math.abs

/** Google's transit list and the open planner's in one: Google's trips in Google's order, then the planner's that Google does not have. */
object TransitMerge {
    private const val SAME_MIN = 3
    private const val SAME_STOP_M = 250.0
    private const val SAME_DAY_S = 3 * 3_600L
    private const val LONGER = 1.5
    private const val HOURS_S = 6 * 3_600L

    /** The planner's trips to list under [google]'s: rides only, none Google already has, none far worse than Google's. */
    fun further(google: List<TransitItinerary>, planner: List<TransitItinerary>): List<TransitItinerary> =
        planner.filter { p -> first(p) != null && google.none { it == p || same(it, p) } && !muchWorse(p, google) }.map { it.copy(fromPlanner = true) }

    /** The same first vehicle by its timetable time (3 minutes), or, under another name for the line, the same kind leaving the same stop in the same minute. */
    fun same(a: TransitItinerary, b: TransitItinerary): Boolean {
        val x = first(a) ?: return false
        val y = first(b) ?: return false
        val from = a.departureEpochSec ?: return false
        if (abs(from - (b.departureEpochSec ?: return false)) > SAME_DAY_S) return false
        val gap = minutesApart(boardClock(x) ?: return false, boardClock(y) ?: return false)
        if (name(x).isNotEmpty() && name(x) == name(y)) return gap <= SAME_MIN
        val p = x.boardStop?.location ?: return false
        val q = y.boardStop?.location ?: return false
        return x.mode == y.mode && gap == 0 && p.distanceTo(q) <= SAME_STOP_M
    }

    /** Later there than Google's earliest trip, and more than half as long again as its shortest or six hours longer. */
    fun muchWorse(t: TransitItinerary, google: List<TransitItinerary>): Boolean {
        val shortest = google.mapNotNull(::seconds).minOrNull() ?: return false
        val earliest = google.mapNotNull { it.arrivalEpochSec }.minOrNull() ?: return false
        val long = seconds(t) ?: return false
        return (long > LONGER * shortest || long > shortest + HOURS_S) && (t.arrivalEpochSec ?: return false) > earliest
    }

    private val CLOCK = Regex("""(\d{1,2})\D(\d{2})""")

    /** The first vehicle's timetable clock in minutes on a 12-hour dial; the departure times keep the halves of a day apart. */
    private fun boardClock(s: TransitStep): Int? {
        val m = CLOCK.find(s.boardStop?.scheduledText ?: s.boardStop?.timeText ?: s.departText ?: return null) ?: return null
        return (m.groupValues[1].toInt() % 12) * 60 + m.groupValues[2].toInt()
    }

    private fun minutesApart(a: Int, b: Int): Int = Math.floorMod(a - b, 720).let { minOf(it, 720 - it) }
    private fun first(t: TransitItinerary): TransitStep? = t.steps.firstOrNull { it.line != null }
    private fun name(s: TransitStep): String = s.line?.name.orEmpty().lowercase().filter { it.isLetterOrDigit() }
    private fun seconds(t: TransitItinerary): Long? {
        val a = t.departureEpochSec ?: return null
        val b = t.arrivalEpochSec ?: return null
        return if (b > a) b - a else null
    }
}
