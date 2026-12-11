package app.vela.core.data.naming

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.StepHead
import app.vela.core.model.StepKind
import app.vela.core.model.StepName
import app.vela.core.nav.RouteProjection

/**
 * Latin names for the streets of a route that the map data names in another script, from
 * Google's steps for the same trip (SPEC 4.2, LineNamer). Google's reply is always in English
 * (`hl=en`), so where it names the street a step goes onto, the open router's
 * "طريق الملك فهد الفرعي" is Google's "King Fahd Branch Rd" at the same turn.
 *
 * The pairs go into [Route.roadNamesLatin], the dictionary the step list, the turn cards and the
 * voice already swap a name from when the reader's language cannot read its script
 * (`SpokenScript.forDisplay`, `forVoice`). A Persian interface, which reads the Arabic script,
 * keeps the Arabic.
 */
object GoogleLatinNames {
    /** Google's step counts for a step from this many meters before it along the line (dial
     *  `googleLatinBeforeM`): Google puts a turn where it begins, at the start of a slip lane, and
     *  on `google_lines/world/riyadh-1` its right turn sits 82 m before the open router's step and
     *  92 m before the corner the tiles find. */
    const val BEFORE_M = 120.0

    /** ...and to this many meters after it (dial `googleLatinAfterM`). */
    const val AFTER_M = 40.0

    /** The departure's street and a street Google names share at least this many meters of line
     *  before the two count as one road (dial `googleLatinDepartM`). On `riyadh-1` the open
     *  router's first street and the one Google heads toward share 222 m. */
    const val DEPART_M = 100.0

    /** A Google step this far off the route's line is not on it. */
    private const val SNAP_M = 40.0

    /** [route] with the pairs [pairs] finds against the steps of Google's route [google] for the
     *  same trip added to its [Route.roadNamesLatin]. A name already there keeps its form. The
     *  same route when there is nothing to add or the switch `googleLatinNames` is off. */
    fun add(route: Route, google: Route, c: Calibration = CalibrationStore.latest): Route {
        if ((google.stepNames.isEmpty() && google.stepHeads.isEmpty()) || !NamingDials.googleLatinNames(c)) return route
        val found = pairs(
            route, google.stepNames, google.stepHeads, google.stepPoints,
            NamingDials.googleLatinBeforeM(c), NamingDials.googleLatinAfterM(c), NamingDials.googleLatinDepartM(c),
        )
        val more = found.filterKeys { it !in route.roadNamesLatin }
        if (more.isEmpty()) return route
        return route.copy(roadNamesLatin = route.roadNamesLatin + more)
    }

