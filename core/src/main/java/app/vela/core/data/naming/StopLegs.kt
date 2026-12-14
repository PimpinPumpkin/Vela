package app.vela.core.data.naming

import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.LegTime
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TrafficSpan
import app.vela.core.model.distanceTo
import app.vela.core.nav.NavEngine
import app.vela.core.nav.RouteProjection

/**
 * A trip with stops on Google's line, leg by leg (SPEC 4.1, Trips with stops). Google's route
 * through the stops and the open router's route through the same stops are cut at each stop
 * ([cuts]); each leg is built the way a single-destination route is ([HybridRoute], from
 * `GoogleMapsDataSource.hybridOn`); and the legs are put back together into one route with one
 * [RouteLeg] per leg ([join]). Cut whole, the open router's steps were placed on whichever pass of
 * Google's line came nearest, and a trip that goes out to a stop and back on the same road has two.
 */
object StopLegs {
    /** Where Google's own leg lengths put a cut, the stop's nearest point is looked for this far
     *  either side of it ([cuts]), or this share of the line when that is more. */
    const val CUT_WINDOW_M = 400.0
    const val CUT_WINDOW_SHARE = 0.03
    /** A leg shorter than this is no leg: two stops at one place. */
    const val MIN_LEG_M = 5.0
    /** A Google step point counts as on the line within this ([googleLegs]), as in [HybridRoute]. */
    private const val ON_LINE_M = 40.0
    /** How far back of the last placed point the next one is looked for. */
    private const val BACK_SLACK_M = 200.0

    /**
     * Meters along [line] where it reaches each of [stops], in order, or null when a stop is
     * farther than [tolM] from it, or two cuts are under [MIN_LEG_M] apart. With [legM], the
     * router's own leg lengths (one more than the stops), a cut is the point nearest the stop
     * within [CUT_WINDOW_M] of where those lengths put it, scaled onto the line; otherwise, and
     * when nothing there is near enough or the nearest is the window's edge, the nearest point
     * past the cut before it.
     */
    fun cuts(line: List<LatLng>, stops: List<LatLng>, legM: List<Double> = emptyList(), tolM: Double = RouteGeometry.STOP_ON_LINE_M): List<Double>? {
        if (line.size < 2) return null
        val cum = RouteProjection.cumulative(line)
        val total = cum.last()
        val legSum = legM.sum()
        val hinted = legM.size == stops.size + 1 && legSum > 0.0
        val scale = if (hinted) total / legSum else 1.0
        val window = maxOf(CUT_WINDOW_M, total * CUT_WINDOW_SHARE)
        val out = ArrayList<Double>(stops.size)
        var from = 0.0
        var sumBefore = 0.0
        for ((i, s) in stops.withIndex()) {
            var at: Double? = null
            if (hinted) {
                sumBefore += legM[i]
                val expect = sumBefore * scale
                val lo = maxOf(from, expect - window)
                val hi = minOf(total, expect + window)
                if (hi > lo) {
                    val (m, d) = NavEngine.projectAlong(line, cum, s, lo, hi)
                    // At the window's edge the nearest point lies outside it: the lengths do not say.
                    if (d <= tolM && m > lo + 1.0 && m < hi - 1.0) at = m
                }
            }
            if (at == null) {
                val (m, d) = NavEngine.projectAlong(line, cum, s, from, total)
                if (d <= tolM) at = m
            }
            val cut = at ?: return null
            if (cut - from < MIN_LEG_M || total - cut < MIN_LEG_M) return null
            out += cut
            from = cut
        }
        return out
    }

    /** The legs of a line [total] meters long cut at [cuts], as (from, to) meters. */
    private fun bounds(cuts: List<Double>, total: Double): List<Pair<Double, Double>> =
        (listOf(0.0) + cuts).zip(cuts + total)

