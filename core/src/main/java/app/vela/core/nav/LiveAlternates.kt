package app.vela.core.nav

import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The other ways to the destination that stay on the map during a drive or a walk (SPEC 4.6, Other
 * routes): which of a list of routes qualify, how long one stays, and where it leaves the line
 * being driven. All pure; [NavSession] keeps the list.
 */
object LiveAlternates {
    /** How many are kept. */
    const val MAX = 2

    /** What counts as another way. A walk's other way is often the next street over, about 100 m
     *  off, which a drive's figures would call the same road. */
    enum class Rules(val sameM: Double, val splitM: Double, val farM: Double) {
        DRIVE(sameM = 250.0, splitM = 150.0, farM = 150.0),
        WALK(sameM = 40.0, splitM = 40.0, farM = 75.0);

        companion object {
            /** Null for a mode that keeps none. */
            fun of(mode: TravelMode): Rules? = when (mode) {
                TravelMode.DRIVE -> DRIVE
                TravelMode.WALK -> WALK
                else -> null
            }
        }
    }

    /** Another way, and how many seconds longer it takes than the route being driven (less than 0:
     *  shorter), measured when both times were asked for. The difference holds for as long as the
     *  two share the road, where a time of its own would grow stale with every minute driven. */
    data class Other(val route: Route, val moreS: Double)

    fun etaS(r: Route): Double = r.durationInTrafficSeconds ?: r.durationSeconds

    /**
     * Of [others], in order, the first [MAX] that end at [dest], pass every one of [stops], and
     * split from [driven]. [apart] is a route shown otherwise (a faster route on offer): one on
     * its roads is left out.
     */
    fun pick(others: List<Other>, driven: Route, apart: Route?, stops: List<LatLng>, dest: LatLng, rules: Rules): List<Other> =
        others.filter { (r, _) ->
            r.polyline.size >= 5 && r.polyline.last().distanceTo(dest) <= NavSession.REACH_TOLERANCE_M &&
                RouteGeometry.divergent(driven, r, rules.splitM) &&
                (apart == null || RouteGeometry.divergent(apart, r, rules.sameM)) &&
                (stops.isEmpty() || NavEngine.stopMarks(r, stops).none { it == null })
        }.take(MAX)

    /** [fresh] first, then those of [before] that still qualify and are not one of them. A check
     *  that comes back with fewer routes does not take a way that is still ahead off the map. */
    fun merge(fresh: List<Other>, before: List<Other>, driven: Route, apart: Route?, stops: List<LatLng>, dest: LatLng, rules: Rules): List<Other> =
        (fresh + pick(before, driven, apart, stops, dest, rules).filter { o -> fresh.none { !RouteGeometry.divergent(it.route, o.route, rules.sameM) } }).take(MAX)

    /** After a change from [left] to [taken], which took [takenMoreS] longer: the route left leads, so
     *  the driver can go straight back, and every difference is told against the new route. Any on
     *  the new route's roads go, the one taken among them. */
    fun afterSwap(others: List<Other>, left: Route?, taken: Route, takenMoreS: Double, rules: Rules): List<Other> =
        (listOfNotNull(left?.let { Other(it, -takenMoreS) }) + others.map { it.copy(moreS = it.moreS - takenMoreS) })
            .filter { RouteGeometry.divergent(taken, it.route, rules.splitM) }.take(MAX)

    /** The point where an alternate leaves the driven line: its vertex, and how far along the driven
     *  line that is. */
    class Fork(val altIdx: Int, val baseM: Double)

    /** On the shared road an alternate lies this close to the driven line. */
    const val JOIN_M = 30.0

    /** A split shorter than this is an offset between two maps of one road. */
    private const val SUSTAIN_M = 300.0