    /**
     * Local name to Google's name for each step of [route] onto a street whose name has a letter
     * in a script other than Latin. Google's steps are placed on the route's line, each step at the
     * sum of the lengths before it. A step takes the Google step that names its street in Latin
     * letters only, turns the same way (or gives no side), and sits nearest it from [beforeM]
     * before it to [afterM] after it, when the step is also the one nearest that Google step in the
     * same window: a bare turn at Google's corner keeps Google's name from a named turn further on.
     * A Google step that stays on its road ("Sharp left to stay on X") counts only when the open
     * router's street before the step is the same one. A silent name change along a step
     * (`RoadRename`) pairs with the nearest Google step in the window that gives no side or only
     * bears. The departure's street pairs by the line both share ([departNames]). A local name
     * Google calls two different things is left out.
     *
     * [heads] are Google's departures and [points] the point of every Google step, which ends the
     * stretch of line a Google step names.
     */
    internal fun pairs(
        route: Route,
        names: List<StepName>,
        heads: List<StepHead> = emptyList(),
        points: List<LatLng> = emptyList(),
        beforeM: Double = BEFORE_M,
        afterM: Double = AFTER_M,
        departM: Double = DEPART_M,
    ): Map<String, String> {
        val line = route.polyline
        if (line.size < 2) return emptyMap()
        val google = names.filter { n -> n.road?.trim()?.let(::readsLatin) == true }
        if (google.isEmpty() && heads.none { h -> listOfNotNull(h.on, h.toward).any { readsLatin(it.trim()) } }) return emptyMap()
        val cum = RouteProjection.cumulative(line)
        val grid = RouteGeometry.SegmentGrid(line, cum)
        // Each of Google's named steps at its place along the line.
        val placed = google.mapNotNull { g -> grid.along(g.at, SNAP_M)?.let { g to it } }
        val ms = route.maneuvers
        val at = DoubleArray(ms.size)
        var sum = 0.0
        for ((k, m) in ms.withIndex()) { at[k] = sum; sum += m.distanceMeters }
        fun inWindow(stepAt: Double, googleAt: Double) = googleAt >= stepAt - beforeM && googleAt <= stepAt + afterM
        fun turns(k: Int) = ms[k].type != ManeuverType.DEPART && ms[k].type != ManeuverType.ARRIVE

        val seen = LinkedHashMap<String, String?>()
        fun offer(local: String, latin: String) {
            val had = seen[local]
            if (local !in seen) seen[local] = latin
            else if (had != null && !had.equals(latin, ignoreCase = true)) seen[local] = null
        }
        for ((k, m) in ms.withIndex()) {
            for (x in m.renames) {
                val local = x.road?.trim()?.takeIf(::foreign) ?: continue
                val p = at[k] + x.atMeters
                placed.filter { (g, a) -> inWindow(p, a) && (g.left == null || g.kind == StepKind.SLIGHT || g.kind == StepKind.KEEP) }
                    .minByOrNull { kotlin.math.abs(it.second - p) }
                    ?.let { offer(local, it.first.road!!.trim()) }
            }
            if (!turns(k)) continue
            val local = m.road?.trim()?.takeIf(::foreign) ?: continue
            val (g, ga) = placed.filter { (g, a) -> inWindow(at[k], a) && sideFits(m.type, g) }
                .minByOrNull { kotlin.math.abs(it.second - at[k]) } ?: continue
            // The step nearest that Google step, of any name, must be this one.
            val nearest = ms.indices.filter { turns(it) && inWindow(at[it], ga) && sideFits(ms[it].type, g) }
                .minByOrNull { kotlin.math.abs(at[it] - ga) }
            if (nearest != k) continue
            if (g.stays) {
                val before = ms.getOrNull(k - 1)?.let { it.roadAt(it.distanceMeters).first?.trim() }
                if (before != local) continue
            }
            offer(local, g.road!!.trim())
        }
        ms.firstOrNull()?.takeIf { it.type == ManeuverType.DEPART }?.let { first ->
            val local = first.road?.trim()?.takeIf(::foreign) ?: return@let
            val total = cum.last()
            // Where Google's steps begin, for the end of the stretch each one names.
            val stops = (points.mapNotNull { grid.along(it, SNAP_M) } + names.mapNotNull { grid.along(it.at, SNAP_M) }).sorted()
            val head = heads.mapNotNull { h -> grid.along(h.at, SNAP_M)?.takeIf { it <= SNAP_M }?.let { h to it } }.minByOrNull { it.second }
            departNames(first, local, ms.getOrNull(1), total, placed, head, stops, beforeM, afterM, departM).forEach { offer(local, it) }
        }
        @Suppress("UNCHECKED_CAST")
        return seen.filterValues { it != null } as Map<String, String>
    }

