package app.vela.core.nav

import app.vela.core.data.PaintedRoads
import app.vela.core.gtiles.GTileKey
import app.vela.core.model.Lane
import app.vela.core.model.LaneSource
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sign

/**
 * Lane rows for the plain turns the open router left bare. Google's app draws a lane row at many junctions where the open router (OSRM `intersections[0].lanes`)
 * has none. Three sources, each filling only a turn that has no lanes yet; B also takes the place of a C row, the poorer one:
 *
 *  A. OpenStreetMap `turn:lanes` on the turn's APPROACH: the last [APPROACH_M] of the route line before it is matched to a way (within [MATCH_M], heading within
 *     [MATCH_DEG]); the way nearest the junction is taken, and its turn lanes count only when that way ENDS at the junction. Usable lanes are the ones whose turn
 *     set holds the turn's direction ("through;right" serves both; "none" or empty is through, and a turn no lane marks may take the unmarked lane on its own edge,
 *     as the open router does).
 *  B. The arrows and the width of the street in Google's own picture ([LanePaint]), where OpenStreetMap tags no turn lanes: the lanes with the turn's arrow are lit,
 *     or the curb lane when the turn goes there and it carries no arrow. In central Davis 57 street ends have a painted turn lane and OpenStreetMap tags 13 of them.
 *  C. The OpenStreetMap lane COUNT alone, for a turn toward the curb side off a road that goes on past the junction: the curb lane goes straight or turns, the others
 *     go straight.
 *
 * B and C are drawn and never spoken ([app.vela.core.nav.NavEngine.spokenLanes]). Nothing is invented: every lane traces to a tag, a count or the paint, and
 * [Maneuver.laneSource] records which ([logLines], the `VelaLanes` log line).
 */
object LaneSources {
    const val APPROACH_M = 60.0
    const val MATCH_M = 12.0
    const val MATCH_DEG = 25.0
    /** How far the approach way's end may sit from the maneuver point and still be "at the junction". */
    const val END_AT_M = 30.0
    /** A road goes on past a junction when a way leaves it within this of the approach's heading. */
    const val THROUGH_DEG = 30.0

    /** The approach way matched to a maneuver: its tags, the travel direction along it, whether it
     *  ends at the junction, whether another way carries the road straight on from there, and whether a road leaves the junction
     *  straight on ([through]) and to the curb side ([curbRoad]), whichever way they belong to. */
    data class Approach(
        val tags: Map<String, String>, val forward: Boolean, val endsAtJunction: Boolean, val goesOn: Boolean = false,
        val through: Boolean = goesOn, val curbRoad: Boolean = false,
    )

    /** Whether a row is looked for at [m]: a plain turn with no lanes yet, or with the ones a count alone gave. */
    internal fun wants(m: Maneuver): Boolean = (m.lanes.isEmpty() || m.laneSource == LaneSource.OSM_COUNT) && abs(target(m) ?: 0) in 2..3

    /** The driver's heading into the turn [atM] along the line. */
    internal fun headingInto(poly: List<LatLng>, cum: DoubleArray, atM: Double): Double =
        RouteProjection.pointAt(poly, cum, (atM - 25.0).coerceAtLeast(0.0)).bearingTo(RouteProjection.pointAt(poly, cum, (atM - 5.0).coerceAtLeast(0.1)))

    /** [route] with the sources applied to every step that has no lanes. Unchanged without ways. [tile]: Google's street tiles on the phone (source B).
     *  [keepsLeft]: the side traffic keeps, unless a roundabout of the route says it. */
    fun fill(route: Route, ways: List<PaintedRoads.Way>, keepsLeft: Boolean = false, tile: (GTileKey) -> ByteArray? = { null }): Route {
        if (ways.isEmpty() || route.polyline.size < 2) return route
        val poly = route.polyline
        val cum = RouteProjection.cumulative(poly)
        val left = route.maneuvers.firstNotNullOfOrNull { it.roundabout }?.clockwise ?: keepsLeft
        var at = 0.0
        var prevAt = 0.0
        val legs = route.legs.map { leg ->
            leg.copy(maneuvers = leg.maneuvers.map { m ->
                val here = alongOf(poly, cum, m.location, at)
                at += m.distanceMeters
                val out = if (!wants(m)) m
                    else forStep(m, approach(poly, cum, here, here - prevAt, m.location, ways, left), left, bend(poly, cum, here)) {
                        LanePaint.of(RouteProjection.pointAt(poly, cum, here), headingInto(poly, cum, here), left, tile)
                    } ?: m
                prevAt = here
                out
            })
        }
        return route.copy(legs = legs)
    }

