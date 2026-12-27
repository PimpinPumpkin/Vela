package app.vela.core.data.naming

import app.vela.core.data.RouteGeometry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.distanceTo

/**
 * Google's line with the best steps available for each part of it (2026-10-02).
 *
 * Google's route knows about closures and traffic; the open router's steps carry lanes, exit
 * numbers and sign text. Where the two routes run along the same road the open router's maneuvers
 * are kept as they are. Where Google's line leaves the open route (a [Stretch]) the turns come
 * from that piece of Google's line, named from the map tiles ([LineNamer]). Nothing is routed
 * through points, so the result cannot loop or double back, and it is Google's line exactly.
 */
object HybridRoute {
    /** A sample of Google's line this far from the open route is off it. Tight on purpose: at
     *  45 m a frontage road beside a highway counted as the same road, and the open router's
     *  steps for the one would have been read out on the other; at 25 m a parking aisle 18 m
     *  beside a street did (the open router's "Turn left onto G Street" was read out in the lot,
     *  found reading a step list, 2026-10-02). Two drawings of one road are a lane or two apart. */
    const val OFF_M = 15.0
    /** A shorter run off the open route is drawing noise (the other side of a wide junction),
     *  not a different way. It was 120 m, and a different way out of a parking lot or round one
     *  block went unnoticed: the open router's turn where it rejoins was read out on a line that
     *  goes straight there, and Google's own turns were not said (end-to-end study, 2026-10-02). */
    const val MIN_RUN_M = 40.0
    /** Two runs off the open route with less than this of shared road between them are one. */
    const val JOIN_GAP_M = 60.0
    /** A stretch's edge keeps this far from a corner of the line sharper than [EDGE_BEND_DEG]. */
    const val EDGE_CLEAR_M = 60.0
    const val EDGE_BEND_DEG = 35.0
    /** Each stretch reaches this far into the shared road at both ends, so the turn off the
     *  shared road and the turn back onto it belong to the stretch. */
    const val PAD_M = 90.0
    /** A stretch really begins where the two lines part, not where they are already [OFF_M]
     *  apart: an exit ramp runs beside its highway for hundreds of meters first, and the open
     *  router's "take the exit" sits at the fork. Each end is walked back (and forward) to where
     *  the lines are within this of each other, at most [WALK_MAX_M], before the pad. */
    private const val TIGHT_M = 10.0
    private const val WALK_MAX_M = 600.0
    /** A sample of Google's line is on the open route only where the two run within this of
     *  the same way, each read over [WAY_M] either side. */
    private const val SAME_WAY_DEG = 90.0
    private const val WAY_M = 10.0
    /** An open-router maneuver is carried over only when the open route's own path after it
     *  stays on Google's line: checked every [AGREE_STEP_M] for up to [AGREE_M] of its leg. */
    private const val AGREE_M = 400.0
    private const val AGREE_STEP_M = 40.0
    private const val AGREE_OFF_M = 15.0
    private const val AGREE_BACK_M = 80.0
    private const val AGREE_BACK_STEP_M = 20.0
    /** Two tile-named maneuvers this close with the same road are one (a ramp's two bends). */
    private const val SAME_ROAD_M = 150.0
    private const val STEP_M = 20.0
    /** An open-router maneuver has to sit this close to Google's line to be carried over. */
    private const val SNAP_M = 40.0
    private val HARD_TURNS = setOf(ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT)
    private const val UNTRUSTED_BEND_DEG = 50.0
    private const val FLAT_DEG = 20.0
    private const val UTURN_DEG = 100.0
    private const val FLAT_REACH_M = 40.0
    private const val FLAT_CHECK_FROM_M = 50.0
    private const val PLACE_REACH_M = 40.0
    private const val PLACE_REACH_END_M = 150.0
    private const val TRIP_END_M = 400.0
    /** Two maneuvers this close together are the same junction; the open router's is kept. */
    private const val MERGE_M = 30.0
    /** A matched turn that follows a dropped U-turn whose way back is at most this long takes the
     *  line's side (dial `uturnSpurM`; 0 turns the rule off). */
    const val SPUR_M = 60.0
    internal fun spurMaxM(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("uturnSpurM", SPUR_M).coerceIn(0.0, 150.0)
    private val SIDED_TURNS = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
        ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
    )
    private val RIGHT_TURNS = setOf(ManeuverType.TURN_RIGHT, ManeuverType.SHARP_RIGHT, ManeuverType.SLIGHT_RIGHT)

    /** [man] turned to the side [line] bends at [at] (the strongest bend within [FLAT_REACH_M]),
     *  worded as the line turns; as it is when the line agrees or runs straight. */
    private fun onLinesSide(man: Maneuver, line: List<LatLng>, cum: DoubleArray, at: Double): Maneuver {
        var peak = 0.0
        var o = -FLAT_REACH_M
        while (o <= FLAT_REACH_M) {
            val b = app.vela.core.nav.StepAudit.bendAt(line, cum, at + o)
            if (kotlin.math.abs(b) > kotlin.math.abs(peak)) peak = b
            o += 10.0
        }
        if (kotlin.math.abs(peak) < FLAT_DEG || (peak > 0) == (man.type in RIGHT_TURNS)) return man
        val (type0, mod0) = LineNamer.classify(peak)
        val sharp = type0 == ManeuverType.UTURN
        val type = if (sharp) (if (peak > 0) ManeuverType.SHARP_RIGHT else ManeuverType.SHARP_LEFT) else type0
        val mod = if (sharp) (if (peak > 0) "sharp right" else "sharp left") else mod0
        val bare = man.road.isNullOrBlank() || man.instruction == man.instructionNoRoad
        val noRoad = RouteGeometry.osrmPhrase("turn", mod, null, null, null, null)
        return man.copy(
            type = type,
            instruction = if (bare) noRoad else RouteGeometry.osrmPhrase("turn", mod, app.vela.core.nav.instructionRoad(man.road, man.ref), null, null, null),
            instructionNoRoad = noRoad,
        )
    }
    /** Meters along Google's line, padded. */
    data class Stretch(val fromM: Double, val toM: Double)

    /** The length of [line] in meters, on the scale a [Stretch] is measured. */
    fun lengthOf(line: List<LatLng>): Double = if (line.size < 2) 0.0 else cumulative(line).last()

    /**
     * How much of a stretch's match may sit off the line at its start and at its end: [slackM]
     * at an end that is the trip's own, else 0. [lineM] is [lengthOf] the line the stretch was
     * cut from, never the route's stated distance. That figure is not measured along the line:
     * where it runs longer the last stretch loses its slack, and where it runs shorter a stretch
     * that stops short of the end gets it.
     */
    fun tripEndSlack(s: Stretch, lineM: Double, slackM: Double): Pair<Double, Double> =
        (if (s.fromM <= 0.0) slackM else 0.0) to (if (s.toM >= lineM - 1.0) slackM else 0.0)

