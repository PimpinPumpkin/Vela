package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.data.CalibrationNeededException
import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.dbl
import app.vela.core.data.google.int
import app.vela.core.data.google.long
import app.vela.core.data.google.str
import app.vela.core.model.LatLng
import app.vela.core.model.LegTime
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TollNote
import app.vela.core.model.TrafficSpan
import app.vela.core.model.distanceTo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Parses the `/maps/preview/directions` response.
 *
 * Schema calibrated against a live capture (2026-06-15):
 *   routes        `root[0][1]`            (array of alternative routes)
 *   per route `r` summary at `r[0]`:
 *     distance m  `[2][0]`   ("10.6 miles" text at `[2][1]`)
 *     duration s  `[3][0]`   typical/no-traffic ("22 min" at `[3][1]`)
 *     traffic s   `[10][0][0]`  live duration_in_traffic ("18 min") — the goal
 *     start pt    `[7][3][2]` = [.., .., lat, lng]
 *     end pt      `[7][3][3]`
 *   legs          `r[1][j]`, one per leg of a trip asked through stops, each with its own summary
 *                 at `[0]` in the route summary's shape (distance, typical, traffic at the same
 *                 indices; calibrated 2026-10-10 on a one-stop Davis fixture).
 *   steps         emitted as `<step maneuver='TURN' meters='120'>Turn <turn side='LEFT'>left
 *                 </turn> onto <roadlist><road>Elm St</road></roadlist></step>` markup strings
 *                 scattered through the route subtree. The maneuver attr is GENERIC ('TURN',
 *                 'ON_RAMP', 'ROUNDABOUT_ENTER_AND_EXIT', 'NAME_CHANGE', …) — the left/right +
 *                 slight/sharp live in the child `<turn side= type=>`, the road in `<road>`. NOTE:
 *                 roundabout steps carry NO `<road>` keyless ("take the 2nd exit", no "onto X").
 *
 * The exact encoded overview-polyline field did not decode cleanly during
 * calibration, so geometry is currently APPROXIMATED from the in-bounds
 * coordinate points present in the route subtree. This is good enough to draw a
 * route and to place maneuvers for ETA/preview; tightening it to the true
 * per-step polyline is the one remaining calibration item (CALIBRATE: geometry).
 */
object DirectionsParser {
    /** The legs' distances may differ from the trip's by this fraction and still be its legs. */
    private const val LEG_TILE_SLACK = 0.03

    /** [key]'s remote path when the bundle carries one, else the compiled [fallback] indices. */
    private fun JsonElement?.atPath(paths: Map<String, List<Int>>, key: String, vararg fallback: Int): JsonElement? {
        val p = paths[key] ?: fallback.toList()
        var n: JsonElement? = this
        for (i in p) { n = n.at(i) }
        return n
    }

    fun parse(root: JsonElement, paths: Map<String, List<Int>> = Calibration.DEFAULT_DIRECTIONS_PATHS): List<Route> {
        val P = paths
        val routes = root.atPath(P, "routes", 0, 1).arr()
            ?: throw CalibrationNeededException("directions routes (root[0][1])")
        // Google ships each route's real geometry as delta-encoded E7 coordinate
        // arrays at root[0][7][i] (index-aligned with the route summaries) — so the
        // drawn line follows the actual roads of *that* route, alternates included.
        val geoms = root.atPath(P, "geometries", 0, 7).arr()
        val parsed = routes.mapIndexedNotNull { i, r ->
            runCatching { parseRoute(r, decodeGeometry(geoms?.getOrNull(i)), P) }.getOrNull()
        }
        if (parsed.isEmpty()) throw CalibrationNeededException("directions: 0 routes parsed")
        return parsed
    }