    /** Lanes for one bare step from its approach (A, then B, C), or null. */
    internal fun forStep(m: Maneuver, ap: Approach?, keepsLeft: Boolean, bendDeg: Double = 90.0, paint: () -> LanePaint? = { null }): Maneuver? {
        // Only the way that ENDS at the junction describes it: a way running on past it (a mainline past
        // its exit) holds turn lanes and a count for somewhere else.
        if (ap == null) return null
        if (!ap.endsAtJunction) return painted(m, ap, keepsLeft, bendDeg, paint)
        turnsOf(ap)?.let { t ->
            val tg = target(m)
            usable(t, tg)?.let { mask ->
                // An unmarked lane that serves a turn draws the turn too, as the open router draws it.
                val turn = tg != null && abs(tg) >= 2
                return m.copy(lanes = t.indices.map { i ->
                    Lane(if (turn && mask[i] && t[i].all { it == "none" }) listOf("straight", arrowOf(m)) else t[i], mask[i])
                }, laneSource = LaneSource.OSM_TAGS)
            }
        }
        painted(m, ap, keepsLeft, bendDeg, paint)?.let { return it }
        val n = countOf(ap) ?: return null
        return if (bendDeg >= CURB_TURN_DEG) curbTurn(m, ap, keepsLeft, n) else null
    }

    /** How far the line turns at [atM], degrees, from 30 m before to 30 m after. */
    internal fun bend(poly: List<LatLng>, cum: DoubleArray, atM: Double): Double {
        fun p(d: Double) = RouteProjection.pointAt(poly, cum, (atM + d).coerceIn(0.0, cum.last()))
        return angle(p(-30.0).bearingTo(p(-5.0)), p(5.0).bearingTo(p(30.0)))
    }

    /** A slight turn is no curb-lane turn: at Miyamasuzaka-ue in Tokyo ("slight left") Google lights the RIGHT of two lanes. */
    private const val CURB_TURN_DEG = 60.0

    /** Source C: [n] untagged lanes and a turn toward the curb, off a road that goes on. */
    private fun curbTurn(m: Maneuver, ap: Approach, keepsLeft: Boolean, n: Int): Maneuver? {
        if (n < 2 || !ap.goesOn || turnsOf(ap) != null || (m.type != ManeuverType.TURN_LEFT && m.type != ManeuverType.TURN_RIGHT)) return null
        if ((m.type == ManeuverType.TURN_LEFT) != keepsLeft) return null
        val curb = if (keepsLeft) 0 else n - 1
        return m.copy(lanes = List(n) { Lane(if (it == curb) listOf("straight", arrowOf(m)) else listOf("straight"), it == curb) }, laneSource = LaneSource.OSM_COUNT)
    }

    /** Source B. Turn lanes tagged in OSM are left to source A even where they do not serve the turn. */
    private fun painted(m: Maneuver, ap: Approach, keepsLeft: Boolean, bendDeg: Double, paint: () -> LanePaint?): Maneuver? {
        val turn = target(m) ?: return null
        if (abs(turn) !in 2..3 || bendDeg < CURB_TURN_DEG || (ap.endsAtJunction && turnsOf(ap) != null)) return null
        val curb = if (keepsLeft) "left" else "right"
        val want = if (turn > 0) "right" else "left"
        val row = paint()?.lanes(curb, onewayOf(ap.tags) != 0, if (ap.endsAtJunction) countOf(ap) else null) ?: return null
        val lit = if (want in row) row.map { it == want } else if (want == curb && row.last() == null) row.indices.map { it == row.lastIndex } else return null
        // Where the road ends, one lane without an arrow can only go to the curb side; of several nothing is known.
        if (!ap.through && null in row && (!ap.curbRoad || row.count { it == null } > 1)) return null
        val lanes = row.mapIndexed { i, arrow ->
            Lane(when {
                arrow != null -> listOf(arrow)
                !ap.through -> listOf(curb)
                i == row.lastIndex && (ap.curbRoad || lit[i]) -> listOf("straight", curb)
                else -> listOf("straight")
            }, lit[i])
        }.let { if (curb == "left") it.reversed() else it }
        // Google's own words about the lanes win over a picture that says otherwise.
        if (m.laneHint != null && hintMask(m.laneHint, lanes.size)?.let { it != lanes.map(Lane::valid) } == true) return null
        return m.copy(lanes = lanes, laneSource = LaneSource.GOOGLE_PAINT)
    }

    // ---------------------------------------------------------------- approach matching