    /** Where [google] leaves [open], or runs along it the other way, as padded and merged
     *  stretches along [google]. Empty when the two are the same way. */
    fun stretches(google: List<LatLng>, open: List<LatLng>): List<Stretch> {
        if (google.size < 2 || open.size < 2) return emptyList()
        val openCum = cumulative(open)
        val grid = RouteGeometry.SegmentGrid(open, openCum)
        val cum = cumulative(google)
        val total = cum.last()
        val offRuns = ArrayList<Stretch>()
        var start = -1.0
        var m = 0.0
        fun way(line: List<LatLng>, c: DoubleArray, at: Double): Double? {
            val a = pointAt(line, c, (at - WAY_M).coerceAtLeast(0.0))
            val b = pointAt(line, c, (at + WAY_M).coerceAtMost(c.last()))
            if (a.distanceTo(b) < 2.0) return null
            val k = kotlin.math.cos(Math.toRadians(a.lat))
            return Math.toDegrees(kotlin.math.atan2((b.lng - a.lng) * k, b.lat - a.lat))
        }
        // On the open route means near it AND going its way: a line that turns round in the
        // road comes back along the open route's own street the other way, and read as on it,
        // its U-turn was never said.
        fun farFrom(at: Double, tol: Double): Boolean {
            val passes = grid.allAlong(pointAt(google, cum, at), tol)
            if (passes.isEmpty()) return true
            val g = way(google, cum, at) ?: return false
            return passes.none { a ->
                val o = way(open, openCum, a) ?: return@none true
                kotlin.math.abs((g - o + 540.0) % 360.0 - 180.0) < SAME_WAY_DEG
            }
        }
        while (m <= total) {
            val off = farFrom(m, OFF_M)
            if (off && start < 0) start = m
            if (!off && start >= 0) { offRuns += Stretch(start, m); start = -1.0 }
            m += STEP_M
        }
        if (start >= 0) offRuns += Stretch(start, total)
        // Runs a short way apart are one departure: a line that crosses the open route between
        // two aisles of a parking lot is off it the whole way, not twice for 60 m.
        val joined = ArrayList<Stretch>()
        for (r in offRuns) {
            val last = joined.lastOrNull()
            if (last != null && r.fromM - last.toM <= JOIN_GAP_M) joined[joined.lastIndex] = Stretch(last.fromM, r.toM) else joined += r
        }
        val raw = joined.filter { it.toM - it.fromM >= MIN_RUN_M }
        // Walk each end out to where the two lines actually part and meet again.
        val runs = raw.map { r ->
            var a = r.fromM
            while (a > 0.0 && r.fromM - a < WALK_MAX_M && farFrom(a, TIGHT_M)) a -= STEP_M
            var b = r.toM
            while (b < total && b - r.toM < WALK_MAX_M && farFrom(b, TIGHT_M)) b += STEP_M
            Stretch(a.coerceAtLeast(0.0), b.coerceAtMost(total))
        }
        // Pad, clamp, merge what now touches. An end is never left just before or after a
        // corner of the line: the piece handed to the matcher would begin (or end) AT the turn,
        // which then reads as its start and is not said (a left 2 m into a stretch was lost).
        fun clearOfCorner(at: Double, dir: Int): Double {
            var edge = at
            repeat(3) {
                var x = 0.0
                var corner = -1.0
                while (x <= EDGE_CLEAR_M) {
                    val p = edge - dir * x // looking INTO the stretch from its edge
                    if (p in 0.0..total && kotlin.math.abs(app.vela.core.nav.StepAudit.bendAt(google, cum, p)) >= EDGE_BEND_DEG) { corner = p; break }
                    x += 10.0
                }
                if (corner < 0) return edge
                edge = (corner + dir * EDGE_CLEAR_M).coerceIn(0.0, total)
            }
            return edge
        }
        val out = ArrayList<Stretch>()
        for (r in runs) {
            val a = clearOfCorner((r.fromM - PAD_M).coerceAtLeast(0.0), -1); val b = clearOfCorner((r.toM + PAD_M).coerceAtMost(total), 1)
            val last = out.lastOrNull()
            if (last != null && a <= last.toM) out[out.lastIndex] = Stretch(last.fromM, maxOf(last.toM, b)) else out += Stretch(a, b)
        }
        return out
    }

    /**
     * Null when the open route's maneuver [k] can be read out on Google's line: the open route
     * COMES Google's way into it (the 80 m before it, or its "turn left" where it joins the line
     * from a side street is a turn the line does not make) and GOES Google's way after it (up to
     * 400 m of its leg, the end of the leg always sampled, or it is the open router leaving the
     * line: an exit Google does not take peels away slowly). Otherwise how far back and how far
     * on the first disagreement is, as (back, on), 0 for the side that agrees.
     */
    private fun unvouched(
        openMs: List<Maneuver>, k: Int, here: Double, grid: RouteGeometry.SegmentGrid, openLine: List<LatLng>, openCum: DoubleArray,
    ): Pair<Double, Double>? {
        val man = openMs[k]
        val back = minOf(if (k > 0) openMs[k - 1].distanceMeters else 0.0, AGREE_BACK_M)
        var bk = AGREE_BACK_STEP_M
        while (bk <= back) {
            if (grid.along(pointAt(openLine, openCum, here - bk), AGREE_OFF_M) == null) return bk to 0.0
            bk += AGREE_BACK_STEP_M
        }
        val upTo = minOf(man.distanceMeters, AGREE_M)
        var d = minOf(AGREE_STEP_M, upTo)
        while (d <= upTo && upTo > 0.0) {
            if (grid.along(pointAt(openLine, openCum, here + d), AGREE_OFF_M) == null) return 0.0 to d
            d = if (d < upTo && d + AGREE_STEP_M > upTo) upTo else d + AGREE_STEP_M
        }
        return null
    }

    /**
     * [stretches], widened so that NO open-route step is left that cannot be read out: a step
     * outside every stretch that fails [unvouched] gets a stretch of its own around it, out to
     * where the routes part. Without this such a step was simply dropped and, when both routes
     * make the turn and Google leaves that street 200 m later, nobody said it (end-to-end
     * study, 2026-10-02).
     *
     * Then every exit in Google's own steps ([exits], `Route.exitSigns`) and every turn ([turns],
     * `Route.stepNames` with a side) that the open route has no step for gets a stretch around it
     * too, unless one already reaches round it ([googleUncovered]): the stretch's naming then says
     * it. An exit whose gore lay on the open route's part of the line, with Google's line leaving
     * the open route only at a fork on the ramp past it, was never said.
     */
    fun stretchesFor(
        google: List<LatLng>, open: Route,
        exits: List<app.vela.core.model.ExitSign> = emptyList(), turns: List<app.vela.core.model.StepName> = emptyList(),
    ): List<Stretch> {
        val base = stretches(google, open.polyline)
        if (google.size < 2 || open.polyline.size < 2) return base
        val cum = cumulative(google)
        val total = cum.last()
        val grid = RouteGeometry.SegmentGrid(google, cum)
        val openMs = open.maneuvers
        val openCum = cumulative(open.polyline)
        val more = ArrayList<Stretch>(base)
        // Each open step's place on Google's line, for Google's own steps below.
        val openSteps = ArrayList<StepAt>()
        var openAt = 0.0
        for ((k, man) in openMs.withIndex()) {
            val here = openAt
            openAt += man.distanceMeters
            if (k == 0 || k == openMs.lastIndex) continue
            val a = grid.along(man.location, SNAP_M) ?: continue
            openSteps += StepAt(a, man.type, app.vela.core.nav.ExitLabel.of(man.instruction))
            if (base.any { a >= it.fromM && a <= it.toM }) continue
            val (bk, on) = unvouched(openMs, k, here, grid, open.polyline, openCum) ?: continue
            more += Stretch((a - bk - PAD_M).coerceAtLeast(0.0), (a + on + PAD_M).coerceAtMost(total))
        }
        more += googleUncovered(google, cum, grid, openSteps, more, exits, turns)
        if (more.size == base.size) return base
        val out = ArrayList<Stretch>()
        for (r in more.sortedBy { it.fromM }) {
            val last = out.lastOrNull()
            if (last != null && r.fromM <= last.toM) out[out.lastIndex] = Stretch(last.fromM, maxOf(last.toM, r.toM)) else out += r
        }
        return out
    }

