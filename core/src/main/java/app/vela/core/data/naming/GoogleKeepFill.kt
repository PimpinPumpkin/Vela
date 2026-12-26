package app.vela.core.data.naming

import app.vela.core.data.RouteGeometry
import app.vela.core.model.Lane
import app.vela.core.model.LaneSide
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.nav.RouteProjection
import kotlin.math.abs

/**
 * A keep or slight turn of Google's off onto another road that a route built on Google's line
 * still has no step for ([HybridRoute.googleStepsWithout], a keep) becomes a keep step. Where the
 * map draws the lanes that leave at a freeway split as ramps off a main line that runs straight
 * on, neither the open router nor the map match has a step there, and the driver got no line and
 * no lanes where Google says "Keep left".
 *
 * The keep goes in at Google's point on the line, as KEEP_LEFT or KEEP_RIGHT by Google's side. The
 * step whose leg spans the point is cut there. A straight-on step (CONTINUE or STRAIGHT) that
 * starts from [SNAP_M] before the point to [NamingDials.googleKeepFillAheadM] after it is moved to
 * the point and becomes the keep instead, with its road and lanes. Nothing goes in where any other
 * step starts within [SNAP_M] of the point. The keep enters the road the route is on
 * [NamingDials.googleKeepFillAheadM] past the point (a name change in between is the keep's road,
 * no rename), else the road Google's words name. It is worded as the tile namer words Google's
 * keeps: "Keep left onto US 50", or "Keep left to stay on I 80" where that is the road the car is
 * on ([RouteGeometry.stayOnForks]). Its lanes are the open router's at that junction: the
 * straight-on step's own, else those of the junction its route passes straight through nearest
 * the point within [NamingDials.googleKeepFillLaneM] along the line ([Route.passLanes]), when the
 * lanes they light are a block at the keep's side. Switch `googleKeepFill`.
 */
object GoogleKeepFill {
    /** A step this close to Google's point is at the same junction. The stitch's own "one
     *  junction" distance. */
    const val SNAP_M = 30.0
    /** Past Google's point (the gore) this far, a name change or a straight-on step belongs to the
     *  keep: the tile namer's `GOOGLE_KEEP_CLEAR_M`. Dial `googleKeepFillAheadM`. */
    const val AHEAD_M = 150.0
    /** The open router's junction this far from Google's point along the line gives the keep its
     *  lanes. Dial `googleKeepFillLaneM`. */
    const val LANE_M = 200.0
    /** A junction farther than this from the line is not on it (a hybrid's open route can go
     *  another way): `NavEngine.DIVERGE_ON_LINE_M`. */
    private const val ON_LINE_M = 15.0

    private val STRAIGHT_ON = setOf(ManeuverType.CONTINUE, ManeuverType.STRAIGHT)

    /** A route with its missing keeps put in, and how many went in. */
    data class Filled(val route: Route, val added: Int)

    /** [route], built on [google]'s line with its steps tiling that line in one leg, with each of
     *  Google's keeps it has no step for put in. The same route when none goes in or the switch is
     *  off. */
    fun fill(route: Route, google: Route): Filled {
        if (!NamingDials.googleKeepFill() || route.legs.size != 1 || route.polyline.size < 2) return Filled(route, 0)
        var ms = route.legs[0].maneuvers
        if (ms.size < 2) return Filled(route, 0)
        val line = route.polyline
        val wanted = HybridRoute.googleStepsWithout(stepsAt(ms), line, google.exitSigns, google.stepNames).filter { it.keep && it.left != null }
        if (wanted.isEmpty()) return Filled(route, 0)
        val cum = RouteProjection.cumulative(line)
        val grid = RouteGeometry.SegmentGrid(line, cum)
        val passes = route.passLanes.mapNotNull { j -> grid.along(j.at, ON_LINE_M)?.let { it to j.lanes } }
        val aheadM = NamingDials.googleKeepFillAheadM()
        val laneM = NamingDials.googleKeepFillLaneM()
        var added = 0
        // From the last, so a keep put in never moves the place of one still to come.
        for (g in wanted.sortedByDescending { it.atM }) {
            ms = keepAt(ms, g, line, cum, passes, aheadM, laneM) ?: continue
            added++
        }
        if (added == 0) return Filled(route, 0)
        // A keep with lanes can narrow the lanes of a fork just before it.
        val out = RouteGeometry.lanesToNextFork(ms)
        return Filled(route.copy(legs = listOf(route.legs[0].copy(maneuvers = out))), added)
    }

    /** Each step's place along the line (the sum of the steps before it), for
     *  [HybridRoute.googleStepsWithout]. */
    private fun stepsAt(ms: List<Maneuver>): List<HybridRoute.StepAt> {
        var at = 0.0
        return ms.map { m -> HybridRoute.StepAt(at, m.type, app.vela.core.nav.ExitLabel.of(m.instruction)).also { at += m.distanceMeters } }
    }

