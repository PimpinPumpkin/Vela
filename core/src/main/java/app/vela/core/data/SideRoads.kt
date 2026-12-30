package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.naming.HybridRoute
import app.vela.core.data.naming.TurnBans
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavEngine
import app.vela.core.nav.RouteCorners
import app.vela.core.nav.RouteProjection
import kotlin.math.abs

/**
 * One road with two roadways going the same way, side by side: express, toll or carpool lanes
 * beside the main lanes, local lanes beside through lanes (SPEC 4.2, Two roadways of one road).
 * Which of the two a car may use, or wants to pay for, is the driver's to know, so the one that
 * has to be entered is optional: the main lanes lead when they cost little more ([settle]), and a
 * car in the other roadway than the route's is followed there without a word ([Watch]).
 *
 * The pairs come from the answers of one request ([remember]): Google's routes against each
 * other, and against the open router's, whose car profile leaves reversible and carpool-only
 * roadways out and so runs in the main lanes.
 */
object SideRoads {
    /** The two lines are one roadway within this, both Google's... */
    const val SAME_M = 5.0
    /** ...or one the open router's, drawn from another map. */
    const val SAME_OPEN_M = 11.0
    /** Two roadways of one road lie no farther apart than this. */
    const val MAX_APART_M = 70.0
    /** A stretch shorter than this is a ramp or a turn lane, not a roadway. */
    const val MIN_M = 500.0
    /** The two go the same way within this many degrees, from the first meter apart: a block's
     *  side street leaves at a corner. */
    const val MAX_ANGLE_DEG = 35.0
    /** The main lanes lead when they cost at most this much more. */
    const val LOSS_S = 120.0
    /** A step of Google's this far before a stretch, or [AFTER_M] past it, belongs to it. */
    private const val BEFORE_M = 250.0
    private const val AFTER_M = 100.0
    /** Google's steps this near before the one into a replaced stretch go with it. */
    private const val CLEAR_M = 60.0
    private const val KEEP_PAIRS = 48
    /** A route uses a roadway when more than this share of points along it lie on the route. */
    private const val USE_SHARE = 0.6
    private const val USE_SAMPLES = 20
    private const val STEP_M = 20.0
    private const val MAX_SAMPLES = 6_000
    /** The lines may touch for this long inside one stretch. */
    private const val TOUCH_M = 60.0
    /** How much the two roadways' lengths over a stretch may differ, as a share. */
    private const val LENGTH_SHARE = 0.12
    /** A stretch of the open router's line is another roadway only this far from Google's. */
    private const val OPEN_APART_M = 13.0

    /** The main lanes first. Dial `sideMain`, a switch, on by default. */
    fun prefers(c: Calibration = CalibrationStore.latest): Boolean = c.tune("sideMain", 1.0).let { !it.isFinite() || it >= 0.5 }

    /** [LOSS_S]. Dial `sideMainLossS`, 0 to 900. */
    fun lossS(c: Calibration = CalibrationStore.latest): Double =
        c.tune("sideMainLossS", LOSS_S).takeIf { it.isFinite() }?.coerceIn(0.0, 900.0) ?: LOSS_S

    /** [MAX_APART_M]. Dial `sideApartM`, 20 to 150. */
    fun apartM(c: Calibration = CalibrationStore.latest): Double =
        c.tune("sideApartM", MAX_APART_M).takeIf { it.isFinite() }?.coerceIn(20.0, 150.0) ?: MAX_APART_M

    /** [MIN_M]. Dial `sideMinM`, 200 to 5000. */
    fun minM(c: Calibration = CalibrationStore.latest): Double =
        c.tune("sideMinM", MIN_M).takeIf { it.isFinite() }?.coerceIn(200.0, 5_000.0) ?: MIN_M

    /** A stretch of one line, [fromM] to [toM] along it, with another line beside it, [otherFromM]
     *  to [otherToM] along that one. [starts] and [ends]: the two are one line right before it (or
     *  it begins with the route) and right after it. [maxM], [medianM]: how far apart they lie. */
    data class Stretch(
        val fromM: Double, val toM: Double, val otherFromM: Double, val otherToM: Double,
        val starts: Boolean, val ends: Boolean, val maxM: Double, val medianM: Double,
    )