    /**
     * [google] cut at [cuts] (meters along its line): each leg its slice of the line, measured in
     * line meters; the Google steps on that slice (its exits, named steps, departures and step points);
     * its traffic spans, from the leg's start; and its own time, from Google's leg times when the
     * reply has one per leg, else its share of the trip's by length. Each leg is a route to
     * build a single-destination hybrid on.
     */
    fun googleLegs(google: Route, cuts: List<Double>): List<Route> {
        val line = google.polyline
        val cum = RouteProjection.cumulative(line)
        val total = cum.last()
        val legTimes = google.legTimes.takeIf { it.size == cuts.size + 1 }
        // Google's spans are in its stated meters; the legs are in line meters.
        val k = if (google.distanceMeters > 0.0) total / google.distanceMeters else 1.0
        val exitsAt = inOrder(line, cum, google.exitSigns.map { it.at })
        val namesAt = inOrder(line, cum, google.stepNames.map { it.at })
        val headsAt = inOrder(line, cum, google.stepHeads.map { it.at })
        val pointsAt = inOrder(line, cum, google.stepPoints)
        fun <T> on(items: List<T>, at: List<Double?>, a: Double, b: Double) = items.filterIndexed { i, _ -> at[i]?.let { it >= a - 1.0 && it <= b + 1.0 } == true }
        return bounds(cuts, total).mapIndexed { j, (a, b) ->
            val len = b - a
            val share = if (total > 0.0) len / total else 0.0
            val t = legTimes?.get(j)
            val typical = t?.typicalSeconds ?: google.durationSeconds * share
            val traffic = if (google.durationInTrafficSeconds == null) null else t?.trafficSeconds ?: google.durationInTrafficSeconds * share
            google.copy(
                polyline = HybridRoute.slice(line, a, b),
                legs = emptyList(),
                distanceMeters = len,
                durationSeconds = typical,
                durationInTrafficSeconds = traffic,
                trafficSpans = google.trafficSpans.mapNotNull { s ->
                    val from = maxOf(s.startMeters * k, a)
                    val to = minOf((s.startMeters + s.lengthMeters) * k, b)
                    if (to - from < 1.0) null else TrafficSpan(s.level, from - a, to - from)
                },
                legTimes = emptyList(),
                exitSigns = on(google.exitSigns, exitsAt, a, b),
                stepNames = on(google.stepNames, namesAt, a, b),
                stepHeads = on(google.stepHeads, headsAt, a, b),
                stepPoints = on(google.stepPoints, pointsAt, a, b),
                drawPolyline = null,
                made = "",
            )
        }
    }

    /** Each of [pts] placed along [line] in order (null when off it): each is looked for from a
     *  little before the last one placed, so a road driven out and back takes the right pass. */
    private fun inOrder(line: List<LatLng>, cum: DoubleArray, pts: List<LatLng>): List<Double?> {
        val total = cum.last()
        var from = 0.0
        return pts.map { p ->
            val (m, d) = NavEngine.projectAlong(line, cum, p, (from - BACK_SLACK_M).coerceAtLeast(0.0), total)
            if (d <= ON_LINE_M) { from = maxOf(from, m); m } else null
        }
    }