    /**
     * Google's names for the street [local] the route departs on ([first], followed by [next]):
     * both routes follow one line, so where the stretch of line the departure covers and the
     * stretch one of Google's names covers share at least [departM] meters, they are one road.
     * The departure covers the line from its start to its first step or name change. Its last
     * [beforeM] meters are left out, since Google may put that step's turn there, unless that step
     * is the arrival. Google's departure that starts on a street ("Head west on X") covers the line
     * to Google's next step; one that names only where it heads ("Head toward X") covers the same
     * when Google's next step is the departure's own first step and does not turn onto X there (X
     * is then the road the departure joins without a turn; a start that only crosses X reads the
     * same and is not told apart). Each of Google's named steps covers the line from its point to
     * the next of Google's steps ([stops]). Each name that shares enough is returned: more than one
     * leaves the street out.
     */
    private fun departNames(
        first: Maneuver, local: String, next: Maneuver?, total: Double,
        placed: List<Pair<StepName, Double>>, head: Pair<StepHead, Double>?, stops: List<Double>,
        beforeM: Double, afterM: Double, departM: Double,
    ): List<String> {
        val renamed = first.renames.filter { it.road?.trim() != local }.minOfOrNull { it.atMeters }
        val end = minOf(renamed ?: Double.MAX_VALUE, first.distanceMeters, total)
        val clear = if (renamed == null && (next == null || next.type == ManeuverType.ARRIVE)) end else end - beforeM
        if (clear < departM) return emptyList()
        fun after(a: Double) = stops.firstOrNull { it > a + 1.0 } ?: total
        // Google's names for stretches of line: (name, from, to).
        val spans = ArrayList<Triple<String, Double, Double>>()
        head?.let { (h, ha) ->
            val g2 = after(ha)
            val on = h.on?.trim()?.takeIf(::readsLatin)
            val toward = h.toward?.trim()?.takeIf(::readsLatin)
            if (on != null) spans += Triple(on, 0.0, g2)
            else if (toward != null && g2 >= end - beforeM && g2 <= end + afterM) {
                val onto = placed.firstOrNull { kotlin.math.abs(it.second - g2) <= 1.0 }?.first
                if (onto == null || onto.stays || !onto.road!!.trim().equals(toward, ignoreCase = true)) spans += Triple(toward, 0.0, g2)
            }
        }
        for ((g, a) in placed) spans += Triple(g.road!!.trim(), a, after(a))
        // Meters each name shares with the departure's stretch, case aside.
        val shared = LinkedHashMap<String, Pair<String, Double>>()
        for ((name, from, to) in spans) {
            val m = minOf(to, clear) - maxOf(from, 0.0)
            if (m <= 0.0) continue
            val key = name.lowercase()
            shared[key] = (shared[key]?.first ?: name) to ((shared[key]?.second ?: 0.0) + m)
        }
        return shared.values.filter { it.second >= departM }.map { it.first }
    }

    /** Whether a step of type [t] can be Google's step [g]: any when Google gives no side; a merge,
     *  a roundabout or a U-turn for either side; a turn, ramp, fork or keep for its own side; a
     *  continue only for a step that bears ("Slight left onto", "Keep right"). */
    private fun sideFits(t: ManeuverType, g: StepName): Boolean {
        val left = g.left ?: return true
        return when (t) {
            ManeuverType.MERGE, ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT, ManeuverType.UTURN -> true
            ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT,
            ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT -> left
            ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT,
            ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT -> !left
            ManeuverType.CONTINUE, ManeuverType.STRAIGHT -> g.kind == StepKind.SLIGHT || g.kind == StepKind.KEEP
            else -> false
        }
    }

    /** A letter in a script other than Latin. */
    internal fun foreign(s: String): Boolean = s.any { Character.isLetter(it) && !neutral(Character.UnicodeScript.of(it.code)) }

    /** Latin letters and no letter of another script. */
    internal fun readsLatin(s: String): Boolean =
        s.any { Character.isLetter(it) && Character.UnicodeScript.of(it.code) == Character.UnicodeScript.LATIN } && !foreign(s)

    private fun neutral(sc: Character.UnicodeScript) =
        sc == Character.UnicodeScript.LATIN || sc == Character.UnicodeScript.COMMON || sc == Character.UnicodeScript.INHERITED
}