    private fun parseRoute(route: JsonElement, googleGeometry: List<LatLng>?, P: Map<String, List<Int>>): Route? {
        val summary = route.atPath(P, "summary", 0) ?: return null
        val distance = summary.atPath(P, "distance", 2, 0).dbl() ?: return null
        val typicalDur = summary.atPath(P, "typical", 3, 0).dbl() ?: return null
        val trafficDur = summary.atPath(P, "traffic", 10, 0, 0).dbl() // null when no live traffic (e.g. off-peak)
        // Typical best→worst spread: summary[10][4] = [lowSeconds, highSeconds, "label"].
        // Google's own depart-time planning hint ("usually 1 hr 8 min to 1 hr 27 min"),
        // present on longer trips; absent (null) on short/no-traffic ones.
        val typicalLow = summary.atPath(P, "typicalLow", 10, 4, 0).dbl()
        val typicalHigh = summary.atPath(P, "typicalHigh", 10, 4, 1).dbl()

        val start = coord(summary.atPath(P, "start", 7, 3, 2))
        val end = coord(summary.atPath(P, "end", 7, 3, 3))
        // Google's own geometry when present; otherwise a straight start→end segment
        // (the data source can still snap that to an open router). Never a guess that
        // doubles back on itself.
        val polyline = googleGeometry?.takeIf { it.size >= 2 } ?: listOfNotNull(start, end)
        // A reply with no step list still drives: a start and an arrival, so the drive tracks
        // progress and arrives (the nav engine does nothing on a route with no steps).
        val steps = collectSteps(route)
        val maneuvers = (if (app.vela.core.data.google.DirectionsDials.googleStepPoints()) placeAtPoints(steps, polyline) else null)
            ?: placeManeuvers(steps.map { it.first }, polyline).ifEmpty { bareSteps(polyline, distance, typicalDur) }
        val ferryNotice = runCatching { noted(summary.atPath(P, "advisories", 9), "ferry") }.getOrDefault(false)
        // A route that starts on the boat has no ferry step: its first is "Head west on Seattle - Bainbridge Ferry".
        val withBoat = if (ferryNotice && maneuvers.none { it.ferry }) maneuvers.mapIndexed { i, m ->
            if (i == 0 && m.type == ManeuverType.DEPART && m.instruction.trimEnd().endsWith(" Ferry", ignoreCase = true)) m.copy(ferry = true) else m
        } else maneuvers
        // The legs of a trip asked through stops, each timed on its own. Kept only when they tile
        // the trip's distance; a direct trip's single leg says nothing the summary does not.
        val legTimes = route.atPath(P, "legs", 1).arr()?.mapNotNull { leg ->
            val s = leg.atPath(P, "legSummary", 0)
            val d = s.atPath(P, "distance", 2, 0).dbl() ?: return@mapNotNull null
            val t = s.atPath(P, "typical", 3, 0).dbl() ?: return@mapNotNull null
            LegTime(d, t, s.atPath(P, "traffic", 10, 0, 0).dbl())
        }.orEmpty().takeIf { it.size >= 2 && kotlin.math.abs(it.sumOf { l -> l.distanceMeters } - distance) <= distance * LEG_TILE_SLACK }.orEmpty()

        return Route(
            source = app.vela.core.model.RouteSource.GOOGLE_NAMED,
            polyline = polyline.ifEmpty { listOfNotNull(start, end) },
            legs = listOf(RouteLeg(distance, typicalDur, trafficDur, withBoat)),
            legTimes = legTimes,
            distanceMeters = distance,
            durationSeconds = typicalDur,
            durationInTrafficSeconds = trafficDur,
            summary = summary.atPath(P, "summaryText", 1).str(),
            trafficSpans = parseTrafficSpans(route, P),
            typicalLowSeconds = typicalLow,
            typicalHighSeconds = typicalHigh,
            exitSigns = runCatching { exitSigns(route) }.getOrDefault(emptyList()),
            stepNames = runCatching { stepNames(route) }.getOrDefault(emptyList()),
            stepHeads = runCatching { stepHeads(route) }.getOrDefault(emptyList()),
            stepPoints = runCatching { stepPoints(route) }.getOrDefault(emptyList()),
            googleLegSides = runCatching { legSides(route, P) }.getOrDefault(emptyList()),
            ferrySpans = ferrySpansOf(withBoat),
            ferryNotice = ferryNotice,
            tolls = if (runCatching { tolled(summary.atPath(P, "advisories", 9)) }.getOrDefault(false)) TollNote.MAY_HAVE_TOLLS else null,
        )
    }

    /**
     * Google's own word that a route has tolls: a note in the summary ("This route has tolls.",
     * in the reply's language) whose icon is `.../directions/advisory/svg/toll2.svg`. The icon is
     * read, not the text, so any language works. A route with no notes has null there, so a
     * moved field reads as no tolls; the live health probe asks a toll trip to catch that.
     */
    internal fun tolled(advisories: JsonElement?): Boolean = noted(advisories, "toll")

    /** Where each ferry step sits along the route: the steps' lengths tile the line. */
    internal fun ferrySpansOf(maneuvers: List<Maneuver>): List<app.vela.core.model.FerrySpan> {
        var at = 0.0
        return maneuvers.mapNotNull { m ->
            val from = at
            at += m.distanceMeters
            if (m.ferry) app.vela.core.model.FerrySpan(from, m.distanceMeters, m) else null
        }
    }

    /** Whether a note's icon is the one for [what] ("toll2.svg", "ferry3.svg"). */
    private fun noted(advisories: JsonElement?, what: String): Boolean {
        fun strings(n: JsonElement?): Sequence<String> = when (n) {
            is JsonArray -> n.asSequence().flatMap { strings(it) }
            is JsonPrimitive -> if (n.isString) sequenceOf(n.content) else emptySequence()
            else -> emptySequence()
        }
        return strings(advisories).any { "/advisory/" in it && what in it.substringAfterLast('/').lowercase() }
    }

    /** Per-segment live traffic: `route[3][5][0]` is a list of `[level, startMeters,
     *  lengthMeters]` — only the congested stretches (free-flow gaps are omitted).
     *  Note this hangs off the route node itself, NOT the `[0]` summary. Calibrated
     *  2026-06-19 against Davis→Sac + Berkeley→SF (levels 1=moderate, 2=heavy seen;
     *  span starts+lengths chain contiguously through each jam, sum < route length). */
    private fun parseTrafficSpans(route: JsonElement, P: Map<String, List<Int>>): List<TrafficSpan> {
        val arr = route.atPath(P, "spans", 3, 5, 0).arr() ?: return emptyList()
        return arr.mapNotNull { s ->
            val level = s.at(0).int() ?: return@mapNotNull null
            val start = s.at(1).dbl() ?: return@mapNotNull null
            val len = s.at(2).dbl() ?: return@mapNotNull null
            // Only congested spans are listed; drop a zero-length or stray non-graded
            // (level < 1) entry so the route gradient never paints a free-flow stretch.
            if (len <= 0.0 || level < 1) null else TrafficSpan(level, start, len)
        }.sortedBy { it.startMeters } // gradient stops must walk start→end in order
    }