    /** A Google turn counts only where its line bends at least this much within [FLAT_REACH_M]:
     *  a corner, not a keep or a lane that drifts aside. */
    private const val GOOGLE_TURN_DEG = 45.0
    /** A step this close to a Google turn's point is that turn. */
    private const val GOOGLE_TURN_M = 60.0

    /** One of Google's own steps with no step for it: [atM] along Google's line, an [exit], a [keep]
     *  (a keep or slight turn off onto another road, where the line need not bend) or a turn, the
     *  side Google gives it ([left], null when it gives none), and for a keep the road its words
     *  name ([road], null when they name none). */
    data class GoogleStep(val atM: Double, val exit: Boolean, val keep: Boolean = false, val left: Boolean? = null, val road: String? = null)

    /** A step placed on Google's line for [googleStepsWithout]: [atM] along it, its [type], and the
     *  exit number its words carry ([app.vela.core.nav.ExitLabel]). */
    data class StepAt(val atM: Double, val type: ManeuverType, val exit: String? = null)

    /** A step with Google's exit number counts for that exit this far either side of its point:
     *  the router's step sits at the gore, Google's where the exit lane starts, and on a captured
     *  Boston line the two were 252 m apart. */
    private const val SAME_EXIT_NUMBER_M = 600.0

    /**
     * Google's own steps on [line] that [steps] (each step's place along [line] and its type) have
     * no step for: an exit of [exits] with none to its side from [EXIT_SIGN_EARLY_M] before its
     * point to [EXIT_SIGN_LATE_M] after (the window [numberOpenExits] reads Google's exits in) and
     * none with its exit number within [SAME_EXIT_NUMBER_M], and a turn of [turns] that has a side, where the line bends at least [GOOGLE_TURN_DEG], with
     * none within [GOOGLE_TURN_M]. Where the line does not bend that much, a keep or a slight turn
     * whose words do not stay on the road ([app.vela.core.model.StepName.kind],
     * [app.vela.core.model.StepName.stays]) still counts, in the exit's window: a split between
     * two freeways bends a few degrees, and Google's point for it is the gore (switch
     * `googleKeepSteps`). A merge, a roundabout or a U-turn counts for either side, and
     * so does any step for an exit whose side Google does not give. A straight on, a start or an
     * arrival counts for none. The trip's own first and last [FLAT_CHECK_FROM_M] are left out.
     */
    fun googleStepsWithout(
        steps: List<StepAt>, line: List<LatLng>,
        exits: List<app.vela.core.model.ExitSign>, turns: List<app.vela.core.model.StepName>,
    ): List<GoogleStep> {
        if (line.size < 2 || (exits.isEmpty() && turns.none { it.left != null })) return emptyList()
        val cum = cumulative(line)
        return googleStepsWithout(steps, line, cum, RouteGeometry.SegmentGrid(line, cum), exits, turns)
    }

    private fun googleStepsWithout(
        steps: List<StepAt>, line: List<LatLng>, cum: DoubleArray, grid: RouteGeometry.SegmentGrid,
        exits: List<app.vela.core.model.ExitSign>, turns: List<app.vela.core.model.StepName>,
    ): List<GoogleStep> {
        val total = cum.last()
        val out = ArrayList<GoogleStep>()
        val keeps = NamingDials.googleKeepSteps()
        for (sg in exits) {
            val g = grid.along(sg.at, SNAP_M) ?: continue
            val number = sg.number?.trim()?.uppercase()
            if (steps.none { s ->
                    (s.atM - g in -EXIT_SIGN_EARLY_M..EXIT_SIGN_LATE_M && saysSide(s.type, sg.left)) ||
                        (number != null && s.exit == number && kotlin.math.abs(s.atM - g) <= SAME_EXIT_NUMBER_M)
                }) out += GoogleStep(g, true, left = sg.left)
        }
        for (sn in turns) {
            val left = sn.left ?: continue
            val g = grid.along(sn.at, SNAP_M) ?: continue
            if (g < FLAT_CHECK_FROM_M || g > total - FLAT_CHECK_FROM_M) continue
            var most = 0.0
            var o = -FLAT_REACH_M
            while (o <= FLAT_REACH_M) {
                most = maxOf(most, kotlin.math.abs(app.vela.core.nav.StepAudit.bendAt(line, cum, g + o)))
                o += 10.0
            }
            if (most < GOOGLE_TURN_DEG) {
                if (!keeps || sn.stays || (sn.kind != app.vela.core.model.StepKind.KEEP && sn.kind != app.vela.core.model.StepKind.SLIGHT)) continue
                if (steps.none { s -> s.atM - g in -EXIT_SIGN_EARLY_M..EXIT_SIGN_LATE_M && saysSide(s.type, left) }) out += GoogleStep(g, false, keep = true, left = left, road = sn.road)
                continue
            }
            if (steps.none { kotlin.math.abs(it.atM - g) <= GOOGLE_TURN_M && saysSide(it.type, left) }) out += GoogleStep(g, false, left = left)
        }
        return out.sortedBy { it.atM }
    }

    /** Whether a step of type [t] can be the one Google gives to side [left] (null: either). */
    private fun saysSide(t: ManeuverType, left: Boolean?): Boolean = when (t) {
        ManeuverType.MERGE, ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT, ManeuverType.UTURN -> true
        ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT,
        ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT -> left != false
        ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT,
        ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT -> left != true
        else -> false
    }