    /** Every stretch of [a] with [b] beside it. [sameM]: how near is the same roadway. */
    fun beside(a: List<LatLng>, b: List<LatLng>, sameM: Double = SAME_M, apartM: Double = MAX_APART_M, minM: Double = MIN_M): List<Stretch> {
        if (a.size < 2 || b.size < 2) return emptyList()
        val ac = RouteProjection.cumulative(a)
        val bc = RouteProjection.cumulative(b)
        val grid = RouteGeometry.SegmentGrid(b, bc)
        val out = ArrayList<Stretch>()
        var from = -1.0; var to = 0.0; var bFrom = 0.0; var bTo = 0.0
        var starts = false
        val offs = ArrayList<Double>()
        // What the last sample was: with the other line, or away from it.
        var together = true
        fun close(ends: Boolean) {
            if (from >= 0.0) {
                val len = to - from
                val other = bTo - bFrom
                if (len >= minM && abs(other - len) <= maxOf(TOUCH_M, len * LENGTH_SHARE)) {
                    offs.sort()
                    out += Stretch(from, to, bFrom, bTo, starts, ends, offs.last(), offs[offs.size / 2])
                }
            }
            from = -1.0; offs.clear()
        }
        // A trip across a country is read at wider steps, never at more than [MAX_SAMPLES].
        val stepM = maxOf(STEP_M, ac.last() / MAX_SAMPLES)
        var m = 0.0
        while (m <= ac.last()) {
            val p = RouteProjection.pointAt(a, ac, m)
            val on = grid.along(p, apartM)
            val off = on?.let { p.distanceTo(RouteProjection.pointAt(b, bc, it)) }
            when {
                on == null || off == null || angle(course(a, ac, m), course(b, bc, on)) > MAX_ANGLE_DEG || from >= 0.0 && on < bTo - stepM -> {
                    close(ends = false); together = false
                }
                off <= sameM -> {
                    if (from >= 0.0 && m - to > TOUCH_M) close(ends = true)
                    if (from < 0.0) together = true
                }
                else -> {
                    if (from < 0.0) { from = m; bFrom = on; starts = together }
                    to = m; bTo = on; offs += off
                }
            }
            m += stepM
        }
        // Still apart where the route ends: two ways to its door, not two roadways.
        close(ends = false)
        return out
    }

    /** Google's steps that belong to [fromM]..[toM] of [r]'s line. */
    private fun steps(r: Route, cum: DoubleArray, fromM: Double, toM: Double): Int =
        r.stepPoints.count { p -> RouteProjection.alongMeters(r.polyline, cum, p)?.let { it >= fromM - BEFORE_M && it <= toM + AFTER_M } == true }

    /** The stretches of [a], a Google route, on the optional one of two roadways, [b]'s being the
     *  other: the one with more of Google's steps, which has to be entered and left. */
    internal fun optional(a: Route, b: Route, apartM: Double = MAX_APART_M, minM: Double = MIN_M): List<Stretch> {
        if (a.stepPoints.isEmpty() || b.stepPoints.isEmpty()) return emptyList()
        val s = beside(a.polyline, b.polyline, SAME_M, apartM, minM).filter { it.starts && it.ends }
        if (s.isEmpty()) return s
        val ac = RouteProjection.cumulative(a.polyline)
        val bc = RouteProjection.cumulative(b.polyline)
        return s.filter { steps(a, ac, it.fromM, it.toM) > steps(b, bc, it.otherFromM, it.otherToM) }
    }

    private fun time(r: Route) = r.durationInTrafficSeconds ?: r.durationSeconds

    /** Which roadway this drive's car has been seen to take where the route had the other one. */
    enum class Driver { UNKNOWN, MAIN, OPTIONAL }
    @Volatile var driver = Driver.UNKNOWN

    /** [google] with the route to drive first, whether the main lanes were put there, and why. */
    class Settled(val google: List<Route>, val mainFirst: Boolean, val note: String = "")