    /** Decode a route-geometry node: `[0]` = latitude deltas (E7, first element
     *  absolute), `[1]` = longitude deltas — into a real polyline. */
    private fun decodeGeometry(node: JsonElement?): List<LatLng>? {
        val lat = node.at(0).arr() ?: return null
        val lng = node.at(1).arr() ?: return null
        if (lat.size != lng.size || lat.size < 2) return null
        var la = 0L
        var ln = 0L
        return lat.indices.map { i ->
            la += lat[i].long() ?: 0L
            ln += lng[i].long() ?: 0L
            LatLng(la / 1e7, ln / 1e7)
        }
    }

    private fun coord(node: JsonElement?): LatLng? {
        val lat = node.at(2).dbl()
        val lng = node.at(3).dbl()
        return if (lat != null && lng != null) LatLng(lat, lng) else null
    }

    // --- maneuvers ----------------------------------------------------------

    private val MANEUVER_ATTR = Regex("maneuver='([^']+)'")
    private val METERS_ATTR = Regex("meters='([0-9]+)'")
    private val TAGS = Regex("<[^>]+>")
    private val WS = Regex("\\s+")
    // Google prefixes lane steps with "Use the right 2 lanes to …" / "Use any lane
    // to …". Pull that clause out as a separate hint and leave a clean instruction.
    private val LANE_PHRASE = Regex("^(Use (?:the .+? lanes?|any lane)) to ", RegexOption.IGNORE_CASE)

    /** A start at the first point of [poly] covering the whole trip, then the arrival. */
    internal fun bareSteps(poly: List<LatLng>, distance: Double, duration: Double): List<Maneuver> {
        if (poly.size < 2) return emptyList()
        val phrase = app.vela.core.data.RouteGeometry::osrmPhrase
        return listOf(
            Maneuver(ManeuverType.DEPART, phrase("depart", null, null, null, null, null), poly.first(), distance, duration),
            Maneuver(ManeuverType.ARRIVE, phrase("arrive", null, null, null, null, null), poly.last(), 0.0, 0.0),
        )
    }

    /**
     * The `<step>` markup steps of [route] in the reply's order, each with the point of the step it
     * belongs to (`[7][2]`, the array that holds the markup at `[1]`; [forEachStep]), or null for
     * markup found outside such an array. A step whose markup gives no side takes the side of its
     * ramp icon, as [exitSigns] does.
     */
    private fun collectSteps(route: JsonElement): List<Pair<Maneuver, LatLng?>> {
        val raw = ArrayList<Triple<String, LatLng?, Boolean?>>()
        // A ferry's markup leaves out where it lands; the step's parts say "to Bainbridge Island".
        val ferryWords = HashMap<String, String>()
        fun markup(n: JsonElement, at: LatLng?, rampLeft: Boolean?) {
            when (n) {
                is JsonArray -> n.forEach { markup(it, at, rampLeft) }
                is JsonPrimitive -> n.str()?.let { if (it.contains("<step ")) raw.add(Triple(it, at, rampLeft)) }
                else -> {}
            }
        }
        fun point(st: JsonArray) = LatLng(st.at(7, 2, 2).dbl()!!, st.at(7, 2, 3).dbl()!!)
        fun walk(n: JsonElement) {
            when (n) {
                is JsonArray -> when {
                    n.isNotEmpty() && isStep(n[0]) -> {
                        val st = n[0] as JsonArray
                        markup(st, point(st), rampSide(n))
                        ferryText(st)?.let { (markup, words) -> ferryWords[markup] = words }
                        n.drop(1).forEach(::walk)
                    }
                    isStep(n) -> { markup(n, point(n), null); ferryText(n)?.let { (markup, words) -> ferryWords[markup] = words } }
                    else -> n.forEach(::walk)
                }
                is JsonPrimitive -> markup(n, null, null)
                else -> {}
            }
        }
        walk(route)
        return raw.map { (s, at, rampLeft) -> parseStep(s, rampLeft).let { m -> ferryWords[s]?.let { m.copy(instruction = it) } ?: m } to at }
    }

    /** A ferry step's markup and its whole instruction from its `[14]` parts, or null for any other step. */
    private fun ferryText(step: JsonArray): Pair<String, String>? {
        val markup = step.at(1).str()?.takeIf { MANEUVER_ATTR.find(it)?.groupValues?.get(1).equals("FERRY", ignoreCase = true) } ?: return null
        val words = braced(step).replace("{", "").replace("}", "").replace(WS, " ").trim()
        return if (words.isEmpty()) null else markup to words
    }