    /** The way under the last [APPROACH_M] of [poly] before [atM] (at most [backM] back: the previous
     *  maneuver's leg is another road), nearest the junction first. */
    internal fun approach(poly: List<LatLng>, cum: DoubleArray, atM: Double, backM: Double, junction: LatLng, ways: List<PaintedRoads.Way>, keepsLeft: Boolean = false): Approach? {
        var d = 5.0
        val limit = minOf(APPROACH_M, backM)
        while (d <= limit) {
            val p = RouteProjection.pointAt(poly, cum, atM - d)
            val h = RouteProjection.pointAt(poly, cum, atM - d - 4.0).bearingTo(RouteProjection.pointAt(poly, cum, atM - d + 4.0))
            var best: Approach? = null; var bestD = MATCH_M; var bestEnd = junction
            for (w in ways) {
                if (w.points.size < 2) continue
                val oneway = onewayOf(w.tags)
                for (i in 0 until w.points.size - 1) {
                    val a = w.points[i]; val b = w.points[i + 1]
                    val dist = segDist(p, a, b)
                    if (dist > bestD) continue
                    val sb = a.bearingTo(b)
                    val fwd = when {
                        angle(sb, h) <= MATCH_DEG -> true
                        angle(sb, h + 180.0) <= MATCH_DEG -> false
                        else -> null
                    } ?: continue
                    if ((oneway == 1 && !fwd) || (oneway == -1 && fwd)) continue
                    val end = if (fwd) w.points.last() else w.points.first()
                    bestD = dist; bestEnd = end
                    best = Approach(w.tags, fwd, end.distanceTo(junction) <= END_AT_M)
                }
            }
            if (best != null) return best.copy(
                goesOn = leads(bestEnd, 1.0, h, THROUGH_DEG, ways), through = leads(junction, JUNCTION_M, h, THROUGH_DEG, ways),
                curbRoad = leads(junction, JUNCTION_M, h + if (keepsLeft) -90.0 else 90.0, CURB_ROAD_DEG, ways),
            )
            d += 5.0
        }
        return null
    }

    /** The crossing roads of one junction meet the turn's own point within this (a road of two carriageways has several points). */
    private const val JUNCTION_M = 15.0
    private const val CURB_ROAD_DEG = 40.0

    /** Whether some way can be driven from a point of it within [within] of [from] in the direction [h], give or take [tol]. */
    private fun leads(from: LatLng, within: Double, h: Double, tol: Double, ways: List<PaintedRoads.Way>): Boolean = ways.any { w ->
        val p = w.points
        val oneway = onewayOf(w.tags)
        fun leaves(a: LatLng, b: LatLng) = a.distanceTo(from).let { it < within && it < b.distanceTo(from) } && angle(a.bearingTo(b), h) <= tol
        (0 until p.lastIndex).any { i -> (oneway != -1 && leaves(p[i], p[i + 1])) || (oneway != 1 && leaves(p[i + 1], p[i])) }
    }

    /** 1 = one-way along the way, -1 = one-way against it, 0 = two-way. */
    internal fun onewayOf(t: Map<String, String>): Int = when (t["oneway"]?.trim()) {
        "yes", "1", "true" -> 1
        "-1", "reverse" -> -1
        "no", "false", "0" -> 0
        else -> if (t["junction"] in setOf("roundabout", "circular") || t["highway"] == "motorway" || t["highway"] == "motorway_link") 1 else 0
    }

    /** The approach's turn lanes, left to right in the travel direction, as OSRM-style indications. */
    internal fun turnsOf(ap: Approach): List<List<String>>? {
        val t = ap.tags
        val raw = if (onewayOf(t) != 0) t["turn:lanes"] ?: t[if (ap.forward) "turn:lanes:forward" else "turn:lanes:backward"]
            else t[if (ap.forward) "turn:lanes:forward" else "turn:lanes:backward"]
        val lanes = raw?.split('|')?.map { l -> l.split(';').map { indication(it) }.distinct() } ?: return null
        return lanes.takeIf { it.size in 1..10 }
    }

    /**
     * How many lanes the approach has in the travel direction: `lanes` on a one-way; on a two-way road
     * `lanes:forward` / `lanes:backward` for the direction, else `lanes` minus the other direction's
     * count (and any `lanes:both_ways`), else half of an EVEN `lanes` when neither direction is tagged
     * and no lane is shared; finally the size of the turn-lane list. Null when no tag says.
     */
    internal fun countOf(ap: Approach): Int? {
        val t = ap.tags
        fun n(k: String) = t[k]?.trim()?.toIntOrNull()?.takeIf { it in 1..10 }
        val c = if (onewayOf(t) != 0) n("lanes") else {
            val own = n(if (ap.forward) "lanes:forward" else "lanes:backward")
            val other = n(if (ap.forward) "lanes:backward" else "lanes:forward")
            val total = n("lanes")
            val both = t["lanes:both_ways"]?.trim()?.toIntOrNull() ?: 0
            own ?: if (total != null && other != null) (total - other - both).takeIf { it >= 1 }
                else if (total != null && total % 2 == 0 && !t.containsKey("lanes:both_ways")) total / 2 else null
        }
        return c ?: turnsOf(ap)?.size
    }

