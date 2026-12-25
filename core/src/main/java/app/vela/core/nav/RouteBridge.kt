package app.vela.core.nav

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.LegTime
import app.vela.core.model.LimitSpan
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TrafficSpan
import app.vela.core.model.distanceTo

/**
 * A slow reroute that bridges back onto the route the car left (SPEC 4.6, Rerouting). When the
 * car is under [maxSpeedMps] and the open router's own route from it runs back onto the old
 * route's line within [rejoinM] of travel, going that line's way, the reroute drives the open
 * router's route only up to that point ([join]) and the old route from there on ([stitch]): its
 * steps, names, lanes and traffic. No Google request is made. Anything else is the full reroute.
 *
 * Off by default (dial `bridgeReroute`).
 */
object RouteBridge {
    /** The car's speed must be under this, m/s. */
    const val MAX_SPEED_MPS = 8.0
    /** The open router's route must run onto the old line within this many meters of travel. */
    const val REJOIN_M = 300.0
    /** How long the open router is waited for before the full reroute is asked. */
    const val WAIT_MS = 3_000L
    /** A point of the open route this near the old line is on it... */
    const val ON_M = 15.0
    /** ...going within this of the old line's way there... */
    const val JOIN_DEG = 45.0
    /** ...and stays on it, going its way, for this far. */
    const val RUN_M = 100.0
    /** How far the open route's run may differ from the old line's over the same stretch. */
    const val RUN_SLACK_M = 15.0
    /** The open route is sampled this often. */
    const val STEP_M = 5.0
    /** The join may lie this far behind where the car left the old line (where the engine last
     *  placed it), never farther: a bridge does not send the car back. */
    const val BEHIND_M = 25.0
    /** The join may lie no farther along the old line past where the car left it than this many
     *  times [rejoinM]: past that the open router skipped a piece of the old route that its
     *  router may have taken for a reason (a closure, a banned turn, traffic). */
    const val SKIP_FACTOR = 2.0
    /** A step of either route this near past the join is the join's own turn. */
    const val JOIN_SLACK_M = 10.0
    /** A stop must lie this far past the join on the old line. */
    const val STOP_CLEAR_M = 20.0
    /** A reroute that pins no heading (under the heading term's speed) is judged for turning the
     *  car round against the car's course over this much of its own track ([trackCourse]). */
    const val TRACK_COURSE_M = 15.0
    /** A bridge step that ends this far before the join gets the old road's name at the join. */
    const val RENAME_GAP_M = 20.0
    /** The bridged route, to the next stop or the end, may be this share longer than the open
     *  router's own route there... */
    const val LONGER_PCT = 5.0
    /** ...plus this many meters. Longer, the old route's remainder is a detour from where the car
     *  is now and the full reroute is asked. */
    const val LONGER_M = 300.0
    /** [Route.made] word of a bridged route; the bridge's step count follows. */
    const val MADE = "bridge="

    /** The rule. Dial `bridgeReroute`, a switch, off by default. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("bridgeReroute", 0.0).let { it.isFinite() && it >= 0.5 }

    /** [MAX_SPEED_MPS]. Dial `bridgeMaxSpeedMs`, 0 to 30. */
    fun maxSpeedMps(c: Calibration = CalibrationStore.latest): Double =
        c.tune("bridgeMaxSpeedMs", MAX_SPEED_MPS).takeIf { it.isFinite() }?.coerceIn(0.0, 30.0) ?: MAX_SPEED_MPS

    /** [REJOIN_M]. Dial `bridgeRejoinM`, 50 to 1000. */
    fun rejoinM(c: Calibration = CalibrationStore.latest): Double =
        c.tune("bridgeRejoinM", REJOIN_M).takeIf { it.isFinite() }?.coerceIn(50.0, 1_000.0) ?: REJOIN_M