    /** Where [alt] first leaves [base] for good, or null when the two never run together before
     *  they part. Distances are to the line, not its vertices: on a long straight road those are
     *  hundreds of meters apart. */
    fun forkOf(base: List<LatLng>, alt: List<LatLng>): Fork? {
        if (base.size < 2 || alt.size < 2) return null
        val cum = RouteProjection.cumulative(base)
        val step = (alt.size / 120).coerceAtLeast(1)
        val baseStep = (base.size / 120).coerceAtLeast(1)
        fun near(p: LatLng): Pair<Double, Double> {
            val c = (base.indices step baseStep).minByOrNull { p.distanceTo(base[it]) } ?: 0
            return project(base, cum, p, c - 2 * baseStep, c + 2 * baseStep)
        }
        val at = alt.indices step step
        val seen = at.map { near(alt[it]) }
        val run = DoubleArray(seen.size)
        for (s in 1 until seen.size) run[s] = run[s - 1] + alt[s * step].distanceTo(alt[(s - 1) * step])
        var f = 0
        while (f < seen.size) {
            if (seen[f].second <= JOIN_M) { f++; continue }
            var g = f
            while (g < seen.size && seen[g].second > JOIN_M && run[g] - run[f] < SUSTAIN_M) g++
            if (g < seen.size && seen[g].second <= JOIN_M) { f = g; continue } // back on the road
            val h = f - 1
            if (h < 0) return null
            // From the last sample on the road to its last vertex on the road.
            var k = h * step
            var m = seen[h].first
            while (k + 1 < f * step) {
                val (nextM, off) = near(alt[k + 1])
                if (off > JOIN_M) break
                k++
                m = nextM
            }
            return Fork(k, m)
        }
        return null
    }

    /** The car is this far past the split, and this far off the alternate, before it goes. */
    const val PAST_M = 20.0
    const val OFF_M = 25.0

    /** Whether [alt] can still be taken by a car at [car], [carM] along the driven line. One that
     *  shares the road stays until its split is behind ([fork]); one that never did stays while it
     *  is near. */
    fun stillAhead(alt: List<LatLng>, fork: Fork?, car: LatLng, carM: Double, rules: Rules): Boolean {
        if (alt.size < 2) return false
        if (fork != null && carM - fork.baseM <= PAST_M) return true
        val off = project(alt, null, car, 0, alt.size - 1).second
        return off <= if (fork != null) OFF_M else rules.farM
    }

    /** Which way [alt] leaves [base] at [fork]: 1 left, -1 right, 0 when it cannot be told. */
    fun side(base: List<LatLng>, alt: List<LatLng>, fork: Fork): Int {
        val cum = RouteProjection.cumulative(base)
        val from = alt[fork.altIdx]
        val on = RouteProjection.pointAt(base, cum, fork.baseM + SIDE_LOOK_M)
        val away = along(alt, fork.altIdx, SIDE_LOOK_M)
        val k = cos(Math.toRadians(from.lat))
        val cross = (on.lng - from.lng) * k * (away.lat - from.lat) - (on.lat - from.lat) * (away.lng - from.lng) * k
        return if (cross > 1e-10) 1 else if (cross < -1e-10) -1 else 0
    }

    private const val SIDE_LOOK_M = 80.0

    /** The points past [fork] where [alt]'s bubble may stand, the best first: [ANCHOR_M] along it, or
     *  the first point clear of the driven line and of the [labeled] alternates, then back toward
     *  the split and on from there, every [ANCHOR_STEP_M]. */
    fun bubblePoints(base: List<LatLng>, alt: List<LatLng>, fork: Fork?, labeled: List<List<LatLng>>): List<LatLng> {
        if (alt.size < 2) return emptyList()
        val start = fork?.altIdx ?: 0
        val pts = (1..(ANCHOR_FAR_M / ANCHOR_STEP_M).toInt()).map { it * ANCHOR_STEP_M to along(alt, start, it * ANCHOR_STEP_M) }.distinctBy { it.second }
        val lines = listOf(base) + labeled
        val clear = pts.filter { (_, p) -> lines.all { it.size < 2 || project(it, null, p, 0, it.size - 1).second > CLEAR_M } }
        if (clear.isEmpty()) return listOf(if (fork != null) pts.last().second else alt[alt.size / 2])
        val best = clear.indices.minByOrNull { kotlin.math.abs(clear[it].first - ANCHOR_M) } ?: 0
        return (clear.subList(0, best + 1).asReversed() + clear.drop(best + 1)).map { it.second }
    }

    /** A point of an alternate's line where its bubble may stand: [pastM] meters past the split,
     *  and whether no other alternate runs there ([own]). */
    data class Spot(val at: LatLng, val pastM: Double, val own: Boolean)