    /** One OSM `turn:lanes` value as the indication OSRM would emit (what the lane diagram reads). */
    internal fun indication(v: String): String = when (v.trim()) {
        "through" -> "straight"
        "left", "right" -> v.trim()
        "slight_left" -> "slight left"
        "slight_right" -> "slight right"
        "sharp_left" -> "sharp left"
        "sharp_right" -> "sharp right"
        "reverse" -> "uturn"
        "merge_to_left" -> "merge to left"
        "merge_to_right" -> "merge to right"
        else -> "none"
    }

    // ---------------------------------------------------------------- direction matching

    /** Signed direction level of an indication: straight 0, right +, left -, u-turn -4. */
    internal fun bucket(ind: String): Int = when (ind) {
        "uturn" -> -4
        "sharp left" -> -3
        "left" -> -2
        "slight left", "merge to left" -> -1
        "slight right", "merge to right" -> 1
        "right" -> 2
        "sharp right" -> 3
        else -> 0
    }

    /** The maneuver's signed direction (same levels), or null when the type pins none. A roundabout
     *  reads its exit angle. */
    internal fun target(m: Maneuver): Int? = when (m.type) {
        ManeuverType.UTURN -> -4
        ManeuverType.SHARP_LEFT -> -3
        ManeuverType.TURN_LEFT -> -2
        ManeuverType.SLIGHT_LEFT, ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT -> -1
        ManeuverType.SLIGHT_RIGHT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT -> 1
        ManeuverType.TURN_RIGHT -> 2
        ManeuverType.SHARP_RIGHT -> 3
        ManeuverType.STRAIGHT, ManeuverType.CONTINUE -> 0
        ManeuverType.ROUNDABOUT -> m.roundabout?.exitAngleDeg?.let { a ->
            val s = sign(a).toInt()
            when { abs(a) < 25 -> 0; abs(a) < 65 -> s; abs(a) < 140 -> 2 * s; else -> 3 * s }
        }
        else -> null
    }

    /**
     * Which lanes serve a maneuver of direction [target]: the lanes holding the indication nearest
     * the target on its own side (a slight move may also take a straight lane: a ramp off the left of
     * a through road). A plain turn (two levels or more) never takes a straight lane: a road whose
     * lanes do not mark the turn says nothing about it. Null when no lane serves it or the target is
     * unknown. A turn that no lane marks falls back to [edgeNone].
     */
    internal fun usable(lanes: List<List<String>>, target: Int?): List<Boolean>? {
        target ?: return null
        val all = lanes.flatten().map { bucket(it) }.distinct()
        val pick = when {
            target == -4 -> all.firstOrNull { it == -4 }
            target == 0 -> all.firstOrNull { it == 0 }
            else -> all.filter { (sign(it.toDouble()) == sign(target.toDouble()) && it != -4) || (it == 0 && abs(target) == 1) }
                .minWithOrNull(compareBy({ abs(it - target) }, { if (it == 0) 1 else 0 }))
        } ?: return edgeNone(lanes, target)
        val mask = lanes.map { l -> l.any { bucket(it) == pick } }
        return mask.takeIf { it.any { v -> v } }
    }

    /** A turn no lane marks may use the unmarked lane on its own edge ("left|||" on a right turn: the
     *  right lane), the rule the open router applies to OSM's "none" lanes; a marked edge lane says
     *  nothing about the turn. */
    private fun edgeNone(lanes: List<List<String>>, target: Int): List<Boolean>? {
        if (abs(target) !in 2..3 || lanes.size < 2) return null
        val edge = if (target > 0) lanes.lastIndex else 0
        if (!lanes[edge].all { it == "none" }) return null
        return lanes.indices.map { it == edge }
    }

    // ---------------------------------------------------------------- Google's sentence

    private val SIDE_N = Regex("use the (left|right|middle) (\\d+) lanes", RegexOption.IGNORE_CASE)
    private val SIDE_1 = Regex("use the (left|right|middle) lane\\b", RegexOption.IGNORE_CASE)
    private val NTH = Regex("(\\d+)(?:st|nd|rd|th) (?:lane )?from the (left|right)", RegexOption.IGNORE_CASE)
    private val ANY = Regex("use any lane", RegexOption.IGNORE_CASE)