    /** [WAIT_MS]. Dial `bridgeWaitMs`, 500 to 6000. */
    fun waitMs(c: Calibration = CalibrationStore.latest): Long =
        (c.tune("bridgeWaitMs", WAIT_MS.toDouble()).takeIf { it.isFinite() }?.coerceIn(500.0, 6_000.0) ?: WAIT_MS.toDouble()).toLong()

    /** [LONGER_PCT]. Dial `bridgeLongerPct`, 0 to 50. */
    fun longerPct(c: Calibration = CalibrationStore.latest): Double =
        c.tune("bridgeLongerPct", LONGER_PCT).takeIf { it.isFinite() }?.coerceIn(0.0, 50.0) ?: LONGER_PCT

    /** [LONGER_M]. Dial `bridgeLongerM`, 0 to 3000. */
    fun longerM(c: Calibration = CalibrationStore.latest): Double =
        c.tune("bridgeLongerM", LONGER_M).takeIf { it.isFinite() }?.coerceIn(0.0, 3_000.0) ?: LONGER_M

    /** Where the open route runs onto the old line: [openM] meters along the open route, [oldM]
     *  meters along the old one. */
    data class Join(val openM: Double, val oldM: Double)

    /** What [plan] decided: the bridged [route] and its stops' [marks], or null and [why] not. */
    class Plan(val route: Route?, val marks: List<Double?>, val why: String, val join: Join? = null, val bridgeM: Double = 0.0, val bridgeSteps: Int = 0)

    /** The car's course over the last [TRACK_COURSE_M] of its [track] (oldest first, ending where
     *  it is), or null when the track is shorter. */
    fun trackCourse(track: List<LatLng>): Double? {
        if (track.size < 2) return null
        var m = 0.0
        for (i in track.size - 2 downTo 0) {
            m += track[i].distanceTo(track[i + 1])
            if (m >= TRACK_COURSE_M) return RouteCorners.bearing(track[i], track.last())
        }
        return null
    }

    /** Whether [r] was bridged ([stitch]). */
    fun bridged(r: Route): Boolean = r.made.split(';').any { it.startsWith(MADE) }

    /**
     * The first point of [open], within [maxM] of its start, that is on [old]'s line ([ON_M]),
     * going its way ([JOIN_DEG]), and stays on it going its way for [RUN_M]. The point on the old
     * line must lie from [BEHIND_M] behind [leftAtM] (where the car left it) to [SKIP_FACTOR] times
     * [maxM] past it. Null when there is none.
     */
    fun join(old: Route, open: Route, leftAtM: Double, maxM: Double): Join? {
        if (old.polyline.size < 2 || open.polyline.size < 2) return null
        val oldCum = RouteProjection.cumulative(old.polyline)
        val openCum = RouteProjection.cumulative(open.polyline)
        val oldTotal = oldCum.last()
        val openTotal = openCum.last()
        val lo = (leftAtM - BEHIND_M).coerceIn(0.0, oldTotal)
        val hi = (leftAtM + SKIP_FACTOR * maxM).coerceIn(lo, oldTotal)
        fun openAt(m: Double) = RouteProjection.pointAt(open.polyline, openCum, m)
        var p = 0.0
        while (p <= maxM && p + RUN_M <= openTotal) {
            val (along, off) = NavEngine.projectAlong(old.polyline, oldCum, openAt(p), lo, hi)
            if (off <= ON_M && along >= lo && along + RUN_M <= oldTotal &&
                angle(course(open.polyline, openCum, p), course(old.polyline, oldCum, along)) <= JOIN_DEG &&
                runs(old, oldCum, ::openAt, p, along)
            ) return Join(p, along)
            p += STEP_M
        }
        return null
    }