    /**
     * The route of [google] to lead: when the soonest one is on an optional roadway and another
     * route has the main lanes beside it, that route, if it costs at most [lossS] more. A driver
     * who has stayed in the main lanes ([Driver.MAIN]) gets them whatever they cost, on the open
     * router's line where Google gives no route in them ([inMainLanes]); one who has taken the
     * optional roadway gets Google's order. [may] is asked of the main one first (a reroute keeps
     * to routes that go on).
     */
    fun settle(
        google: List<Route>, open: Route?, driver: Driver = this.driver, lossS: Double = LOSS_S,
        apartM: Double = MAX_APART_M, minM: Double = MIN_M, may: (Route) -> Boolean = { true },
    ): Settled {
        val best = google.minByOrNull { time(it) } ?: return Settled(google, false)
        if (driver == Driver.OPTIONAL) return Settled(google, false)
        // Each optional roadway of the answer, with the route that has the main lanes beside it. A
        // route is on one whichever pair showed it, and when it leaves it elsewhere.
        val ways = google.flatMap { a -> google.filter { it !== a }.flatMap { b -> optional(a, b, apartM, minM).map { HybridRoute.slice(a.polyline, it.fromM, it.toM) to b } } }
        val main = if (ways.isEmpty()) null else {
            val on = google.map { r ->
                val grid = RouteGeometry.SegmentGrid(r.polyline, RouteProjection.cumulative(r.polyline))
                ways.map { (way, _) ->
                    val cum = RouteProjection.cumulative(way)
                    (0..USE_SAMPLES).count { k -> grid.along(RouteProjection.pointAt(way, cum, cum.last() * k / USE_SAMPLES), SAME_M) != null } > USE_SAMPLES * USE_SHARE
                }
            }
            val bests = on[google.indexOf(best)]
            google.filterIndexed { i, r -> r !== best && may(r) && on[i].none { it } && ways.indices.any { bests[it] && ways[it].second === r } }.minByOrNull { time(it) }
        }
        val stays = driver == Driver.MAIN
        if (main != null) {
            val costS = time(main) - time(best)
            if (!stays && costS > lossS) return Settled(google, false, "main lanes ${costS.toInt()} s slower, not taken")
            return Settled(listOf(main) + google.filter { it !== main }, true, "main lanes lead, ${costS.toInt()} s slower")
        }
        if (!stays || open == null) return Settled(google, false)
        val first = google.first()
        val moved = inMainLanes(first, open, apartM, minM) ?: return Settled(google, false)
        return Settled(listOf(moved) + google.drop(1), true, "main lanes from the open router's line")
    }

    /** The stretches of Google's [g] on a roadway a step of Google's enters, beside [open], the
     *  open router's route: from where the two part at that step to where they last meet before
     *  Google's next step past it. */
    internal fun entered(g: Route, open: Route, apartM: Double = MAX_APART_M, minM: Double = MIN_M): List<Stretch> {
        if (g.stepPoints.isEmpty()) return emptyList()
        val cum = RouteProjection.cumulative(g.polyline)
        val at = g.stepPoints.mapNotNull { RouteProjection.alongMeters(g.polyline, cum, it) }.sorted()
        val out = ArrayList<Stretch>()
        for (s in beside(g.polyline, open.polyline, SAME_OPEN_M, apartM, minM)) {
            if (!s.starts || !s.ends) continue
            val last = out.lastOrNull()
            // No step of Google's between the two: the car is still on the roadway it entered.
            if (last != null && at.none { it > last.fromM + AFTER_M && it < s.fromM + AFTER_M }) {
                out[out.lastIndex] = last.copy(toM = s.toM, otherToM = s.otherToM, maxM = maxOf(last.maxM, s.maxM))
            } else if (at.any { it >= s.fromM - BEFORE_M && it <= s.fromM + AFTER_M }) out += s
        }
        return out.filter { it.maxM >= OPEN_APART_M }
    }