    /**
     * [open], the open router's route through the stops, cut at [cuts] (meters along its own
     * line): each leg its slice of the line with a departure, the steps that begin on it, and an
     * arrival. A step that runs through a cut ends there; the rest of it, its later name changes
     * included, is the next leg's departure, on the road the step was on at the cut. With
     * [google], Google's legs ([googleLegs]), a departure that is the open router's own way onto
     * Google's line is put right ([departOnLine]). Null when the steps cannot be placed on the line.
     */
    fun openLegs(open: Route, cuts: List<Double>, google: List<Route>? = null): List<Route>? {
        val line = open.polyline
        val ms = open.maneuvers
        if (line.size < 2 || ms.size < 2 || ms.first().type != ManeuverType.DEPART || ms.last().type != ManeuverType.ARRIVE) return null
        val total = RouteProjection.cumulative(line).last()
        val stepSum = ms.sumOf { it.distanceMeters }
        if (stepSum <= 0.0 || total <= 0.0) return null
        // The steps' lengths tile the line; scaled onto it, each step's start in line meters.
        val k = total / stepSum
        val starts = ms.runningFold(0.0) { acc, m -> acc + m.distanceMeters * k }
        // [m] ending [len] step meters in: its time and its name changes cut to match.
        fun cut(m: Maneuver, len: Double): Maneuver = if (len >= m.distanceMeters - 1e-6) m else m.copy(
            distanceMeters = len.coerceAtLeast(0.0),
            durationSeconds = if (m.distanceMeters > 0.0) m.durationSeconds * len.coerceAtLeast(0.0) / m.distanceMeters else 0.0,
            renames = m.renames.filter { it.atMeters < len },
        )
        val inner = 1 until ms.lastIndex
        val legs = bounds(cuts, total)
        val out = ArrayList<Route>(legs.size)
        for ((j, ab) in legs.withIndex()) {
            val (a, b) = ab
            val slice = HybridRoute.slice(line, a, b)
            val steps = ArrayList<Maneuver>()
            if (j == 0) {
                steps += cut(ms[0], minOf(starts[1], b) / k)
            } else {
                // The leg's departure, on the road the car is on at the stop: the step that runs
                // through it (the last to begin before it), with its name changes after the stop.
                val i = ms.indices.lastOrNull { it < ms.lastIndex && starts[it] < a - EDGE_M } ?: 0
                val m = ms[i]
                val into = (a - starts[i]) / k
                // A name change a few meters past the cut is the road it leaves on: the router's
                // stop and the point of its line nearest the pin are not quite the same.
                val (road, ref) = m.roadAt(into + DEPART_NAME_SLACK_M)
                val next = inner.firstOrNull { starts[it] >= a - EDGE_M }
                val len = ((minOf(b, next?.let { starts[it] } ?: b) - a) / k).coerceAtLeast(0.0)
                steps += Maneuver(
                    ManeuverType.DEPART, RouteGeometry.osrmPhrase("depart", null, road, null, null, null), slice.first(), len,
                    if (m.distanceMeters > 0.0) m.durationSeconds * len / m.distanceMeters else 0.0,
                    road = road, ref = ref, instructionNoRoad = RouteGeometry.osrmPhrase("depart", null, null, null, null, null),
                    renames = m.renames.filter { it.atMeters > into + DEPART_NAME_SLACK_M }.map { it.copy(atMeters = it.atMeters - into) }.filter { it.atMeters < len },
                )
            }
            for (i in inner) {
                val s = starts[i]
                if (s < a - EDGE_M || s >= b - EDGE_M) continue
                steps += cut(ms[i], (minOf(starts[i + 1], b) - s) / k)
            }
            if (j == legs.lastIndex) steps += ms.last() else {
                val i = ms.indices.lastOrNull { it < ms.lastIndex && starts[it] < b - EDGE_M } ?: 0
                val (road, ref) = ms[i].roadAt((b - starts[i]) / k)
                steps += Maneuver(ManeuverType.ARRIVE, "", slice.last(), 0.0, 0.0, road = road, ref = ref)
            }
            val share = (b - a) / total
            val built = open.copy(
                polyline = slice,
                legs = listOf(RouteLeg((b - a) / k, open.durationSeconds * share, null, steps)),
                distanceMeters = (b - a) / k,
                durationSeconds = open.durationSeconds * share,
                durationInTrafficSeconds = null,
                legTimes = emptyList(),
                trafficSpans = emptyList(),
                diverges = open.diverges.filter { d -> slice.any { it.distanceTo(d.at) <= ON_LINE_M } },
                passLanes = open.passLanes.filter { d -> slice.any { it.distanceTo(d.at) <= ON_LINE_M } },
            )
            out += google?.getOrNull(j)?.takeIf { j > 0 && departOnLineOn() }?.let { departOnLine(built, it) } ?: built
        }
        return out
    }