    /** Whether the open route from [p] (at [along] on the old line) stays on the old line going
     *  its way for [RUN_M], advancing along it about as far. */
    private fun runs(old: Route, oldCum: DoubleArray, openAt: (Double) -> LatLng, p: Double, along: Double): Boolean {
        var last = along
        var q = p + STEP_M
        while (q <= p + RUN_M + 1e-6) {
            val (a, d) = NavEngine.projectAlong(old.polyline, oldCum, openAt(q), last - STEP_M, last + STEP_M + 2 * ON_M + RUN_SLACK_M)
            if (d > ON_M || a < last - 1.0) return false
            last = a
            q += STEP_M
        }
        return kotlin.math.abs((last - along) - RUN_M) <= RUN_SLACK_M
    }

    /** The course of [poly] over the 10 m from [m] (the 10 m before it at the line's end). */
    private fun course(poly: List<LatLng>, cum: DoubleArray, m: Double): Double {
        val end = cum.last()
        val from = if (m + 10.0 <= end) m else (end - 10.0).coerceAtLeast(0.0)
        return RouteCorners.bearing(RouteProjection.pointAt(poly, cum, from), RouteProjection.pointAt(poly, cum, (from + 10.0).coerceAtMost(end)))
    }

    private fun angle(a: Double, b: Double): Double {
        val d = kotlin.math.abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    /**
     * The decision on [open], the open router's best route from the car, against [old], the route
     * the car left [leftAtM] meters along: the bridged route, or why not. [headingDeg] and [behind]
     * are the reroute's own (`RouteGeometry.startsAgainst`, `startsBehind`, `goesBack`): a route
     * that turns the car round is the full reroute's to weigh. [stops] are the stops left, in order,
     * with [oldMarks] their marks on [old]: none may lie behind [STOP_CLEAR_M] past the join, and
     * each must have a mark on the bridged route. The bridged route to the first stop, or to the
     * end, may be no longer than [open] (which goes there) by more than [longerPct] percent plus
     * [longerM].
     */
    fun plan(
        old: Route, open: Route?, leftAtM: Double, headingDeg: Double?, behind: List<LatLng>,
        stops: List<LatLng>, oldMarks: List<Double?>, maxM: Double,
        longerPct: Double = LONGER_PCT, longerM: Double = LONGER_M,
    ): Plan {
        fun no(why: String) = Plan(null, emptyList(), why)
        if (open == null || !open.drivable || !open.hasRealSteps || open.polyline.size < 2 || open.maneuvers.size < 2) return no("the open router gave no route")
        if (headingDeg != null && (app.vela.core.data.RouteGeometry.startsAgainst(open.polyline, headingDeg) ||
                app.vela.core.data.RouteGeometry.startsBehind(open.polyline, headingDeg)) ||
            app.vela.core.data.RouteGeometry.goesBack(open.polyline, behind)
        ) return no("the open router's route turns the car round")
        val j = join(old, open, leftAtM, maxM) ?: return no("the open router's route does not run onto the old one within ${maxM.toInt()} m")
        if (oldMarks.size != stops.size || oldMarks.any { it == null || it < j.oldM + STOP_CLEAR_M }) return no("a stop lies on the piece it would replace")
        val s = stitched(open, old, j) ?: return no("the old route has no step past the join")
        val marks = NavEngine.stopMarks(s.route, stops)
        if (marks.any { it == null }) return no("a stop is off the bridged route")
        val bridgedM = marks.firstOrNull() ?: s.route.distanceMeters
        if (bridgedM > open.distanceMeters * (1.0 + longerPct / 100.0) + longerM) {
            return no("the route it left runs ${(bridgedM - open.distanceMeters).toInt()} m longer than the open router's own")
        }
        return Plan(s.route, marks, "bridged", j, s.bridgeM, s.steps)
    }

    /**
     * [open] up to the join [j], then [old] from it. The open route's steps placed before the join
     * (and within [JOIN_SLACK_M] past it) are the bridge; the last of them is the turn onto the old
     * line, and takes the rest of the old step the join falls in, up to that step's end. The old
     * steps after it follow as they were. The line is the open route's to the join, then the old
     * line from the join's point on it. Traffic, limits, Google's points and the drawn line are
     * the old route's from the join, moved by what the bridge adds; the old route's flags and
     * source carry over. Null when the join falls in the old route's last step.
     */
    fun stitch(open: Route, old: Route, j: Join): Route? = stitched(open, old, j)?.route

    /** [stitch]'s route, with the bridge's length on the new line ([bridgeM]) and its step count. */
    internal class Stitched(val route: Route, val bridgeM: Double, val steps: Int)

    internal fun stitched(open: Route, old: Route, j: Join): Stitched? {
        if (open.polyline.size < 2 || old.polyline.size < 2) return null
        val openCum = RouteProjection.cumulative(open.polyline)
        val oldCum = RouteProjection.cumulative(old.polyline)
        val oldTotal = oldCum.last()
        val om = open.maneuvers
        val dm = old.maneuvers
        if (om.isEmpty() || dm.size < 2) return null
        val openAt = NavEngine.placeSteps(open, openCum)
        val oldAt = NavEngine.placeSteps(old, oldCum)
        // The bridge: the open steps up to the join, never its arrival.
        val b = om.indices.lastOrNull { openAt[it] <= j.openM + JOIN_SLACK_M && om[it].type != ManeuverType.ARRIVE } ?: return null
        // The old step the join falls in; the next one is the first the old route keeps.
        val k = dm.indices.lastOrNull { oldAt[it] <= j.oldM + JOIN_SLACK_M } ?: 0
        if (k + 1 > dm.lastIndex) return null
        val kEnd = oldAt[k + 1]

        // The line: the open route to the join, then the old line from the join's point on it.
        val joinPt = RouteProjection.pointAt(old.polyline, oldCum, j.oldM)
        val head = open.polyline.filterIndexed { i, _ -> openCum[i] < j.openM - 0.5 }
        val tailFrom = RouteProjection.segmentEnd(oldCum, j.oldM)
        val tail = old.polyline.subList(tailFrom, old.polyline.size).dropWhile { it.distanceTo(joinPt) < 0.5 }
        val line = head + joinPt + tail
        val cum = RouteProjection.cumulative(line)
        val bridgeM = cum[head.size]
        // Meters along the old line from the join to meters along the new line.
        val shift = bridgeM - j.oldM

        // The bridge's last step: to the join on the open route, then the rest of old step k.
        val last = om[b]
        val lastOpenM = (j.openM - openAt[b]).coerceAtLeast(0.0)
        val lastOldM = (kEnd - j.oldM).coerceAtLeast(0.0)
        val openFrac = if (last.distanceMeters > 0.0) (lastOpenM / last.distanceMeters).coerceIn(0.0, 1.0) else 0.0
        val oldK = dm[k]
        val kLen = (kEnd - oldAt[k]).coerceAtLeast(0.0)
        val oldFrac = if (kLen > 0.0) (lastOldM / kLen).coerceIn(0.0, 1.0) else 0.0
        // The old road's name where the bridge comes onto it, when the bridge's turn is well
        // before the join (it came onto the old road with no turn of its own), then the old step's
        // own name changes past the join.
        val intoM = (bridgeM - openAt[b]).coerceAtLeast(0.0)
        val atJoin = oldK.roadAt(j.oldM - oldAt[k])
        val joinRename = if (intoM >= RENAME_GAP_M && atJoin != last.roadAt(lastOpenM)) {
            listOf(RoadRename(intoM, atJoin.first, atJoin.second))
        } else emptyList()
        val laterRenames = oldK.renames.filter { it.atMeters > j.oldM - oldAt[k] }
            .map { it.copy(atMeters = intoM + it.atMeters - (j.oldM - oldAt[k])) }
        val joined = last.copy(
            distanceMeters = intoM + lastOldM,
            durationSeconds = last.durationSeconds * openFrac + oldK.durationSeconds * oldFrac,
            renames = last.renames.filter { it.atMeters < intoM } + joinRename + laterRenames,
        )
        // The old step after the join: only the lights and stop signs it still drives through.
        val next = dm[k + 1].let { s ->
            s.copy(
                lightsBeforeM = s.lightsBeforeM.filter { it <= lastOldM },
                stopsBeforeM = s.stopsBeforeM.filter { it <= lastOldM },
            )
        }
        val bridgeSteps = om.subList(0, b) + joined

        // The legs: the bridge takes the place of old step k at the front of its leg, which keeps
        // its later steps; the legs before it go and the ones after it stay, so a stop past the
        // join still ends its own leg.
        val legs = ArrayList<RouteLeg>()
        var first = 0
        for (leg in old.legs) {
            val n = leg.maneuvers.size
            val upTo = first + n
            if (upTo > k) {
                val steps = leg.maneuvers.mapIndexedNotNull { i, m ->
                    when (first + i) {
                        in 0 until k + 1 -> null
                        k + 1 -> next
                        else -> m
                    }
                }
                if (first <= k) {
                    val all = bridgeSteps + steps
                    val d = all.sumOf { it.durationSeconds }
                    val ratio = leg.durationInTrafficSeconds?.let { t -> if (leg.durationSeconds > 0) t / leg.durationSeconds else null }
                    legs += RouteLeg(all.sumOf { it.distanceMeters }, d, ratio?.let { d * it }, all)
                } else legs += leg.copy(maneuvers = steps)
            }
            first = upTo
        }

        // The times: the bridge's by its steps, the rest the old route's own share from the join.
        val bridgeS = bridgeSteps.dropLast(1).sumOf { it.durationSeconds } + last.durationSeconds * openFrac
        val oldStepS = dm.sumOf { it.durationSeconds }
        val oldRestS = if (old.durationSeconds > 0.0 && oldStepS >= old.durationSeconds * 0.7) {
            oldK.durationSeconds * oldFrac + dm.drop(k + 1).sumOf { it.durationSeconds }
        } else old.durationSeconds * ((oldTotal - j.oldM) / oldTotal).coerceIn(0.0, 1.0)
        val duration = bridgeS + oldRestS
        val ratio = old.trafficRatio

        fun alongOld(p: LatLng): Double? = RouteProjection.alongMeters(old.polyline, oldCum, p)
        fun alongOpen(p: LatLng): Double? = RouteProjection.alongMeters(open.polyline, openCum, p)
        fun keptOld(p: LatLng) = alongOld(p)?.let { it > j.oldM } == true
        fun keptOpen(p: LatLng) = alongOpen(p)?.let { it < j.openM } == true

        val made = (old.made.split(';').filter { it.isNotBlank() && !it.startsWith(MADE) } + "$MADE${bridgeSteps.size}").joinToString(";")
        val legTimes = legTimesFrom(old, oldTotal, j.oldM, bridgeM, bridgeS, ratio)
        // Google's side for each leg's end goes with the legs before the join.
        val droppedLegs = if (old.legTimes.size >= 2) old.legTimes.size - legTimes.size else old.legs.size - legs.size
        val route = old.copy(
            polyline = line,
            legs = legs,
            distanceMeters = cum.last(),
            durationSeconds = duration,
            durationInTrafficSeconds = ratio?.let { duration * it },
            trafficSpans = old.trafficSpans.mapNotNull { s -> moved(s.startMeters, s.lengthMeters, j.oldM, shift)?.let { (a, l) -> TrafficSpan(s.level, a, l) } },
            limitSpans = old.limitSpans.mapNotNull { s -> moved(s.startMeters, s.lengthMeters, j.oldM, shift)?.let { (a, l) -> LimitSpan(a, l, s.kmh) } },
            typicalLowSeconds = null,
            typicalHighSeconds = null,
            drawPolyline = old.drawPolyline?.let { drawn -> drawnFrom(drawn, joinPt)?.let { head + joinPt + it } },
            made = made,
            legTimes = legTimes,
            exitSigns = old.exitSigns.filter { keptOld(it.at) },
            stepNames = old.stepNames.filter { keptOld(it.at) },
            stepHeads = old.stepHeads.filter { keptOld(it.at) },
            stepPoints = old.stepPoints.filter { keptOld(it) },
            googleLegSides = if (droppedLegs > 0 && old.googleLegSides.size > droppedLegs) old.googleLegSides.drop(droppedLegs) else old.googleLegSides,
            diverges = open.diverges.filter { keptOpen(it.at) } + old.diverges.filter { keptOld(it.at) },
            passLanes = open.passLanes.filter { keptOpen(it.at) } + old.passLanes.filter { keptOld(it.at) },
            roadNamesLatin = old.roadNamesLatin + open.roadNamesLatin,
            provisional = false,
        )
        return Stitched(route, bridgeM, bridgeSteps.size)
    }

    /** A stretch of the old line ([start], [length]) as kept past [fromM] and moved by [shift]. */
    private fun moved(start: Double, length: Double, fromM: Double, shift: Double): Pair<Double, Double>? {
        val end = start + length
        if (end <= fromM) return null
        val a = maxOf(start, fromM)
        return (a + shift) to (end - a)
    }

    /** [drawn] (the old route's drawn line) from the point nearest [p] on. Null when [p] is not on it. */
    private fun drawnFrom(drawn: List<LatLng>, p: LatLng): List<LatLng>? {
        if (drawn.size < 2) return null
        val cum = RouteProjection.cumulative(drawn)
        val m = RouteProjection.alongMeters(drawn, cum, p) ?: return null
        val from = RouteProjection.segmentEnd(cum, m)
        return drawn.subList(from, drawn.size).dropWhile { it.distanceTo(p) < 0.5 }
    }

    /** [Route.legTimes] of the bridged route: the old ones from the leg the join falls in, that leg
     *  cut at the join and the bridge put in front of it. */
    private fun legTimesFrom(old: Route, oldTotal: Double, joinM: Double, bridgeM: Double, bridgeS: Double, ratio: Double?): List<LegTime> {
        val lt = old.legTimes
        if (lt.size < 2) return lt
        val sum = lt.sumOf { it.distanceMeters }
        if (sum <= 0.0) return lt
        val scale = oldTotal / sum
        var start = 0.0
        for ((i, t) in lt.withIndex()) {
            val end = start + t.distanceMeters * scale
            if (joinM < end || i == lt.lastIndex) {
                val frac = if (end > start) ((end - joinM) / (end - start)).coerceIn(0.0, 1.0) else 0.0
                val first = LegTime(
                    distanceMeters = bridgeM + t.distanceMeters * frac,
                    typicalSeconds = bridgeS + t.typicalSeconds * frac,
                    trafficSeconds = t.trafficSeconds?.let { it * frac + bridgeS * (ratio ?: 1.0) },
                )
                return listOf(first) + lt.drop(i + 1)
            }
            start = end
        }
        return lt
    }

    /** The words of a bridged route's trip note, numbers only. */
    fun noteFor(p: Plan, leftAtM: Double, speedMps: Double, oldSteps: Int): String {
        val j = p.join ?: return "reroute: no bridge (${p.why})"
        val r = p.route ?: return "reroute: no bridge (${p.why})"
        return "reroute: bridged back onto the route it left at ${"%.1f".format(java.util.Locale.US, speedMps)} m/s, " +
            "${p.bridgeM.toInt()} m of the open router's route in ${p.bridgeSteps} step(s), joining ${(j.oldM - leftAtM).toInt()} m past where the car left it; " +
            "${r.maneuvers.size - p.bridgeSteps} of its ${oldSteps} steps kept, no Google request"
    }
}