    /** Google's [g] with each roadway it enters ([entered]) replaced by [open]'s line beside it, and
     *  Google's own steps there gone; its times stay. Null when it enters none. */
    fun inMainLanes(g: Route, open: Route, apartM: Double = MAX_APART_M, minM: Double = MIN_M): Route? {
        val on = entered(g, open, apartM, minM)
        if (on.isEmpty()) return null
        val gc = RouteProjection.cumulative(g.polyline)
        // The step into the roadway, just before the two are told apart, goes with it, and one right
        // before that one ("Keep left", then "Merge").
        val at = g.stepPoints.mapNotNull { RouteProjection.alongMeters(g.polyline, gc, it) }
        val clear = on.map { s ->
            val into = at.filter { it >= s.fromM - BEFORE_M && it <= s.fromM + AFTER_M }.maxOrNull() ?: s.fromM
            minOf(into, s.fromM) - CLEAR_M to s.toM + AFTER_M
        }
        fun gone(p: LatLng) = RouteProjection.alongMeters(g.polyline, gc, p)?.let { m -> clear.any { m >= it.first && m <= it.second } } == true
        var r = g.copy(
            stepPoints = g.stepPoints.filterNot(::gone),
            stepNames = g.stepNames.filterNot { gone(it.at) },
            exitSigns = g.exitSigns.filterNot { gone(it.at) },
        )
        // From the last one back, so the meters of the ones before it hold.
        for (s in on.reversed()) {
            val piece = HybridRoute.slice(open.polyline, s.otherFromM, s.otherToM)
            val len = s.toM - s.fromM
            val spanS = if (g.distanceMeters > 0.0) g.durationSeconds * len / g.distanceMeters else 0.0
            r = TurnBans.splice(r, s.fromM, s.toM, TurnBans.Probe(piece, s.otherToM - s.otherFromM, spanS, 0.0))
        }
        return r
    }

    /** One roadway ([own]) with another beside it ([other]), from an answer. [ownOptional],
     *  [otherOptional]: which of them, if either, is the optional one. */
    class Sides(val own: List<LatLng>, val other: List<LatLng>, val ownOptional: Boolean, val otherOptional: Boolean)

    private val pairs = ArrayList<Sides>()
    /** Goes up with each answer kept: a drive reads its route's pairs again. */
    @Volatile var kept = 0
        private set

    /** Keeps the pairs of one answer: each of [routes], as it may be driven, against Google's
     *  [google] and the [open] router's best. The newest [KEEP_PAIRS] are held. */
    fun remember(routes: List<Route>, google: List<Route>, open: Route?, apartM: Double = MAX_APART_M, minM: Double = MIN_M) {
        val found = ArrayList<Sides>()
        fun add(a: Route, b: Route, sameM: Double, aOptional: (Stretch) -> Boolean, bOptional: (Stretch) -> Boolean) {
            for (s in beside(a.polyline, b.polyline, sameM, apartM, minM)) {
                if (!s.starts && !s.ends) continue
                found += Sides(HybridRoute.slice(a.polyline, s.fromM, s.toM), HybridRoute.slice(b.polyline, s.otherFromM, s.otherToM), aOptional(s), bOptional(s))
            }
        }
        for (a in routes) {
            for (b in google) if (a !== b) {
                val mine = optional(a, b, apartM, minM)
                val theirs = optional(b, a, apartM, minM)
                add(a, b, SAME_M, { it in mine }) { s -> theirs.any { it.fromM < s.otherToM && it.toM > s.otherFromM } }
            }
            if (open != null) {
                val mine = entered(a, open, apartM, minM)
                add(a, open, SAME_OPEN_M, { s -> mine.any { it.fromM <= s.fromM && it.toM >= s.toM } }) { false }
            }
        }
        synchronized(pairs) {
            pairs += found
            while (pairs.size > KEEP_PAIRS) pairs.removeAt(0)
            if (found.isNotEmpty()) kept++
        }
    }

    /** A drive is over: what its answers and its driver showed is dropped. */
    fun driveOver() {
        driver = Driver.UNKNOWN
        synchronized(pairs) { pairs.clear(); kept++ }
    }

    /** The other roadway beside a route, [fromM] to [toM] along it. */
    class Beside(val fromM: Double, val toM: Double, val pair: Sides) {
        private val cum = RouteProjection.cumulative(pair.other)
        private val grid = RouteGeometry.SegmentGrid(pair.other, cum)
        /** How far [p] is from the other roadway, or null past [withinM]. */
        fun off(p: LatLng, withinM: Double): Double? = grid.along(p, withinM)?.let { p.distanceTo(RouteProjection.pointAt(pair.other, cum, it)) }
    }

    /** The kept pairs that lie on [line], the newest first. */
    fun along(line: List<LatLng>): List<Beside> {
        if (line.size < 2) return emptyList()
        val all = synchronized(pairs) { ArrayList(pairs) }.asReversed()
        if (all.isEmpty()) return emptyList()
        val grid = RouteGeometry.SegmentGrid(line, RouteProjection.cumulative(line))
        return all.mapNotNull { p -> onLine(p.own, grid, SAME_OPEN_M)?.let { (a, b) -> Beside(a, b, p) } }
    }

