package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.distanceTo

/**
 * What the map shows of the transit list (SPEC 8, Trips): the picked trip in its lines' colors, up to two others in gray, and
 * the time of each on its line. A trip whose longest ride is one already drawn gets no line of its own: four rows with the
 * same train and another bus at its end show that train once.
 */
internal object TransitOverview {
    private const val OTHERS = 2
    /** The list shows this many trips. */
    private const val ROWS = 6
    /** "fill|edge" of the other trips' lines. */
    const val OTHER_COLOR = "#BDC1C6|#959A9F"
    /** A trip's line has a point at least every this much of its length, so a bubble finds a place on a train without stops. */
    private const val PIECES = 120

    fun rideLine(s: TransitStep): List<LatLng> = TransitShapes.of(s)?.takeIf { it.size >= 2 }
        ?: (listOf(s.boardStop) + s.intermediateStops + s.alightStop).mapNotNull { it?.location }

    /** The whole way from door to door, walks straight where their path is not known. */
    fun line(t: TransitItinerary): List<LatLng> {
        val way = ArrayList<LatLng>()
        for (s in t.steps) {
            val leg = if (s.mode == TransitMode.WALK) TransitShapes.of(s) ?: listOfNotNull(s.walkFrom, s.walkTo) else rideLine(s)
            for (p in leg) if (way.lastOrNull() != p) way.add(p)
        }
        val step = meters(way) / PIECES
        if (way.size < 2 || step <= 0) return way
        return way.zipWithNext().flatMap { (a, b) ->
            val n = (a.distanceTo(b) / step).toInt().coerceIn(1, PIECES)
            (0 until n).map { k -> LatLng(a.lat + (b.lat - a.lat) * k / n, a.lng + (b.lng - a.lng) * k / n) }
        } + way.last()
    }

    private fun meters(line: List<LatLng>) = line.zipWithNext { a, b -> a.distanceTo(b) }.sum()

    private fun mainRide(t: TransitItinerary): String? = t.steps.filter { it.line != null }.maxByOrNull { meters(rideLine(it)) }
        ?.let { it.line!!.name + "@" + it.boardStop?.name.orEmpty() }

    /** The other trips drawn beside [chosen]: their place in [trips] and their way. */
    fun others(trips: List<TransitItinerary>, chosen: TransitItinerary): List<Pair<Int, List<LatLng>>> {
        val seen = hashSetOf(mainRide(chosen))
        return trips.withIndex().take(ROWS).filter { (_, t) -> t !== chosen && mainRide(t)?.let(seen::add) == true }
            .map { (i, t) -> i to line(t) }.filter { it.second.size >= 2 }.take(OTHERS)
    }

    fun bubbles(trips: List<TransitItinerary>, chosen: TransitItinerary, others: List<Pair<Int, List<LatLng>>>): List<RouteBubble> {
        val lines = listOf(trips.indexOfFirst { it === chosen } to line(chosen)) + others
        val at = RouteBubblePoints.of(lines.map { it.second }, picked = 0)
        return lines.mapIndexedNotNull { i, (index, _) ->
            val label = (if (i == 0) chosen else trips[index]).durationText?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
            RouteBubble(index = index, at = at[i] ?: return@mapIndexedNotNull null, label = label.replace(HOURS, "$1 h"), selected = i == 0)
        }
    }

    /** Google writes "1 hr 8 min" where the mode tabs and the drives' bubbles say "1 h 8 min". */
    private val HOURS = Regex("(\\d+) hr\\b")
}