    /** The lit lanes of a [count]-lane row that Google's English lane sentence names, or null when the
     *  sentence does not pin them for that count. */
    internal fun hintMask(hint: String, count: Int): List<Boolean>? {
        if (count < 2) return null
        if (ANY.containsMatchIn(hint)) return List(count) { true }
        NTH.find(hint)?.let { g ->
            val k = g.groupValues[1].toInt()
            if (k !in 1..count) return null
            val idx = if (g.groupValues[2].equals("left", true)) k - 1 else count - k
            return List(count) { it == idx }
        }
        val (side, n) = SIDE_N.find(hint)?.let { it.groupValues[1].lowercase() to it.groupValues[2].toInt() }
            ?: SIDE_1.find(hint)?.let { it.groupValues[1].lowercase() to 1 } ?: return null
        if (n !in 1 until count) return null
        return when (side) {
            "left" -> List(count) { it < n }
            "right" -> List(count) { it >= count - n }
            else -> if ((count - n) % 2 != 0) null else List(count) { it >= (count - n) / 2 && it < (count + n) / 2 }
        }
    }

    /** The arrow a lit lane shows: the maneuver's own direction. */
    internal fun arrowOf(m: Maneuver): String = when (target(m)) {
        -4 -> "uturn"; -3 -> "sharp left"; -2 -> "left"; -1 -> "slight left"
        1 -> "slight right"; 2 -> "right"; 3 -> "sharp right"
        else -> "straight"
    }

    /**
     * [lit]'s legs (the same steps as [base]'s, with their lights) with the lane rows [cur] got since: null when [cur]'s steps are other ones.
     */
    fun carry(cur: Route, base: Route, lit: Route): Route? {
        val now = cur.maneuvers; val then = base.maneuvers
        if (now.size != then.size || lit.maneuvers.size != then.size || cur.legs.size != lit.legs.size) return null
        if (now.indices.any { now[it].copy(lanes = then[it].lanes, laneSource = then[it].laneSource) != then[it] }) return null
        var k = 0
        return cur.copy(legs = lit.legs.map { l -> l.copy(maneuvers = l.maneuvers.map { m -> now[k++].let { if (it.laneSource != null) m.copy(lanes = it.lanes, laneSource = it.laneSource) else m } }) })
    }

    // ---------------------------------------------------------------- debug line

    /** One `VelaLanes` line per step with lanes: index, source, count, usable mask ("0001"). */
    fun logLines(route: Route): List<String> = route.maneuvers.mapIndexedNotNull { i, m ->
        if (m.lanes.isEmpty()) null
        else "step $i src=${m.laneSource ?: "OSRM"} n=${m.lanes.size} mask=${m.lanes.joinToString("") { if (it.valid) "1" else "0" }}"
    }

    // ---------------------------------------------------------------- geometry

    /** How far along [poly] the maneuver at [p] sits: its nearest point within [window] of [guess]. */
    internal fun alongOf(poly: List<LatLng>, cum: DoubleArray, p: LatLng, guess: Double, window: Double = 250.0): Double {
        var best = guess; var bestD = Double.MAX_VALUE
        for (i in 0 until poly.size - 1) {
            if (cum[i + 1] < guess - window || cum[i] > guess + window) continue
            val a = poly[i]; val b = poly[i + 1]
            val (t, d) = project(p, a, b)
            if (d < bestD) { bestD = d; best = cum[i] + t * (cum[i + 1] - cum[i]) }
        }
        return best
    }

    private fun angle(a: Double, b: Double): Double { val d = abs(((a - b) % 360.0 + 360.0) % 360.0); return minOf(d, 360.0 - d) }

    private fun segDist(p: LatLng, a: LatLng, b: LatLng): Double = project(p, a, b).second

    /** Fraction along a-b of [p]'s foot and the distance to it, in a local flat frame (meters). */
    private fun project(p: LatLng, a: LatLng, b: LatLng): Pair<Double, Double> {
        val k = cos(Math.toRadians(p.lat))
        val ax = (a.lng - p.lng) * k * 111_320.0; val ay = (a.lat - p.lat) * 110_540.0
        val bx = (b.lng - p.lng) * k * 111_320.0; val by = (b.lat - p.lat) * 110_540.0
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 <= 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
        val x = ax + dx * t; val y = ay + dy * t
        return t to Math.sqrt(x * x + y * y)
    }
}