    /**
     * The stretches [stretchesFor] adds for Google's own steps that the open route ([openSteps],
     * each step's place on [google] and its type) has no step for ([googleStepsWithout]). An exit
     * or a keep gets one from [EXIT_SIGN_EARLY_M] plus [PAD_M] before Google's point to
     * [EXIT_SIGN_LATE_M] plus [PAD_M] after, so that wherever its gore is in that window the slice
     * reaches the road before it; a turn gets [PAD_M] either side. None where a stretch in [have]
     * already reaches from that start to the window's end (to [PAD_M] past a turn).
     */
    private fun googleUncovered(
        google: List<LatLng>, cum: DoubleArray, grid: RouteGeometry.SegmentGrid, openSteps: List<StepAt>,
        have: List<Stretch>, exits: List<app.vela.core.model.ExitSign>, turns: List<app.vela.core.model.StepName>,
    ): List<Stretch> {
        val total = cum.last()
        val out = ArrayList<Stretch>()
        for (g in googleStepsWithout(openSteps, google, cum, grid, exits, turns)) {
            val wide = g.exit || g.keep
            val from = (g.atM - (if (wide) EXIT_SIGN_EARLY_M else 0.0) - PAD_M).coerceAtLeast(0.0)
            val reach = (g.atM + if (wide) EXIT_SIGN_LATE_M else PAD_M).coerceAtMost(total)
            if ((have + out).any { it.fromM <= from && it.toM >= reach }) continue
            out += Stretch(from, (g.atM + (if (wide) EXIT_SIGN_LATE_M else 0.0) + PAD_M).coerceAtMost(total))
        }
        return out
    }

    /** Whether every point of [piece], every [STEP_M], is within [tolM] of [line]. */
    internal fun staysNear(piece: List<LatLng>, line: List<LatLng>, tolM: Double): Boolean {
        if (piece.size < 2 || line.size < 2) return true
        val grid = RouteGeometry.SegmentGrid(line, cumulative(line))
        val cum = cumulative(piece)
        var m = 0.0
        while (m <= cum.last()) {
            if (grid.along(pointAt(piece, cum, m), tolM) == null) return false
            m += STEP_M
        }
        return grid.along(piece.last(), tolM) != null
    }

    /** The piece of [line] between [fromM] and [toM] along it. */
    fun slice(line: List<LatLng>, fromM: Double, toM: Double): List<LatLng> {
        val cum = cumulative(line)
        val out = ArrayList<LatLng>()
        out += pointAt(line, cum, fromM)
        for (k in line.indices) if (cum[k] > fromM && cum[k] < toM) out += line[k]
        out += pointAt(line, cum, toM)
        return out
    }