    /** From where to where [piece] lies on a line, within [tolM], or null when it does not. */
    private fun onLine(piece: List<LatLng>, line: RouteGeometry.SegmentGrid, tolM: Double): Pair<Double, Double>? {
        if (piece.size < 2) return null
        val cum = RouteProjection.cumulative(piece)
        val at = (0..4).map { k -> line.along(RouteProjection.pointAt(piece, cum, cum.last() * k / 4), tolM) ?: return null }
        return if (at.zipWithNext().all { (a, b) -> a <= b }) at.first() to at.last() else null
    }

    /** The other roadway is the car's when it is nearer than the route's by this much... */
    const val NEARER_M = 8.0
    /** ...for this many fixes in a row... */
    const val FIXES = 5
    /** ...and this far. */
    const val RUN_M = 100.0
    /** A fix worse than this says nothing about which of two roadways the car is on. */
    const val MAX_ACC_M = 15.0
    private const val WINDOW_M = 300.0
    /** A route is changed for its other roadway at most this often on a drive. */
    const val MAX_SWITCHES = 4

    /** A car in the other roadway than its route's. Dial `sideFollow`, a switch, on by default. */
    fun follows(c: Calibration = CalibrationStore.latest): Boolean = c.tune("sideFollow", 1.0).let { !it.isFinite() || it >= 0.5 }

    /** [FIXES]. Dial `sideFixes`, 2 to 30. */
    fun fixes(c: Calibration = CalibrationStore.latest): Int =
        c.tune("sideFixes", FIXES.toDouble()).takeIf { it.isFinite() }?.toInt()?.coerceIn(2, 30) ?: FIXES

    /** Which roadway a drive's car is on, fix by fix. Used from the location thread alone. */
    class Watch {
        private var line: List<LatLng>? = null
        private var cum = DoubleArray(0)
        private var read = -1
        private var beside: List<Beside> = emptyList()
        private var hits = 0
        private var hitsFromM = 0.0
        private var switches = 0

        fun reset() { line = null; read = -1; beside = emptyList(); hits = 0; switches = 0 }

        /** The roadway beside [route] that the car at [loc], [alongM] along it, is on, or null when
         *  it is on the route's own or cannot be told from it. */
        fun on(route: List<LatLng>, alongM: Double, loc: LatLng): Beside? {
            if (line !== route || read != kept) {
                read = kept; line = route; hits = 0
                beside = along(route)
                cum = if (beside.isEmpty()) DoubleArray(0) else RouteProjection.cumulative(route)
            }
            val here = beside.filter { alongM >= it.fromM && alongM <= it.toM + AFTER_M }
            if (here.isEmpty()) return null
            val offM = NavEngine.projectAlong(route, cum, loc, alongM - WINDOW_M, alongM + WINDOW_M).second
            return if (offM <= NEARER_M) null else here.firstOrNull { it.off(loc, offM - NEARER_M) != null }
        }

        /** [on] once it has held for [fixes] fixes and [RUN_M]: the car drives the other roadway. */
        fun next(route: List<LatLng>, alongM: Double, loc: LatLng, accuracyM: Double?, fixes: Int = FIXES): Beside? {
            if (accuracyM != null && accuracyM > MAX_ACC_M) return null
            val b = on(route, alongM, loc)
            if (b == null) { hits = 0; return null }
            if (hits == 0) hitsFromM = alongM
            hits++
            return b.takeIf { hits >= fixes && alongM - hitsFromM >= RUN_M && switches < MAX_SWITCHES }
        }

        /** The route is changed for [b]: the driver's roadway is known from here. */
        fun took(b: Beside) {
            switches++; hits = 0
            if (b.pair.ownOptional) driver = Driver.MAIN else if (b.pair.otherOptional) driver = Driver.OPTIONAL
        }
    }

    private fun course(poly: List<LatLng>, cum: DoubleArray, m: Double): Double {
        val end = cum.last()
        val from = (m - 15.0).coerceIn(0.0, (end - 1.0).coerceAtLeast(0.0))
        return RouteCorners.bearing(RouteProjection.pointAt(poly, cum, from), RouteProjection.pointAt(poly, cum, (m + 15.0).coerceAtMost(end)))
    }

    private fun angle(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }
}