    /** [bubblePoints] and [FAR_SPOTS] points over the rest of the line, for a map zoomed out or
     *  moved on. An alternate labeled after another has points only where it runs apart from it. */
    fun spots(base: List<LatLng>, alt: List<LatLng>, fork: Fork?, labeled: List<List<LatLng>>, others: List<List<LatLng>>): List<Spot> {
        if (alt.size < 2) return emptyList()
        val cum = RouteProjection.cumulative(alt)
        val start = fork?.altIdx ?: 0
        val rest = cum.last() - cum[start]
        fun clear(p: LatLng, lines: List<List<LatLng>>) = lines.all { it.size < 2 || project(it, null, p, 0, it.size - 1).second > CLEAR_M }
        val step = maxOf(ANCHOR_STEP_M, (rest - ANCHOR_FAR_M) / FAR_SPOTS)
        val far = (1..FAR_SPOTS).map { ANCHOR_FAR_M + it * step }.takeWhile { it < rest }.map { along(alt, start, it) }.filter { clear(it, listOf(base) + labeled) }
        val near = bubblePoints(base, alt, fork, labeled).filter { labeled.isEmpty() || clear(it, labeled) }
        return (near + far).map { Spot(it, project(alt, cum, it, start, alt.size - 1).first - cum[start], clear(it, others)) }
    }

    /** The street [route] is on [NAME_PAST_M] past its vertex [from], where it left the route being
     *  driven, by the route's own steps; null when they name none there. Nothing is asked for. */
    fun roadPast(route: Route, from: Int): String? {
        val line = route.polyline
        if (from !in line.indices) return null
        val cum = RouteProjection.cumulative(line)
        val at = cum[from] + NAME_PAST_M
        // The step the point lies on, or else the first named one the route takes soon after.
        var start = 0.0
        for (m in route.maneuvers) {
            if (start > at + NAME_SOON_M) break
            if (at < start + m.distanceMeters) {
                val (name, ref) = m.roadAt((at - start).coerceAtLeast(0.0))
                (name ?: ref)?.takeIf { it.isNotBlank() }?.let { return it }
            }
            start += m.distanceMeters
        }
        // A route of Google's not named yet: its departures and the steps that say a street.
        fun alongOf(p: LatLng) = project(line, cum, p, 0, line.size - 1).first
        val named = route.stepHeads.mapNotNull { h -> h.on?.let { alongOf(h.at) to it } } +
            route.stepNames.mapNotNull { n -> n.road?.let { alongOf(n.at) to it } }
        return (named.filter { it.first <= at }.maxByOrNull { it.first }
            ?: named.filter { it.first <= at + NAME_SOON_M }.minByOrNull { it.first })?.second
    }

    private const val NAME_PAST_M = 40.0
    private const val NAME_SOON_M = 300.0
    private const val FAR_SPOTS = 40

    private const val ANCHOR_M = 120.0
    private const val ANCHOR_FAR_M = 600.0
    private const val ANCHOR_STEP_M = 15.0
    private const val CLEAR_M = 35.0

    /** The point [m] meters along [line] from its vertex [from]. */
    private fun along(line: List<LatLng>, from: Int, m: Double): LatLng {
        var left = m
        for (i in from until line.size - 1) {
            val seg = line[i].distanceTo(line[i + 1])
            if (seg > 0.0 && left <= seg) {
                val f = left / seg
                return LatLng(line[i].lat + (line[i + 1].lat - line[i].lat) * f, line[i].lng + (line[i + 1].lng - line[i].lng) * f)
            }
            left -= seg
        }
        return line.last()
    }

    /** [p] on the stretch of [line] between vertices [from] and [to]: meters along by [cum] (0
     *  without it) and meters off it. */
    private fun project(line: List<LatLng>, cum: DoubleArray?, p: LatLng, from: Int, to: Int): Pair<Double, Double> {
        val mLat = 111_320.0
        val mLng = mLat * cos(Math.toRadians(p.lat))
        var bestM = 0.0
        var bestOff = Double.MAX_VALUE
        for (i in from.coerceAtLeast(0) until to.coerceAtMost(line.size - 1)) {
            val ax = (line[i].lng - p.lng) * mLng
            val ay = (line[i].lat - p.lat) * mLat
            val dx = (line[i + 1].lng - p.lng) * mLng - ax
            val dy = (line[i + 1].lat - p.lat) * mLat - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val off = hypot(ax + t * dx, ay + t * dy)
            if (off < bestOff) {
                bestOff = off
                bestM = cum?.let { it[i] + t * (it[i + 1] - it[i]) } ?: 0.0
            }
        }
        return bestM to bestOff
    }
}