    /**
     * [google] with maneuvers stitched from [open] (outside the stretches) and from [named]
     * (inside them; each list is LineNamer's maneuvers for that stretch's slice, DEPART and ARRIVE
     * included, in order). With no stretches at all the open router's steps are put on Google's
     * line as they are (a leg of a trip with stops, [StopLegs]). Null when the result would not
     * start with a departure and end with an arrival, which means a piece could not be placed.
     */
    fun stitch(google: Route, open: Route, named: List<Pair<Stretch, List<Maneuver>>>, untrusted: List<Stretch> = emptyList()): Route? {
        val g = google.polyline
        if (g.size < 2) return null
        val cum = cumulative(g)
        val total = cum.last()
        val grid = RouteGeometry.SegmentGrid(g, cum)
        fun inStretch(a: Double) = named.any { (s, _) -> a >= s.fromM && a <= s.toM }

        data class At(val m: Double, val man: Maneuver, val fromOpen: Boolean)
        val all = ArrayList<At>()
        // Name changes whose maneuver is not kept, at meters along Google's line: they go to
        // whichever kept step runs past that point. Dropped with their step, a road that changed
        // its name partway along a stretch kept the old name on the pill for kilometers.
        val carried = ArrayList<Pair<Double, app.vela.core.model.RoadRename>>()
        val openMs = open.maneuvers
        val openLine = open.polyline
        val openCum = cumulative(openLine)
        // An open-router step's renames, placed on Google's line where the two routes agree.
        fun carryOpen(here: Double, renames: List<app.vela.core.model.RoadRename>) {
            for (r in renames) {
                val at = grid.along(pointAt(openLine, openCum, here + r.atMeters), SNAP_M) ?: continue
                if (!inStretch(at)) carried += at to r
            }
        }
        var openAt = 0.0 // where this maneuver sits along the OPEN route (its steps tile that line)
        for ((k, man) in openMs.withIndex()) {
            val here = openAt
            openAt += man.distanceMeters
            val a = when {
                k == 0 && man.type == ManeuverType.DEPART -> 0.0
                k == openMs.lastIndex && man.type == ManeuverType.ARRIVE -> total
                else -> grid.along(man.location, SNAP_M) ?: run { carryOpen(here, man.renames); null } ?: continue
            }
            if (inStretch(a)) { carryOpen(here, man.renames); continue }
            // Only a step the open route both arrives at and leaves along Google's line
            // (stretchesFor has already put the others inside a stretch; this is the backstop).
            // (The trip's own start and end are places, not turns: they stay whichever way the
            // open route goes next. Without them the route cannot be put together at all.)
            val end = (k == 0 && man.type == ManeuverType.DEPART) || (k == openMs.lastIndex && man.type == ManeuverType.ARRIVE)
            // Every open step's renames are also placed on Google's line: one past where a kept
            // step's leg now ends belongs to the step after it (withCarried drops the repeats).
            carryOpen(here, man.renames)
            if (end || unvouched(openMs, k, here, grid, openLine, openCum) == null) all += At(a, man, true)
        }
        val spurMax = spurMaxM()
        for ((s, ms) in named) {
            var pos = 0.0
            var drift = 0.0   // how far the placed turns have run ahead of the summed step lengths
            var prevLen = 0.0
            var lastPlaced = s.fromM
            var spurBack = Double.NaN // meters back from a U-turn just dropped (the line does not turn round)
            for (man0 in ms) {
                val afterSpur = spurBack
                spurBack = Double.NaN
                var man = man0
                // Where the turn IS on Google's line, when that is near where the steps' lengths
                // put it: the matched path and the line differ in length by a few percent, and
                // adding lengths up put a turn 100 m early by the end of a long stretch.
                // The search is a WINDOW along the line around where the lengths (plus the drift
                // so far) put the turn, sized by the step just driven: the nearest point of the
                // whole line is the wrong pass when the line goes round a block.
                val byLength = s.fromM + pos + drift
                // Wider in the first and last stretch of a trip, where the match is allowed to go
                // round by the street while the line cuts through a lot and the lengths disagree
                // by more. Never before the turn placed just before it: the order is the matcher's.
                val tripEnd = (s.fromM <= 0.0 && byLength < TRIP_END_M) || (s.toM >= total - 1.0 && byLength > total - TRIP_END_M)
                val reach = if (tripEnd) PLACE_REACH_END_M else maxOf(PLACE_REACH_M, prevLen * 0.08)
                // (The window can come out empty: a dropped flat turn moves lastPlaced on and not
                // the drift, so the turn before it can sit past where the lengths put this one.)
                val lo = maxOf(byLength - reach, lastPlaced)
                val a = (alongNear(g, cum, man.location, lo, maxOf(byLength + reach, lo), SNAP_M) ?: byLength).coerceAtLeast(lastPlaced)
                lastPlaced = a
                // Where the match is known to be off the line, nothing it says is used; the
                // line's own corners are read there instead (below).
                if (man.type != ManeuverType.DEPART && man.type != ManeuverType.ARRIVE && untrusted.any { a >= it.fromM && a <= it.toM }) {
                    drift += a - byLength; pos += man.distanceMeters; prevLen = man.distanceMeters; continue
                }
                // A hard turn is said only where Google's line turns. The matcher can open a
                // piece that starts at a junction on the cross street and "turn left" onto the
                // road the line was on all along (seen at the end of an exit ramp, 2026-10-02).
                // (Any bend counts for a left or right, not only one its own way: a right and a
                // left 20 m apart net out to nothing in either's window, and both are real.)
                // A U-turn needs the line to come back on itself: near a destination the match
                // can overshoot and turn round where Google's line simply turns in.
                val uturn = man.type == ManeuverType.UTURN
                if ((man.type in HARD_TURNS || uturn) && a > FLAT_CHECK_FROM_M && a < total - FLAT_CHECK_FROM_M) {
                    var most = 0.0
                    var o = -FLAT_REACH_M
                    while (o <= FLAT_REACH_M) {
                        val bnd = app.vela.core.nav.StepAudit.bendAt(g, cum, a + o)
                        most = maxOf(most, kotlin.math.abs(bnd))
                        o += 10.0
                    }
                    if (most < (if (uturn) UTURN_DEG else FLAT_DEG)) {
                        man.renames.forEach { carried += (a + it.atMeters) to it }
                        if (uturn) spurBack = man.distanceMeters
                        pos += man.distanceMeters; prevLen = man.distanceMeters; continue
                    }
                }
                // A turn right after a U-turn the line does not make is the match's way off a
                // divided road whose cross street the map joins to the far side only: it drives
                // past the junction, turns round and turns into the street, and that turn's side
                // is against the reversed heading ("Turn right" where the line turns left). It
                // takes the line's side.
                if (!afterSpur.isNaN() && afterSpur <= spurMax && man.type in SIDED_TURNS) man = onLinesSide(man, g, cum, a)
                drift += a - byLength
                prevLen = man.distanceMeters
                pos += man.distanceMeters
                // The slice's own ends are real only where the slice starts or ends the trip. A
                // dropped start's renames (the road changing its name before the slice's first
                // turn) stay, at their place on the line.
                if (man.type == ManeuverType.DEPART && s.fromM > 0.0) {
                    man.renames.forEach { carried += (s.fromM + it.atMeters) to it }
                    continue
                }
                if (man.type == ManeuverType.ARRIVE && s.toM < total) continue
                // The trip's own start is at 0 and its end at the end, wherever the matched path's
                // ends project to: every step is found by adding up the lengths before it, so a
                // start pinned 95 m in (a line that loops before setting off) put every later
                // turn 95 m early (a captured Paris trip, 2026-10-02).
                all += At(if (man.type == ManeuverType.ARRIVE) total else if (man.type == ManeuverType.DEPART) 0.0 else a, man, false)
            }
        }
        for (u in untrusted) {
            var x = u.fromM
            while (x <= u.toM) {
                val b = app.vela.core.nav.StepAudit.bendAt(g, cum, x)
                if (kotlin.math.abs(b) < UNTRUSTED_BEND_DEG) { x += 10.0; continue }
                var peak = x; var peakB = b
                var y = x + 10.0
                while (y <= minOf(x + 60.0, u.toM)) { val by = app.vela.core.nav.StepAudit.bendAt(g, cum, y); if (kotlin.math.abs(by) > kotlin.math.abs(peakB)) { peak = y; peakB = by }; y += 10.0 }
                x = peak + 60.0
                if (all.any { kotlin.math.abs(it.m - peak) <= 50.0 }) continue
                val mod = if (peakB > 0) "right" else "left"
                val text = RouteGeometry.osrmPhrase("turn", mod, null, null, null, null)
                all += At(peak, Maneuver(RouteGeometry.osrmType("turn", mod), text, pointAt(g, cum, peak), 0.0, 0.0, instructionNoRoad = text), false)
            }
        }
        all.sortBy { it.m }
        val kept = ArrayList<At>()
        for (x in all) {
            val last = kept.lastOrNull()
            // One junction told by both sources. Two turns from the SAME source that close are
            // two turns (right, then left onto the street 20 m on) and both stay.
            if (last != null && x.fromOpen != last.fromOpen && x.m - last.m < MERGE_M && x.man.type != ManeuverType.ARRIVE && last.man.type != ManeuverType.DEPART) {
                if (x.fromOpen && !last.fromOpen) kept[kept.lastIndex] = x
                continue
            }
            // A ramp's two bends, both named for the road it reaches: one instruction.
            if (last != null && !x.fromOpen && !last.fromOpen && x.m - last.m < SAME_ROAD_M &&
                x.man.road != null && x.man.road == last.man.road && x.man.type == last.man.type && x.man.type !in HARD_TURNS) continue
            kept += x
        }
        if (kept.size < 2 || kept.first().man.type != ManeuverType.DEPART || kept.last().man.type != ManeuverType.ARRIVE) return null
        // Where a stretch gives way to the open route the car is on the open route's road, whichever
        // step the stretch ended on ([withRoadFrom]).
        val openGrid by lazy { RouteGeometry.SegmentGrid(openLine, openCum) }
        val ends = if (!NamingDials.seamRoad()) emptyList() else named.mapNotNull { (s, _) ->
            val at = s.toM + SEAM_PAST_M
            if (at >= total) return@mapNotNull null
            val along = openGrid.along(pointAt(g, cum, at), SNAP_M) ?: return@mapNotNull null
            var o = 0.0
            val on = openMs.firstOrNull { m -> (along < o + m.distanceMeters).also { if (!it) o += m.distanceMeters } } ?: return@mapNotNull null
            val (road, ref) = on.roadAt(along - o)
            if (road.isNullOrBlank() && ref.isNullOrBlank()) null else at to app.vela.core.model.RoadRename(0.0, road, ref)
        }
        val dur = google.durationSeconds
        val out = kept.mapIndexed { k, x ->
            val from = if (k == 0) 0.0 else x.m // the first step starts the line, whatever it is
            val len = if (k == kept.lastIndex) 0.0 else (kept[k + 1].m - from).coerceAtLeast(0.0)
            x.man.copy(
                location = if (x.man.type == ManeuverType.ARRIVE) g.last() else if (k == 0) g.first() else x.man.location,
                distanceMeters = len,
                durationSeconds = if (total > 0.0) dur * len / total else 0.0,
                // A name change the open router placed farther along its own leg than this leg now
                // runs is dropped; a carried one inside this leg is added.
                renames = withCarried(x.man, len, carried.filter { it.first >= from && it.first < from + len }.map { (at, r) -> r.copy(atMeters = at - from) }),
            ).let { m -> ends.filter { it.first >= from && it.first < from + len }.fold(m) { a, (at, r) -> withRoadFrom(a, at - from, r) } }
        }
        // Across the seam between the two sources, the rule each applies inside its own steps: a
        // plain turn onto the road the step before has just named is said without the name
        // ("onto X" twice reads as two streets called X).
        val said = out.mapIndexed { k, m ->
            val prev = out.getOrNull(k - 1)
            if (prev != null && kept[k].fromOpen != kept[k - 1].fromOpen && m.type in HARD_TURNS &&
                !m.road.isNullOrBlank() && m.road.equals(prev.road, ignoreCase = true) && prev.renames.isEmpty() &&
                m.instructionNoRoad != null && prev.instructionNoRoad != null && prev.instruction != prev.instructionNoRoad
            ) m.copy(instruction = m.instructionNoRoad) else m
        }
        val numbered = headRefs(
            numberOpenExits(said, kept.map { it.m }, kept.map { it.fromOpen }, google.exitSigns) { grid.along(it, SNAP_M) },
            kept.map { it.m }, google.stepNames,
        ) { grid.along(it, SNAP_M) }
        // A fork on an exit's ramp that only follows the exit's sign is folded into it where
        // Google's own steps have none near it (RouteGeometry.foldSignedForks).
        val googleAt = google.stepPoints.mapNotNull { grid.along(it, SNAP_M) }
        val shaped = RouteGeometry.stayOnForks(RouteGeometry.foldTurnLanes(google.polyline, RouteGeometry.foldSameRoadMerges(numbered)))
        val shapedAt = shaped.runningFold(0.0) { acc, m -> acc + m.distanceMeters }
        val folded = if (googleAt.isEmpty()) shaped else RouteGeometry.foldSignedForks(shaped) { i ->
            googleAt.none { kotlin.math.abs(it - shapedAt[i]) <= GOOGLE_SILENT_M }
        }
        return google.copy(
            legs = listOf(RouteLeg(google.distanceMeters, google.durationSeconds, google.durationInTrafficSeconds, RouteGeometry.lanesToNextFork(RouteGeometry.exitTowardNext(folded)))),
            provisional = false,
            abbreviatedSteps = false,
            source = RouteSource.GOOGLE_HYBRID,
            // The open route's freeway diverges; NavEngine keeps the ones on Google's line.
            diverges = open.diverges,
            passLanes = open.passLanes,
        )
    }