    /** [ms] with Google's keep [g] put in, or null when it cannot go in ([fill]). */
    private fun keepAt(
        ms: List<Maneuver>, g: HybridRoute.GoogleStep, line: List<LatLng>, cum: DoubleArray,
        passes: List<Pair<Double, List<Lane>>>, aheadM: Double, laneM: Double,
    ): List<Maneuver>? {
        val left = g.left ?: return null
        val p = g.atM
        val starts = DoubleArray(ms.size)
        var acc = 0.0
        for (i in ms.indices) { starts[i] = acc; acc += ms[i].distanceMeters }
        // The step whose leg the point is on; never the arrival.
        val k = ms.indices.lastOrNull { starts[it] <= p } ?: return null
        if (k >= ms.lastIndex || k < 0) return null
        // A straight-on step at the junction: the one the point is on, starting just before it, or
        // the next one, starting a little after it.
        val j = when {
            k > 0 && ms[k].type in STRAIGHT_ON && p - starts[k] <= SNAP_M -> k
            k + 1 < ms.lastIndex && ms[k + 1].type in STRAIGHT_ON && starts[k + 1] - p <= aheadM -> k + 1
            else -> -1
        }
        if (ms.indices.any { it != j && abs(starts[it] - p) <= SNAP_M }) return null
        val out = ms.toMutableList()
        val prev: Maneuver
        val base: Maneuver
        val baseLen: Double
        val baseDur: Double
        val name: String?
        val ref: String?
        val letter: String?
        val renames: List<RoadRename>
        if (j >= 0) {
            // Moved to the point: the step before it ends there, and it starts there.
            val st = ms[j]
            val d = starts[j] - p // > 0: it starts after the point; <= 0: before
            val before = ms[j - 1]
            val beforeLen = p - starts[j - 1]
            val perM = if (before.distanceMeters > 0.0) before.durationSeconds / before.distanceMeters else 0.0
            val stPerM = if (st.distanceMeters > 0.0) st.durationSeconds / st.distanceMeters else 0.0
            prev = before.copy(
                distanceMeters = beforeLen,
                durationSeconds = if (d > 0) perM * beforeLen else before.durationSeconds - stPerM * d,
                // A name change between the point and the straight-on step is the keep's road.
                renames = before.renames.filter { it.atMeters < beforeLen },
            )
            base = st
            baseLen = st.distanceMeters + d
            baseDur = if (d > 0) st.durationSeconds + perM * d else st.durationSeconds + stPerM * d
            name = st.road; ref = st.ref; letter = st.refHeading
            renames = st.renames.map { it.copy(atMeters = it.atMeters + d) }.filter { it.atMeters > 0.0 && it.atMeters < baseLen }
            out[j - 1] = prev
        } else {
            // Cut at the point.
            val m = ms[k]
            val o = p - starts[k]
            val len = m.distanceMeters
            val ahead = minOf(o + aheadM, len)
            val (n, r) = m.roadAt(ahead)
            prev = m.copy(
                distanceMeters = o,
                durationSeconds = if (len > 0.0) m.durationSeconds * o / len else 0.0,
                renames = m.renames.filter { it.atMeters < o },
            )
            base = m
            baseLen = len - o
            baseDur = m.durationSeconds - prev.durationSeconds
            name = n; ref = r
            letter = m.renames.lastOrNull { it.atMeters <= ahead && it.refHeading != null && sameRoute(it.ref, r) }?.refHeading
                ?: m.refHeading?.takeIf { sameRoute(m.ref, r) }
            renames = m.renames.filter { it.atMeters > ahead }.map { it.copy(atMeters = it.atMeters - o) }
            out[k] = prev
        }
        val side = if (left) "slight left" else "slight right"
        val googleRoad = g.road?.takeIf { it.isNotBlank() }
        val said = app.vela.core.nav.instructionRoad(name, ref) ?: googleRoad
        fun fits(ls: List<Lane>) = ls.size >= 2 && app.vela.core.model.laneGuidance(ls)?.side == (if (left) LaneSide.LEFT else LaneSide.RIGHT)
        val lanes = base.lanes.takeIf { j >= 0 && fits(it) }
            ?: passes.filter { (at, ls) -> abs(at - p) <= laneM && fits(ls) }.minByOrNull { abs(it.first - p) }?.second
            ?: emptyList()
        val keep0 = (if (j >= 0) base else Maneuver(base.type, base.instruction, base.location, 0.0, 0.0)).copy(
            type = if (left) ManeuverType.KEEP_LEFT else ManeuverType.KEEP_RIGHT,
            instruction = RouteGeometry.osrmPhrase("fork", side, said, null, null, null),
            instructionNoRoad = RouteGeometry.osrmPhrase("fork", side, null, null, null, null),
            location = RouteProjection.pointAt(line, cum, p),
            distanceMeters = baseLen.coerceAtLeast(0.0),
            durationSeconds = baseDur.coerceAtLeast(0.0),
            road = name ?: if (ref.isNullOrBlank()) googleRoad else null,
            ref = ref,
            refHeading = letter,
            lanes = lanes,
            renames = renames,
        )
        // "Keep left to stay on" the road the car is on, as every other keep says it.
        val keep = RouteGeometry.stayOnForks(listOf(prev, keep0))[1]
        if (j >= 0) out[j] = keep else out.add(k + 1, keep)
        return out
    }

    private fun sameRoute(a: String?, b: String?): Boolean {
        fun key(s: String?) = s?.uppercase()?.filter { it.isLetterOrDigit() }?.takeIf { it.isNotEmpty() }
        return key(a) != null && key(a) == key(b)
    }
}