    /** A Google step's point may sit this far from the line and still place the step there. */
    private const val STEP_POINT_OFF_M = 60.0
    /** The first step is a start of its own only past this far into the line. */
    private const val START_STEP_M = 1.0
    /** Past the search's start, a nearer pass of the line must be closer by this much per meter
     *  farther on to win: a line that passes its own earlier road keeps the earlier pass. */
    private const val STEP_POINT_ANCHOR = 0.02

    /**
     * Google's keyless steps ([collectSteps]) each at its own point on [polyline], in order, with a
     * start at the line's first point and an arrival at its last, and each step's distance the
     * line from it to the next. The list is abbreviated and its step meters do not add up to the
     * line, so placing by meters put a step a kilometer early on a highway and pinned the list's
     * last real step (often a turn far from the end) to the destination. A step with no point, or
     * one more than [STEP_POINT_OFF_M] from the line, goes where its share of the step meters puts
     * it, between its neighbors. Null when no step has a point: [placeManeuvers] places them.
     */
    internal fun placeAtPoints(steps: List<Pair<Maneuver, LatLng?>>, polyline: List<LatLng>): List<Maneuver>? {
        if (polyline.size < 2 || steps.none { it.second != null }) return null
        val cum = DoubleArray(polyline.size).also { c -> for (i in 1 until polyline.size) c[i] = c[i - 1] + polyline[i - 1].distanceTo(polyline[i]) }
        val total = cum.last()
        // Each pointed step's place, searched from the step before it on.
        val at = arrayOfNulls<Double>(steps.size)
        var from = 0.0
        for ((k, st) in steps.withIndex()) {
            val p = st.second ?: continue
            val a = alongFrom(polyline, cum, p, from) ?: continue
            at[k] = a
            from = a
        }
        // The rest by their share of the step meters, kept between their placed neighbors.
        val stepTotal = steps.sumOf { it.first.distanceMeters }.coerceAtLeast(1.0)
        var sum = 0.0
        var lo = 0.0
        val placed = DoubleArray(steps.size)
        for (k in steps.indices) {
            val hi = (k + 1 until steps.size).firstNotNullOfOrNull { at[it] } ?: total
            placed[k] = at[k] ?: (sum / stepTotal * total).coerceIn(lo, maxOf(lo, hi))
            lo = placed[k]
            sum += steps[k].first.distanceMeters
        }
        val phrase = app.vela.core.data.RouteGeometry::osrmPhrase
        val out = ArrayList<Pair<Double, Maneuver>>()
        val first = steps.first().first
        if (first.type != ManeuverType.DEPART && placed[0] > START_STEP_M) {
            out += 0.0 to Maneuver(ManeuverType.DEPART, phrase("depart", null, null, null, null, null), polyline.first(), 0.0, 0.0)
        }
        for ((k, st) in steps.withIndex()) {
            val m = st.first
            val a = when {
                k == 0 && m.type == ManeuverType.DEPART -> 0.0
                k == steps.lastIndex && m.type == ManeuverType.ARRIVE -> total
                else -> placed[k]
            }
            out += a to m.copy(location = pointAlong(polyline, if (total > 0.0) a / total else 0.0))
        }
        if (steps.last().first.type != ManeuverType.ARRIVE) {
            out += total to Maneuver(ManeuverType.ARRIVE, phrase("arrive", null, null, null, null, null), polyline.last(), 0.0, 0.0)
        }
        return out.mapIndexed { k, (a, m) -> m.copy(distanceMeters = ((out.getOrNull(k + 1)?.first ?: a) - a).coerceAtLeast(0.0)) }
    }