    /** A fork with one of Google's steps this close is one Google says ([stitch]). */
    private const val GOOGLE_SILENT_M = 300.0

    /** Google's exit is the open router's exit seen this far later or earlier along the line
     *  (the router's step sits where the ramp parts, Google's where the exit lane starts): the
     *  same window LineNamer gives the tiles' exits. */
    private const val EXIT_SIGN_EARLY_M = 150.0
    private const val EXIT_SIGN_LATE_M = 400.0
    /** The steps a Google exit can be ([numberOpenExits]). */
    private val EXIT_LIKE = setOf(
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
    )

    /**
     * Exit steps carried over from the open router ([fromOpen]) with no exit number take the
     * number of Google's exit at the same place ([signs], `Route.exitSigns`), and keep their own
     * sign text. The open router (the OSRM server) has a number only where OpenStreetMap marks
     * the junction on its way, and Google's exits were only applied inside the stretches
     * (LineNamer): a faster route whose exit sat outside every stretch said
     * "Take the exit toward ..." where the first route had said its number (user drive
     * 2026-12-02). A sign belongs to the ramp, fork or keep nearest it along the line, from either
     * source: an on-ramp a few hundred meters past the exit Google takes is not that exit, and
     * did not take its number. [at] is each step's place along Google's line, [along] places a
     * sign there.
     */
    internal fun numberOpenExits(
        ms: List<Maneuver>, at: List<Double>, fromOpen: List<Boolean>,
        signs: List<app.vela.core.model.ExitSign>, along: (LatLng) -> Double?,
    ): List<Maneuver> {
        val placed = signs.filter { !it.number.isNullOrBlank() }.mapNotNull { sg -> along(sg.at)?.let { it to sg } }
        if (placed.isEmpty()) return ms
        val exitLike = ms.indices.filter { ms[it].type in EXIT_LIKE && at.getOrNull(it) != null }
        val used = HashSet<Int>()
        return ms.mapIndexed { k, m ->
            if (!fromOpen.getOrElse(k) { false } || (m.type != ManeuverType.RAMP_LEFT && m.type != ManeuverType.RAMP_RIGHT) ||
                app.vela.core.nav.ExitLabel.of(m.instruction) != null) return@mapIndexed m
            val here = at.getOrNull(k) ?: return@mapIndexed m
            val best = placed.indices.filter { it !in used && here - placed[it].first in -EXIT_SIGN_EARLY_M..EXIT_SIGN_LATE_M }
                .filter { p -> exitLike.minByOrNull { kotlin.math.abs(at[it] - placed[p].first) } == k }
                .minByOrNull { kotlin.math.abs(here - placed[it].first) } ?: return@mapIndexed m
            val number = placed[best].second.number!!
            val text = withExitNumber(m.instruction, number) ?: return@mapIndexed m
            used += best
            m.copy(instruction = text, instructionNoRoad = m.instructionNoRoad?.let { withExitNumber(it, number) ?: it })
        }
    }

    /**
     * A step onto a numbered road takes the compass letter Google's step at the same place signs
     * that number with ("Turn right onto CA-1 N"), as `Maneuver.refHeading`: the turn card's shield
     * then says "NORTH" beside the number, as Google's does. The map data has the number without a
     * direction. A Google step counts from [HEADING_EARLY_M] before the step to [HEADING_LATE_M]
     * after it, and only for the same route number. A silent rename onto a number takes the letter
     * the same way, as `RoadRename.refHeading`, and so does the stretch that leads into an arrival
     * on the same number ([headIntoArrival]). [at] is each step's place along Google's line,
     * [along] places Google's steps there.
     */
    internal fun headRefs(
        ms: List<Maneuver>, at: List<Double>, names: List<app.vela.core.model.StepName>, along: (LatLng) -> Double?,
    ): List<Maneuver> {
        data class Signed(val at: Double, val route: Pair<String, String>, val letter: String)
        val placed = names.flatMap { n ->
            n.road.orEmpty().split('/').mapNotNull { part ->
                val letter = app.vela.core.nav.parseRouteRef(part).direction ?: return@mapNotNull null
                val route = app.vela.core.nav.routeKey(part) ?: return@mapNotNull null
                along(n.at)?.let { Signed(it, route, letter) }
            }
        }
        if (placed.isEmpty()) return ms
        fun letterAt(ref: String?, p: Double): String? {
            val r = ref?.takeIf { it.isNotBlank() } ?: return null
            if (app.vela.core.nav.parseRouteRef(r).direction != null) return null
            val route = app.vela.core.nav.routeKey(r) ?: return null
            return placed.filter { it.route == route && it.at - p in -HEADING_EARLY_M..HEADING_LATE_M }
                .minByOrNull { kotlin.math.abs(it.at - p) }?.letter
        }
        val out = ms.mapIndexed { k, m ->
            val here = at.getOrNull(k) ?: return@mapIndexed m
            val head = m.refHeading ?: letterAt(m.ref, here)
            val renames = m.renames.map { x ->
                if (x.refHeading != null) x else letterAt(x.ref, here + x.atMeters)?.let { x.copy(refHeading = it) } ?: x
            }
            if (head == m.refHeading && renames == m.renames) m else m.copy(refHeading = head, renames = renames)
        }
        return headIntoArrival(out)
    }