    /** Switch `stopDepartOnLine` ([departOnLine]); 0 keeps the open router's departure. */
    internal fun departOnLineOn(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("stopDepartOnLine", 1.0) >= 0.5

    /**
     * [leg], the open router's leg after a stop, departing on the road the car leaves on along
     * [google], Google's leg. The two routers can put a stop on different roads: Google's line
     * goes straight on past a stop beside a corner while the open router reaches it on the cross
     * street, and its leg leaves along that street and turns onto Google's road. Unchanged when
     * its first [DEPART_CHECK_M] run along Google's line its way. Otherwise the steps up to the
     * first one within [DEPART_REJOIN_M] that is on Google's line where the line does not turn
     * go into the departure, which takes that step's road; with none, the departure names no
     * road, and the joined route keeps the road the car arrived on ([join]).
     */
    internal fun departOnLine(leg: Route, google: Route): Route {
        val ms = leg.maneuvers
        val gl = google.polyline; val ol = leg.polyline
        if (ms.size < 2 || ms[0].type != ManeuverType.DEPART || gl.size < 2 || ol.size < 2) return leg
        val gc = RouteProjection.cumulative(gl); val oc = RouteProjection.cumulative(ol)
        val stepSum = ms.sumOf { it.distanceMeters }
        if (stepSum <= 0.0 || oc.last() <= 0.0 || gc.last() <= 0.0) return leg
        val k = oc.last() / stepSum
        val grid = RouteGeometry.SegmentGrid(gl, gc)
        fun way(line: List<LatLng>, c: DoubleArray, from: Double, to: Double): Double {
            val p = RouteProjection.pointAt(line, c, from.coerceIn(0.0, c.last())); val q = RouteProjection.pointAt(line, c, to.coerceIn(0.0, c.last()))
            return Math.toDegrees(kotlin.math.atan2((q.lng - p.lng) * kotlin.math.cos(Math.toRadians(p.lat)), q.lat - p.lat))
        }
        // The departure's own first meters, against Google's at the same place.
        val reach = (ms[0].distanceMeters * k).coerceIn(DEPART_MIN_M, DEPART_CHECK_M).coerceAtMost(oc.last())
        val end = RouteProjection.pointAt(ol, oc, reach)
        val at = grid.along(end, ON_WAY_M)
        if (at != null && grid.along(ol.first(), ON_WAY_M) != null) {
            val d = kotlin.math.abs((way(ol, oc, 0.0, reach) - way(gl, gc, maxOf(0.0, at - reach), maxOf(at, reach)) + 540.0) % 360.0 - 180.0)
            if (d < SAME_WAY_DEG) return leg
        }
        var before = 0.0
        for (i in 1 until ms.lastIndex) {
            before += ms[i - 1].distanceMeters
            if (before * k > DEPART_REJOIN_M) break
            val m = ms[i]
            val ga = grid.along(m.location, ON_WAY_M) ?: continue
            // Google's line turns there too: a turn the car makes. The departure then names no road.
            var most = 0.0
            var o = -FLAT_REACH_M
            while (o <= FLAT_REACH_M) {
                var b = way(gl, gc, ga + o, ga + o + FLAT_LEG_M) - way(gl, gc, ga + o - FLAT_LEG_M, ga + o)
                b = kotlin.math.abs((b + 540.0) % 360.0 - 180.0)
                most = maxOf(most, b); o += 2.0
            }
            if (most >= FLAT_DEG) break
            val run = before + m.distanceMeters
            val time = ms.subList(0, i + 1).sumOf { it.durationSeconds }
            val depart = ms[0].copy(
                instruction = RouteGeometry.osrmPhrase("depart", null, m.road, null, null, null),
                road = m.road, ref = m.ref, refHeading = m.refHeading,
                distanceMeters = run, durationSeconds = time, lanes = emptyList(),
                renames = m.renames.map { it.copy(atMeters = it.atMeters + before) },
            )
            return leg.copy(legs = listOf(leg.legs.first().copy(maneuvers = listOf(depart) + ms.drop(i + 1))))
        }
        val bare = ms[0].copy(instruction = ms[0].instructionNoRoad ?: RouteGeometry.osrmPhrase("depart", null, null, null, null, null), road = null, ref = null, refHeading = null)
        return leg.copy(legs = listOf(leg.legs.first().copy(maneuvers = listOf(bare) + ms.drop(1))))
    }

    /** [departOnLine]: the departure's first this many meters (at least [DEPART_MIN_M], at most its
     *  own length) are checked against Google's line... */
    const val DEPART_CHECK_M = 25.0
    private const val DEPART_MIN_M = 8.0
    /** ...each end within this of it, going within this of its way. */
    private const val ON_WAY_M = 15.0
    private const val SAME_WAY_DEG = 45.0
    /** A step this far along the open leg at most is its way onto Google's line. */
    const val DEPART_REJOIN_M = 60.0
    /** Google's line turns at a step when its heading over [FLAT_LEG_M] after a point and before
     *  it differs this much within [FLAT_REACH_M] of the step. */
    private const val FLAT_DEG = 30.0
    private const val FLAT_LEG_M = 12.0
    private const val FLAT_REACH_M = 10.0

    /** A step this close to a cut belongs to the leg after it. */
    private const val EDGE_M = 0.5
    /** A name change this far past a cut names the next leg's departure. */
    const val DEPART_NAME_SLACK_M = 5.0

    /**
     * The legs' routes ([legs], each on its own piece of [google]'s line, in order) as one route on
     * Google's line: its line and drawn line joined, one [RouteLeg] per leg, each leg's time and
     * traffic spans in trip order, and Google's leg figures as [Route.legTimes]. The arrival that
     * ends each leg and the departure that starts the next are dropped, as the open router's via
     * points are: the drive says a stop on its own (NavSession). Their length and time go to the
     * step before, and so does the departure's road, as a name change at the stop, where it is not
     * the road that step was already on: dropped with it, a step that leaves its road for another
     * at a stop kept the old name on the road pill for the whole of the next leg. The route's and
     * its legs' distances are on Google's stated scale and the steps' lengths on the line's, as
     * on a single-destination hybrid. Null when a leg is not a departure to an arrival.
     */
    fun join(google: Route, legs: List<Route>, made: String = ""): Route? {
        if (legs.isEmpty() || legs.any { r -> r.maneuvers.size < 2 || r.maneuvers.first().type != ManeuverType.DEPART || r.maneuvers.last().type != ManeuverType.ARRIVE }) return null
        val line = ArrayList<LatLng>()
        val draw = ArrayList<LatLng>()
        fun add(to: MutableList<LatLng>, pts: List<LatLng>) { for (p in pts) if (to.isEmpty() || to.last().distanceTo(p) > 0.05) to += p }
        legs.forEach { add(line, it.polyline); add(draw, it.drawPolyline ?: it.polyline) }
        if (line.size < 2) return null
        // Leg meters are line meters; the route keeps Google's stated scale.
        val lineM = legs.sumOf { it.distanceMeters }
        val k = if (lineM > 0.0 && google.distanceMeters > 0.0) google.distanceMeters / lineM else 1.0
        val legSteps = legs.map { ArrayList<Maneuver>() }
        var prevLeg = -1
        var spanAt = 0.0
        val spans = ArrayList<TrafficSpan>()
        for ((j, r) in legs.withIndex()) {
            r.trafficSpans.forEach { s -> spans += TrafficSpan(s.level, (s.startMeters + spanAt) * k, s.lengthMeters * k) }
            spanAt += r.distanceMeters
            val ms = r.maneuvers
            for ((i, m) in ms.withIndex()) {
                val dropDepart = j > 0 && i == 0
                val dropArrive = j < legs.lastIndex && i == ms.lastIndex
                if (!dropDepart && !dropArrive) {
                    legSteps[j] += m
                    prevLeg = j
                    continue
                }
                if (dropArrive) continue // 0 m and 0 s by construction (the stitch ends a leg there)
                // The departure at a stop: folded into the last kept step.
                val into = legSteps[prevLeg]
                val before = into.removeAt(into.lastIndex)
                val (road, ref) = before.roadAt(before.distanceMeters)
                val atStop = before.distanceMeters
                val renames = before.renames.toMutableList()
                if (!sameRoad(road, ref, m.road, m.ref) && (!m.road.isNullOrBlank() || !m.ref.isNullOrBlank())) {
                    renames += RoadRename(atStop, m.road, m.ref, m.refHeading)
                }
                renames += m.renames.map { it.copy(atMeters = atStop + it.atMeters) }
                into += before.copy(
                    distanceMeters = before.distanceMeters + m.distanceMeters,
                    durationSeconds = before.durationSeconds + m.durationSeconds,
                    renames = renames,
                )
            }
        }
        val routeLegs = legs.mapIndexed { j, r -> RouteLeg(r.distanceMeters * k, r.durationSeconds, r.durationInTrafficSeconds, legSteps[j]) }
        val traffic = if (legs.all { it.durationInTrafficSeconds != null }) legs.sumOf { it.durationInTrafficSeconds!! } else google.durationInTrafficSeconds
        return google.copy(
            polyline = line,
            drawPolyline = draw,
            legs = routeLegs,
            distanceMeters = lineM * k,
            durationSeconds = legs.sumOf { it.durationSeconds },
            durationInTrafficSeconds = traffic,
            trafficSpans = spans,
            legTimes = legs.map { LegTime(it.distanceMeters * k, it.durationSeconds, it.durationInTrafficSeconds) },
            provisional = false,
            abbreviatedSteps = false,
            source = RouteSource.GOOGLE_HYBRID,
            diverges = legs.flatMap { it.diverges }.distinct(),
            passLanes = legs.flatMap { it.passLanes }.distinct(),
            namesShort = legs.any { it.namesShort },
            lanesShort = legs.any { it.lanesShort },
            made = made,
            // Each leg's Latin names for its streets (GoogleLatinNames), an earlier leg's first.
            roadNamesLatin = legs.foldRight(google.roadNamesLatin) { r, acc -> acc + r.roadNamesLatin },
        )
    }

    private fun sameRoad(road: String?, ref: String?, road2: String?, ref2: String?): Boolean {
        fun key(s: String?) = s?.uppercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
        val sameName = !road.isNullOrBlank() && road.equals(road2, ignoreCase = true)
        val sameRef = key(ref) != null && key(ref) == key(ref2)
        return sameName || sameRef || (road.isNullOrBlank() && road2.isNullOrBlank() && key(ref) == key(ref2))
    }
}