    /** How far along [line] the pass nearest [p] at or past [fromM] is, or null when none is within
     *  [STEP_POINT_OFF_M]. A pass farther on wins only by [STEP_POINT_ANCHOR] per meter. */
    private fun alongFrom(line: List<LatLng>, cum: DoubleArray, p: LatLng, fromM: Double): Double? {
        val k = kotlin.math.cos(Math.toRadians(p.lat))
        var best: Double? = null
        var bestScore = Double.MAX_VALUE
        for (i in 0 until line.size - 1) {
            if (cum[i + 1] < fromM) continue
            val a = line[i]; val b = line[i + 1]
            val bx = (b.lng - a.lng) * k; val by = b.lat - a.lat
            val px = (p.lng - a.lng) * k; val py = p.lat - a.lat
            val len2 = bx * bx + by * by
            val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val along = maxOf(fromM, cum[i] + (cum[i + 1] - cum[i]) * t)
            val f = if (cum[i + 1] > cum[i]) ((along - cum[i]) / (cum[i + 1] - cum[i])).coerceIn(0.0, 1.0) else 0.0
            val d = LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f).distanceTo(p)
            if (d > STEP_POINT_OFF_M) continue
            val score = d + STEP_POINT_ANCHOR * (along - fromM)
            if (score < bestScore) { bestScore = score; best = along }
        }
        return best
    }

    // The keyless feed carries the turn DIRECTION in a child <turn side='LEFT'|'RIGHT' type='SLIGHT'
    // |'SHARP'> element — NOT in the maneuver attribute, which is the generic 'TURN' / 'ON_RAMP' /
    // 'ROUNDABOUT_ENTER_AND_EXIT'. (Verified against a live www.google.com directions capture.)
    private val SIDE_ATTR = Regex("<turn\\b[^>]*\\bside='([^']+)'", RegexOption.IGNORE_CASE)
    private val SEVERITY_ATTR = Regex("<turn\\b[^>]*\\btype='([^']+)'", RegexOption.IGNORE_CASE)

    /** One markup step. [rampLeft] is the side of the ramp icon beside it, for a step whose markup
     *  gives none ("Take exit 4A to merge onto I-5 N" is an `OFF_RAMP` with no `<turn>`). */
    internal fun parseStep(s: String, rampLeft: Boolean? = null): Maneuver {
        val token = MANEUVER_ATTR.find(s)?.groupValues?.get(1)
        val side = SIDE_ATTR.find(s)?.groupValues?.get(1) ?: rampLeft?.let { if (it) "LEFT" else "RIGHT" }
        val severity = SEVERITY_ATTR.find(s)?.groupValues?.get(1)
        val type = mapType(token, side, severity)
        val meters = METERS_ATTR.find(s)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
        val text = s.replace(TAGS, " ").replace(WS, " ").trim()
        val lane = LANE_PHRASE.find(text)
        val laneHint = lane?.groupValues?.get(1)?.trim()
        val instruction = (lane?.let { text.removeRange(it.range) } ?: text)
            .trim().replaceFirstChar { it.uppercase() }
        return Maneuver(type, instruction.ifEmpty { "Continue" }, LatLng(0.0, 0.0), meters, 0.0, laneHint = laneHint, ferry = token.equals("FERRY", ignoreCase = true))
    }

    /** Map Google's keyless maneuver [token] (+ the child `<turn>` [side]/[severity]) to a
     *  [ManeuverType]. The feed uses a GENERIC token with left/right + slight/sharp carried
     *  separately, so reading only the token left every plain turn and ramp as UNKNOWN — a generic
     *  arrow and the wrong direction-coded haptic. Old explicit *_LEFT/_RIGHT tokens stay handled in
     *  case the feed varies. */
    internal fun mapType(token: String?, side: String?, severity: String?): ManeuverType {
        val left = side.equals("LEFT", ignoreCase = true)
        val right = side.equals("RIGHT", ignoreCase = true)
        val slight = severity.equals("SLIGHT", ignoreCase = true)
        val sharp = severity.equals("SHARP", ignoreCase = true)
        val keep = severity.equals("KEEP", ignoreCase = true)
        fun lr(l: ManeuverType, r: ManeuverType, fallback: ManeuverType) = if (left) l else if (right) r else fallback
        return when (token?.uppercase()) {
            "DEPART" -> ManeuverType.DEPART
            "DESTINATION", "ARRIVE" -> ManeuverType.ARRIVE
            "TURN_LEFT" -> ManeuverType.TURN_LEFT
            "TURN_RIGHT" -> ManeuverType.TURN_RIGHT
            "TURN_SLIGHT_LEFT" -> ManeuverType.SLIGHT_LEFT
            "TURN_SLIGHT_RIGHT" -> ManeuverType.SLIGHT_RIGHT
            "TURN_SHARP_LEFT" -> ManeuverType.SHARP_LEFT
            "TURN_SHARP_RIGHT" -> ManeuverType.SHARP_RIGHT
            "TURN" -> when {
                keep -> lr(ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT, ManeuverType.STRAIGHT)
                slight -> lr(ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT, ManeuverType.STRAIGHT)
                sharp -> lr(ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT, ManeuverType.STRAIGHT)
                else -> lr(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.STRAIGHT)
            }
            "UTURN", "UTURN_LEFT", "UTURN_RIGHT" -> ManeuverType.UTURN
            "STRAIGHT", "CONTINUE", "NAME_CHANGE", "FERRY" -> ManeuverType.STRAIGHT
            "MERGE", "MERGE_LEFT", "MERGE_RIGHT" -> ManeuverType.MERGE
            "FORK", "FORK_LEFT", "FORK_RIGHT" -> lr(ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.STRAIGHT)
            "ON_RAMP", "OFF_RAMP", "RAMP",
            "RAMP_LEFT", "ON_RAMP_LEFT", "OFF_RAMP_LEFT",
            "RAMP_RIGHT", "ON_RAMP_RIGHT", "OFF_RAMP_RIGHT" ->
                lr(ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.MERGE)
            "KEEP", "KEEP_LEFT", "KEEP_RIGHT" -> lr(ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT, ManeuverType.STRAIGHT)
            else -> when {
                token?.contains("ROUNDABOUT") == true -> ManeuverType.ROUNDABOUT
                left || right -> lr(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.UNKNOWN)
                else -> ManeuverType.UNKNOWN
            }
        }
    }

    /** Position each maneuver at its *actual* cumulative step distance along the
     *  route line. Using the polyline's own length as the denominator (not the
     *  summed step distances) matters: Google's step `meters` and its geometry
     *  length differ by a few percent, and dividing by the step-sum stretched every
     *  mid-route turn off its real spot — so tapping a step landed near, but not on,
     *  the actual turn. Matching the polyline length pins each turn where it is. */
    internal fun placeManeuvers(maneuvers: List<Maneuver>, polyline: List<LatLng>): List<Maneuver> {
        if (maneuvers.isEmpty() || polyline.size < 2) return maneuvers
        // Place each turn by its fraction of the STEP-DISTANCE total, NOT the polyline length.
        // The two often disagree (Google's per-step meters vs our decoded geometry can differ by
        // a lot — seen 3.3 km of steps on a 6.4 km polyline), and dividing by polyLength then
        // crammed every turn into the first half of the route, landing them on the wrong roads
        // ("turn onto a road miles away"). Fraction-of-step-total maps each turn to the right
        // PROPORTIONAL point along the geometry regardless of the absolute-length mismatch.
        val stepTotal = maneuvers.sumOf { it.distanceMeters }.coerceAtLeast(1.0)
        var cum = 0.0
        val lastIdx = maneuvers.lastIndex
        return maneuvers.mapIndexed { i, m ->
            // Each turn sits at the START of its step (cumulative distance of the steps BEFORE it),
            // then we add this step's length. The final maneuver (ARRIVE) is pinned to the route
            // end (1.0) so a few-percent step/geometry drift can't undershoot the destination.
            val frac = if (i == lastIdx) 1.0 else (cum / stepTotal).coerceIn(0.0, 1.0)
            cum += m.distanceMeters
            m.copy(location = pointAlong(polyline, frac))
        }
    }

    // --- exit signs ---------------------------------------------------------

    /**
     * Google's exits on [route], for the steps the map tiles name (`LineNamer`), which know where
     * an exit is but not its number or signs. Every step of the route is in the reply, also the
     * ones the `<step>` markup leaves out (the keyless list is short because only some carry it):
     * `[1]` the markup or "", `[7][2]` = `[_, _, lat, lng]` the maneuver's own point, `[14]` the
     * whole instruction as `[kind, [text, 1?]]` parts, the `1` marking a name ("Take exit ",
     * "4A"*, " to merge onto ", "I-5 N"*, " toward ", "Redding"*). The step sits first in an array
     * whose other parts carry its icon (`dir-tt-ramp-right` on a step leaving a highway).
     * Calibrated 2026-11-14 on Davis, Sacramento, San Francisco, Los Angeles, Boston, Houston,
     * Denver and London trips. The reply is always English (`hl=en`), so the words around the
     * names say what each name is.
     */
    internal fun exitSigns(route: JsonElement): List<app.vela.core.model.ExitSign> =
        ArrayList<app.vela.core.model.ExitSign>().also { out -> forEachStep(route) { st, left -> stepExit(st, left)?.let { out += it } } }

    /**
     * Every step of [route] that names the street it goes onto or the side it turns, at the
     * step's own point, for the turns the map tiles leave unnamed (`LineNamer`). The street is the
     * name after "onto ", "stay on " or "becomes " ("Turn [right] onto [E 8th St]", "[L St] turns
     * [left] and becomes [2nd St]"), the side a name that is "left" or "right". Same parts as
     * [exitSigns], calibrated on the same trips.
     */
    internal fun stepNames(route: JsonElement): List<app.vela.core.model.StepName> =
        ArrayList<app.vela.core.model.StepName>().also { out -> forEachStep(route) { st, _ -> stepName(st)?.let { out += it } } }

    /** The point of every step of [route] (`[7][2]`), in the reply's order. */
    /**
     * The side of the road Google gives for the end of each leg of [route], in order: "left" or
     * "right" from the code in the leg's end block (`[4][3][0][15]`, 1 left, 2 right, beside the
     * words "Destination will be on the left" in the reply's language), "" when the block is there
     * with no side, and null when the leg has no end block at all.
     */
    internal fun legSides(route: JsonElement, P: Map<String, List<Int>> = Calibration.DEFAULT_DIRECTIONS_PATHS): List<String?> =
        route.atPath(P, "legs", 1).arr()?.map { leg ->
            val end = leg.atPath(P, "legEnd", 4).arr() ?: return@map null
            when (end.atPath(P, "legEndSide", 3, 0, 15).dbl()?.toInt()) {
                1 -> "left"
                2 -> "right"
                else -> ""
            }
        }.orEmpty()

    internal fun stepPoints(route: JsonElement): List<LatLng> =
        ArrayList<LatLng>().also { out ->
            forEachStep(route) { st, _ ->
                val lat = st.at(7, 2, 2).dbl(); val lng = st.at(7, 2, 3).dbl()
                if (lat != null && lng != null) out += LatLng(lat, lng)
            }
        }

    /** One of Google's steps as it words it: its point, the whole instruction from its `[14]`
     *  parts with each name in braces ("At the roundabout, take the {2nd} exit onto {A40}"), and
     *  the side of its ramp icon. */
    internal data class StepText(val at: LatLng, val text: String, val rampLeft: Boolean?)

    /** Every step of [route] as Google words it ([StepText]), in the reply's order. Kept beside the
     *  captured world lines (`WorldLinesTest`), where Vela's own steps are compared with them. */
    internal fun stepTexts(route: JsonElement): List<StepText> =
        ArrayList<StepText>().also { out ->
            forEachStep(route) { st, left ->
                val lat = st.at(7, 2, 2).dbl(); val lng = st.at(7, 2, 3).dbl()
                val text = braced(st)
                if (lat != null && lng != null && text.isNotEmpty()) out += StepText(LatLng(lat, lng), text, left)
            }
        }

    /** A step's whole instruction with each name in braces ([StepText.text]). */
    private fun braced(step: JsonArray): String =
        stepParts(step).joinToString("") { if (it.name) "{${it.text}}" else it.text }.replace(WS, " ").trim()

    /** Every departure of [route] ("Head west on {M1}"), one per leg, that names a street
     *  ([headOf]). Same parts as [stepNames]. */
    internal fun stepHeads(route: JsonElement): List<app.vela.core.model.StepHead> =
        ArrayList<app.vela.core.model.StepHead>().also { out ->
            forEachStep(route) { st, _ ->
                val lat = st.at(7, 2, 2).dbl(); val lng = st.at(7, 2, 3).dbl()
                if (lat != null && lng != null) headOf(LatLng(lat, lng), braced(st))?.let { out += it }
            }
        }

    /** A departure at [at] from its words with each name in braces ([StepText.text]): the street
     *  after " on " is the one it starts on and the one after "toward " where it heads ("Head
     *  {northwest} on {Corballis Rd S}", "Head toward {Al Urubah Rd}"). Null for any other step and
     *  for a departure that names neither ("Head {west}"). */
    internal fun headOf(at: LatLng, text: String): app.vela.core.model.StepHead? {
        if (!text.startsWith("Head ")) return null
        var on: String? = null
        var toward: String? = null
        // Each name and the words just before it.
        var from = 0
        while (true) {
            val open = text.indexOf('{', from).takeIf { it >= 0 } ?: break
            val close = text.indexOf('}', open + 1).takeIf { it >= 0 } ?: break
            val before = text.substring(from, open).lowercase()
            val name = text.substring(open + 1, close).trim()
            from = close + 1
            if (name.isEmpty()) continue
            when {
                on == null && toward == null && (before.endsWith(" on ") || before.endsWith(" on the ")) -> on = name
                toward == null && (before.endsWith("toward ") || before.endsWith("toward the ")) -> toward = name
            }
        }
        if (on == null && toward == null) return null
        return app.vela.core.model.StepHead(at, on, toward)
    }

    /** One step of a route: its instruction parts at `[14]` and its point at `[7][2]`. */
    private fun isStep(n: JsonElement?): Boolean {
        val a = n.arr() ?: return false
        return a.size > 14 && a[14] is JsonArray && a.at(7, 2, 2).dbl() != null && a.at(7, 2, 3).dbl() != null
    }

    /** The side of the ramp icon in the parts after the step [a] heads (null without one). */
    private fun rampSide(a: JsonArray): Boolean? =
        a.drop(1).firstNotNullOfOrNull { p -> p.arr()?.firstNotNullOfOrNull { RAMP_ICON.find(it.str().orEmpty()) } }?.groupValues?.get(1)?.let { it == "left" }

    /** Calls [f] with every step of [route] and the side its ramp icon shows (null without one). */
    private fun forEachStep(route: JsonElement, f: (JsonArray, Boolean?) -> Unit) {
        fun walk(n: JsonElement) {
            val a = n as? JsonArray ?: return
            if (a.isNotEmpty() && isStep(a[0])) {
                f(a[0] as JsonArray, rampSide(a))
                return
            }
            if (isStep(a)) { f(a, null); return }
            a.forEach(::walk)
        }
        walk(route)
    }

    /** A step's instruction parts, with names next to each other joined: "Int", "'", "l Airport"
     *  is one sign. */
    private data class StepPart(val text: String, val name: Boolean)
    private fun stepParts(step: JsonArray): List<StepPart> {
        val parts = ArrayList<StepPart>()
        for (f in step[14] as JsonArray) {
            val inner = f.at(1).arr() ?: continue
            val t = inner.getOrNull(0).str() ?: continue
            val name = inner.size > 1
            val last = parts.lastOrNull()
            if (name && last?.name == true) parts[parts.lastIndex] = StepPart(last.text + t, true) else parts += StepPart(t, name)
        }
        return parts
    }

    private fun stepName(step: JsonArray): app.vela.core.model.StepName? {
        val lat = step.at(7, 2, 2).dbl() ?: return null
        val lng = step.at(7, 2, 3).dbl() ?: return null
        val parts = stepParts(step)
        var road: String? = null
        var left: Boolean? = null
        for ((k, p) in parts.withIndex()) {
            if (!p.name) continue
            val t = p.text.trim()
            val before = parts.getOrNull(k - 1)?.takeIf { !it.name }?.text.orEmpty().lowercase()
            when {
                left == null && (t.equals("left", true) || t.equals("right", true)) -> left = t.equals("left", true)
                road == null && t.isNotEmpty() && (before.endsWith("onto ") || before.endsWith("stay on ") || before.endsWith("becomes ")) -> road = t
            }
        }
        if (road == null && left == null) return null
        // What the step does, from its own words (the reply is always English); a road's name is
        // left out, so a street called "Ramp Rd" is not a ramp.
        val words = parts.joinToString("") { p -> if (!p.name || p.text.trim().lowercase() in SIDES) p.text else " " }.lowercase()
        val kind = when {
            KEEP_WORDS.containsMatchIn(words) -> app.vela.core.model.StepKind.KEEP
            SLIGHT_WORDS.containsMatchIn(words) -> app.vela.core.model.StepKind.SLIGHT
            RAMP_WORDS.containsMatchIn(words) -> app.vela.core.model.StepKind.RAMP
            else -> null
        }
        return app.vela.core.model.StepName(LatLng(lat, lng), road, left, kind, stays = STAY_WORDS.containsMatchIn(words))
    }

    private val SIDES = setOf("left", "right")
    private val KEEP_WORDS = Regex("\\bkeep (left|right)\\b")
    private val SLIGHT_WORDS = Regex("\\bslight(ly)? (left|right)\\b")
    private val RAMP_WORDS = Regex("\\bramp\\b")
    private val STAY_WORDS = Regex("\\bstay on\\b")

    private enum class Part { NUMBER, TOWARD, ONTO, FOR, OTHER }
    private val EXIT_WORD = Regex("\\b(exit|junction)\\b", RegexOption.IGNORE_CASE)
    private val RAMP_ICON = Regex("dir-tt-ramp-(left|right)")
    private val RING_EXIT = Regex("""\btake the \d+(?:st|nd|rd|th) exit\b""", RegexOption.IGNORE_CASE)
    private val LOT_EXIT = Regex("""\bexit the parking lot\b""", RegexOption.IGNORE_CASE)
    private val ROUTE_NUMBER = Regex("^[A-Z]{1,3}-?[0-9]{1,4}[A-Z]?( [NSEW]| North| South| East| West)?$")

    /** The exit [step] is, or null when it is no exit: its instruction names an exit or a motorway
     *  junction, or its icon is a ramp off the road ([left] the side it shows), and it is no
     *  roundabout's. */
    private fun stepExit(step: JsonArray, left: Boolean?): app.vela.core.model.ExitSign? {
        val lat = step.at(7, 2, 2).dbl() ?: return null
        val lng = step.at(7, 2, 3).dbl() ?: return null
        val parts = stepParts(step)
        val text = parts.joinToString("") { it.text }
        if ("roundabout" in text.lowercase() || !(left != null || EXIT_WORD.containsMatchIn(text))) return null
        // A numbered exit of a junction is a roundabout's, named for its place where its words do
        // not say "roundabout" ("At Gatwick Interchange, take the 2nd exit"), and leaving a parking
        // lot is no exit off a road.
        if (app.vela.core.data.google.DirectionsDials.googleRingNotExit() && (RING_EXIT.containsMatchIn(text) || LOT_EXIT.containsMatchIn(text))) return null
        // What each name is, from the words just before it; a "/" between two names keeps the
        // first one's kind ("toward Hollywood/I-110").
        var number: String? = null
        val refs = LinkedHashSet<String>(); val places = LinkedHashSet<String>()
        var kind = Part.OTHER
        for ((k, p) in parts.withIndex()) {
            if (!p.name) continue
            val before = parts.getOrNull(k - 1)?.takeIf { !it.name }?.text.orEmpty().lowercase()
            val after = parts.getOrNull(k + 1)?.takeIf { !it.name }?.text.orEmpty().lowercase()
            kind = when {
                before.trim() == "/" -> kind
                before.endsWith("exit ") || before.endsWith("junction ") -> Part.NUMBER
                before.endsWith("toward ") || before.endsWith("signs for ") || before.endsWith("ramp to ") -> Part.TOWARD
                // "Take the Jackson Gap St exit": the exit by its sign.
                before.endsWith("the ") && after.trimStart().startsWith("exit") -> Part.TOWARD
                before.endsWith(" for ") -> Part.FOR
                before.endsWith("onto ") -> Part.ONTO
                else -> Part.OTHER
            }
            val name = p.text.trim()
            when (kind) {
                Part.NUMBER -> if (number == null) number = name
                Part.TOWARD, Part.FOR, Part.ONTO -> if (ROUTE_NUMBER.matches(name)) refs += name else if (kind != Part.ONTO) places += name
                Part.OTHER -> {}
            }
        }
        // A sign that only repeats the exit number says nothing ("exit 147 toward 147/...").
        number?.let { n -> places.remove(n); refs.remove(n) }
        val dest = when {
            refs.isNotEmpty() && places.isNotEmpty() -> refs.joinToString(", ") + ": " + places.joinToString(", ")
            refs.isNotEmpty() -> refs.joinToString(", ")
            places.isNotEmpty() -> places.joinToString(", ")
            else -> null
        }
        if (number == null && dest == null) return null
        return app.vela.core.model.ExitSign(LatLng(lat, lng), number, dest, left)
    }

    private fun pointAlong(poly: List<LatLng>, frac: Double): LatLng {
        val lengths = DoubleArray(poly.size - 1) { poly[it].distanceTo(poly[it + 1]) }
        val target = lengths.sum() * frac
        var acc = 0.0
        for (i in lengths.indices) {
            if (acc + lengths[i] >= target) {
                val f = if (lengths[i] == 0.0) 0.0 else (target - acc) / lengths[i]
                val a = poly[i]; val b = poly[i + 1]
                return LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f)
            }
            acc += lengths[i]
        }
        return poly.last()
    }

}