    /**
     * An arrival on a numbered road that has Google's letter gives it to the stretch leading into
     * it, when that stretch has the same number and no letter of its own. Google names the road at
     * the destination ("Arrive ... CA-1 N") but often has no step where a number begins with no
     * turn. The letter goes on the rename that starts the stretch, or on the maneuver when the
     * stretch is its whole leg.
     */
    private fun headIntoArrival(ms: List<Maneuver>): List<Maneuver> {
        var out = ms
        for (k in 1 until ms.size) {
            val end = ms[k]
            if (end.type != ManeuverType.ARRIVE) continue
            val letter = end.refHeading ?: continue
            val route = end.ref?.let { app.vela.core.nav.routeKey(it) } ?: continue
            val m = out[k - 1]
            fun on(ref: String?) = ref != null && app.vela.core.nav.routeKey(ref) == route
            if (!on(m.roadAt(m.distanceMeters).second)) continue
            if (m.shieldRefAt(m.distanceMeters)?.let { app.vela.core.nav.parseRouteRef(it).direction } != null) continue
            var i = m.renames.size
            while (i > 0 && on(m.renames[i - 1].ref)) i--
            val led = if (i < m.renames.size && !(i == 0 && on(m.ref))) {
                m.copy(renames = m.renames.mapIndexed { j, x -> if (j == i) x.copy(refHeading = letter) else x })
            } else {
                m.copy(refHeading = letter)
            }
            out = out.toMutableList().also { it[k - 1] = led }
        }
        return out
    }

    /** [headRefs] for a whole route whose steps went out as the router gave them (Google's line ran
     *  along the open route the whole way, so nothing was stitched): each step's place is the sum of
     *  the steps before it, and Google's steps are placed on the route's own line. */
    fun headRoute(route: Route, names: List<app.vela.core.model.StepName>): Route {
        if (names.isEmpty() || route.polyline.size < 2) return route
        val cum = cumulative(route.polyline)
        val grid = RouteGeometry.SegmentGrid(route.polyline, cum)
        var at = 0.0
        val legs = route.legs.map { leg ->
            val pos = leg.maneuvers.map { m -> at.also { at += m.distanceMeters } }
            leg.copy(maneuvers = headRefs(leg.maneuvers, pos, names) { grid.along(it, SNAP_M) })
        }
        return if (legs == route.legs) route else route.copy(legs = legs)
    }

    /** [numberOpenExits] for a whole route whose steps went out as the router gave them (Google's
     *  line ran along the open route the whole way, one of the open router's other routes, a
     *  snap): each step's place is the sum of the steps before it, and Google's exits [signs] are
     *  placed on the route's own line, so one off it numbers nothing. */
    fun numberRoute(route: Route, signs: List<app.vela.core.model.ExitSign>): Route {
        if (signs.none { !it.number.isNullOrBlank() } || route.polyline.size < 2) return route
        val cum = cumulative(route.polyline)
        val grid = RouteGeometry.SegmentGrid(route.polyline, cum)
        var at = 0.0
        val legs = route.legs.map { leg ->
            val pos = leg.maneuvers.map { m -> at.also { at += m.distanceMeters } }
            leg.copy(maneuvers = numberOpenExits(leg.maneuvers, pos, leg.maneuvers.map { true }, signs) { grid.along(it, SNAP_M) })
        }
        return if (legs == route.legs) route else route.copy(legs = legs)
    }

    /** How far before a step Google's step can sit and still sign its road: its ramp step starts
     *  where the ramp leaves, the open router's merge where the ramp joins. */
    private const val HEADING_EARLY_M = 400.0
    /** ...and after it. */
    private const val HEADING_LATE_M = 150.0

    /** [instruction], an exit or ramp step in the app's language, said as exit [number] with the
     *  same sign text; null when it is not one of those phrases. */
    internal fun withExitNumber(instruction: String, number: String): String? {
        val mark = "\u0001"
        for (type in listOf("off ramp", "ramp")) for (mod in listOf(null, "right", "left", "slight right", "slight left")) {
            if (instruction == RouteGeometry.osrmPhrase(type, mod, null, null, null, null)) {
                return RouteGeometry.osrmPhrase("off ramp", mod, null, null, number, null)
            }
            val tmpl = RouteGeometry.osrmPhrase(type, mod, null, mark, null, null)
            val i = tmpl.indexOf(mark)
            if (i < 0) continue
            val pre = tmpl.substring(0, i)
            val post = tmpl.substring(i + mark.length)
            if (instruction.length > pre.length + post.length && instruction.startsWith(pre) && instruction.endsWith(post)) {
                val dest = instruction.substring(pre.length, instruction.length - post.length)
                return RouteGeometry.osrmPhrase("off ramp", mod, null, dest, number, null)
            }
        }
        return null
    }

    /** Past a stretch's end this far the open route's road is read ([stitch]). */
    private const val SEAM_PAST_M = 1.0

    /** [m] on the road [r] from [atM] on, when it knows no road of its own there. A stretch that ends on
     *  an on-ramp has a ramp step with no name, and the freeway after it is the open route's: with
     *  no road the pill was blank for the length of the freeway and a keep on it had nothing to stay
     *  on ("Keep right"). */
    private fun withRoadFrom(m: Maneuver, atM: Double, r: app.vela.core.model.RoadRename): Maneuver {
        val (road, ref) = m.roadAt(atM)
        if (!road.isNullOrBlank() || !ref.isNullOrBlank()) return m
        return m.copy(renames = (m.renames + r.copy(atMeters = atM)).sortedBy { it.atMeters })
    }

    /** [m]'s renames inside [len], with [extra] added in order. A rename to the name already in
     *  effect, or a repeat within [RENAME_DUP_M] of one with the same name, is left out. */
    private fun withCarried(m: Maneuver, len: Double, extra: List<app.vela.core.model.RoadRename>): List<app.vela.core.model.RoadRename> {
        val all = (m.renames.filter { it.atMeters < len } + extra).sortedBy { it.atMeters }
        if (extra.isEmpty()) return all
        val out = ArrayList<app.vela.core.model.RoadRename>()
        var name = m.road; var ref = m.ref
        for (r in all) {
            if (r.road.equals(name, ignoreCase = true) && (r.ref ?: ref) == ref) continue
            if (out.lastOrNull()?.let { it.road.equals(r.road, ignoreCase = true) && r.atMeters - it.atMeters < RENAME_DUP_M } == true) continue
            out += r; name = r.road; ref = r.ref
        }
        return out
    }
    private const val RENAME_DUP_M = 60.0

