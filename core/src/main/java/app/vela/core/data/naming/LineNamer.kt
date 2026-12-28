package app.vela.core.data.naming

import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoadRename
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Turn-by-turn for a route whose LINE is right but whose steps are not (issue #478): Google's
 * keyless steps are abbreviated, and forcing the open router through points on Google's line adds
 * crossings and double-backs. Here the line is kept exactly, the turns come from its own bends and
 * each stretch takes the name of the map street it runs along ([NamedLine]s from the vector tiles).
 * Nothing is routed, so nothing can loop. What it cannot give is lane guidance: that lives on the
 * router's junctions, not in the tiles. An exit's number and signs come from Google's own exit at
 * the same place ([Route.exitSigns]), and a turn the tiles cannot name takes the street of Google's
 * own step at its corner ([Route.stepNames]).
 */
object LineNamer {
    private const val STEP_M = 8.0
    private const val HEADING_SPAN_M = 16.0 // each sample's heading is measured over +-16 m
    private const val TURN_WINDOW_M = 32.0 // a turn is the heading change across +-32 m
    private const val TURN_MIN_DEG = 35.0
    private const val TURN_SAME_NAME_DEG = 70.0 // a bend that keeps the name is only a turn past this
    private const val CURVE_RENAME_STRAIGHT_DEG = 25.0 // past a curve into a new name, the line holds this close to straight on
    private const val EVENT_GAP_M = 30.0
    private const val ALIGN_DEG = 35.0
    private const val SHORT_RUN_M = 40.0
    private const val LOOK_M = 400.0
    /** Highway classes: joined by an on-ramp, left by an exit. */
    private val FAST = setOf("motorway", "trunk")
    /** A sample is on a link road when a link running its way is within [LINK_OFF_M] and no
     *  named street is more than [LINK_TIE_M] nearer (a numbered link is in the names too). A
     *  run of such samples, gaps of [LINK_GAP] samples bridged, is a ramp when it is
     *  [RAMP_MIN_M] long and a highway is at one end; a shorter link is a slip lane at an
     *  at-grade junction. The roads at its ends are looked for within twice [LINK_LOOK_M]. */
    private const val LINK_OFF_M = 12.0
    private const val LINK_TIE_M = 1.0
    private const val LINK_LOOK_M = 64.0
    private const val LINK_GAP = 2
    private const val RAMP_MIN_M = 80.0
    /** A link's side is the side of the road it leaves that the line first moves [SIDE_MIN_M] off
     *  to, within twice [LINK_LOOK_M] of the link's start. The road's path past the start is
     *  carried on with its heading, and with its curve when that curve is steady (the same way in
     *  both [LINK_LOOK_M] halves before the start, each under [ROAD_CURVE_DEG], at the lesser
     *  rate). The heading change across the start reads a lane that peels off and runs on beside
     *  the highway as about 0 degrees, and a loop ramp that turns 270 degrees right as 90 left;
     *  where the loop ends, under or over the highway, is the far side. A line that stays within
     *  [SIDE_MIN_M] of the road's path takes its side from the heading change. */
    private const val SIDE_MIN_M = 3.0
    private const val ROAD_CURVE_DEG = 20.0
    /** A bend under this on a highway with no other road after it is a curve, and a link that
     *  merges onto a highway under this is a merge: both quiet (Organic Maps: one way out and
     *  under 50 degrees says nothing). */
    private const val CURVE_DEG = 50.0
    /** Two same-way turns this close onto the same street are one turn (OsmAnd: 50 m). */
    private const val SPLIT_TURN_M = 50.0
    /** One of Google's exits ([Route.exitSigns]) is the tiles' exit when its point is this close
     *  to the line and this close along it to where the line moves onto the link. */
    private const val SIGN_OFF_M = 20.0
    private const val SIGN_ALONG_M = 150.0
    private const val SIGN_LATE_M = 400.0
    /** One of Google's steps ([Route.stepNames]) is at a turn's corner when its point is this
     *  close to the turn, and a slight bend with none of them this close is a curve. */
    private const val STEP_NAME_M = 25.0
    private const val CURVE_STEP_M = 40.0
    /** A keep of Google's between two highways is said only this far from every other step of the
     *  tiles (dial `tileGoogleKeepClearM`). */
    const val GOOGLE_KEEP_CLEAR_M = 150.0
    /** The lenient matching distance in a car, for reading a bend loosely in strict mode. */
    private const val LOOSE_OFF_M = 30.0
    private val PLAIN = setOf("turn", "continue")
    private val ELEVATED_ROADS = setOf("motorway", "trunk", "primary", "secondary", "tertiary")
    /** `transportation_name` classes a car does not drive on. */
    private val NOT_DRIVEN = setOf("path", "rail", "transit", "aerialway", "pier", "raceway", "busway", "bus_guideway", "bridleway", "cycleway")
    /** Strict mode: a turn names its street only when the line stays on it this long after the
     *  turn, and a ramp or a rename only when the road it reaches runs this long. */
    // Vars, not consts, so the naming study (NamingStudyTest) can sweep them.
    internal var STRICT_RUN_M = 60.0
    internal var STRICT_FAR_RUN_M = 100.0
    /** Strict mode's own matching distance (the lenient one is 30 m driving). */
    internal var STRICT_MAX_OFF_M = 12.0
    /** Strict mode: two differently named streets this close in distance to a sample, both
     *  running its way, leave the sample unnamed. The farther one counts past
     *  [STRICT_MAX_OFF_M] too. */
    internal var AMBIGUOUS_M = 12.0
    /** Part of the line that must carry a name before the result is trusted. */
    const val MIN_NAMED_SHARE = 0.6
    /** Lower on foot: lanes and paths are often unnamed, and an unnamed stretch reads "Turn left"
     *  from the open router too (a Dhaka walk matched 59%). */
    const val MIN_NAMED_SHARE_WALK = 0.5
    /** Share of the last named line that matched a street, for the diagnostics line. */
    @Volatile var lastNamedShare = 0.0
    /** Desk hook (NamingStudyTest): one line per bend with what decided it. Never set in the app. */
    internal var onBend: ((String) -> Unit)? = null

    /**
     * [route] named from [lines], or null when too little of it lines up with a named street.
     * Google's keyless step LIST is not used: it is short, and its steps are placed by their
     * share of the trip, a kilometer off on a highway. Its exits are, at their own points.
     */
    /**
     * [strict] is for driving guidance stitched into a route (HybridRoute), where a wrong street
     * name is worse than none: "Turn right" sends nobody the wrong way, "Turn right onto Smith
     * Street" at John Street does. In strict mode the line is never refused for being thinly
     * named (its turns still come out, bare), a sample between two differently named streets
     * takes neither name, and a turn or a rename carries a name only when the line then stays on
     * that street for a real distance.
     */
    fun name(route: Route, lines: List<NamedLine>, mode: TravelMode, strict: Boolean = false): Route? {
        val poly = route.polyline
        if (poly.size < 2) return null
        val s = resample(poly)
        if (s.size < 3) return null
        val total = s.last().m
        val maxOff = if (strict) STRICT_MAX_OFF_M else if (mode == TravelMode.WALK) 25.0 else 30.0
        val (links, streets) = lines.partition { it.link }
        // On foot, a road flyover's name never labels the street underneath (issue #478, Dhaka).
        // In a car, a footpath, track bed or busway beside the road never names it.
        val usable = when (mode) {
            TravelMode.WALK -> streets.filterNot { it.bridge && it.cls in ELEVATED_ROADS }
            TravelMode.DRIVE -> streets.filterNot { it.cls in NOT_DRIVEN }
            else -> streets
        }
        val idx = SegIndex(usable)

        // 1. A name per sample: the nearest street within maxOff that runs the same way.
        val names = s.map { p -> idx.nearestAligned(p.pt, p.brg, maxOff, strict) }
        val named = names.count { it != null }.toDouble() / names.size
        lastNamedShare = named
        if (!strict && named < (if (mode == TravelMode.WALK) MIN_NAMED_SHARE_WALK else MIN_NAMED_SHARE)) return null

        // Samples on a link road, for telling a ramp from an at-grade turn onto a highway.
        val onLink = if (mode != TravelMode.DRIVE || links.isEmpty()) BooleanArray(s.size) else SegIndex(links).let { li ->
            BooleanArray(s.size) { k ->
                val d = li.alignedDist(s[k].pt, s[k].brg)
                // A link with a name or route number is in the names too, on the same line.
                d < LINK_OFF_M && d <= idx.alignedDist(s[k].pt, s[k].brg) + LINK_TIE_M
            }
        }

        // 2. Runs of one name; short runs (a cross street at a junction) and gaps absorbed.
        val runName = smoothRuns(s, names)

        // Strict: a name counts at sample k only when the same name holds for [minM] onward.
        fun solid(k: Int, minM: Double): NameRun? {
            val r = runName.getOrNull(k) ?: return null
            if (!strict) return r
            var j = k
            while (j + 1 < s.size && runName[j + 1]?.name == r.name) j++
            return if (s[j].m - s[k].m >= minM || j == s.lastIndex && s[j].m - s[k].m >= minM / 2) r else null
        }

        // 3. Turns: local peaks of the heading change across +-TURN_WINDOW_M.
        val w = (TURN_WINDOW_M / STEP_M).toInt().coerceAtLeast(1)
        val delta = DoubleArray(s.size) { i ->
            if (i < w || i + w >= s.size) 0.0 else RouteGeometry.bearingDelta(s[i - w].brg, s[i + w].brg)
        }
        val turns = ArrayList<Int>()
        for (i in s.indices) {
            val a = abs(delta[i])
            if (a < TURN_MIN_DEG) continue
            if ((i > 0 && abs(delta[i - 1]) > a) || (i + 1 < s.size && abs(delta[i + 1]) >= a)) continue
            if (turns.isNotEmpty() && s[i].m - s[turns.last()].m < EVENT_GAP_M) {
                if (a > abs(delta[turns.last()])) turns[turns.lastIndex] = i
                continue
            }
            turns += i
        }

        // 4. Events: a turn is announced when the name changes across it or it bends hard; a name
        // change with no turn is a rename folded into the step before (as the open router's are).
        // [onto] is the named road a link leads to, where a link made the step.
        data class Ev(val i: Int, val type: ManeuverType, val mod: String?, val road: String?, val osrm: String, val exitNo: String? = null, val dest: String? = null, val google: app.vela.core.model.StepName? = null, val onto: NameRun? = null, val googleKeep: Boolean = false)
        val events = ArrayList<Ev>()
        // The nearest named run within LOOK_M either side: a ramp or a link is unnamed in the
        // tiles, and the road it leads to is what the instruction should name.
        fun runAroundAt(i: Int, dir: Int): Int? {
            var k = (i + dir * w).coerceIn(0, s.lastIndex)
            while (k in s.indices && abs(s[k].m - s[i].m) <= LOOK_M) {
                if ((if (dir > 0) solid(k, STRICT_FAR_RUN_M) else runName[k]) != null) return k
                k += dir
            }
            return null
        }
        fun runAround(i: Int, dir: Int): NameRun? = runAroundAt(i, dir)?.let { runName[it] }
        val drive = mode == TravelMode.DRIVE
        val near = (LINK_LOOK_M / STEP_M).toInt()
        // The heading along the line, unwrapped: a loop that turns 270 degrees reads 270, not -90.
        val heading = DoubleArray(s.size).also { h -> for (k in 1 until s.size) h[k] = h[k - 1] + RouteGeometry.bearingDelta(s[k - 1].brg, s[k].brg) }
        // True when the line first moves off to the right of the road it is on at [from], before
        // [to] (see SIDE_MIN_M), false to the left, null when it stays on that road's path.
        fun sideAfter(from: Int, to: Int): Boolean? {
            val a = from.coerceIn(0, s.lastIndex); val b = to.coerceIn(a, s.lastIndex)
            if (b - a < 2) return null
            // The road's own curve, when it is steady: the same way in both halves of the 2 x near
            // before, at the lesser rate. A bend in one half only is the link peeling off early.
            val b1 = (a - near).coerceAtLeast(0); val b2 = (b1 - near).coerceAtLeast(0)
            fun rate(x: Int, y: Int) = if (y > x && abs(heading[y] - heading[x]) <= ROAD_CURVE_DEG) (heading[y] - heading[x]) / (s[y].m - s[x].m) else Double.NaN
            val r1 = rate(b1, a); val r2 = rate(b2, b1)
            val perM = if (r1 * r2 > 0.0) (if (abs(r1) < abs(r2)) r1 else r2) else 0.0
            var off = 0.0
            for (k in a + 1..b) {
                off += (s[k].m - s[k - 1].m) * sin(Math.toRadians(heading[k] - heading[a] - perM * (s[k].m - s[a].m)))
                if (abs(off) >= SIDE_MIN_M) return off > 0
            }
            return null
        }
        fun ramp(a: Double) = if (a > 0) ManeuverType.RAMP_RIGHT else ManeuverType.RAMP_LEFT
        fun linkEvent(i: Int, bend: Double, ls: LinkStretch): Ev {
            val right = sideAfter(ls.from - w, ls.from + 2 * near) ?: (bend > 0)
            val a = abs(bend).coerceAtLeast(1.0).let { if (right) it else -it }
            return when (ls.kind) {
                LinkKind.ON -> Ev(i, ramp(a), classify(a).second, ls.road, "on ramp", onto = ls.onto)
                LinkKind.OFF -> Ev(i, ramp(a), classify(a).second, ls.road, "off ramp", onto = ls.onto)
                LinkKind.STAY -> Ev(i, if (a > 0) ManeuverType.KEEP_RIGHT else ManeuverType.KEEP_LEFT, if (a > 0) "slight right" else "slight left", ls.road, "fork", onto = ls.onto)
            }
        }
        // The named road the line is on just past a link's end in [dir], skipping the link's own
        // name when it carries one.
        fun beside(k: Int, dir: Int): NameRun? {
            var m = k + dir
            while (m in s.indices && abs(m - k) <= 2 * near) {
                if (!onLink[m]) (if (dir > 0) solid(m, STRICT_RUN_M) else runName[m])?.let { return it }
                m += dir
            }
            return null
        }
        fun linkStretches(): List<LinkStretch> {
            val out = ArrayList<LinkStretch>()
            var k = 0
            while (k < s.size) {
                if (!onLink[k]) { k++; continue }
                var j = k; var g = k + 1
                while (g < s.size) { if (onLink[g]) { j = g; g++ } else if (g - j <= LINK_GAP) g++ else break }
                if (s[j].m - s[k].m >= RAMP_MIN_M) {
                    val from = beside(k, -1); val to = beside(j, 1)
                    val toFast = to?.cls in FAST
                    when {
                        // Off a highway and back onto it: a link between its express and local
                        // lanes, a keep rather than an exit.
                        from?.cls in FAST && to != null && to.name == from?.name -> out += LinkStretch(k, j, LinkKind.STAY, to.name, true, to)
                        from?.cls in FAST -> out += LinkStretch(k, j, LinkKind.OFF, to?.name, toFast, to)
                        toFast -> out += LinkStretch(k, j, LinkKind.ON, to?.name, true, to)
                    }
                }
                k = j + 1
            }
            return out
        }

        // Link roads that join or leave a highway, said once each, as a router that reads the
        // junctions says them: the exit where the line leaves the highway (bend or no bend), the
        // ramp where it leaves the street, nothing along the link or where it merges, and a plain
        // turn where it ends at a street.
        val stretches = if (drive) linkStretches() else emptyList()
        onBend?.let { cb -> stretches.forEach { cb("link ${it.kind} ${s[it.from].m.toInt()}..${s[it.to].m.toInt()} m to ${it.road} fast=${it.toFast}") } }
        // A bend belongs to a link when the line is on it within a turn window either side.
        fun stretchAt(i: Int) = stretches.firstOrNull { i + w >= it.from && i - w <= it.to }
        val announced = HashSet<LinkStretch>()
        // A bend at [i] that the line makes on the before-road's own line, then goes straight on
        // where that road ends and the next begins: the road curving, and a rename. Strict naming
        // leaves a junction's samples unsure and the runs give them to the road before, so the
        // name may change up to two turn windows past the peak. Null when it is one; otherwise
        // the first test it failed, for the desk hook. Every test that cannot be read (no tile
        // line, no heading) fails it, and the bend is said as before.
        var curveDrift = 0.0
        fun curveThenRename(i: Int, before: NameRun): String? {
            if (runName[i]?.name != before.name) return "not on the road before at the peak"
            var j = i + 1
            while (j < s.size && j <= i + 2 * w && runName[j]?.name == before.name) j++
            if (j >= s.size || j > i + 2 * w) return "no new name within two turn windows"
            val onwardRun = runName[j] ?: return "no name after"
            val onward = onwardRun.name
            // Streets only: a highway's own rules (links, forks, keeps) decide there.
            if (drive && (before.cls in FAST || onwardRun.cls in FAST || onLink[i] || onLink[j])) return "highway or link"
            // On the before-road's own line from the peak to within half a turn window of the
            // name change. A corner where that road runs straight on fails at the peak.
            var k = i; var last = Double.NaN
            while (k < j) { last = idx.alignedBearing(s[k].pt, s[k].brg, before.name, STRICT_MAX_OFF_M) ?: break; k++ }
            if (k == i || j - k > w / 2) return "off the road's own line"
            val x = s[k - 1].pt
            // Google says something here with a side: a turn, as it says.
            if (route.stepNames.any { g -> g.left != null && (g.at.distanceTo(s[i].pt) <= CURVE_STEP_M || g.at.distanceTo(x) <= CURVE_STEP_M) }) return "Google has a turn here"
            // No street meets the line on the curve itself: a junction there is a choice.
            for (c in (i - w / 2).coerceAtLeast(0)..i) idx.touching(s[c].pt, before.name, STRICT_MAX_OFF_M)?.let { return "a street meets the curve ($it, ${(s[i].m - s[c].m).toInt()} m before the peak)" }
            // Then straight on: every heading for two turn windows past the name change within
            // CURVE_RENAME_STRAIGHT_DEG of that road's last heading. A fork off a straight road
            // leaves at the whole bend, and a turn made of the road's curve and a second bend past
            // the rename (whose peaks can run together into one) is still that turn.
            val p = (j + w / 2).coerceAtMost(s.lastIndex)
            val ahead = s[p].brg
            if (j + 2 * w > s.lastIndex) return "the line ends"
            val drift = (j..j + 2 * w).maxOf { abs(RouteGeometry.bearingDelta(last, s[it].brg)) }
            if (drift >= CURVE_RENAME_STRAIGHT_DEG) return "does not go straight on (${drift.toInt()} deg)"
            curveDrift = drift
            // End to end: the before-road goes no farther (it runs on, forks or turns away there),
            // the next road comes from no farther back (a road the line joins, a roundabout), and
            // no other street runs beside the line just past that point or just before it.
            val q = (k - 1 - w / 2).coerceAtLeast(i)
            return when {
                idx.reaches(x, before.name, last) -> "the road before runs on"
                idx.reaches(x, before.name, last, except = last, fromDeg = 90.0, toDeg = 120.0) -> "the road before turns away"
                idx.reaches(x, onward, (ahead + 180.0) % 360.0, except = last) -> "the new road comes from behind"
                idx.besideOther(s[p].pt, ahead, onward, LOOSE_OFF_M) -> "a street beside, after"
                idx.besideOther(s[q].pt, s[q].brg, before.name, LOOSE_OFF_M) -> "a street beside, before"
                else -> null
            }
        }

        for (i in turns) {
            // Names come from right at the turn; the look-around only finds the highway a ramp joins
            // or leaves (an unnamed campus path must not borrow a street 300 m away).
            val before = runName.getOrNull((i - w).coerceAtLeast(0))
            val after = solid((i + w).coerceAtMost(s.lastIndex), STRICT_RUN_M)
            val beforeFar = runAround(i, -1)
            val afterFar = runAround(i, 1)
            val a = delta[i]
            val same = before != null && before.name == after?.name
            val ls = stretchAt(i)
            onBend?.invoke("bend ${s[i].m.toInt()} m ${a.toInt()} deg | before ${before?.name}/${before?.cls} after ${after?.name}/${after?.cls} | " +
                "far ${beforeFar?.name}/${beforeFar?.cls} -> ${afterFar?.name}/${afterFar?.cls} | link ${ls?.kind} ${ls?.let { "${s[it.from].m.toInt()}..${s[it.to].m.toInt()}" }}")
            if (ls != null) {
                // A bend onto the link (off it a turn window before) is where it is said; a bend
                // with the line on the link both sides is a curve of the ramp, and a bend off it
                // at the far end is a plain turn onto the street it meets.
                val atStart = ls !in announced && i - w < ls.from
                // A turn onto a named street that the link then leaves is that turn; the link is
                // said where the line moves onto it.
                val ontoStreet = after != null && after.cls !in FAST && after.name != ls.road
                if (atStart && !ontoStreet) {
                    announced += ls
                    events += linkEvent(i, a, ls)
                    continue
                }
                if (!atStart) {
                    // A merge onto a highway is quiet unless it bends like a turn (a ramp ending
                    // at a junction on an at-grade highway).
                    val atEnd = i + w > ls.to
                    if (!atEnd || abs(a) < (if (ls.toFast) CURVE_DEG else TURN_MIN_DEG)) continue
                    // A link onto a highway that ends in a turn is a turn lane: the turn is the step.
                    if (ls.kind == LinkKind.ON) announced += ls
                    val (type, mod) = classify(a)
                    events += Ev(i, type, mod, after?.name ?: ls.road, osrmFor(type))
                    continue
                }
            }
            if (same && abs(a) < TURN_SAME_NAME_DEG) continue
            // A bend on the before-road's own line that goes straight on into a new name is held
            // to the same-name rule: under TURN_SAME_NAME_DEG it is that road's curve, and the new
            // name a rename.
            if (before != null && abs(a) < TURN_SAME_NAME_DEG) {
                val why = curveThenRename(i, before)
                if (why == null) {
                    onBend?.invoke("  curve of ${before.name}, then a rename; nearest other street to the curve ${((i - w / 2).coerceAtLeast(0)..i).minOf { idx.otherDist(s[it].pt, before.name) }.toInt()} m")
                    onBend?.invoke("  straight on after: ${curveDrift.toInt()} deg at most")
                    continue
                }
                onBend?.invoke("  said as a turn: $why")
            }
            if (before == null && after == null && abs(a) < 45.0) continue
            val bIn = drive && beforeFar?.cls in FAST; val aIn = drive && afterFar?.cls in FAST
            // A bend in a highway that leads onto no other road is a curve.
            if (bIn && abs(a) < CURVE_DEG && (after == null || same)) continue
            val (type, mod) = classify(a)
            // A gentle split between two highways is a keep. A bend that keeps the name is a
            // "continue". A bend onto or off a highway with no link road there is an at-grade
            // junction and says "Turn left onto", as the open router does.
            events += when {
                bIn && aIn && abs(a) < 55.0 -> Ev(i, if (a > 0) ManeuverType.KEEP_RIGHT else ManeuverType.KEEP_LEFT, if (a > 0) "slight right" else "slight left", afterFar?.name, "fork")
                same -> Ev(i, type, mod, after?.name, "continue")
                else -> Ev(i, type, mod, after?.name, osrmFor(type))
            }
        }
        // A link with no bend where it starts (an exit that peels off gently) is said where the
        // line moves onto it, on the side it moves to.
        for (ls in stretches) {
            if (ls in announced || ls.from < w || ls.from + w > s.lastIndex) continue
            val a = RouteGeometry.bearingDelta(s[(ls.from - near).coerceAtLeast(0)].brg, s[(ls.from + near).coerceAtMost(s.lastIndex)].brg)
            events += linkEvent(ls.from, if (a == 0.0) 1.0 else a.coerceIn(-54.0, 54.0), ls)
        }
        // A split between two highways that the tiles draw with no link road and that bends too
        // little to be a turn (a freeway that hands over to another, a few degrees apart): Google's
        // keep or slight turn there, off onto another road, is said as a keep to Google's side,
        // where the tiles' highway changes its name or number across it and they have no step
        // within [NamingDials.tileGoogleKeepClearM]. Google's step vouches for it, so a plain
        // highway curve with a new name stays quiet. An exit of Google's at the same point is
        // said as that exit, below.
        val keepClearM = NamingDials.tileGoogleKeepClearM()
        if (drive && NamingDials.tileGoogleKeeps()) for (g in route.stepNames) {
            val left = g.left ?: continue
            if (g.stays || (g.kind != app.vela.core.model.StepKind.KEEP && g.kind != app.vela.core.model.StepKind.SLIGHT)) continue
            if (route.exitSigns.any { it.at.distanceTo(g.at) <= SIGN_OFF_M }) continue
            val k = s.indices.minByOrNull { s[it].pt.distanceTo(g.at) } ?: continue
            if (s[k].pt.distanceTo(g.at) > SIGN_OFF_M || k < w || k > s.lastIndex - w) continue
            if (events.any { abs(s[it.i].m - s[k].m) <= keepClearM }) continue
            val from = runAround(k, -1) ?: continue
            val onto = runAround(k, 1) ?: continue
            val how = when {
                from.cls !in FAST || onto.cls !in FAST -> "not highway to highway"
                from.name == onto.name && from.ref == onto.ref -> "the same road on"
                else -> null
            }
            onBend?.invoke("google keep ${s[k].m.toInt()} m ${from.name}/${from.ref} -> ${onto.name}/${onto.ref}: ${how ?: "said"}")
            if (how != null) continue
            events += Ev(k, if (left) ManeuverType.KEEP_LEFT else ManeuverType.KEEP_RIGHT, if (left) "slight left" else "slight right", onto.name, "fork", onto = onto, googleKeep = true)
        }
        events.sortBy { it.i }
        // A turn the tiles leave unnamed (strict mode wants the street to run on after the turn,
        // and the short middle of a grid jog does not) takes the street of Google's own step at the
        // same corner, when that step turns the same way. A slight bend left unnamed where Google
        // has no step and the tiles, read loosely, have the same street both sides is the road
        // curving, and is not said. Google's silence alone is not enough: its keyless list can
        // skip a real junction (a kilometer of "Head toward" from Trafalgar Square).
        val gs = if (drive) route.stepNames.filter { g -> s.any { it.pt.distanceTo(g.at) <= SIGN_OFF_M } } else emptyList()
        if (gs.isNotEmpty()) {
            val used = HashSet<app.vela.core.model.StepName>()
            fun loose(k: Int) = idx.nearestAligned(s[k.coerceIn(0, s.lastIndex)].pt, s[k.coerceIn(0, s.lastIndex)].brg, LOOSE_OFF_M)?.name
            var j = 0
            while (j < events.size) {
                val e = events[j]
                if (e.road != null || e.osrm !in PLAIN || e.exitNo != null || e.dest != null) { j++; continue }
                val p = s[e.i].pt
                val right = delta[e.i] > 0
                val g = gs.filter { it !in used && it.at.distanceTo(p) <= STEP_NAME_M && (it.left == null || it.left == !right) }
                    .minByOrNull { it.at.distanceTo(p) }
                val how = when {
                    g?.road != null -> { used += g; events[j] = e.copy(road = g.road, google = g); j++; "named ${g.road}" }
                    g == null && abs(delta[e.i]) < 55.0 && gs.none { it.at.distanceTo(p) <= CURVE_STEP_M } && loose(e.i - w) == loose(e.i + w) -> { events.removeAt(j); "curve, dropped" }
                    else -> { j++; "left bare" }
                }
                onBend?.invoke("google step ${s[e.i].m.toInt()} m ${delta[e.i].toInt()} deg: $how")
            }
        }

        // One turn read as two (a wide corner, a jog onto the same street): two plain turns the
        // same way within [SPLIT_TURN_M] whose second goes onto the street the first did are one
        // turn of their summed angle, as OsmAnd merges them. So are two where one took the street
        // of Google's step and Google has no other step at the other (Google's "Mace Blvd" and the
        // tiles' "Mace Boulevard" at one wide corner). Two bends that both keep the name are a
        // hairpin, not a U-turn, and stay as they are.
        fun oneCorner(e1: Ev, e2: Ev): Boolean {
            val g = e1.google ?: e2.google ?: return false
            val other = if (e1.google != null) e2 else e1
            return other.google == null && other.road != null && gs.none { it != g && it.at.distanceTo(s[other.i].pt) <= STEP_NAME_M }
        }
        var k = 0
        while (k + 1 < events.size) {
            val e1 = events[k]; val e2 = events[k + 1]
            val plain = e1.osrm in PLAIN && e2.osrm in PLAIN && (e1.osrm == "turn" || e2.osrm == "turn")
            val a1 = delta[e1.i]; val a2 = delta[e2.i]
            if (plain && a1 * a2 > 0 && s[e2.i].m - s[e1.i].m < SPLIT_TURN_M && e2.road != null && (e2.road == e1.road || oneCorner(e1, e2))) {
                val (type, mod) = classify((a1 + a2).coerceIn(-180.0, 180.0))
                events[k] = Ev(e1.i, type, mod, e2.road, osrmFor(type), google = e2.google)
                events.removeAt(k + 1)
            } else k++
        }
        // The tiles say where an exit is but not its number or signs; Google's exit at the same
        // place does, and which side it leaves on. Each of Google's exits goes to the tiles' exit
        // nearest it along the line. A tiles' exit found up to [SIGN_LATE_M] past it is the same
        // exit seen late (a long exit lane hugs the highway) and moves back to Google's point.
        // Where the tiles have no step near it at all, Google's exit is said as it is: the tiles
        // missed the link road, and an exit nobody says is the worse miss.
        if (drive && route.exitSigns.isNotEmpty()) {
            val placed = route.exitSigns.mapNotNull { sg ->
                val k = s.indices.minByOrNull { s[it].pt.distanceTo(sg.at) } ?: return@mapNotNull null
                if (s[k].pt.distanceTo(sg.at) <= SIGN_OFF_M) k to sg else null
            }.sortedBy { it.first }
            fun signed(e: Ev, sg: app.vela.core.model.ExitSign, at: Int): Ev {
                val right = sg.left?.not() ?: (e.type == ManeuverType.RAMP_RIGHT)
                val agrees = (e.type == ManeuverType.RAMP_RIGHT) == right
                return e.copy(
                    i = at, type = if (right) ManeuverType.RAMP_RIGHT else ManeuverType.RAMP_LEFT,
                    mod = if (agrees) e.mod else if (right) "slight right" else "slight left",
                    exitNo = sg.number, dest = sg.dest,
                )
            }
            val signedAt = HashSet<Int>()
            for ((k, sg) in placed) {
                val at = s[k].m
                val same = events.indices.filter { it !in signedAt && events[it].osrm == "off ramp" && abs(s[events[it].i].m - at) <= SIGN_ALONG_M }
                    .minByOrNull { abs(s[events[it].i].m - at) }
                val how = when {
                    same != null -> { events[same] = signed(events[same], sg, events[same].i); signedAt += same; "matched" }
                    events.any { abs(s[it.i].m - at) <= SIGN_ALONG_M } -> "left alone, a step is here"
                    // At an end of the line it may be the next piece's exit (a hybrid stretch is
                    // a piece of Google's line, and the open router's steps go on from its ends).
                    k < w || k > s.lastIndex - w -> "left alone, at an end of the line"
                    else -> {
                        val next = events.indices.firstOrNull { s[events[it].i].m > at }
                        if (next != null && next !in signedAt && events[next].osrm == "off ramp" && s[events[next].i].m - at <= SIGN_LATE_M) {
                            events[next] = signed(events[next], sg, k); signedAt += next; "moved back from ${s[events[next].i].m.toInt()} m"
                        } else {
                            val a = sg.left?.let { if (it) -1.0 else 1.0 }
                                ?: sideAfter(k - w, k + 2 * near)?.let { if (it) 1.0 else -1.0 }
                                ?: RouteGeometry.bearingDelta(s[(k - near).coerceAtLeast(0)].brg, s[(k + near).coerceAtMost(s.lastIndex)].brg).let { if (it == 0.0) 1.0 else it }
                            events += Ev(k, ramp(a), if (a > 0) "slight right" else "slight left", null, "off ramp", sg.number, sg.dest)
                            events.sortBy { it.i }
                            signedAt.clear(); events.indices.filterTo(signedAt) { events[it].exitNo != null || events[it].dest != null }
                            "added"
                        }
                    }
                }
                onBend?.invoke("google exit ${at.toInt()} m ${sg.number} -> ${sg.dest} left=${sg.left}: $how")
            }
        }

        // 5. Maneuvers, with the renames between them.
        val dur = route.durationSeconds.takeIf { it > 0 } ?: 0.0
        fun share(fromM: Double, toM: Double) = if (total > 0) dur * (toM - fromM) / total else 0.0
        val renameAt = ArrayList<Pair<Double, NameRun>>()
        for (i in 1 until s.size) {
            val r = runName[i] ?: continue
            val prev = runName[i - 1]
            // (A keep from Google's step says the new road: its own name change past the gore is
            // no rename.)
            if (prev != null && prev.name != r.name && solid(i, STRICT_FAR_RUN_M) != null && events.none { abs(s[it.i].m - s[i].m) < EVENT_GAP_M } &&
                events.none { it.googleKeep && it.road == r.name && s[i].m - s[it.i].m in 0.0..keepClearM }) {
                renameAt += s[i].m to r
            }
        }
        val out = ArrayList<Maneuver>()
        val starts = listOf(0.0) + events.map { s[it.i].m }
        val ends = events.map { s[it.i].m } + total
        fun renamesIn(a: Double, b: Double) = renameAt.filter { it.first > a && it.first < b }
            .map { RoadRename(it.first - a, it.second.name, it.second.ref) }
        val first = runName.firstOrNull { it != null }
        out += Maneuver(
            ManeuverType.DEPART, RouteGeometry.osrmPhrase("depart", null, app.vela.core.nav.instructionRoad(first?.name, first?.ref), null, null, null), s[0].pt,
            ends[0] - starts[0], share(starts[0], ends[0]), road = first?.name, ref = first?.ref,
            renames = renamesIn(starts[0], ends[0]),
            instructionNoRoad = RouteGeometry.osrmPhrase("depart", null, null, null, null, null),
        )
        for ((k, e) in events.withIndex()) {
            val a = starts[k + 1]; val b = ends[k + 1]
            val ahead = runName.getOrNull((e.i + w).coerceAtMost(s.lastIndex))
            val run = if (e.osrm in LINK_STEPS) {
                // An exit, a ramp or a keep takes the route number of the road at its link's far
                // end, else of the road a turn window on unless that is the road it leaves: an
                // exit lane runs beside its highway, and the highway's number was the exit's.
                val left = runName.getOrNull((e.i - w).coerceAtLeast(0))
                fun leaves(r: NameRun) = left != null && (r.name == left.name || (r.ref != null && r.ref == left.ref))
                e.onto ?: ahead?.takeUnless(::leaves) ?: e.road?.let { r -> runAround(e.i, 1)?.takeIf { it.name == r && !leaves(it) } }
            } else {
                // A street named from Google's step takes the tiles' route number only when the
                // tiles have the same street there.
                ahead?.takeUnless { e.google != null && it.name != e.road }
            }
            val said = app.vela.core.nav.instructionRoad(e.road, run?.ref)
            // A bend that keeps the name is a corner of the same road: "Turn left to stay on" it.
            val stayOn = if (e.osrm == "continue") RouteGeometry.cornerStayOn(e.mod, said) else null
            out += Maneuver(
                e.type,
                stayOn ?: RouteGeometry.osrmPhrase(e.osrm, e.mod, said, e.dest, e.exitNo, null),
                s[e.i].pt, b - a, share(a, b), road = e.road, ref = run?.ref,
                renames = renamesIn(a, b),
                instructionNoRoad = RouteGeometry.osrmPhrase(if (stayOn != null) "turn" else e.osrm, e.mod, null, e.dest, e.exitNo, null),
            )
        }
        out += Maneuver(ManeuverType.ARRIVE, RouteGeometry.osrmPhrase("arrive", null, null, null, null, null), poly.last(), 0.0, 0.0)
        val done = route.copy(
            // A keep or ramp onto the road the car is on says "stay on" it, as the routers' steps do.
            legs = listOf(RouteLeg(route.distanceMeters, route.durationSeconds, route.durationInTrafficSeconds, RouteGeometry.stayOnForks(out))),
            provisional = false,
            abbreviatedSteps = false,
            source = RouteSource.GOOGLE_LINE_NAMED,
        )
        // Google's steps sign a route number with its direction ("Turn left onto CA-1 N"); the
        // tiles have the number alone. A step on the same number takes the letter.
        // A street the tiles name in a script other than Latin takes Google's Latin name for a
        // reader who cannot read it (GoogleLatinNames).
        return if (drive) app.vela.core.nav.FirstCard.headed(GoogleLatinNames.add(HybridRoute.headRoute(done, route.stepNames), route), route) else done
    }

    private enum class LinkKind { ON, OFF, STAY }
    /** A link road the line runs on from sample [from] to [to], leaving a highway ([LinkKind.OFF])
     *  or joining one ([LinkKind.ON]), or leaving one and coming back to it ([LinkKind.STAY]).
     *  [road] is the road it leads to, [toFast] whether that is a highway. */
    private data class LinkStretch(val from: Int, val to: Int, val kind: LinkKind, val road: String?, val toFast: Boolean, val onto: NameRun? = null)

    /** The steps a link road or a highway split makes. */
    private val LINK_STEPS = setOf("off ramp", "on ramp", "fork")

    private fun osrmFor(t: ManeuverType) = when (t) {
        ManeuverType.UTURN -> "continue"
        else -> "turn"
    }

    internal fun classify(a: Double): Pair<ManeuverType, String> {
        val side = if (a > 0) "right" else "left"
        val r = a > 0
        return when {
            abs(a) >= 165.0 -> ManeuverType.UTURN to "uturn"
            abs(a) >= app.vela.core.data.RouteGeometry.SHARP_TURN_DEG -> (if (r) ManeuverType.SHARP_RIGHT else ManeuverType.SHARP_LEFT) to "sharp $side"
            abs(a) >= 55.0 -> (if (r) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT) to side
            else -> (if (r) ManeuverType.SLIGHT_RIGHT else ManeuverType.SLIGHT_LEFT) to "slight $side"
        }
    }

    data class NameRun(val name: String, val ref: String?, val cls: String?)

    /** A route number worth a shield. The tiles also carry heritage designations as refs ("US 40
     *  Historic" on a downtown street), which are not what any sign on the road says. */
    private fun shieldRef(ref: String?): String? = ref?.takeUnless { it.contains("historic", ignoreCase = true) }

    private fun smoothRuns(s: List<Sample>, names: List<NamedLine?>): List<NameRun?> {
        val raw = names.map { it?.let { l -> NameRun(l.name, shieldRef(l.ref), l.cls) } }.toMutableList()
        // Collapse runs shorter than SHORT_RUN_M into the longer neighbor (a cross street's name
        // picked up for a few samples at a junction, or a short gap).
        repeat(3) {
            var i = 0
            while (i < raw.size) {
                var j = i
                while (j + 1 < raw.size && raw[j + 1] == raw[i]) j++
                val len = s[j].m - s[i].m + STEP_M
                if (len < SHORT_RUN_M && (i > 0 || j < raw.lastIndex)) {
                    val left = if (i > 0) raw[i - 1] else null
                    val right = if (j < raw.lastIndex) raw[j + 1] else null
                    val fill = left ?: right
                    if (fill != null && fill != raw[i]) for (k in i..j) raw[k] = fill
                }
                i = j + 1
            }
        }
        return raw
    }

    data class Sample(val pt: LatLng, val m: Double, var brg: Double = 0.0)

    private fun resample(poly: List<LatLng>): List<Sample> {
        val out = ArrayList<Sample>()
        var acc = 0.0
        out += Sample(poly[0], 0.0)
        var next = STEP_M
        for ((a, b) in poly.zipWithNext()) {
            val d = a.dist(b)
            if (d <= 0.0) continue
            while (acc + d >= next) {
                val t = (next - acc) / d
                out += Sample(LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t), next)
                next += STEP_M
            }
            acc += d
        }
        if (acc - out.last().m > 1.0) out += Sample(poly.last(), acc)
        val span = (HEADING_SPAN_M / STEP_M).toInt().coerceAtLeast(1)
        for (i in out.indices) {
            val a = out[(i - span).coerceAtLeast(0)].pt
            val b = out[(i + span).coerceAtMost(out.lastIndex)].pt
            out[i].brg = a.bearing(b)
        }
        return out
    }

    /** Segments of the named lines, bucketed on a ~50 m grid for the nearest-aligned search. */
    private class SegIndex(lines: List<NamedLine>) {
        private data class Seg(val a: LatLng, val b: LatLng, val brg: Double, val line: NamedLine)
        private val cell = 50.0
        private val grid = HashMap<Long, MutableList<Seg>>()
        private val lat0 = lines.firstOrNull()?.points?.firstOrNull()?.lat ?: 0.0
        private val kx = 111_320.0 * cos(Math.toRadians(lat0))
        private fun key(gx: Int, gy: Int) = (gx.toLong() shl 32) xor (gy.toLong() and 0xffffffffL)
        init {
            for (l in lines) for ((a, b) in l.points.zipWithNext()) {
                val seg = Seg(a, b, a.bearing(b), l)
                val x0 = (minOf(a.lng, b.lng) * kx / cell).toInt(); val x1 = (maxOf(a.lng, b.lng) * kx / cell).toInt()
                val y0 = (minOf(a.lat, b.lat) * 111_320.0 / cell).toInt(); val y1 = (maxOf(a.lat, b.lat) * 111_320.0 / cell).toInt()
                if ((x1 - x0 + 1).toLong() * (y1 - y0 + 1) > 400) continue
                for (gx in x0..x1) for (gy in y0..y1) grid.getOrPut(key(gx, gy)) { ArrayList() } += seg
            }
        }
        fun nearestAligned(p: LatLng, brg: Double, maxOff: Double, strict: Boolean = false): NamedLine? {
            val gx = (p.lng * kx / cell).toInt(); val gy = (p.lat * 111_320.0 / cell).toInt()
            // The nearest street, and the nearest with ANOTHER name running the same way (a frontage
            // road beside a highway, the next street of a tight grid): close enough, and the sample
            // is unsure. Both are taken over every segment and maxOff is applied last, so a street
            // past maxOff still counts as the other one whatever order the segments come in.
            var best: NamedLine? = null; var bestD = Double.MAX_VALUE
            var otherD = Double.MAX_VALUE
            for (dx in -1..1) for (dy in -1..1) for (seg in grid[key(gx + dx, gy + dy)].orEmpty()) {
                val diff = abs(RouteGeometry.bearingDelta(brg, seg.brg)).let { if (it > 90.0) 180.0 - it else it }
                if (diff > ALIGN_DEG) continue
                val d = segDist(p, seg.a, seg.b)
                if (d < bestD) {
                    if (best != null && best.name != seg.line.name) otherD = minOf(otherD, bestD)
                    bestD = d; best = seg.line
                } else if (best != null && seg.line.name != best.name) otherD = minOf(otherD, d)
            }
            if (bestD >= maxOff) return null
            if (strict && otherD - bestD < AMBIGUOUS_M) return null
            return best
        }
        /** Meters to the nearest line running [brg]'s way near [p], or infinity past one cell. */
        fun alignedDist(p: LatLng, brg: Double): Double {
            val gx = (p.lng * kx / cell).toInt(); val gy = (p.lat * 111_320.0 / cell).toInt()
            var bestD = Double.POSITIVE_INFINITY
            for (dx in -1..1) for (dy in -1..1) for (seg in grid[key(gx + dx, gy + dy)].orEmpty()) {
                val diff = abs(RouteGeometry.bearingDelta(brg, seg.brg)).let { if (it > 90.0) 180.0 - it else it }
                if (diff <= ALIGN_DEG) bestD = minOf(bestD, segDist(p, seg.a, seg.b))
            }
            return bestD
        }
        /** The heading of the street named [name] at [p], turned to [brg]'s way: its nearest
         *  segment within [maxOff] running within ALIGN_DEG of [brg], or null when it has none. */
        fun alignedBearing(p: LatLng, brg: Double, name: String, maxOff: Double): Double? {
            val gx = (p.lng * kx / cell).toInt(); val gy = (p.lat * 111_320.0 / cell).toInt()
            var bestD = maxOff; var best: Double? = null
            for (dx in -1..1) for (dy in -1..1) for (seg in grid[key(gx + dx, gy + dy)].orEmpty()) {
                if (seg.line.name != name) continue
                val diff = abs(RouteGeometry.bearingDelta(brg, seg.brg))
                if ((if (diff > 90.0) 180.0 - diff else diff) > ALIGN_DEG) continue
                val d = segDist(p, seg.a, seg.b)
                if (d < bestD) { bestD = d; best = if (diff > 90.0) (seg.brg + 180.0) % 360.0 else seg.brg }
            }
            return best
        }
        /** Meters from [p] to the nearest street not named [except], any way, within a grid cell. */
        fun otherDist(p: LatLng, except: String): Double {
            val gx = (p.lng * kx / cell).toInt(); val gy = (p.lat * 111_320.0 / cell).toInt()
            var d = Double.POSITIVE_INFINITY
            for (dx in -1..1) for (dy in -1..1) for (seg in grid[key(gx + dx, gy + dy)].orEmpty())
                if (seg.line.name != except) d = minOf(d, segDist(p, seg.a, seg.b))
            return d
        }
        /** The name of a street not named [except] within [maxOff] of [p], any way, or null. */
        fun touching(p: LatLng, except: String, maxOff: Double): String? {
            val gx = (p.lng * kx / cell).toInt(); val gy = (p.lat * 111_320.0 / cell).toInt()
            for (dx in -1..1) for (dy in -1..1) for (seg in grid[key(gx + dx, gy + dy)].orEmpty())
                if (seg.line.name != except && segDist(p, seg.a, seg.b) < maxOff) return seg.line.name
            return null
        }
        /** True when a street not named [except] runs [brg]'s way beside [p]: within [maxOff] and
         *  ALIGN_DEG, with [p] abreast of one of its segments rather than past either end. */
        fun besideOther(p: LatLng, brg: Double, except: String, maxOff: Double): Boolean {
            val gx = (p.lng * kx / cell).toInt(); val gy = (p.lat * 111_320.0 / cell).toInt()
            for (dx in -1..1) for (dy in -1..1) for (seg in grid[key(gx + dx, gy + dy)].orEmpty()) {
                if (seg.line.name == except) continue
                val diff = abs(RouteGeometry.bearingDelta(brg, seg.brg)).let { if (it > 90.0) 180.0 - it else it }
                if (diff > ALIGN_DEG) continue
                val t = segT(p, seg.a, seg.b)
                if (t > 0.0 && t < 1.0 && segDist(p, seg.a, seg.b) < maxOff) return true
            }
            return false
        }
        /** True when a street named [name] has part of its line [HEADING_SPAN_M] to [TURN_WINDOW_M]
         *  from [x] at [fromDeg] up to [toDeg] off [toward] (by default the side [toward] points
         *  to), leaving out segments that run [except]'s way (within ALIGN_DEG: the other
         *  carriageway of a divided road). */
        fun reaches(x: LatLng, name: String, toward: Double, except: Double? = null, fromDeg: Double = 0.0, toDeg: Double = 90.0): Boolean {
            val gx = (x.lng * kx / cell).toInt(); val gy = (x.lat * 111_320.0 / cell).toInt()
            val ox = x.lng * kx; val oy = x.lat * 111_320.0
            for (dx in -1..1) for (dy in -1..1) for (seg in grid[key(gx + dx, gy + dy)].orEmpty()) {
                if (seg.line.name != name) continue
                if (except != null && abs(RouteGeometry.bearingDelta(except, seg.brg)).let { if (it > 90.0) 180.0 - it else it } <= ALIGN_DEG) continue
                val ax = seg.a.lng * kx - ox; val ay = seg.a.lat * 111_320.0 - oy
                val bx = seg.b.lng * kx - ox; val by = seg.b.lat * 111_320.0 - oy
                val n = (hypot(bx - ax, by - ay) / 2.0).toInt().coerceAtLeast(1)
                for (m in 0..n) {
                    val px = ax + (bx - ax) * m / n; val py = ay + (by - ay) * m / n
                    val d = hypot(px, py)
                    if (d < HEADING_SPAN_M || d > TURN_WINDOW_M) continue
                    val brg = (Math.toDegrees(atan2(px, py)) + 360.0) % 360.0
                    if (abs(RouteGeometry.bearingDelta(toward, brg)).let { it >= fromDeg && it < toDeg }) return true
                }
            }
            return false
        }
        private fun segDist(p: LatLng, a: LatLng, b: LatLng): Double {
            val ax = a.lng * kx; val ay = a.lat * 111_320.0
            val bx = b.lng * kx - ax; val by = b.lat * 111_320.0 - ay
            val px = p.lng * kx - ax; val py = p.lat * 111_320.0 - ay
            val l = bx * bx + by * by
            val t = if (l == 0.0) 0.0 else ((px * bx + py * by) / l).coerceIn(0.0, 1.0)
            return hypot(px - t * bx, py - t * by)
        }
        /** Where [p]'s foot falls along the segment, 0 at [a] and 1 at [b], not clamped. */
        private fun segT(p: LatLng, a: LatLng, b: LatLng): Double {
            val ax = a.lng * kx; val ay = a.lat * 111_320.0
            val bx = b.lng * kx - ax; val by = b.lat * 111_320.0 - ay
            val px = p.lng * kx - ax; val py = p.lat * 111_320.0 - ay
            val l = bx * bx + by * by
            return if (l == 0.0) 0.0 else (px * bx + py * by) / l
        }
    }
}

private fun LatLng.dist(o: LatLng): Double {
    val dy = (lat - o.lat) * 111_320.0
    val dx = (lng - o.lng) * 111_320.0 * cos(Math.toRadians(lat))
    return hypot(dx, dy)
}

private fun LatLng.bearing(o: LatLng): Double {
    val dy = o.lat - lat
    val dx = (o.lng - lng) * cos(Math.toRadians(lat))
    return (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
}