    /**
     * The line to draw for a hybrid route: OpenStreetMap geometry wherever there is some. Outside
     * the [stretches] (where [google] runs along [open] within [OFF_M]) each run of Google's line is
     * replaced by the open route's own stretch between the same two points; inside a stretch the
     * matched road shape from [shapes] when it has one, else Google's line. A piece that does not
     * line up (its ends more than [DRAW_JOIN_M] from Google's, or a length off by more than a
     * third) keeps Google's line, so the result can never take a different way than Google's.
     * A piece left on Google's line goes through [nudge] when one is given ([RoadCenter]: moved
     * onto the middle of the map's roads where one is close enough).
     */
    fun drawLine(
        google: List<LatLng>, open: List<LatLng>, stretches: List<Stretch>, shapes: Map<Stretch, List<LatLng>>,
        nudge: ((List<LatLng>) -> List<LatLng>)? = null,
    ): List<LatLng>? {
        if (google.size < 2 || open.size < 2) return null
        val gCum = cumulative(google)
        val total = gCum.last()
        val oCum = cumulative(open)
        val oTotal = oCum.last()
        val out = ArrayList<LatLng>()
        fun add(pts: List<LatLng>) { for (p in pts) if (out.isEmpty() || out.last().distanceTo(p) > 0.05) out += p }
        // Runs along Google's line: shared runs between the stretches, then the stretches.
        val sorted = stretches.sortedBy { it.fromM }
        var at = 0.0
        var oAt = 0.0 // how far along the open route the drawing has come (monotonic)
        fun shared(a: Double, b: Double) {
            if (b - a < 1.0) return
            val gPiece = slice(google, a, b)
            val pa = pointAt(google, gCum, a); val pb = pointAt(google, gCum, b)
            val oa = alongNear(open, oCum, pa, maxOf(0.0, oAt - 30.0), minOf(oTotal, oAt + (b - a) + 400.0), DRAW_JOIN_M)
            val ob = oa?.let { alongNear(open, oCum, pb, it, minOf(oTotal, it + (b - a) * 1.5 + 100.0), DRAW_JOIN_M) }
            if (oa == null || ob == null || ob <= oa || kotlin.math.abs((ob - oa) - (b - a)) > (b - a) / 3.0 + 10.0) { add(nudge?.invoke(gPiece) ?: gPiece); return }
            val oPiece = slice(open, oa, ob)
            oAt = ob
            // [stretches] only asks whether Google's line stays near the open route. An open
            // route that takes an exit and the entrance straight back stays near Google's line
            // all the way (the ramps run beside the motorway, the bridge crosses it), so the
            // loop has to be caught from this side: such a run is drawn on Google's line.
            if (!staysNear(oPiece, gPiece, OFF_M)) { add(nudge?.invoke(gPiece) ?: gPiece); return }
            add(oPiece)
        }
        for (s in sorted) {
            shared(at, s.fromM)
            val gPiece = slice(google, s.fromM, s.toM)
            val shape = shapes[s]
            val len = s.toM - s.fromM
            if (shape != null && shape.size >= 2 &&
                shape.first().distanceTo(gPiece.first()) <= DRAW_JOIN_M && shape.last().distanceTo(gPiece.last()) <= DRAW_JOIN_M &&
                kotlin.math.abs(cumulative(shape).last() - len) <= len / 3.0 + 10.0
            ) add(shape) else add(shape?.let { splice(gPiece, it) } ?: nudge?.invoke(gPiece) ?: gPiece)
            // The open route rejoins somewhere past the stretch: find it from there.
            alongNear(open, oCum, gPiece.last(), oAt, oTotal, OFF_M * 2)?.let { oAt = it }
            at = s.toM
        }
        shared(at, total)
        return out.takeIf { it.size >= 2 }
    }
    private const val DRAW_JOIN_M = 25.0
    /** How near Google's line must run to a matched road shape to be drawn on it ([splice]). */
    private const val SPLICE_NEAR_M = 9.0

    /**
     * A matched road shape whose ends do not meet the stretch's ends (a trip that starts in a lot,
     * a match that gives up before the stretch does): the part of Google's line that runs along
     * the shape is drawn on the shape, the rest stays Google's. Google draws its line in the
     * driving lane, a few meters to one side of the road's middle, which on a road-width stripe
     * reads as the route hanging off the street (2026-10-04). Null when the two never run together
     * or the lengths disagree.
     */
    internal fun splice(gPiece: List<LatLng>, shape: List<LatLng>): List<LatLng>? {
        if (gPiece.size < 2 || shape.size < 2) return null
        val sCum = cumulative(shape)
        val gCum = cumulative(gPiece)
        val on = gPiece.map { alongNear(shape, sCum, it, 0.0, sCum.last(), SPLICE_NEAR_M) }
        val i = on.indexOfFirst { it != null }
        val j = on.indexOfLast { it != null }
        if (i < 0 || j <= i) return null
        val a = on[i]!!; val b = on[j]!!
        val gLen = gCum[j] - gCum[i]
        if (b <= a || gLen < 20.0 || kotlin.math.abs((b - a) - gLen) > gLen / 3.0 + 10.0) return null
        return gPiece.subList(0, i) + slice(shape, a, b) + gPiece.subList(j + 1, gPiece.size)
    }

    /** Along-distance of the point of [line] nearest [p] between [lo] and [hi] meters along it,
     *  or null when nothing there is within [tolM]. */
    private fun alongNear(line: List<LatLng>, cum: DoubleArray, p: LatLng, lo: Double, hi: Double, tolM: Double): Double? {
        if (hi < lo) return null
        val k = kotlin.math.cos(Math.toRadians(p.lat))
        var best: Double? = null
        var bestD = tolM
        for (i in 0 until line.size - 1) {
            if (cum[i + 1] < lo) continue
            if (cum[i] > hi) break
            val a = line[i]; val b = line[i + 1]
            val bx = (b.lng - a.lng) * k; val by = b.lat - a.lat
            val px = (p.lng - a.lng) * k; val py = p.lat - a.lat
            val len2 = bx * bx + by * by
            val t = if (len2 <= 0.0) 0.0 else ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
            val along = (cum[i] + (cum[i + 1] - cum[i]) * t).coerceIn(lo, hi)
            val q = pointAt(line, cum, along)
            val d = q.distanceTo(p)
            if (d < bestD) { bestD = d; best = along }
        }
        return best
    }

    private fun cumulative(line: List<LatLng>): DoubleArray {
        val cum = DoubleArray(line.size)
        for (i in 1 until line.size) cum[i] = cum[i - 1] + line[i - 1].distanceTo(line[i])
        return cum
    }

    private fun pointAt(line: List<LatLng>, cum: DoubleArray, m: Double): LatLng {
        if (m <= 0.0) return line.first()
        if (m >= cum.last()) return line.last()
        val i = app.vela.core.nav.RouteProjection.segmentEnd(cum, m)
        val seg = cum[i] - cum[i - 1]
        val f = if (seg <= 0.0) 0.0 else (m - cum[i - 1]) / seg
        return LatLng(line[i - 1].lat + (line[i].lat - line[i - 1].lat) * f, line[i - 1].lng + (line[i].lng - line[i - 1].lng) * f)
    }
}
