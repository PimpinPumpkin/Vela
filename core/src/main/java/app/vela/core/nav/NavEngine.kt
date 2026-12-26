package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure turn-by-turn logic: given a [Route], the previous [NavState] and a fresh
 * location, return the next state plus any [NavEvent]s (voice lines, reroute
 * request, arrival). Pure and side-effect free so it unit-tests without Android
 * — the ViewModel feeds it the location stream and performs the events.
 */
object NavEngine {
    private const val OFF_ROUTE_M = 40.0      // was 45; moving GPS error is <20 m + a lane offset,
                                              // and the corridor width is most of the wrong-turn lag
                                              // on shallow-angle divergences (user 2026-07-15)
    private const val OFF_ROUTE_HITS = 3      // debounce GPS jitter before rerouting (was 4 - a
                                              // moving fix >40 m off three times running is real)
    private const val FAR_OFF_M = 90.0        // this far off counts toward a reroute at ANY speed
                                              // (parking-lot creep sits under the moving floor);
                                              // while MOVING it also counts DOUBLE - >90 m is never
                                              // jitter, so a clear wrong road reroutes in ~2 fixes
    private const val ARRIVE_RADIUS_M = 25.0
    /** The step advances no farther than this from its turn at a crawl or a standstill. */
    private const val ADVANCE_MIN_M = 5.0

    /** Meters out from a turn at which its line at the turn plays: about 2.5 s at [v] m/s. */
    internal fun turnNowM(v: Double): Double = (v * 2.5).coerceIn(ARRIVE_RADIUS_M, 90.0)

    /** Meters out from a turn at which the step moves on to the next one, at [v] m/s. */
    internal fun advanceM(v: Double): Double = (v * 2.5).coerceIn(ADVANCE_MIN_M, 90.0)

    /** Meters out from a turn inside which a point at [v] m/s counts as at the turn: its line at
     *  the turn plays, or the step moves on. Blind travel holds short of it (#745). */
    fun atTurnM(v: Double): Double = maxOf(turnNowM(v), advanceM(v))
    /** In [NavState.spoken]: the turn-now line of the step has been said (0 and 1 are the bands). */
    const val TURN_NOW_SLOT = 2
    /** In [NavState.spoken]: the step's turn-now WORDS were already said as the "then" of the line
     *  just before, so its turn-now point buzzes without speaking ([CHAIN_REPEAT_S]). */
    const val TURN_NOW_SAID_SLOT = 3
    /** A chained step whose own turn-now line would come within this many seconds of the "then"
     *  that named it, in the same words, is not said again: at speed two forks 45 m apart said
     *  "keep slight right" twice in two seconds. */
    const val CHAIN_REPEAT_S = 5.0
    /** The full voice's one approach line ([oneApproach]) comes this many seconds before a
     *  maneuver: a quarter mile at 65 mph. */
    const val FAST_APPROACH_S = 15.0
    /** From this pace (15 m/s, 34 mph) an exit, fork or keep gets the one approach line too. */
    const val EXIT_ONE_LINE_MPS = 15.0
    /** A band the car reaches within this many seconds of a prompt is taken as said by it. */
    private const val BAND_MERGE_S = 8.0
    /** The lead before the voice's first sound; with the language's pace ([NavStrings.speechCps]),
     *  how long a line takes ([speechSeconds]). */
    private const val SPEECH_LEAD_S = 0.6

    /** How long [line] takes to say in the guidance language, the lead included. */
    internal fun speechSeconds(line: String): Double = line.length / nav().speechCps + SPEECH_LEAD_S
    /** The pace the two estimates above assume at a crawl, so a standstill divides by something. */
    /** The slowest pace the prompt timing reckons with: a slow walk. A higher floor (5 m/s once)
     *  read a walker's 150 m band as 8 s away and merged it, so walkers and cyclists lost the
     *  near prompt and its haptic. */
    private const val MIN_PACE_MPS = 1.5
    private const val ARRIVE_PROX_M = 40.0    // crow-flies arrival fallback (dest snapped to the road; lots/driveways)
    private const val END_PARK_ALONG_M = 60.0 // stopped this close to the end along the route, with turns still unsaid, is arrived
    private const val PARK_STILL_FIXES = 10    // ... once stopped this many fixes in a row (about 10 s)
    private const val DEST_ZONE_M = 150.0     // no rerouting this close to the destination (arrival territory)
    private const val SIDE_OFF_LINE_M = 20.0  // farther than this off the line in the zone, the arrival's side is not said
    private const val SIDE_OFF_FIXES = 2      // ... on this many fixes in a row (one GPS jump is not a lot)
    private const val SIDE_COURSE_MPS = 2.5   // a course this fast or faster says which way the car drives the zone
    private const val SIDE_AGAINST_DEG = 120.0 // a course this far off the line's way is against it (a corner never is)
    private const val ON_ROUTE_M = 60.0       // within this of the windowed route → keep tracking progress
    private const val STOP_ON_ROUTE_M = 150.0 // a waypoint farther than this from the line isn't on this route
    private const val PASSED_SLACK_M = 75.0   // this far PAST a maneuver = it happened during a gap → advance silently
    /** A window match this far ahead of the progress so far must agree with the car's course
     *  (projectAlong): a fix moves progress 40 m at most at highway speed. */
    private const val JUMP_COURSE_M = 80.0
    private const val JUMP_COURSE_DEG = 60.0
    private const val ANCHOR_PENALTY = 0.02 // meters of perpendicular distance per meter of along-route distance from the anchor
    /** A pass of the line running more than this against the car's course is the other way of a
     *  road the route drives twice ([projectAlong], [AGAINST_PASS_M]). */
    private const val AGAINST_PASS_DEG = 120.0
    /** Meters added to the score of such a pass (dial `againstPassM`). A route that comes back along
     *  the road it went out on lies on itself: the car on the pass back, going its way, was held on
     *  the pass out by the 2 cm a meter anchor rule, read as driving against the route and
     *  rerouted. 20 m is the anchor rule's 1,000 m: the pass the car's way wins anywhere in the
     *  600 m window, and a pass the other way still wins where it is the only one. */
    const val AGAINST_PASS_M = 20.0
    /** Fixes in a row a match the against-pass rule moves more than [JUMP_COURSE_M] ahead must
     *  hold for before it is taken (dial `againstPassFixes`). */
    const val AGAINST_PASS_FIXES = 2
    private const val REACQUIRE_JUMP_M = 1_500.0 // a global re-acquire jumping farther than this needs persistence
    private const val DEFAULT_ACC_M = 12.0    // assumed GPS accuracy when a fix carries none (dead-reckoning)
    private const val HEADING_OFF_DEG = 60.0  // moving this far AGAINST the route's local direction counts
                                              // as an off-route hit even INSIDE the distance corridor. A
                                              // wrong turn onto a nearby-parallel road can sit within the
                                              // corridor for blocks - distance alone never latched, so the
                                              // engine kept guiding on the OLD route with no reroute and no
                                              // redrawn line (device report 2026-07-16). The same 3-hit
                                              // debounce absorbs turn transients and lane changes.
    /** The heading term needs this speed when driving ([update]'s headingMinMps): a GPS course
     *  under it is mostly noise. A car pulling away from a light between tall buildings was read
     *  crawling backward along its own route at 2.7 to 3.9 m/s for three fixes, right on the
     *  line, and the route was dropped for one that sent it the other way. */
    const val HEADING_MIN_MPS = 5.0
    /** How far ahead or behind a turn the route makes still counts as the way to go for the heading term. */
    private const val HEADING_NEAR_M = 25.0
    /** Within this of the road behind the car counts as still going its way ([update], straight on
     *  where the route turns). A turn from a stop with the fix lagging had swung 17 degrees one fix
     *  past the corner; a car going straight holds its course within a few. */
    private const val STRAIGHT_ON_DEG = 12.0
    /** How much of the way from the line to the car must point along the road behind for a car
     *  to count as past the corner ([update], straight on where the route turns). Past a corner of
     *  60 degrees or more the share is 0.87 to 1; a car beside the line short of it is near 0. */
    private const val STRAIGHT_AHEAD_SHARE = 0.5
    /** A fix the phone rates worse than this says nothing about the course (NavSession). */
    const val HEADING_MAX_ACC_M = 30.0

    /**
     * Accuracy-scaled off-route corridor, in meters, for a travel mode. Real navigators (OsmAnd,
     * Organic Maps) don't threshold on a fixed distance - they widen the tolerance with the GPS
     * fix's own reported accuracy: TIGHT when the fix is clean (a wrong turn is caught fast), WIDE
     * when it's noisy (urban-canyon multipath can't false-reroute). `base + K*accuracy`, clamped per
     * mode. Foot/bike ride tighter than driving because the PATH is narrow (a meter or two), but they
     * still widen under bad GPS - which is why fixed 22/28 m felt extreme (user 2026-07-15): those
     * only make sense when the fix is good. `accuracyM` null (dead-reckoning) → a typical-GPS default.
     *
     * Sanity points (accuracy → driving corridor): 5 m → ~28, 12 m → ~42, 30 m → 70 (cap). Driving
     * self-tightens well below the old flat 40 m when GPS is clean, which is the "40 is too high"
     * the user hit, without inviting false reroutes when GPS degrades.
     */
    fun offRouteCorridor(mode: TravelMode, accuracyM: Double?): Double {
        val acc = (accuracyM ?: DEFAULT_ACC_M).coerceIn(3.0, 40.0)
        return when (mode) {
            TravelMode.WALK -> (8.0 + 1.8 * acc).coerceIn(15.0, 50.0)
            TravelMode.BICYCLE -> (12.0 + 1.9 * acc).coerceIn(18.0, 55.0)
            else -> (18.0 + 2.0 * acc).coerceIn(24.0, 70.0)
        }
    }

    /** The "unambiguously far, counts at any speed / counts double while moving" distance: twice the
     *  off-route corridor, capped per mode so it can't run away when GPS is very coarse. */
    fun farOffDistance(mode: TravelMode, offRouteM: Double): Double {
        val cap = when (mode) {
            TravelMode.WALK -> 60.0
            TravelMode.BICYCLE -> 75.0
            else -> 110.0
        }
        return (offRouteM * 2.0).coerceAtMost(cap)
    }

    /** Meters from [from] to [to] along compass [bearingDeg] (negative behind). */
    private fun aheadAlong(from: LatLng, to: LatLng, bearingDeg: Double): Double {
        val east = (to.lng - from.lng) * 111_320.0 * cos(Math.toRadians(from.lat))
        val north = (to.lat - from.lat) * 111_195.0
        val b = Math.toRadians(bearingDeg)
        return east * kotlin.math.sin(b) + north * kotlin.math.cos(b)
    }

    /** Compass bearing of the route segment at [m] meters along, or null on a degenerate line. */
    private fun routeBearingAt(poly: List<LatLng>, cum: DoubleArray, m: Double): Double? {
        if (poly.size < 2 || cum.size != poly.size) return null
        var i = 1
        while (i < poly.size - 1 && cum[i] < m) i++
        val a = poly[i - 1]
        val b = poly[i]
        val dLng = Math.toRadians(b.lng - a.lng)
        val y = kotlin.math.sin(dLng) * cos(Math.toRadians(b.lat))
        val x = cos(Math.toRadians(a.lat)) * kotlin.math.sin(Math.toRadians(b.lat)) -
            kotlin.math.sin(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * kotlin.math.cos(dLng)
        return (Math.toDegrees(kotlin.math.atan2(y, x)) + 360.0) % 360.0
    }

    private fun round50(m: Double) = kotlin.math.round(m / 50.0) * 50.0
    private fun round10(m: Double) = kotlin.math.round(m / 10.0) * 10.0

    /** Remaining travel time from the remaining STEPS (pro-rated current leg), scaled by the
     *  route's live-traffic ratio. The old `remaining / whole-route-average-speed` read "4 min"
     *  for a 15-minute downtown tail after a fast freeway (and poisoned the faster-route
     *  comparison, which measures candidates against this number). Falls back to the average
     *  when the steps don't carry usable durations (Google's abbreviated fallback). */
    private fun remainingDuration(
        route: Route,
        maneuvers: List<Maneuver>,
        stepIndex: Int,
        distToNext: Double,
        remaining: Double,
        approachLegM: Double, // geometric length of the leg being driven (resolved positions)
    ): Double {
        val base = route.durationSeconds
        val stepDurSum = maneuvers.sumOf { it.durationSeconds }
        if (route.polyline.size < 2 || base <= 0.0 || stepDurSum < base * 0.7) return remaining / avgSpeed(route)
        // Time to reach the target = the approach leg's own pace over what's left of it…
        val approachLeg = maneuvers.getOrNull(stepIndex - 1)
        val approach = if (approachLeg != null && approachLegM > 1.0) {
            (distToNext / approachLegM).coerceIn(0.0, 1.0) * approachLeg.durationSeconds
        } else {
            distToNext / avgSpeed(route)
        }
        // …plus every whole leg after the target (durationSeconds = travel AFTER maneuver k).
        var rest = 0.0
        for (k in stepIndex until maneuvers.lastIndex) rest += maneuvers[k].durationSeconds
        val ratio = (route.durationInTrafficSeconds ?: base) / base
        return (approach + rest) * ratio
    }

    /** A leg boundary ([Route.legTimes]) counts as [atM] within this, or 1.5% of the line. */
    const val LEG_MATCH_M = 250.0
    private const val LEG_MATCH_FRAC = 0.015

    /** The lowest and highest a leg's own time may be, against the pro-rated time of the same
     *  leg ([legScale]): past these the two disagree about the road, not the traffic. */
    private const val LEG_SCALE_MIN = 0.25
    private const val LEG_SCALE_MAX = 4.0

    /**
     * The index of the leg ([Route.legTimes]) that ends at [atM], a stop the trip was asked
     * through, or -1. The boundaries are the legs' distances stretched onto the line's own length,
     * which a stop's mark is measured on; a boundary counts when it lies within [LEG_MATCH_M] (or
     * 1.5% of the line) of [atM]. -1 when the route carries no legs.
     */
    fun legEndingAt(route: Route, atM: Double): Int {
        val legs = route.legTimes
        if (legs.size < 2 || route.polyline.size < 2) return -1
        val sum = legs.sumOf { it.distanceMeters }
        if (sum <= 0.0) return -1
        val total = geomFor(route).cum.last()
        val k = total / sum
        var cum = 0.0
        var best = -1
        var bestOff = Double.MAX_VALUE
        for (j in 0 until legs.lastIndex) {
            cum += legs[j].distanceMeters * k
            val off = kotlin.math.abs(cum - atM)
            if (off < bestOff) { bestOff = off; best = j }
        }
        return if (best < 0 || bestOff > maxOf(LEG_MATCH_M, total * LEG_MATCH_FRAC)) -1 else best
    }

    /** A leg's own time: its live figure when the route has traffic, else its typical. */
    private fun legSeconds(route: Route, leg: app.vela.core.model.LegTime): Double =
        if (route.durationInTrafficSeconds != null) leg.trafficSeconds ?: leg.typicalSeconds else leg.typicalSeconds

    /** Seconds of the trip past [atM] from the route's own leg times: the sum of the legs after
     *  the one ending there ([legEndingAt]), or null. */
    fun legSecondsBeyond(route: Route, atM: Double): Double? {
        val j = legEndingAt(route, atM)
        if (j < 0) return null
        return route.legTimes.drop(j + 1).sumOf { legSeconds(route, it) }
    }

    /** Seconds from the route's start to the stop at [atM] from the route's own leg times: the
     *  legs up to and including the one ending there, or null. The closing-time check's figure
     *  at the start of a drive. */
    fun legSecondsTo(route: Route, atM: Double): Double? {
        val j = legEndingAt(route, atM)
        if (j < 0) return null
        return route.legTimes.take(j + 1).sumOf { legSeconds(route, it) }
    }

    /**
     * How much longer the leg ending at [atM] takes by its own figure than by the steps'
     * pro-rating: the leg's own seconds over [secondsBeyond] at [legStartM] less at [atM]. The
     * engine's time to the mark (its remaining time less [secondsBeyond] at the mark) reaches zero
     * at the mark and shrinks as the trip's does; times this it starts at the leg's own figure and
     * still reaches zero, so a stop's countdown is Google's where the traffic sits unevenly over
     * the legs, and never stalls or runs out early. 1.0 with no matching leg or a leg the steps
     * give no time to, and never past [LEG_SCALE_MIN] or [LEG_SCALE_MAX].
     */
    fun legScale(route: Route, atM: Double, legStartM: Double): Double {
        val j = legEndingAt(route, atM)
        if (j < 0) return 1.0
        val own = legSeconds(route, route.legTimes[j])
        val prorated = secondsBeyond(route, legStartM) - secondsBeyond(route, atM)
        if (own <= 0.0 || prorated <= 0.0) return 1.0
        return (own / prorated).coerceIn(LEG_SCALE_MIN, LEG_SCALE_MAX)
    }

    /**
     * Seconds of the trip still to drive past [atM] meters along [route], reckoned the way
     * [remainingDuration] reckons the whole trip: each maneuver's leg at its own pace, the leg
     * [atM] falls on pro-rated by how much of it lies beyond, scaled by the route's live-traffic
     * ratio; the route's average speed when the steps carry no usable durations. So the time to a
     * point on the route is the engine's remaining time less this, and the two always add up to
     * the trip (the next-stop figures in [NavSession.nextStop], which then scale the time to a
     * stop by its leg's own figure, [legScale]).
     */
    fun secondsBeyond(route: Route, atM: Double): Double {
        val maneuvers = route.maneuvers
        if (route.polyline.size < 2 || maneuvers.isEmpty()) return 0.0
        val geom = geomFor(route)
        val total = geom.cum.last()
        val base = route.durationSeconds
        if (base <= 0.0 || maneuvers.sumOf { it.durationSeconds } < base * 0.7) return (total - atM).coerceAtLeast(0.0) / avgSpeed(route)
        var t = 0.0
        // The last maneuver's own duration is left out, as in [remainingDuration]: it is the arrival.
        for (k in 0 until maneuvers.lastIndex) {
            val a = geom.manAlong[k]
            val b = geom.manAlong[k + 1]
            if (b <= atM) continue
            val len = b - a
            t += if (a >= atM || len <= 0.0) maneuvers[k].durationSeconds else maneuvers[k].durationSeconds * (b - atM) / len
        }
        return t * ((route.durationInTrafficSeconds ?: base) / base)
    }

    /**
     * One fix of the drive: progress, off-route, the step in hand and what is said ([stepUpdate]).
     *
     * LOOKING PAST A STEP THAT SAYS NOTHING. While the step in hand is [quiet] (a straight-on
     * rename, a roundabout's own exit), the step after it that speaks has its lines said at its
     * own distances: the same fix is run again with that step in hand, and its lines, its bands
     * and its per-step marks are kept ([NavState.aheadStep]) while the quiet step stays on the
     * card. Held until the car passed the quiet step, a turn 250 m past a rename had its far line
     * at 260 m instead of 450, an exit with a rename in its last two miles lost its two-mile line,
     * and a start or a fork followed by a rename lost its "Continue on" line. Dial `lookPastQuiet`.
     */
    fun update(
        route: Route,
        state: NavState,
        loc: LatLng,
        imperial: Boolean = false,
        speedMps: Double? = null,
        movingFloorMps: Double = 2.0,
        offRouteM: Double = OFF_ROUTE_M,
        farOffM: Double = FAR_OFF_M,
        bearingDeg: Double? = null,
        stop: StopAhead? = null,
        headingMinMps: Double = HEADING_MIN_MPS,
        trackRide: Boolean = false,
        cornerQuiet: Boolean = false,
        headingRule: Boolean = true,
        // The fix's reported accuracy, meters; null is a good fix. A drive started off its line
        // judges whether it starts on it from a good fix only ([StartJoin]).
        accuracyM: Double? = null,
    ): Pair<NavState, List<NavEvent>> {
        fun pass(st: NavState) = stepUpdate(route, st, loc, imperial, speedMps, movingFloorMps, offRouteM, farOffM, bearingDeg, stop, headingMinMps, trackRide, cornerQuiet, headingRule, accuracyM)
        val (s, events) = pass(state)
        val ms = route.maneuvers
        val k = s.stepIndex
        val looks = !s.arrived && !s.offRoute && k in 1 until ms.lastIndex && quiet(ms, k) && VoiceDials.lookPastQuiet()
        // The marks are left as they are when nothing is looked at: a step reached past the quiet
        // one takes its slots on the advance, and an off-route blip on the quiet one keeps them.
        // The held far band the look kept goes on with the step it was held for.
        if (!looks) {
            val held = state.aheadStep == k && state.farHeldStep == k && s.farHeldStep != k
            return (if (held) s.copy(farHeldM = state.farHeldM, farHeldStep = k) else s) to events
        }
        // A line said for the quiet step's own fix (the turn before it, the stop's approach) has
        // the fix to itself; the step ahead is looked at on the next one.
        if (events.any { it is NavEvent.Speak }) return s to events
        val j = nextSpoken(ms, k)
        if (j <= k) return s to events
        val ahead = state.copy(
            stepIndex = j,
            spoken = if (state.aheadStep == j) state.aheadSpoken else emptySet(),
            chainedStep = s.chainedStep, chainedBands = s.chainedBands,
            continuedStep = s.continuedStep, startContinue = s.startContinue,
            earlySaidStep = s.earlySaidStep, earlyKeptStep = s.earlyKeptStep, stopCuedAtM = s.stopCuedAtM,
            farHeldM = if (state.farHeldStep == j) state.farHeldM else 0.0,
            farHeldStep = if (state.farHeldStep == j) j else -1,
        )
        val (a, aheadEvents) = pass(ahead)
        if (a.arrived || a.offRoute != s.offRoute) return s to events
        return s.copy(
            aheadStep = j,
            // A step already at its turn in the look (two quiet steps in a row) is fully said.
            aheadSpoken = if (a.stepIndex == j) a.spoken else setOf(0, 1, TURN_NOW_SLOT),
            chainedStep = a.chainedStep, chainedBands = a.chainedBands,
            continuedStep = a.continuedStep, startContinue = a.startContinue,
            earlySaidStep = a.earlySaidStep, earlyKeptStep = a.earlyKeptStep, stopCuedAtM = a.stopCuedAtM,
            farHeldM = a.farHeldM, farHeldStep = a.farHeldStep,
        ) to (events + aheadEvents.filter { it is NavEvent.Speak || it is NavEvent.Haptic })
    }

    private fun stepUpdate(
        route: Route,
        state: NavState,
        loc: LatLng,
        imperial: Boolean = false,
        // Live GPS speed (m/s) — scales the prompt/turn-now distances with how fast the driver is
        // actually moving and gates off-route counting while stationary. null (tests, replays
        // without speed, unknown) keeps the legacy fixed distances + counts as "moving".
        speedMps: Double? = null,
        // "Stationary" floor for the off-route gate + arrival clause, MODE-AWARE (NavSession
        // passes it): 2 m/s for driving, ~0.6 for walking — a walker's 1.4 m/s must count as
        // moving or pedestrian rerouting never fires and walkers "arrive" 50 m early.
        movingFloorMps: Double = 2.0,
        // Off-route corridor + "unambiguously far" distance, MODE-AWARE (NavSession passes them).
        // Driving keeps the wide 40 m corridor: a car has lane offset + shallow-angle divergence lag,
        // so a narrower corridor false-reroutes. Walking/biking is far more precise (a walker is on a
        // known sidewalk/path a few meters wide), so NavSession hands down a much tighter pair -
        // otherwise a pedestrian who takes the wrong footpath drifts 40 m before Vela notices.
        offRouteM: Double = OFF_ROUTE_M,
        farOffM: Double = FAR_OFF_M,
        // The fix's COURSE (compass deg, from GPS bearing), when known. Off-route detection is
        // distance-first, but distance alone can't catch a wrong turn onto a road that runs within
        // the corridor of the planned one - the heading term ([HEADING_OFF_DEG]) does.
        bearingDeg: Double? = null,
        // The next stop on a drive with stops (NavSession), so the voice says it is coming the
        // way it says the destination is. Null = no stop cues, everything else unchanged.
        stop: StopAhead? = null,
        // The speed the heading term needs, MODE-AWARE (NavSession passes it): [HEADING_MIN_MPS]
        // driving; a walker or cyclist keeps the moving floor.
        headingMinMps: Double = HEADING_MIN_MPS,
        // A GPX track ride (TrackRide), or a walk (NavSession, switch `walkShortBands`): the
        // approach bands and the "then" distance are a cyclist's ([farBand], [nearBand],
        // [TRACK_CHAIN_M]), with no early "then" ([dueNext]). False keeps every other drive as is.
        trackRide: Boolean = false,
        // A drive (NavSession, DRIVE): Google's rhythm. A turn, exit or fork says a far and a near
        // line and nothing at it ([driveQuiet]); its near line carries a step close after it, and
        // the next step's line waits until the car is [CORNER_CLEAR_M] past it. False keeps the
        // line at the turn and the highway's one approach line (walking, cycling).
        cornerQuiet: Boolean = false,
        // The course counts against the route ([HEADING_OFF_DEG], straight on where the route
        // turns). False on a walk (NavSession, switch `walkDistanceOnly`): a walk leaves its route
        // by distance only.
        headingRule: Boolean = true,
        accuracyM: Double? = null,
    ): Pair<NavState, List<NavEvent>> {
        val events = mutableListOf<NavEvent>()
        val maneuvers = route.maneuvers
        if (maneuvers.isEmpty() || state.arrived) return state to events

        // Forward progress along the route (monotonic). Project the fix onto the polyline
        // within a window around how far we'd already traveled — NOT globally — so a route
        // that passes near itself (switchback / cloverleaf / parallel return leg) can't make
        // "remaining" collapse by matching a far leg. Only re-acquire globally when we've
        // clearly left the window (a reroute or a big GPS gap); when genuinely off-route we
        // hold the last progress rather than snapping it to a wrong leg. Also produced here:
        // [offDist], the perpendicular distance of the projection we ADOPTED (or the best seen
        // while holding) — the off-route check below keys on it, NOT on the whole-polyline
        // minimum, so "near the RETURN leg of an out-and-back" can't mask a genuine exit.
        val geom = geomFor(route)
        val cum = geom.cum
        val total = cum.lastOrNull() ?: 0.0
        var reacquireHits = state.reacquireHits
        var passHits = 0
        // Where progress landed when the against-pass rule's jump was taken on this fix, so the
        // steps it went past are skipped ([passSkip]); minus infinity on every other fix.
        var passLandM = Double.NEGATIVE_INFINITY
        val traveled: Double
        val offDist: Double
        if (route.polyline.size < 2) {
            traveled = 0.0
            offDist = 0.0
        } else {
            // Anchored on the progress so far: on a road driven out and back (a U-turn by
            // roundabout, "3rd exit onto the road you came on") both passes are under the fix,
            // and the plain nearest one put progress 600 m ahead on the way IN, skipping the
            // roundabout's steps and misreading the next card by that much (a captured Milton
            // Keynes route, 2026-10-02).
            // A round trip ends where it starts: until the car is [loopGuardM] in, the route's last
            // stretch is no match for a fix. On a loop short enough for the window to reach its end,
            // a fix at the start that drifted 15 m onto the road the trip comes back on read as the
            // end of the trip, and the drive arrived as it set off.
            val guardM = loopGuardM(route.polyline, total)
            val capM = if (guardM > 0.0 && state.traveledM < guardM) total - guardM else Double.POSITIVE_INFINITY
            val course = bearingDeg?.takeIf { (speedMps ?: 0.0) >= maxOf(headingMinMps, movingFloorMps) }
            val plain = projectAlong(route.polyline, cum, loc, state.traveledM - 60.0, state.traveledM + 600.0, anchorM = state.traveledM, capM = capM, courseDeg = course)
            // On a drive at the heading term's own speed, a pass of a road the route drives twice
            // that runs against the car's course scores worse ([AGAINST_PASS_M]). A match that
            // rule moves more than JUMP_COURSE_M ahead is taken only once it has held for
            // [againstPassFixes] fixes: one bad course must not skip a stretch, since progress only
            // goes forward.
            val passCourse = course?.takeIf { cornerQuiet && !trackRide && (speedMps ?: 0.0) >= HEADING_MIN_MPS }
            val byPass = passCourse?.let { projectAlong(route.polyline, cum, loc, state.traveledM - 60.0, state.traveledM + 600.0, anchorM = state.traveledM, capM = capM, courseDeg = course, passCourseDeg = it) }
            val jumps = byPass != null && kotlin.math.abs(byPass.first - plain.first) > 1.0 && byPass.first - state.traveledM > JUMP_COURSE_M
            passHits = if (jumps) state.passHits + 1 else 0
            val (wM, wD) = when {
                byPass == null -> plain
                jumps && passHits < againstPassFixes() -> plain
                else -> byPass
            }
            if (wD <= ON_ROUTE_M && state.traveledM <= total) {
                traveled = maxOf(state.traveledM, wM)
                offDist = wD
                reacquireHits = 0
                if (jumps && wM == byPass?.first && passSkip()) passLandM = traveled
            } else {
                // Re-acquire globally, but prefer the candidate NEAREST our last progress: a plain
                // nearest-perpendicular global search on a route that reuses the same asphalt
                // (out-and-back, divided highway, cloverleaf return leg) matches the OTHER pass
                // about half the time — teleporting `traveled` miles ahead, which the monotonic
                // ratchet then locks in for the rest of the drive. The along-distance penalty makes
                // any same-perpendicular tie resolve to the near pass; a genuine far re-entry still
                // wins because nothing near the anchor matches at all. A BIG along-jump must also
                // PERSIST (a couple of fixes) before we adopt it — a single accepted outlier landing
                // near a far leg would otherwise teleport progress, firing every stop cue it passes
                // (permanently) and skipping turns; a genuine gap (tunnel) keeps producing the same
                // far match and gets adopted on the 3rd fix.
                val (gM, gD) = projectNearAnchor(route.polyline, cum, loc, state.traveledM, capM)
                val bigJump = kotlin.math.abs(gM - state.traveledM) > REACQUIRE_JUMP_M && gD >= 20.0
                if (gD <= ON_ROUTE_M && (!bigJump || reacquireHits >= 2)) {
                    traveled = gM
                    offDist = gD
                    reacquireHits = 0
                } else {
                    traveled = state.traveledM.coerceIn(0.0, total)
                    offDist = minOf(wD, gD)
                    // CONSECUTIVE persistence: a plausible far candidate counts up, any fix with
                    // no candidate resets — else isolated outliers minutes apart could sum to the
                    // bar and the third-ever outlier would still teleport progress.
                    reacquireHits = if (gD <= ON_ROUTE_M) reacquireHits + 1 else 0
                }
            }
        }
        val remaining = (total - traveled).coerceAtLeast(0.0)

        // Off-route: the adopted-projection distance, debounced over several fixes. NOT counted
        // while stationary — red-light multipath drift toward a parallel street must not reroute
        // a parked car (Google visibly refuses to reroute while stationary). The stationary floor
        // is MODE-AWARE ([movingFloorMps]): a walker's 1.4 m/s must count as moving or pedestrian
        // rerouting is dead. Unknown speed counts as moving so tests/replays keep old behavior.
        // EXCEPTION - a FAR deviation counts at ANY speed (real drive 2026-07-14): creeping out of
        // a parking lot sits under the 2 m/s floor the whole way, so a driver leaving the route at
        // walking pace never accumulated hits and the reroute (and the redrawn line) never came.
        // Stationary multipath jitter is tens of meters at worst; FAR_OFF_M is comfortably beyond
        // anything a parked car's GPS invents, so counting it can't bring back red-light reroutes.
        val moving = (speedMps ?: 99.0) >= movingFloorMps
        // Heading term: moving with a course >HEADING_OFF_DEG against the route's local direction is
        // an off-route hit even INSIDE the distance corridor. A wrong turn onto a nearby-parallel
        // road (or right after a missed fork, before the roads separate) stays within the corridor
        // for blocks - the projection kept snapping the driver onto the OLD route and guidance
        // carried on with its turns, no reroute, no redrawn line. Turn transients and lane changes
        // are absorbed by the same OFF_ROUTE_HITS debounce; a legit route turn flips the snapped
        // segment's bearing along with the driver's, so it doesn't accumulate hits.
        // The course is held against the road just ahead and just behind too ([HEADING_NEAR_M]):
        // mid-turn it has swung while the projection still sits before the corner, or not swung
        // enough when the fix is already placed past it, and a turn the route makes was read as
        // driving against it (a reroute 3 s after a right turn from a stop, taken as told, real
        // drive 2026-11-17). A wrong turn points away from the road on both sides of the corner.
        fun against(m: Double) = routeBearingAt(route.polyline, cum, m)?.let { rb ->
            kotlin.math.abs(((bearingDeg!! - rb + 540.0) % 360.0) - 180.0) > HEADING_OFF_DEG
        }
        val headingOff = headingRule && moving && (speedMps ?: 99.0) >= headingMinMps && bearingDeg != null &&
            against(traveled) == true && against(minOf(total, traveled + HEADING_NEAR_M)) != false &&
            against(maxOf(0.0, traveled - HEADING_NEAR_M)) != false
        // STRAIGHT ON WHERE THE ROUTE TURNS: past the corner the fix projects onto the corner
        // itself, the road behind it still runs the car's way, so [headingOff] never fires and the
        // car had to get 40 m off and three fixes on (7 s at 11 m/s on a mock drive past a Davis
        // corner) before anything changed. Going the way of the road behind and against the road
        // ahead, a quarter of the corridor off, is that case. The car must also be AHEAD of the
        // point it projects to, along the road behind ([STRAIGHT_AHEAD_SHARE] of the way off): a car
        // short of the corner sits beside the line, and in a lane on a wide road it is a quarter
        // corridor off, so without this every turn read as straight on from 25 m before the corner.
        val behindBearing = routeBearingAt(route.polyline, cum, maxOf(0.0, traveled - HEADING_NEAR_M))
        val straightPast = headingRule && moving && (speedMps ?: 99.0) >= headingMinMps && bearingDeg != null &&
            behindBearing?.let { rb ->
                kotlin.math.abs(((bearingDeg!! - rb + 540.0) % 360.0) - 180.0) <= STRAIGHT_ON_DEG
            } == true && against(minOf(total, traveled + HEADING_NEAR_M)) == true &&
            aheadAlong(RouteProjection.pointAt(route.polyline, cum, traveled), loc, behindBearing!!) >= STRAIGHT_AHEAD_SHARE * offDist
        // A DRIVE THAT STARTED OFF ITS LINE (a parking lot, a driveway) has not reached the route
        // yet: no hits, so no "Rerouting", until it is on the line moving its way, or has gone
        // another way ([StartJoin]). A car leaving a lot drives its aisles every way at once.
        val withLine = bearingDeg != null && (speedMps ?: 0.0) >= maxOf(headingMinMps, movingFloorMps) && against(traveled) == false
        val offLineDeg = if (bearingDeg != null && (speedMps ?: 0.0) >= maxOf(headingMinMps, movingFloorMps)) {
            routeBearingAt(route.polyline, cum, traveled)?.let { rb -> kotlin.math.abs(((bearingDeg - rb + 540.0) % 360.0) - 180.0) }
        } else null
        val joined = if (!state.joinPending) state else StartJoin.next(
            state, offDist, accuracyM, withLine, speedMps, route.polyline.firstOrNull()?.let { loc.distanceTo(it) } ?: 0.0,
            offLineDeg = offLineDeg, corridorM = offRouteM,
        )
        val joinPending = joined.joinPending
        val offHits = when {
            joinPending -> 0
            offDist <= offRouteM && !headingOff && !(straightPast && offDist > offRouteM * 0.25) -> 0
            !moving && offDist <= farOffM -> state.offRouteHits
            // Moving AND unambiguously far: no jitter reaches the far distance at speed, so escalate -
            // the reroute fires after ~2 fixes instead of a full debounce (user 2026-07-15,
            // "waits far too long after a wrong turn").
            moving && offDist > farOffM -> state.offRouteHits + 2
            // Moving AGAINST the route and already a quarter-corridor off the line: a wrong turn,
            // not a wide legit one (which stays within a few meters of the corner while the
            // projection catches up). Counts double, so a deliberate left-instead-of-straight
            // reroutes on the 2nd fix after the turn instead of the 3rd; the sustained
            // back-on-course check in NavSession discards the rare false one (real drive
            // 2026-09-07: "kept going on the correct route for too long").
            moving && headingOff && offDist > offRouteM * 0.25 -> state.offRouteHits + 2
            moving && straightPast && offDist > offRouteM * 0.25 -> state.offRouteHits + 2
            else -> state.offRouteHits + 1
        }
        // RETRYING A REROUTE THE SESSION COULD NOT START (inside its cooldown, or after a failed
        // fetch): the session sets the hit count back to 0 ([NavState.retryReroute]) so that a few
        // more deviated fixes ask again. The car is still off the route meanwhile: set back to
        // "on the route" too, the card showed the old route's turn on every other fix of a
        // reroute's cooldown and the old route's lines were no longer muted. Off it stays while
        // the hits rebuild, or the car stands off the line; the retry asks when they are back.
        val retrying = state.retryReroute && state.offRoute
        val latched = offHits >= OFF_ROUTE_HITS
        val offRoute = latched || retrying && (offHits > 0 || !moving && offDist > offRouteM)
        // Consecutive on-corridor+moving fixes — the SUSTAINED "back on the line" signal. offRoute clears
        // on ONE fix within OFF_ROUTE_M, which is too weak to justify abandoning an in-flight reroute (a
        // single spurious graze on a parallel/overlapping leg would kill a legitimate reroute). This counts
        // UP only while genuinely on-corridor and moving, and resets the instant we're off — so NavSession's
        // back-on-course discard can require a real, multi-fix rejoin, not a one-frame coincidence.
        val onRouteStreak = when {
            // A heading-diverged fix is NOT "back on the line" even inside the corridor - else the
            // back-on-course check would discard a legitimate wrong-way reroute mid-fetch.
            offDist > offRouteM || headingOff -> 0
            !moving -> state.onRouteStreak
            else -> state.onRouteStreak + 1
        }
        // No rerouting in the destination zone (parked 50 m short of the snapped endpoint is an
        // ARRIVAL, not off-route) — but the zone is measured by CROW distance to the endpoint,
        // never by `remaining`: the progress hold freezes `remaining` the moment you leave the
        // line, so a remaining-based guard suppressed the (edge-triggered, once-only) reroute
        // event FOREVER for a turn missed near the destination — frozen banner, no voice, no
        // arrival, while the driver leaves the area. Crow distance keeps growing as you drive
        // away, so the guard releases and the reroute fires.
        val crowToDest = loc.distanceTo(maneuvers.last().location)
        val outsideDestZone = remaining > DEST_ZONE_M || crowToDest > DEST_ZONE_M
        var rerouteBlocked = state.rerouteBlocked
        if (offRoute && !state.offRoute || retrying && latched) {
            // Rising edge: fire, unless we're in the destination zone — then REMEMBER the
            // suppression, because the edge only happens once and the driver may keep going.
            // A retry fires when its hits are back at the bar.
            if (outsideDestZone) events += NavEvent.RerouteNeeded else rerouteBlocked = true
        } else if (offRoute && rerouteBlocked && outsideDestZone) {
            // The suppressed excursion left the destination zone (wrong parking entrance that
            // exits to another street, one-way around the block) — fire the deferred reroute.
            events += NavEvent.RerouteNeeded
            rerouteBlocked = false
        }
        if (!offRoute) rerouteBlocked = false
        // In the destination zone a drive is never rerouted, so a car that goes another way there (a
        // different aisle of the lot, the far entrance, a U-turn) keeps the route, and the route's
        // side of the destination. The last clear reading decides: off the line on two fixes in a
        // row, or moving against it, the side is not said; on the line moving its way, it is. A
        // course part way round (a corner just before the end) decides nothing.
        val endOffFixes = if (!outsideDestZone && offDist > SIDE_OFF_LINE_M) state.endOffFixes + 1 else 0
        val courseOff = bearingDeg?.takeIf { (speedMps ?: 0.0) >= SIDE_COURSE_MPS }?.let { brg ->
            routeBearingAt(route.polyline, cum, traveled)?.let { rb -> kotlin.math.abs(((brg - rb + 540.0) % 360.0) - 180.0) }
        }
        val endOffLine = when {
            outsideDestZone -> false
            offRoute || endOffFixes >= SIDE_OFF_FIXES -> true
            offDist > SIDE_OFF_LINE_M -> state.endOffLine
            courseOff == null -> state.endOffLine
            courseOff > SIDE_AGAINST_DEG -> true
            courseOff <= HEADING_OFF_DEG -> false
            else -> state.endOffLine
        }

        // Along-route position of each maneuver, resolved SEQUENTIALLY: each maneuver projects
        // onto the polyline strictly FORWARD of the previous one (maneuvers are ordered along
        // the route by definition — the same non-decreasing technique stopMarks uses). This is
        // exact on reused asphalt by construction (a return-leg turn can never match its
        // outbound twin — the previous maneuver already sits past it; the old GLOBAL projection
        // read such a turn "in 1 mile" when it was 12 miles away), AND it is independent of the
        // step-length metadata — a prefix-sum estimate broke on any source whose distances don't
        // tile the polyline (Google's abbreviated fallback; old trip recordings made before via
        // distances were folded carry km-wrong step lengths). A location that can't be found on
        // the polyline at all (damaged data) falls back to the anchored global match.
        // Computed once per ROUTE in [geomFor] (it depends on nothing but the route), not per fix.
        val manAlong = geom.manAlong
        fun maneuverAlong(k: Int): Double = manAlong[k]

        var spoken = state.spoken
        // Silent catch-up: fast-forward past maneuvers CLEARLY behind us. A GPS gap (tunnel,
        // garage) can pass several maneuvers in one update — the old one-step-per-fix advance
        // replayed each missed turn as an at-the-turn command with a firm haptic, one per second
        // ("Turn left!" buzz, "Turn right!" buzz) for turns already made. The slack is bigger
        // than one fix's travel at highway speed, so a normally-approached turn still gets its
        // spoken turn-now via the advance logic below.
        // A car that turned round onto the pass back of a road the route drives twice skips every
        // step up to where it landed ([passSkip]): those within the slack are turns it never made.
        var idxCur = state.stepIndex.coerceIn(0, maneuvers.lastIndex)
        while (idxCur < maneuvers.lastIndex && route.polyline.size >= 2 &&
            (traveled - maneuverAlong(idxCur) > PASSED_SLACK_M || maneuverAlong(idxCur) <= passLandM)
        ) {
            idxCur += 1
            // The step the fixes before looked at past a quiet one keeps what was said for it.
            spoken = if (idxCur == state.aheadStep) state.aheadSpoken else emptySet()
        }
        val target = maneuvers[idxCur]

        // Distance to the CURRENT maneuver measured ALONG the route, not crow-flies. Crow-flies
        // fired the prompt + advanced the step whenever the maneuver was geographically near,
        // even if miles ahead along the road — a highway curving back near an exit announced
        // "take the exit" miles early, then skipped the real one. The maneuver sits ON the line,
        // so project it (window-anchored, above) and subtract how far we've traveled.
        val dtn = if (route.polyline.size < 2) loc.distanceTo(target.location)
            else (maneuverAlong(idxCur) - traveled).coerceAtLeast(0.0)

        var stepIndex = idxCur

        // The DEPART ("Head out / Head east on …") maneuver sits at the start point (dtn ≈ 0), and it's
        // ALREADY spoken by NavSession.start ("Head east on F St"). Announcing it
        // here again — the approach prompts AND the interrupt on arrival — is what cut the start prompt
        // off with "a similar direction". Skip it entirely and advance silently to the first real turn,
        // which announces itself as you approach it (Google does the same).
        val isDepart = target.type == ManeuverType.DEPART
        val isArrive = target.type == ManeuverType.ARRIVE
        // This turn was already said as the "then ..." of the one before it, a block back: its
        // approach lines are taken as said. Its line at the turn itself still comes.
        if (state.chainedStep == idxCur && spoken.isEmpty()) spoken = state.chainedBands
        // Lane guidance from OSRM's per-lane data (same info as the banner arrows) — spoken as a
        // PREFACE on the first prompt that fires for the step, Google-style ("use the right 2
        // lanes to take exit 172 toward Sacramento"), so the lanes come BEFORE the maneuver.
        // Not while another ramp or fork leaves the freeway to the same side before the step: at
        // that moment its lane leads there ([divergeBefore]).
        val lane = spokenLanes(target, cornerQuiet)?.takeUnless { cornerQuiet && !trackRide && divergeBefore(geom, traveled, idxCur, target.type) }
        // ManeuverType.CONTINUE is minted ONLY for "same physical road, keep driving straight" —
        // OSRM continue/new-name+straight (RouteGeometry.osrmType) and the obf engine
        // CONTINUE_ON_STREET (ghType) — so it can never carry a turn, fork, ramp, merge or u-turn.
        // Saying it is pure noise ("Continue onto X" when you do nothing, even when the NAME
        // changes under you — Google stays silent there too), so drop the voice + haptics; the
        // step stays on the map + step list. STRAIGHT is the same "no driver action" case — OSRM
        // stamps a dead-straight rename / straight-through as "turn"+"straight" (→ STRAIGHT), and a
        // spoken "go straight" while the road just renames under you is exactly the reported noise;
        // silence it too. One escape hatch for BOTH: only when the lanes show a GENUINE fork — an off
        // lane that ALSO goes straight-ish, i.e. a parallel road you'd drift onto ("use the left 2 lanes
        // to stay on I-80") — do we speak (continueHasGenuineFork). A plain turn bay at an intersection
        // (an off lane marked only left/right) is NOT a fork: you sail straight through, Google stays
        // silent, and so do we — the reported "it says use the lanes to continue when only the name changes".
        val redundantContinue =
            (target.type == ManeuverType.CONTINUE || target.type == ManeuverType.STRAIGHT) &&
                !app.vela.core.model.continueHasGenuineFork(target.lanes) ||
                ringExit(route.maneuvers, idxCur)
        // MUTE turn guidance while off-route (Google's behavior): the progress snap still maps
        // the driver onto the OLD route while a reroute is pending (or failing in a dead spot),
        // and as the phantom snap drifts past old maneuvers the engine happily announced them -
        // "turn right onto X" spoken on a street that turn doesn't exist on (the wrong-direction
        // report, 2026-07-13). "Rerouting" is the only thing worth saying until a route matches
        // the road under the wheels. Step advance below stays live so progress/back-on-course
        // bookkeeping is untouched.
        val voiceSilent = isDepart || redundantContinue || offRoute

        // Approach prompts, SPEED-SCALED (Google/OsmAnd scale announcements with speed — the fixed
        // 400 m gave a 75 mph driver 12 s to cross three lanes for an exit). max(fixed, v×T) keeps
        // city/walking behavior — and every existing test — byte-identical. `spoken` stores the
        // band SLOT (0=far, 1=near), not the meter value: the thresholds move between fixes.
        val v = speedMps ?: 0.0
        // 35/10 s (were 25/8, 2026-07-17): a real-drive A/B had Google announcing up to ~0.2 mi
        // sooner at highway speed and lockstep in town — the floors keep city/walking behavior
        // byte-identical, the T is what moves the open-road prompt earlier (~+0.2 mi at 70 mph).
        val liveFarM = farBand(v, trackRide) // ~35 s out on the open road
        // A DRIVE'S FAR BAND HOLDS WHILE THE CAR SLOWS FOR AN EXIT. Braking for traffic in the last
        // kilometer before an exit shrank the band faster than the car closed on the exit, so its
        // first line came at the 400 m floor where Google spoke at half a mile. An exit, ramp, fork
        // or keep's far band is never smaller than the largest it was within FAR_HOLD_M of the step
        // (at most FAR_HOLD_MAX_M, so one stray speed reading cannot stretch it), counted on the
        // step's own leg only. A town turn keeps the live band: held, a car slowing for the lights
        // before it heard "In half a mile" where the recorded drives had "In a quarter mile".
        // Track rides, walking and cycling keep the live band.
        val heldBefore = if (state.farHeldStep == idxCur) state.farHeldM else 0.0
        // The step before this one that speaks: a quiet step between them (a rename) is part of
        // this step's leg, and the corner the car last turned at is that step's.
        val prevSpoken = if (idxCur > 0 && VoiceDials.lookPastQuiet()) {
            var p = idxCur - 1
            while (p > 0 && quiet(maneuvers, p)) p--
            p
        } else idxCur - 1
        val onLeg = idxCur == 0 || traveled >= manAlong[prevSpoken]
        val holds = cornerQuiet && !trackRide && SpokenDetail.exitLike(target.type) && target.type != ManeuverType.UTURN
        val farHeld = if (holds && onLeg && dtn <= FAR_HOLD_M) maxOf(heldBefore, minOf(liveFarM, FAR_HOLD_MAX_M)) else heldBefore
        val farM = maxOf(liveFarM, farHeld)
        val nearM = nearBand(v, trackRide)  // ~10 s out
        // At highway pace the full voice gives a maneuver ONE approach line, FAST_APPROACH_S out
        // ("In a quarter mile" from 50 to 80 mph), and its line at the turn (oneApproach). Far,
        // near and at the turn made eight lines of one exit, the fork on its ramp and the merge
        // after it. Both bands are the same distance, so they are said as one.
        val detail = SpokenDetail.mode
        // The held band is the current step's; a later step's is its own, from the car's speed. A
        // drive's freeway exit says its first line at half a mile at most, as Google's does.
        fun bandsFor(i: Int): Pair<Double, Double> {
            val far = minOf(if (i == idxCur) farM else liveFarM, exitFarM(maneuvers, i, cornerQuiet, trackRide))
            return if (detail == SpokenDetail.Mode.FULL && !cornerQuiet && oneApproach(maneuvers, i, v)) {
                maxOf(nearM, round50(v * FAST_APPROACH_S)).let { it to it }
            } else if (townNear(maneuvers, i, cornerQuiet, trackRide)) far to townNearBand(v)
            else far to nearM
        }
        // The line at the turn, ~2.5 s before it (the fixed 25 m fired ≤1 s before a 75 mph gore
        // point). Needed by the approach prompts too, which must end before it cuts in.
        val turnNowM = turnNowM(v)

        // The next stop is said after the last maneuver before it ("Turn left onto Covell
        // Boulevard, then Davis Food Co-op will be on your right"), and "into the parking lot"
        // when the map says that turn enters one. Only on the step's first line and its turn-now
        // line, so a stop is named at most twice for its turn. A drive's quiet turn, which says
        // nothing at its corner, names it on its near line instead, as it does the destination:
        // on the far line, 400 m or more out, it was the only time the stop was said.
        val stopLeft = when (stop?.side) { "left" -> true; "right" -> false; else -> null }
        // The destination's side, said on the approach as at the arrival.
        val arriveLeft = when (target.side) { "left" -> true; "right" -> false; else -> null }
        val thenStopHere = stop != null && !isArrive && !isDepart && idxCur == stopLegManeuver(route, manAlong, stop.atM)
        // The turn into the stop's parking lot (NavSession.lotTurn), which is the turn off the
        // street and may sit a turn or two before the last one: its lines say so, and when it is
        // also the last turn before the stop, the stop follows on the same line.
        val lotTurnLeft = if (stop != null && !isArrive && !isDepart && idxCur == stop.lotTurn && target.road.isNullOrBlank() && target.ref.isNullOrBlank()) turnLeftOf(target.type) else null
        val lotLine = lotTurnLeft?.let { nav().intoLot(it) }
        var stopCuedNow = false
        fun withStop(line: String): String {
            if (!thenStopHere) return line
            stopCuedNow = true
            return if (lotTurnLeft != null) nav().intoLotThen(lotTurnLeft, stop!!.label, stopLeft)
            else nav().thenStop(line, stop!!.label, stopLeft)
        }
        // THE STOP FIRST. A step that comes [StopAhead.holdGapM] or more past the next stop says
        // nothing until the car has reached the stop (a stop is passed [NavSession.STOP_ARRIVE_TOL_M]
        // short of its mark), and no line before the stop names it: Google's order, the stop and
        // then the way on from it. Said before it, "Make a U-turn" came before the stop it follows,
        // and again after. A step closer to the stop keeps its lines, so a stop driven through
        // does not leave its turn unsaid until the corner. The banner shows the stop meanwhile
        // ([NavState.stopFirstM]).
        fun pastStop(i: Int) = stop != null && stop.holdsNext && traveled < stop.atM - NavSession.STOP_ARRIVE_TOL_M &&
            manAlong[i] - stop.atM >= stop.holdGapM
        val stopFirst = pastStop(idxCur)
        // TWO TURNS TOO CLOSE TO SAY ONE AT A TIME. The turn after this one, when it follows
        // within CHAIN_M, rides on this one's lines: "Turn right onto Elm Street, then turn left
        // onto Oak Avenue". Said apart, the second turn's approach landed on top of the first
        // turn's own line or was cut by it. Never on a line that already carries a stop.
        val nextIdx = if (isArrive || isDepart || thenStopHere) -1 else chainedNext(maneuvers, manAlong, idxCur, if (trackRide) TRACK_CHAIN_M else CHAIN_M).takeUnless { it >= 0 && pastStop(it) } ?: -1
        // FURTHER ON, BUT DUE AT ONCE. A next step past CHAIN_M whose first prompt would fire as
        // soon as this turn is made rides on the line at this turn only: "Take the ramp, then keep
        // left". Said apart, "Take the exit" and "In a quarter mile, keep slight left" came a
        // second apart. Its bands the car reaches within BAND_MERGE_S of here count as said; a
        // later one is still said. A step with lanes says them in the "then". Not on a track
        // ride: there the next turn is said on its own line with its distance, so a "then" means
        // the two turns are a few meters apart ([TRACK_CHAIN_M]).
        val laterIdx = if (nextIdx >= 0 || isArrive || isDepart || thenStopHere || trackRide) -1 else dueNext(maneuvers, manAlong, idxCur, liveFarM + v.coerceAtLeast(MIN_PACE_MPS) * BAND_MERGE_S).takeUnless { it >= 0 && pastStop(it) } ?: -1
        // A merge named in the "then" is said: it has one line, and this was it.
        val laterBands = if (laterIdx < 0) emptySet() else if (maneuvers[laterIdx].type == ManeuverType.MERGE) setOf(0, 1) else {
            val gap = manAlong[laterIdx] - manAlong[idxCur]
            val pace = v.coerceAtLeast(MIN_PACE_MPS)
            bandsFor(laterIdx).toList().withIndex().filter { (_, d) -> (gap - d) / pace < BAND_MERGE_S }.map { it.index }.toSet()
        }
        // GOOGLE'S TOWN RHYTHM: two lines, the far one with its distance and the near one, and
        // nothing at the corner, where the driver is turning. The near line names the turn after.
        val quietCorner = cornerQuiet && detail == SpokenDetail.Mode.FULL && !trackRide && driveQuiet(maneuvers, idxCur)
        // This quiet turn was said as the "then" of the step before it: its own line is only said
        // when it ends before the corner at the car's pace ([endsBeforeCorner]).
        val saidAsThen = quietCorner && !isArrive && state.chainedStep == idxCur
        fun endsBeforeCorner(letters: Int) = dtn / v.coerceAtLeast(MIN_PACE_MPS) >= letters / nav().speechCps + SPEECH_LEAD_S
        // The near line's "then": a step close after it ([quietThenM]); a step further on gets its
        // own lines, the first with its distance.
        val chainIdx = if (nextIdx >= 0) nextIdx
            else laterIdx.takeIf { it >= 0 && manAlong[it] - manAlong[idxCur] <= quietThenM(maneuvers, idxCur, it) } ?: -1
        // The destination close after the last turn rides on its near line, as Google's does:
        // "Turn right onto Kadema Drive. Then your destination will be on the left".
        val arriveIdx = if (chainIdx < 0 && stop == null && idxCur < maneuvers.lastIndex) nextSpoken(maneuvers, idxCur + 1)
            .takeIf { maneuvers[it].type == ManeuverType.ARRIVE && manAlong[it] - manAlong[idxCur] <= ARRIVE_THEN_M } ?: -1 else -1
        // Just round a quiet corner, the next turn's first line waits until the turn is made.
        val prevCornerHold = cornerQuiet && !trackRide && idxCur > 0 && driveQuiet(maneuvers, prevSpoken) &&
            traveled < manAlong[prevSpoken] + CORNER_CLEAR_M
        var chainedOnNear = false
        var chainedNow = false
        var chainedIdx = -1
        // The words the "then" gave the chained step, and whether they were said at this turn.
        var thenSaid: String? = null
        var thenAtTurn = false
        // What building a line records about the step after it, to put back when the line is held unsaid.
        fun chainMarks(): Array<Any?> = arrayOf(chainedOnNear, chainedNow, chainedIdx, thenSaid, thenAtTurn)
        fun restoreChainMarks(m: Array<Any?>) {
            chainedOnNear = m[0] as Boolean; chainedNow = m[1] as Boolean; chainedIdx = m[2] as Int
            thenSaid = m[3] as String?; thenAtTurn = m[4] as Boolean
        }
        fun withNext(line: String, idx: Int = nextIdx): String {
            if (idx < 0) return line
            val (both, plain) = joinNext(target, maneuvers[idx], line, dtn + manAlong[idx] - manAlong[idxCur], detail, cornerQuiet)
            if (both != line) { chainedNow = true; chainedIdx = idx; thenSaid = plain; thenAtTurn = false }
            return both
        }
        // The line at the turn, with the next turn on it when the two are chained ([joinAtTurn]).
        fun turnNowLine(plain: String): String {
            val idx = if (quietCorner) chainIdx else if (nextIdx >= 0) nextIdx else laterIdx
            if (idx < 0) return plain
            val gap = manAlong[idx] - manAlong[idxCur]
            val j = joinAtTurn(target, maneuvers[idx], plain, dtn + gap, dtn + gap - turnNowM, v, detail, lotLine == null && !thenStopHere, cornerQuiet)
            if (j.chained) { chainedNow = true; chainedIdx = idx; thenSaid = j.thenSaid; thenAtTurn = j.atTurn }
            return j.line
        }
        if (!voiceSilent && !stopFirst && detail != SpokenDetail.Mode.FULL) {
            // One short line a maneuver (see SpokenDetail): exits from far out, turns from near.
            val fromFar = !isArrive && (SpokenDetail.exitLike(target.type) || v >= SpokenDetail.FAST_MPS)
            val band = if (fromFar) farM else nearM
            if (spoken.isEmpty() && dtn <= band && SpokenDetail.speaks(detail, target.type, v) &&
                (!isArrive || dtn > ARRIVE_RADIUS_M * 2)
            ) {
                spoken = setOf(0, 1)
                val sayM = (if (dtn >= band * 0.85) band else round10(dtn)).coerceAtLeast(10.0)
                val line = when {
                    isArrive -> nav().destinationWillBe(arriveLeft)
                    // An exit keeps its number and road: that is what the sign overhead says.
                    SpokenDetail.exitLike(target.type) -> nav().repeatShort(target.spokenInstruction())
                    else -> nav().repeatShort(lotLine ?: target.instructionNoRoad ?: target.spokenInstruction())
                }
                events += NavEvent.Speak(nav().inThen(spokenDistance(sayM, imperial), withNext(withStop(line))))
                if (!isArrive) events += NavEvent.Haptic(target.type, approaching = true)
            }
        }
        var continuedStep = state.continuedStep
        if (!voiceSilent && !stopFirst && detail == SpokenDetail.Mode.FULL && !prevCornerHold && cornerQuiet && !trackRide &&
            continuedStep != idxCur && !isArrive
        ) {
            // Google's "Continue on US 50 East for 3 miles", once, just past a fork or keep onto a
            // numbered highway with the next step a way off.
            continueAfter(maneuvers, manAlong, idxCur, traveled, v, imperial, farM)?.let {
                events += NavEvent.Speak(it)
                continuedStep = idxCur
            }
        }
        var startContinue = state.startContinue
        if (startContinue) {
            // Google's second line on a drive started at a standstill: "Head northeast on X", then
            // "Continue on X for three quarters of a mile" once rolling along it.
            val line = if (!voiceSilent && !stopFirst && detail == SpokenDetail.Mode.FULL && !prevCornerHold && cornerQuiet && !trackRide)
                startContinueLine(maneuvers, manAlong, idxCur, traveled, v, imperial, farM) else null
            if (line != null) {
                events += NavEvent.Speak(line)
                continuedStep = idxCur
                startContinue = false
            } else if (traveled > CONTINUE_WINDOW_M || stepIndex > idxCur) startContinue = false
        }
        // GOOGLE'S TWO-MILE LINE. A drive's freeway exit at the end of a long stretch is said about
        // two miles out as well, in the words of its first line: "In 2 miles, take exit 4 toward
        // Covell Boulevard". Its far and near lines follow as before.
        var earlySaid = state.earlySaidStep
        if (!voiceSilent && detail == SpokenDetail.Mode.FULL && !prevCornerHold && cornerQuiet && !trackRide &&
            !isArrive && earlySaid != idxCur && spoken.isEmpty() && events.none { it is NavEvent.Speak }
        ) {
            earlyLine(maneuvers, manAlong, idxCur, dtn, v, imperial, lane, state.earlyKeptStep == idxCur, bandsFor(idxCur).first)?.let {
                events += NavEvent.Speak(it)
                earlySaid = idxCur
            }
        }
        // The approach line said on this fix, taken back when the line at the turn comes on the same
        // fix (a route that starts, or is swapped in, inside the turn-now point): one line for one
        // turn, not two in one second with the second cutting the first off.
        var approachLine: NavEvent.Speak? = null
        var approachTick: NavEvent.Haptic? = null
        var approachFirst = false
        var approachMarks: Array<Any?>? = null
        if (!voiceSilent && !stopFirst && detail == SpokenDetail.Mode.FULL && !prevCornerHold) {
            val bands = bandsFor(idxCur).toList()
            val due = bands.withIndex().filter { (slot, d) ->
                dtn <= d && slot !in spoken &&
                    // Arrival gets ONE approach cue at the near band ("your destination will be
                    // ahead") — it used to be excluded entirely: silence from the last turn until
                    // "You have arrived". Skip it when we're already at the arrival line.
                    (!isArrive || (slot == 1 && dtn > ARRIVE_RADIUS_M * 2)) &&
                    // A MERGE gets ONE approach prompt (near band only): the ramp step just said
                    // where you're going, and a long on-ramp otherwise narrated the same road
                    // three more times in declining counts (real-drive report, 2026-07-17).
                    (target.type != ManeuverType.MERGE || slot == 1)
            }
            // A roundabout's or U-turn's late far line waits for its near line ([farNearHold]).
            val holdFar = due.isNotEmpty() && due.last().index == 0 && farNearHold(maneuvers, idxCur, cornerQuiet, trackRide, dtn, bands, v)
            if (due.isNotEmpty() && !holdFar) {
                val firstForStep = spoken.isEmpty()
                val spokenBefore = spoken
                val marks = chainMarks()
                val stopMark = stopCuedNow
                spoken = spoken + due.map { it.index }
                val band = due.last().value // the NEAREST due band is the one spoken
                // Speak the REAL distance: entering a short step used to announce the literal
                // threshold ("In 400 meters" for a turn 40 m away) — and both bands fired
                // back-to-back. One prompt per update, larger bands silently consumed.
                val sayM = (if (dtn >= band * 0.85) band else round10(dtn)).coerceAtLeast(10.0)
                val instruction = when {
                    isArrive -> nav().destinationWillBe(arriveLeft)
                    // spokenSign drops the secondary sign destinations for SPEECH (the banner keeps
                    // the full sign) - speaking the whole sign took long enough that the next
                    // prompt interrupted it mid-sentence.
                    // A drive's fork to places says them as Google's second sentence, on its far line:
                    // "Keep slight left. Follow signs for Sacramento and South Lake Tahoe".
                    firstForStep && due.last().index == 0 && cornerQuiet && !trackRide && lotLine == null &&
                        followSignsLine(target, lane) != null -> followSignsLine(target, lane)!!
                    firstForStep && lane != null -> nav().useLanesToDo(lane.side, lane.count, nav().spokenSign(lotLine ?: target.spokenInstruction()))
                    firstForStep -> nav().spokenSign(lotLine ?: target.spokenInstruction())
                    // The step's SECOND prompt drops the sign-destination tail ("toward X"):
                    // the far band already named it, and repeating the whole thing at every
                    // band read as "the same shit in declining feet counts" off an exit
                    // (real-drive report, 2026-07-17; Google shortens repeats the same way).
                    // A drive's exit keeps its lanes on the near line, as Google's: "Use the right
                    // lane to take exit 519B".
                    cornerQuiet && !trackRide && lane != null && SpokenDetail.exitLike(target.type) && lotLine == null ->
                        nav().useLanesToDo(lane.side, lane.count, nav().repeatShort(target.spokenInstruction()))
                    else -> nav().repeatShort(lotLine ?: target.spokenInstruction())
                }
                val pace = v.coerceAtLeast(MIN_PACE_MPS)
                // The light or stop-sign cue (lightCue) rides on the plain form only: a lane line
                // already says where to be, and "go past this light, then use the left 2 lanes" has
                // the order backward. A line that names the stop after it takes none either: two
                // "then"s. One that names the turn after it takes "At the light" or "At the stop
                // sign" alone, which add no "then". The step's near line is the one said at the
                // near band, or close enough before it that the near band counts as said by it.
                val nearLine = due.last().index == 1 || bands.size > 1 && bands[1] < sayM && (sayM - bands[1]) / pace < BAND_MERGE_S
                val cue = if (isArrive) null else lightCue(target, dtn, if (nearLine) CueLine.NEAR else CueLine.FAR)
                // The step's first line names the turn after it, except a quiet town turn's far line:
                // Google says the "then" on the near line only.
                val chainFirst = firstForStep && nextIdx >= 0 && !(quietCorner && !nearLine)
                fun wrap(instr: String) = when {
                    thenStopHere && quietCorner && nearLine -> withStop(instr)
                    firstForStep && thenStopHere && !quietCorner -> withStop(instr)
                    quietCorner && nearLine && !thenStopHere && !isArrive && chainIdx >= 0 -> {
                        val own = if (firstForStep && lane != null) instr else withLight(cue.takeIf { it == LightCue.AT_LIGHT || it == LightCue.AT_STOP }, instr)
                        withNext(own, chainIdx).also { if (it != own) chainedOnNear = true }
                    }
                    quietCorner && nearLine && !thenStopHere && !isArrive && arriveIdx >= 0 -> {
                        val own = if (firstForStep && lane != null) instr else withLight(cue.takeIf { it == LightCue.AT_LIGHT || it == LightCue.AT_STOP }, instr)
                        val side = when (maneuvers[arriveIdx].side) { "left" -> true; "right" -> false; else -> null }
                        // A language with no "then" says the turn alone, and the destination keeps
                        // its own approach line.
                        nav().thenAfter(own, nav().destinationWillBe(side)).also {
                            if (it != own) { chainedNow = true; chainedIdx = arriveIdx; chainedOnNear = true }
                        }
                    }
                    isArrive || (firstForStep && lane != null) -> instr
                    chainFirst -> withNext(withLight(cue.takeIf { it == LightCue.AT_LIGHT || it == LightCue.AT_STOP }, instr))
                    else -> withLight(cue.takeIf { it != LightCue.NEXT_STOP && !standsInForDistance(it) }, instr)
                }
                // "At the next stop sign, turn right onto ..." stands in for the distance, on a
                // plain line only.
                val stopFirst = thenStopHere && (if (quietCorner) nearLine else firstForStep)
                val nextStop = cue == LightCue.NEXT_STOP && !(firstForStep && (stopFirst || lane != null)) && !chainFirst &&
                    !(quietCorner && nearLine && (chainIdx >= 0 || arriveIdx >= 0))
                val distancePhrase = spokenDistance(sayM, imperial)
                // A far line that says the near one too keeps its distance ([mergedNeedsDistance]).
                val mergedFar = due.last().index == 0 &&
                    mergedNeedsDistance(cue, (firstForStep && lane != null) || stopFirst, chainIdx >= 0 || arriveIdx >= 0)
                // A quiet town turn's near line has no distance, as Google's: "At the light, turn
                // left onto Elm Street". Said 9 to 10 s out, the number was stale by its end.
                fun say(instr: String) = when {
                    nextStop -> withLight(LightCue.NEXT_STOP, instr)
                    // "At the next light, use the right two lanes to turn right" stands in for the
                    // distance as the stop sign's does, lanes and all.
                    standsInForDistance(cue) && !chainFirst && !stopFirst -> withLight(cue, instr)
                    quietCorner && nearLine && !mergedFar -> wrap(instr)
                    else -> nav().inThen(distancePhrase, wrap(instr))
                }
                // A drive's merge onto a highway with nothing to do for a while says Google's line
                // instead: "Continue on I 80 East for 9 miles".
                val mergeOn = if (cornerQuiet && !trackRide && target.type == ManeuverType.MERGE) mergeContinue(maneuvers, manAlong, idxCur, v, imperial, farM) else null
                var line = mergeOn ?: say(instruction)
                // Entering a short step at speed, the whole line was still playing when the line
                // at the turn cut in (it interrupts), and the sign's tail was what got cut. When
                // the car reaches the turn-now point before the line could end, the first prompt
                // keeps its lanes and drops the tail, as a repeat does.
                if (mergeOn == null && firstForStep && !isArrive && (dtn - turnNowM) / pace < speechSeconds(line)) {
                    val brief = nav().repeatShort(lotLine ?: target.spokenInstruction())
                    line = say(if (lane != null) nav().useLanesToDo(lane.side, lane.count, brief) else brief)
                }
                // A quiet turn already said as the "then" of the step before it (a turn close after a
                // fork) says its own near line only when the line ends before the corner at the
                // car's pace. It waits while it would not: slowing for the light, it is said then;
                // rolling through, it played inside the turn, so it is left unsaid.
                if (saidAsThen && due.last().index == 1 && !endsBeforeCorner(line.length)) {
                    spoken = spokenBefore
                    restoreChainMarks(marks)
                    stopCuedNow = stopMark
                } else {
                    approachLine = NavEvent.Speak(line).also { events += it }
                    approachFirst = firstForStep
                    approachMarks = marks
                    // A band the car reaches within BAND_MERGE_S of this line is said by it: entering
                    // a step 170 m from its turn said the line, and the 150 m band said it again
                    // three seconds later.
                    spoken = spoken + bands.withIndex().filter { (slot, d) -> slot !in spoken && d < sayM && (sayM - d) / pace < BAND_MERGE_S }.map { it.index }
                    // A light "get ready" tick once the NEAR band is reached, so bikers/walkers feel
                    // the turn coming without looking or hearing.
                    if (due.last().index == 1 && !isArrive) approachTick = NavEvent.Haptic(target.type, approaching = true).also { events += it }
                }
            }
        }

        // Turn-now / step advance, also speed-scaled (turnNowM above). Final ARRIVAL adds
        // proximity fallbacks: OSRM snaps the destination to the road, and parking 30-50 m
        // short/off used to never arrive, and then "Rerouting" fired in the parking lot.
        // THE STEP MOVES ON WHEN THE CAR IS AT THE TURN, which at low speed is later than the
        // voice says it. Both used to happen 25 m out, so a car waiting at a stop line 20 m short
        // of its left turn was shown the turn after it, 0.9 miles on, and the road name under the
        // car was the next road's (a real drive, 2026-10-07). At speed the two still coincide.
        val advanceM = advanceM(v)
        // Parked just short of the last turn (the lot's entrance, a driveway round the corner):
        // the step stays on that turn until the car is at it, so without this the arrival test
        // below, which runs on the last step, is never reached and the drive never ends.
        val crowEnd = loc.distanceTo(maneuvers.last().location)
        // Parked, not waiting to turn in: a car stopped to yield at the lot's entrance 3 s after
        // "Turn right" was told it had arrived. Stopped for PARK_STILL_FIXES fixes in a row.
        val stillFixes = if (moving) 0 else state.stillFixes + 1
        val parkedAtEnd = stillFixes >= PARK_STILL_FIXES && remaining <= END_PARK_ALONG_M && crowEnd <= ARRIVE_PROX_M
        if (idxCur < maneuvers.lastIndex && !parkedAtEnd) {
            // Just round a quiet corner the line at a turn close after it waits too: said in the
            // hold, it played inside the corner and the near line said it again after.
            if (dtn <= turnNowM && TURN_NOW_SLOT !in spoken && !prevCornerHold && !stopFirst) {
                // Said as a "then" already, and the line would still be playing at the corner: the
                // buzz only, and its near line can still come if the car stops short of the turn.
                var runsIntoCorner = false
                if (!voiceSilent) {
                    // Turn-now repeats short once any approach band already spoke the full
                    // instruction — "Take the ramp", not the whole sign again (see repeatShort).
                    val plainTurn = if (spoken.isEmpty()) nav().spokenSign(lotLine ?: target.spokenInstruction()) else lotLine?.let { nav().repeatShort(it) } ?: short(target, target.spokenInstruction())
                    // "At the light" or "At the stop sign" again at the turn. Never "Go past" this late.
                    val turnText = withLight(lightCue(target, dtn, CueLine.NOW), plainTurn)
                    // A roundabout said at its near band by its own approach is not said again at
                    // its entry, where the driver is yielding and the words would be the same. The
                    // line still comes when it carries the step after it (roundabouts in a row), and
                    // when the near band was only taken as said by the "then" of the turn before. A
                    // drive's town turn names it on its near line and leaves the roundabout's own
                    // near line to be said after the corner; the entry then said it a third time.
                    val ringSaid = target.type == ManeuverType.ROUNDABOUT && 1 in spoken &&
                        !(state.chainedStep == idxCur && 1 in state.chainedBands) && nextIdx < 0 && laterIdx < 0
                    // A merge says one line, the road it joins, on its approach or as the "then" of
                    // the step before. At the merge itself there is nothing to choose.
                    val mergeSaid = target.type == ManeuverType.MERGE && 1 in spoken && nextIdx < 0 && laterIdx < 0
                    // The shorter modes said their one line on the approach; the buzz below stays.
                    // A town turn whose near line was said has nothing more to say at the corner.
                    val cornerSaid = quietCorner && 1 in spoken
                    if (detail == SpokenDetail.Mode.FULL && !ringSaid && !mergeSaid && !cornerSaid && TURN_NOW_SAID_SLOT !in spoken) {
                        // An approach line said on this same fix gives way to this one, which is
                        // then said in the words of the step's first line.
                        val takeBack = approachLine
                        val afterApproach = chainMarks()
                        approachMarks?.takeIf { takeBack != null }?.let { restoreChainMarks(it) }
                        val text = if (takeBack != null && approachFirst) {
                            withLight(lightCue(target, dtn, CueLine.NOW), nav().spokenSign(lotLine ?: target.spokenInstruction()))
                        } else turnText
                        val marks = chainMarks()
                        val stopMark = stopCuedNow
                        val nowLine = turnNowLine(withStop(turnText))
                        runsIntoCorner = saidAsThen && !endsBeforeCorner(nowLine.length)
                        if (runsIntoCorner) {
                            restoreChainMarks(if (takeBack != null) afterApproach else marks)
                            stopCuedNow = stopMark
                        } else {
                            if (takeBack != null) events.removeAll { it === takeBack || it === approachTick }
                            events += NavEvent.Speak(nowLine, interrupt = true)
                        }
                    }
                    events += NavEvent.Haptic(target.type) // firm, direction-coded buzz at the turn
                }
                // The line at the turn said the turn: no approach line after it.
                spoken = spoken + TURN_NOW_SLOT + (if (runsIntoCorner) emptySet() else setOf(0, 1))
            }
            if (dtn <= advanceM) {
                stepIndex = idxCur + 1
                spoken = if (stepIndex == state.aheadStep) state.aheadSpoken else emptySet()
            }
        } else {
            val crow = crowEnd
            // Stationary clause requires crow ≤ 60 (not 120): a red light 45 m along-route short
            // of a just-past-the-intersection destination must not end the session from the
            // stop line (arrival tears the whole nav session + service down).
            // The two straight-line tests wait while the line still turns ahead of a car on it
            // ([straightLineArrives]): where Google's line runs on into a lot, 40 m from its end in
            // a straight line was the lot's entrance, or the street before it.
            val arrivedNow = parkedAtEnd || (idxCur == maneuvers.lastIndex && (
                dtn <= ARRIVE_RADIUS_M ||
                    (crow <= ARRIVE_PROX_M || remaining <= 50.0 && !moving && crow <= 60.0) &&
                    straightLineArrives(dtn, crow, offDist)
                ))
            if (arrivedNow) {
                events += NavEvent.Arrived
                // ONE line, not two stacked (user 2026-07-15): when the route knows the side, the
                // side IS the arrival ("Your destination is on the right"); "You have arrived"
                // is the fallback for a side we can't resolve.
                val side = route.maneuvers.lastOrNull()?.side?.takeUnless { endOffLine }
                val line = side?.let { nav().destinationSide(left = it == "left") }
                    ?: nav().arrived().trim().trimEnd(';')
                events += NavEvent.Speak(line, interrupt = true)
                return state.copy(
                    arrived = true,
                    distanceToNextManeuver = 0.0,
                    remainingDistance = 0.0,
                    remainingDuration = 0.0,
                ) to events
            }
        }
        // The stop's own approach cue, when no maneuver line named it: "In 500 feet, Davis Food
        // Co-op will be on your right", at the near distance, like the destination's. Said once
        // per stop, in every voice setting (the stop is an arrival), never off route, and never
        // on top of another line in the same fix (the next fix still has it in range).
        var stopCuedAt = if (stopCuedNow && stop != null) stop.atM else state.stopCuedAtM
        // A quiet turn whose near line will name the stop holds its own cue until that line.
        val stopOnNearLine = thenStopHere && quietCorner && 1 !in spoken && TURN_NOW_SLOT !in spoken
        if (stop != null && stopCuedAt != stop.atM && !offRoute && !stopOnNearLine && events.none { it is NavEvent.Speak }) {
            val toStop = stop.atM - traveled
            if (toStop <= nearM && toStop > ARRIVE_RADIUS_M * 2) {
                val sayM = (if (toStop >= nearM * 0.85) nearM else round10(toStop)).coerceAtLeast(10.0)
                // The stop's name opens the line and keeps its capital; "your stop" does not.
                val cue = nav().stopAhead(stop.label, stopLeft)
                events += NavEvent.Speak(if (stop.label.isBlank()) nav().inThen(spokenDistance(sayM, imperial), cue) else nav().inThenName(spokenDistance(sayM, imperial), cue))
                stopCuedAt = stop.atM
            }
        }
        val newTarget = maneuvers[stepIndex]
        // Distance to the next turn measured ALONG the road, not crow-flies (which on a long
        // curved step reads wildly wrong) — the maneuver's window-anchored projection (see
        // maneuverAlong above; the old forward-window-from-traveled projection could still
        // match a LATER pass of the same asphalt and read a far turn as near) minus progress.
        val distToNext = when {
            newTarget.type == ManeuverType.ARRIVE -> remaining
            route.polyline.size < 2 -> loc.distanceTo(newTarget.location)
            else -> (maneuverAlong(stepIndex) - traveled).coerceAtLeast(0.0)
        }
        // The approach leg's GEOMETRIC length (between the two resolved maneuver positions) —
        // pro-rates the remaining-time estimate without trusting the step-length metadata.
        val approachLegM = if (stepIndex > 0) (manAlong[stepIndex] - manAlong[stepIndex - 1]) else manAlong[stepIndex]
        val newState = state.copy(
            stepIndex = stepIndex,
            distanceToNextManeuver = distToNext,
            remainingDistance = remaining,
            remainingDuration = remainingDuration(route, maneuvers, stepIndex, distToNext, remaining, approachLegM),
            offRoute = offRoute,
            offRouteHits = offHits,
            retryReroute = retrying && offRoute && !latched,
            onRouteStreak = onRouteStreak,
            spoken = spoken,
            traveledM = traveled,
            reacquireHits = reacquireHits,
            rerouteBlocked = rerouteBlocked,
            stopCuedAtM = stopCuedAt,
            stopFirstM = if (pastStop(stepIndex)) (stop!!.atM - traveled).coerceAtLeast(0.0) else -1.0,
            stillFixes = stillFixes,
            endOffLine = endOffLine,
            endOffFixes = endOffFixes,
            joinPending = joinPending,
            joinFixes = joined.joinFixes,
            joinOffM = joined.joinOffM,
            joinStartM = joined.joinStartM,
            joinJudged = joined.joinJudged,
            joinOnStreet = joined.joinOnStreet,
            joinWrong = joined.joinWrong,
            passHits = passHits,
            chainedStep = if (chainedNow) chainedIdx else state.chainedStep,
            continuedStep = continuedStep,
            startContinue = startContinue,
            farHeldM = farHeld,
            farHeldStep = idxCur,
            earlySaidStep = earlySaid,
            // Named on a near line, the turn after keeps its own near line, said after this corner.
            // A town turn that will say nothing at its corner keeps its near line however it was named.
            chainedBands = if (!chainedNow) state.chainedBands
            // The arrival said as a "then" has nothing more before the line on arriving.
            else if (maneuvers[chainedIdx].type == ManeuverType.ARRIVE) setOf(0, 1)
            else if (chainedOnNear || (cornerQuiet && !trackRide && (driveQuiet(maneuvers, chainedIdx) || thenDropsRoad(maneuvers[chainedIdx])))) (if (chainedIdx == laterIdx) laterBands - 1 else setOf(0))
            else (if (chainedIdx == laterIdx) laterBands else setOf(0, 1)) +
                (if (thenAtTurn && chainRepeatsSoon(maneuvers, manAlong, idxCur, chainedIdx, dtn, turnNowM, v, thenSaid)) setOf(TURN_NOW_SAID_SLOT) else emptySet()),
        )
        return newState to events
    }

    /** How far past the last maneuver before a stop the stop may sit for that maneuver to say it
     *  ("..., then <stop> will be on your right"): "then" means soon. */
    const val STOP_THEN_M = 300.0
    /** A step at least this far past the next stop waits for the stop ([StopAhead.holdGapM], dial
     *  `stopFirstGapM`). */
    const val STOP_FIRST_GAP_M = 100.0
    /** How far before a stop, or the end of a trip, its turn into the parking lot may be, and how
     *  many bare turns back from there are looked at for it. */
    const val LOT_DEST_BACK_M = 400.0
    const val LOT_DEST_TURNS = 3
    /** A pin this close to the route line is on the road: "ahead", not a side. OSRM
     *  (`MINIMAL_RELATIVE_DISTANCE`) and Valhalla (`street_side_tolerance`) use the same 5 m. */
    private const val SIDE_MIN_OFF_M = 5.0
    /** The line is read this far either side of the stop's mark for the side test. */
    private const val SIDE_SPAN_M = 25.0
    /** A destination within this many degrees of straight on past the end of the line is ahead,
     *  not on a side ([aheadAngle], dial `arriveAheadDeg`). */
    const val ARRIVE_AHEAD_DEG = 35.0
    /** A side the router gave is taken away only within this many degrees of straight on
     *  ([aheadAngle], dial `arriveAheadRouterDeg`): the router read it against its own line. */
    const val ARRIVE_AHEAD_ROUTER_DEG = 20.0
    /** The routes whose line is the router's own, so a side on their arrive step was read against it. */
    private val ROUTER_OWN_LINE = setOf(RouteSource.OSRM, RouteSource.OSRM_VIA_SNAP, RouteSource.VALHALLA, RouteSource.OBF, RouteSource.GRAPHHOPPER)
    /** Straight on past the end of the line is its direction over this last stretch ([aheadAngle]). */
    private const val ARRIVE_DIR_M = 8.0
    /** More bend than this through the mark and the side is not said (a corner, a U-turn). */
    private const val SIDE_MAX_BEND_DEG = 45.0
    /** A trip that ends this close past its last turn, on a way with no name, ends down a driveway
     *  ([endsDownDriveway]). The same 150 m as [ARRIVE_THEN_M], the reach of "Then your destination". */
    const val DRIVEWAY_MAX_M = 150.0

    /** How far past a town turn the car is before the next turn's first line is said
     *  ([update]'s cornerQuiet): the line comes once the turn is made, not inside it. */
    const val CORNER_CLEAR_M = 15.0

    /** A fork or keep, for [spokenLanes]. */
    private val FORK_TYPES = setOf(
        ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
    )

    private val TOWN_TURN_TYPES = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
        ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
    )

    /** Step [i] on a drive says Google's two lines, far with its distance and near without, and
     *  none at the turn: a left or right (slight and sharp too), the turn onto an on-ramp, a ramp,
     *  an exit, a fork or a keep, at any speed. U-turns, roundabouts and merges keep their own. */
    internal fun driveQuiet(ms: List<Maneuver>, i: Int): Boolean =
        i in ms.indices && (ms[i].type in TOWN_TURN_TYPES || (SpokenDetail.exitLike(ms[i].type) && ms[i].type != ManeuverType.UTURN))

    /**
     * On a drive, whether step [i]'s far line, due [dtn] meters out, waits for its near line: the
     * step is a roundabout or a U-turn, whose near line keeps its distance, and the car would reach
     * the near band (the second of [bands]) under [VoiceDials.farNearGapS] seconds from here at
     * [v], or at [TOWN_PACE_MPS] when slower. Said both, the two lines had the same words and
     * distances a few seconds apart: "In 800 feet, at the roundabout, take the 1st exit" and 9 s
     * later "In 500 feet, at the roundabout, take the 1st exit". The near line is then the step's
     * first, with its lanes. The pace is never under town speed: a car pulling away from the corner
     * before the step reads slow on the fix the far line comes due, and at its own speed the gap
     * looked long enough. Under [TOWN_PACE_MPS] the rule is the step's length against its bands,
     * so [upcomingPrompts] prepares what [update] says at any town speed. This takes the place of
     * [BAND_MERGE_S] for such a step, whose far line, rounded to 10 m, still left the near line to
     * come.
     */
    internal fun farNearHold(ms: List<Maneuver>, i: Int, cornerQuiet: Boolean, trackRide: Boolean, dtn: Double, bands: List<Double>, v: Double): Boolean {
        if (!cornerQuiet || trackRide || i !in ms.indices) return false
        if (ms[i].type != ManeuverType.ROUNDABOUT && ms[i].type != ManeuverType.UTURN) return false
        val gapS = VoiceDials.farNearGapS()
        val near = bands.getOrNull(1) ?: return false
        if (gapS <= 0.0 || near >= dtn) return false
        return (dtn - near) / maxOf(v, TOWN_PACE_MPS) < gapS
    }

    /** A fork or keep whose sign names places only, said as Google's two sentences: the head with
     *  its lanes, then "Follow signs for A and B" ([NavStrings.followSigns]). Null for any other
     *  step, a sign with a route on it, or a language without the sentence. */
    private fun followSignsLine(m: Maneuver, lane: app.vela.core.model.LaneGuidance?): String? {
        if (m.type !in FORK_KEEP_TYPES) return null
        val places = nav().signParts(m.spokenInstruction())
        if (places.isEmpty() || places.any { routeKey(it) != null }) return null
        val follow = nav().followSigns(places) ?: return null
        val head = nav().repeatShort(m.spokenInstruction())
        return (if (lane != null) nav().useLanesToDo(lane.side, lane.count, head) else head) + ". " + follow
    }

    private val FORK_KEEP_TYPES = setOf(ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT, ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT)

    /** The furthest a quiet step's near line names the step after it ([update]): Google named a
     *  fork 320 m past an exit, and not a turn 400 or 460 m past one. */
    const val QUIET_THEN_M = 350.0
    /** The same between two town turns, where the distance takes longer to drive: Google named a
     *  turn 65 and 148 m on, and gave a step 281 and 373 m on its own line. */
    const val QUIET_THEN_TURN_M = 200.0

    /** The furthest after quiet step [k] its near line names step [j]. */
    private fun quietThenM(ms: List<Maneuver>, k: Int, j: Int): Double =
        if (ms[k].type in TOWN_TURN_TYPES && ms[j].type in TOWN_TURN_TYPES) QUIET_THEN_TURN_M else QUIET_THEN_M

    /** Whether a quiet step's far line that counts as its near line too says its distance: it is
     *  said short of the near band, so without one it sounds like a turn right here. A light or
     *  stop sign in it already says where. [plain]: the line takes no cue (lanes, a stop);
     *  [then]: it names the step after, and takes "At the light" or "At the stop sign" only. */
    private fun mergedNeedsDistance(cue: LightCue?, plain: Boolean, then: Boolean): Boolean =
        plain || cue == null || (cue == LightCue.GO_PAST && then)
    /** The furthest after a quiet turn the destination rides on its near line: Google did so 20 m
     *  and about 100 m on, and gave one 180 m on its own line. */
    const val ARRIVE_THEN_M = 150.0

    /** "Continue on ... for ..." only with at least this far to the next step (Google said
     *  "for three quarters of a mile" with 1.2 km to go). */
    const val CONTINUE_MIN_M = 1200.0
    /** And only this close past the fork or keep it follows. */
    const val CONTINUE_WINDOW_M = 300.0
    /** A drive started at a standstill says its first road's "Continue on" this far along, past
     *  the opener (Google said it 23 s after "Head northeast on ..."). */
    const val START_CONTINUE_M = 100.0

    /** The first step from [from] on that says something ([quiet] ones skipped). */
    /** How far along [route] its first spoken step after the departure is; null with none. */
    /** A drive whose start said nothing ([NavSession] opens it with no line when the departure
     *  names no road, or the first spoken step is near): the first spoken step's line with its
     *  distance ("In half a mile, Merge onto I 80 East") and that step's index, when its own first
     *  line is not due within [OPEN_DUE_S] at [speedMps]. A merge's first line is its near band,
     *  anything else its far band. Null when that line comes soon enough by itself. A start on an
     *  on-ramp, rolling, said nothing for 27 s until the merge's line. */
    internal fun openingStepLine(route: Route, alongM: Double, speedMps: Double, imperial: Boolean): Pair<String, Int>? {
        val ms = route.maneuvers
        if (ms.size < 2) return null
        val k = nextSpoken(ms, 1)
        val m = ms.getOrNull(k) ?: return null
        if (m.type == ManeuverType.ARRIVE) return null
        val dtn = geomFor(route).manAlong[k] - alongM
        if (dtn <= 0.0) return null
        val first = if (m.type == ManeuverType.MERGE) nearBand(speedMps) else farBand(speedMps)
        if (dtn - first <= speedMps.coerceAtLeast(MIN_PACE_MPS) * OPEN_DUE_S) return null
        return nav().inThen(spokenDistance(round10(dtn), imperial), m.spokenInstruction()) to k
    }

    /** Meters along [route] from step [a] to step [b]. */
    internal fun gapAlong(route: Route, a: Int, b: Int): Double {
        val along = geomFor(route).manAlong
        return if (a in along.indices && b in along.indices) along[b] - along[a] else 0.0
    }

    /** See [openingStepLine]. */
    const val OPEN_DUE_S = 8.0

    internal fun firstSpokenM(route: Route): Double? {
        val ms = route.maneuvers
        if (ms.size < 2) return null
        val i = nextSpoken(ms, 1)
        return (0 until i).sumOf { ms[it].distanceMeters }
    }

    internal fun nextSpoken(ms: List<Maneuver>, from: Int): Int {
        var j = from
        while (j < ms.lastIndex && quiet(ms, j)) j++
        return j
    }

    /** The numbered highway step [p] puts the car on, as a sign on it or just before it names it
     *  ("I 80 East"), else its ref ("US 50"); null when it is no numbered route. */
    internal fun highwayLabel(ms: List<Maneuver>, p: Int): String? {
        val ref = (ms[p].ref ?: ms[p].road)?.takeIf { it.isNotBlank() } ?: return null
        val key = routeKey(ref) ?: return null
        for (k in p downTo maxOf(0, p - 2)) {
            nav().signParts(ms[k].spokenInstruction()).firstOrNull { routeKey(it) == key }?.let { return it }
        }
        return ref
    }

    /** The "Continue on ..." line for the car [traveled] meters along, on the way to step [idx]:
     *  just past a fork, keep or ramp onto a numbered highway, with the next step at least
     *  [CONTINUE_MIN_M] away and its far line 8 s off. Null otherwise. */
    private fun continueAfter(ms: List<Maneuver>, manAlong: DoubleArray, idx: Int, traveled: Double, v: Double, imperial: Boolean, farM: Double): String? {
        var p = idx - 1
        while (p > 0 && quiet(ms, p)) p--
        if (p < 1 || !SpokenDetail.exitLike(ms[p].type) || ms[p].type == ManeuverType.UTURN) return null
        val past = traveled - manAlong[p]
        if (past < CORNER_CLEAR_M || past > CONTINUE_WINDOW_M) return null
        val road = highwayLabel(ms, p) ?: return null
        val left = manAlong[nextSpoken(ms, idx)] - traveled
        if (left < maxOf(CONTINUE_MIN_M, farM + v * BAND_MERGE_S)) return null
        return nav().continueFor(road, nav().spokenLength(left, imperial))
    }

    /** The "Continue on Covell Boulevard for three quarters of a mile" for a drive started at a
     *  standstill, [START_CONTINUE_M] to [CONTINUE_WINDOW_M] along its first road and still short
     *  of its first step [idx], with the next spoken step (the arrival included) [CONTINUE_MIN_M]
     *  away and its far line 8 s off. The road is the departure's route label or name. A road
     *  that takes another name before that step is not named: "Continue for 10 miles", as
     *  Google says it ([sameRoadTo]). Null otherwise. */
    private fun startContinueLine(ms: List<Maneuver>, manAlong: DoubleArray, idx: Int, traveled: Double, v: Double, imperial: Boolean, farM: Double): String? {
        val dep = ms.firstOrNull()?.takeIf { it.type == ManeuverType.DEPART } ?: return null
        var p = idx - 1
        while (p > 0 && quiet(ms, p)) p--
        if (p != 0 || traveled < START_CONTINUE_M || traveled > CONTINUE_WINDOW_M) return null
        if (!SpokenRoadNames.enabled) return null
        val next = nextSpoken(ms, idx)
        val left = manAlong[next] - traveled
        if (left < maxOf(CONTINUE_MIN_M, farM + v * BAND_MERGE_S)) return null
        val length = nav().spokenLength(left, imperial)
        if (!sameRoadTo(ms, next, traveled)) return nav().continueAhead(length)
        val road = highwayLabel(ms, 0) ?: (dep.road ?: signedRef(dep.ref))?.takeIf { it.isNotBlank() } ?: return null
        return nav().continueFor(road, length)
    }

    /** Whether the road the departure is on [traveled] meters in is still the road just before
     *  step [next], as the road pill names it (a piece known only by the same number keeps it). */
    private fun sameRoadTo(ms: List<Maneuver>, next: Int, traveled: Double): Boolean {
        val here = ms[0].roadAt(traveled).let { (n, r) -> roadLabel(n, r) } ?: return false
        val last = ms.getOrNull(next - 1) ?: return false
        val there = last.roadAt(last.distanceMeters).let { (n, r) -> roadLabel(n, r) }
        return here.equals(there, ignoreCase = true)
    }

    /** Merge [idx]'s line as Google says it when the highway it joins goes on a while: "Continue on
     *  I 80 East for 9 miles", the length from the merge to the next step. Null otherwise. */
    private fun mergeContinue(ms: List<Maneuver>, manAlong: DoubleArray, idx: Int, v: Double, imperial: Boolean, farM: Double): String? {
        val road = highwayLabel(ms, idx) ?: return null
        val left = manAlong[nextSpoken(ms, idx + 1)] - manAlong[idx]
        if (left < maxOf(CONTINUE_MIN_M, farM + v * BAND_MERGE_S)) return null
        return nav().continueFor(road, nav().spokenLength(left, imperial))
    }

    /** Whether step [i], approached at [speedMps], gets one approach line instead of two in the full
     *  voice: anything at [SpokenDetail.FAST_MPS] or more, and an exit, fork, keep, U-turn or the
     *  turn onto an on-ramp ([onRampTurn]) from [EXIT_ONE_LINE_MPS], so a car near 50 mph on the
     *  way to an exit is not given far, near and at the turn by turns. */
    internal fun oneApproach(ms: List<Maneuver>, i: Int, speedMps: Double): Boolean =
        speedMps >= SpokenDetail.FAST_MPS ||
            speedMps >= EXIT_ONE_LINE_MPS && (SpokenDetail.exitLike(ms[i].type) || onRampTurn(ms, i))

    /** A turn onto a nameless road whose next spoken step, within 600 m, is a merge: the turn onto
     *  an on-ramp (`RouteGeometry.rampTurns` words it "Take the ramp"). */
    internal fun onRampTurn(ms: List<Maneuver>, i: Int): Boolean {
        val m = ms[i]
        if (turnLeftOf(m.type) == null || !m.road.isNullOrBlank() || !m.ref.isNullOrBlank() || m.distanceMeters > 600.0) return false
        var j = i + 1
        while (j < ms.size && quiet(ms, j)) j++
        return j < ms.size && ms[j].type == ManeuverType.MERGE
    }

    /** The voice says nothing for maneuver [i] in any setting: a continue or a straight-on with no
     *  real fork in its lanes, or a roundabout's own exit ([ringExit]). */
    internal fun quiet(ms: List<Maneuver>, i: Int): Boolean {
        val m = ms[i]
        return (m.type == ManeuverType.CONTINUE || m.type == ManeuverType.STRAIGHT) &&
            !app.vela.core.model.continueHasGenuineFork(m.lanes) || ringExit(ms, i)
    }

    /**
     * The exit step of the roundabout just entered. Its entry already said which exit to take,
     * and both carry the same words, so the exit step speaking was the roundabout said twice and
     * a long line cut off inside the ring; as the "then" of the entry it named the same
     * roundabout again. The turn card's "then" row passes over it too. An exit step whose entry
     * is not the maneuver before it (a route that starts inside the ring) still speaks.
     */
    internal fun ringExit(ms: List<Maneuver>, i: Int): Boolean =
        i > 0 && ms[i].type == ManeuverType.EXIT_ROUNDABOUT && ms[i - 1].type == ManeuverType.ROUNDABOUT

    /** The maneuver whose leg the stop at [atM] sits on, among those the voice speaks (a silent
     *  rename on the way is passed over), when the stop is within [STOP_THEN_M] of it; else -1. */
    internal fun stopLegManeuver(route: Route, manAlong: DoubleArray, atM: Double): Int {
        val ms = route.maneuvers
        var k = -1
        for (i in ms.indices) { if (manAlong[i] <= atM) k = i else break }
        while (k > 0 && quiet(ms, k)) k--
        if (k <= 0 || ms[k].type == ManeuverType.ARRIVE || ms[k].type == ManeuverType.DEPART) return -1
        return if (atM - manAlong[k] <= STOP_THEN_M) k else -1
    }

    /** Two turns this close along the road are said on one line ([chainedNext]): a town block. */
    const val CHAIN_M = 130.0

    /** The next maneuver the voice speaks after [k], when it is within [CHAIN_M] of it and is not
     *  the arrival (which has lines of its own); else -1. */
    internal fun chainedNext(ms: List<Maneuver>, manAlong: DoubleArray, k: Int, chainM: Double = CHAIN_M): Int {
        var j = k + 1
        while (j < ms.size && quiet(ms, j)) j++
        if (j >= ms.size || ms[j].type == ManeuverType.ARRIVE || ms[j].type == ManeuverType.DEPART) return -1
        return if (manAlong[j] - manAlong[k] <= chainM) j else -1
    }

    /** True when step [j], named as "then [said]" on the turn-now line of step [k], would say the
     *  same words at its own turn-now point within [CHAIN_REPEAT_S] of now ([dtn] meters short of
     *  [k], at [speedMps]). */
    internal fun chainRepeatsSoon(
        ms: List<Maneuver>, manAlong: DoubleArray, k: Int, j: Int, dtn: Double, turnNowM: Double,
        speedMps: Double, said: String?,
    ): Boolean {
        if (said == null || j !in ms.indices) return false
        val own = short(ms[j], ms[j].spokenInstruction())
        // A "then" that left out the route the line before it had just said counts as the same words.
        if (!own.equals(said, ignoreCase = true) && !nav().repeatShort(ms[j].spokenInstruction()).equals(said, ignoreCase = true)) return false
        val toOwnNow = dtn + (manAlong[j] - manAlong[k]) - turnNowM
        return toOwnNow / speedMps.coerceAtLeast(MIN_PACE_MPS) < CHAIN_REPEAT_S
    }

    /** A track ride's "then" distance: a cyclist's town block, where [CHAIN_M] is a car's. */
    const val TRACK_CHAIN_M = 60.0
    /** The approach bands' floors on a track ride: at riding speed the 35 s and 10 s bands are
     *  well under a car's 400 m and 150 m floors, and those floors made nearly every turn's first
     *  line due the moment the turn before it was made, so it was chained ("Turn left, then turn
     *  right" with the right 300 m on). */
    const val TRACK_FAR_MIN_M = 150.0
    const val TRACK_NEAR_MIN_M = 50.0

    /** The far approach band at [v] m/s: about 35 s out, at least 400 m (a track ride: [TRACK_FAR_MIN_M]). */
    internal fun farBand(v: Double, trackRide: Boolean = false) = maxOf(if (trackRide) TRACK_FAR_MIN_M else 400.0, round50(v * 35.0))

    /** On a drive an exit, ramp, fork or keep's far band is the largest [farBand] seen while the
     *  car was within this of the step, past the step before it ([update], [NavState.farHeldM]):
     *  about a minute out at 70 mph, so a slowdown for traffic that begins inside it does not pull
     *  the first line in. */
    const val FAR_HOLD_M = 2000.0
    /** The most a held far band can be: [farBand] at 36 m/s (80 mph). */
    const val FAR_HOLD_MAX_M = 1250.0

    /** On a drive a freeway exit's first approach line comes no farther out than this, and is
     *  said "In half a mile" ([exitFarM], dial `exitFarM`). The speed's far band put it at "three
     *  quarters of a mile" from 29 m/s. Google said it 800 to 900 m out on the Sacramento fixture
     *  drive. */
    const val EXIT_FAR_M = 850.0
    /** A drive's roundabout or U-turn whose near line would follow its far line within this many
     *  seconds, at [TOWN_PACE_MPS] or the car's speed when faster, says the near line only
     *  ([farNearHold], dial `farNearGapS`). In town that is a far line due less than 180 m before
     *  the near band, which only a step shorter than its far band has: the bands are 250 m apart. */
    const val FAR_NEAR_GAP_S = 12.0
    /** Where a freeway exit's two-mile line is said, meters before the exit ([earlyLine], dial
     *  `exitEarlyM`; two miles is 3219 m). Google said "In 2 miles" 3.1 to 3.2 km out. */
    const val EXIT_EARLY_M = 3200.0
    /** The two-mile line is said only for an exit this far or farther past the step before it
     *  that joined the freeway, or the route's start ([earlyStretch], dial `exitEarlyStretchM`).
     *  Google said it after stretches of 3.3 miles and more, and gave an exit 0.8 to 1 mile past
     *  the step before only "In half a mile". It keeps the line well clear of "Continue on I 80
     *  East for 3 miles". */
    const val EXIT_EARLY_STRETCH_M = 4800.0
    /** The two-mile line needs the car at this speed or faster (dial `exitEarlyMps`): the route
     *  carries no road class, and in a jam two miles is minutes away. */
    const val EXIT_EARLY_MPS = SpokenDetail.FAST_MPS
    /** The two-mile line is said only this close to [EXIT_EARLY_M] (as a share of it), so it
     *  always means two miles; a car that reaches the exit's stretch later goes without it. */
    private const val EXIT_EARLY_SHARE = 0.85

    /** A ramp step: the exit off a freeway, or a ramp off a fast road. */
    private fun rampStep(m: Maneuver) = m.type == ManeuverType.RAMP_LEFT || m.type == ManeuverType.RAMP_RIGHT

    /** The most step [i]'s far band can be on a drive in the full voice ([VoiceDials.exitFarM] for
     *  a ramp, held or not), else infinity. */
    internal fun exitFarM(ms: List<Maneuver>, i: Int, cornerQuiet: Boolean, trackRide: Boolean): Double {
        if (!cornerQuiet || trackRide || SpokenDetail.mode != SpokenDetail.Mode.FULL || i !in ms.indices || !rampStep(ms[i])) return Double.POSITIVE_INFINITY
        return VoiceDials.exitFarM().takeIf { it > 0.0 } ?: Double.POSITIVE_INFINITY
    }

    /** Whether ramp [i] is at least [VoiceDials.exitEarlyStretchM] past the step before it that the
     *  voice speaks, and that step joined a freeway: a merge, a ramp, a fork or a keep, or the
     *  route's start. A road joined by a turn is crossed at grade, and Google called the ramp off
     *  one "the ramp" and said no two-mile line. */
    internal fun earlyStretch(ms: List<Maneuver>, manAlong: DoubleArray, i: Int): Boolean {
        if (i < 1 || i !in ms.indices || manAlong.size != ms.size) return false
        var p = i - 1
        while (p > 0 && quiet(ms, p)) p--
        val joins = p == 0 || ms[p].type == ManeuverType.MERGE || (SpokenDetail.exitLike(ms[p].type) && ms[p].type != ManeuverType.UTURN)
        return joins && manAlong[i] - manAlong[p] >= VoiceDials.exitEarlyStretchM()
    }

    /** Google's two-mile line, in the words of the step's first line: "In 2 miles, use the right
     *  lane to take exit 4 toward Covell Boulevard". [lane]: the lanes said where it is said. */
    internal fun earlyText(m: Maneuver, lane: app.vela.core.model.LaneGuidance?, imperial: Boolean): String {
        val sign = nav().spokenSign(m.spokenInstruction())
        return nav().inThen(nav().spokenLength(VoiceDials.exitEarlyM(), imperial), if (lane != null) nav().useLanesToDo(lane.side, lane.count, sign) else sign)
    }

    /**
     * A drive's two-mile line for ramp [i], [dtn] meters ahead at [v] m/s, or null: the car is
     * within [VoiceDials.exitEarlyM] of it and no more than [EXIT_EARLY_SHARE] inside that, at
     * [VoiceDials.exitEarlyMps] or faster, the ramp is reached by a long stretch ([earlyStretch],
     * or [kept] by a route swap) and its first line ([farM] out) is more than [BAND_MERGE_S] away.
     */
    private fun earlyLine(
        ms: List<Maneuver>, manAlong: DoubleArray, i: Int, dtn: Double, v: Double, imperial: Boolean,
        lane: app.vela.core.model.LaneGuidance?, kept: Boolean, farM: Double,
    ): String? {
        if (!rampStep(ms[i]) || !VoiceDials.exitEarly()) return null
        val at = VoiceDials.exitEarlyM()
        if (dtn > at || dtn < at * EXIT_EARLY_SHARE || dtn - farM < v * BAND_MERGE_S) return null
        if (v < VoiceDials.exitEarlyMps()) return null
        if (!kept && !earlyStretch(ms, manAlong, i)) return null
        return earlyText(ms[i], lane, imperial)
    }
    /** The approach bands (0 far, 1 near) a turn [toTurnM] ahead is already inside at [v] m/s:
     *  the ones the engine counts as said when it says that turn's line there. */
    internal fun bandsWithin(toTurnM: Double, v: Double, trackRide: Boolean = false): Set<Int> =
        setOfNotNull(0.takeIf { toTurnM <= farBand(v, trackRide) }, 1.takeIf { toTurnM <= nearBand(v, trackRide) })

    /**
     * [state] on the first fix of a walk ([loc]), moved past the turns the walker already stands
     * past: a walk is planned from where the phone was before Start, often across a corner or two
     * from where the walker is by then, and the engine said the line at the turn for a corner
     * behind the walker. The fix is looked for along the first
     * [windowM] of the line and must lie within [corridorM] of it; a turn counts as passed when
     * the fix is at least [minBehindM] beyond it, so a walker standing at a corner is still told
     * to turn there. Nothing is said for the turns passed, and the step ahead is said as usual.
     * [state] as it is when no turn is passed.
     */
    internal fun passedAtStart(route: Route, state: NavState, loc: LatLng, corridorM: Double, windowM: Double, minBehindM: Double): NavState {
        val ms = route.maneuvers
        if (ms.size < 3 || route.polyline.size < 2 || state.stepIndex > 1 || state.traveledM > 0.0) return state
        val g = geomFor(route)
        val (along, off) = projectAlong(route.polyline, g.cum, loc, 0.0, windowM, anchorM = 0.0)
        if (off > corridorM) return state
        val first = state.stepIndex.coerceAtLeast(1)
        var k = first
        while (k < ms.lastIndex && g.manAlong[k] + minBehindM <= along) k++
        if (k == first) return state
        return state.copy(
            traveledM = along, stepIndex = k, distanceToNextManeuver = (g.manAlong[k] - along).coerceAtLeast(0.0),
            spoken = emptySet(), chainedStep = -1, aheadStep = -1, aheadSpoken = emptySet(),
        )
    }

    /** [state] moved forward to [alongM] on [route], for a paused drive resuming there: the steps
     *  behind are done, the one ahead is current, and the approach bands the car is already inside
     *  count as said, since the resume line says that step, and so does its two-mile line when the
     *  car is inside it or will be within [BAND_MERGE_S]. A car back on the line behind its
     *  progress keeps the progress it had. */
    internal fun resumedAt(route: Route, state: NavState, alongM: Double, speedMps: Double?): NavState {
        val last = route.maneuvers.lastIndex
        if (last < 0 || route.polyline.size < 2 || alongM <= state.traveledM) return state
        val manAlong = geomFor(route).manAlong
        var k = state.stepIndex.coerceIn(0, last)
        while (k < last && manAlong[k] <= alongM) k++
        val toNext = (manAlong[k] - alongM).coerceAtLeast(0.0)
        val pace = (speedMps ?: 0.0).coerceAtLeast(MIN_PACE_MPS)
        // A quiet step ahead says nothing: the resume line says the step after it that speaks
        // ([resumeStep]), whose bands are the ones taken as said, looked at past the quiet one.
        val j = resumeStep(route, k, ahead = -1)
        val toSaid = (manAlong[j] - alongM).coerceAtLeast(0.0)
        val said = bandsWithin(toSaid, speedMps ?: 0.0)
        // Kept as the step looked at past the quiet one, and taken up when the car reaches it,
        // with the dial off too: the resume line said it.
        return state.copy(
            traveledM = alongM, stepIndex = k, distanceToNextManeuver = toNext,
            spoken = if (j == k) said else emptySet(), chainedStep = -1,
            aheadStep = if (j != k) j else -1, aheadSpoken = if (j != k) said else emptySet(),
            offRoute = false, offRouteHits = 0, reacquireHits = 0, retryReroute = false,
            earlySaidStep = if (toSaid - VoiceDials.exitEarlyM() < pace * BAND_MERGE_S) j else state.earlySaidStep,
        )
    }

    /** The step a resumed drive names with step [k] in hand: the step looked at past it ([ahead],
     *  [NavState.aheadStep]) or the next that speaks when [k] is quiet, else [k]. */
    internal fun resumeStep(route: Route, k: Int, ahead: Int): Int {
        val ms = route.maneuvers
        if (k !in ms.indices) return k
        if (ahead > k && ahead <= ms.lastIndex) return ahead
        return if (k < ms.lastIndex && quiet(ms, k)) nextSpoken(ms, k) else k
    }

    /** The farthest apart two routes' steps may be and still be the same turn ([carrySaid]), and
     *  how far past the turn's far side their lines must still agree. */
    const val SAME_TURN_M = 30.0

    /**
     * The state a route swap starts [to] on, from [fresh]. Steps of [to] the car is already past
     * are done, said or not: a re-check asked before a corner can land after it, and a new route
     * still holding that corner within [PASSED_SLACK_M] would say its line at the turn after the
     * turn was made. And when [to]'s next spoken step is the turn [old] was on on [from],
     * within [SAME_TURN_M], of the same type and roundabout exit, with the two lines agreeing to
     * [SAME_TURN_M] past its far side (a roundabout's exit step, or [RouteHeal.FAR_SIDE_M] past its
     * entry), its approach bands and turn-now line count as said, and so do the step its lines
     * named as their "then" when that is [to]'s next step too: the new route does not say them
     * again. Its held far band ([NavState.farHeldM]) goes on with it, and so does a ramp's two-mile
     * line ([earlyLine]): said ([NavState.earlySaidStep]), or still to come when [from] reached the
     * ramp by a long enough stretch ([NavState.earlyKeptStep]). A turn that differs is said
     * in full. [car]: where the car is.
     */
    internal fun carrySaid(from: Route, old: NavState, to: Route, car: LatLng, fresh: NavState): NavState {
        val tm = to.maneuvers
        if (tm.size < 2 || to.polyline.size < 2) return fresh
        val tCum = cumulative(to.polyline)
        val tAlong = placeSteps(to, tCum)
        val (tCar, off) = projectAlong(to.polyline, tCum, car, 0.0, 1_000.0, anchorM = 0.0)
        if (off > ON_ROUTE_M) return fresh
        var ahead = 1
        while (ahead < tm.lastIndex && tAlong[ahead] < tCar) ahead++
        fun at(k: Int, base: NavState) = base.copy(stepIndex = k, traveledM = tCar, distanceToNextManeuver = (tAlong[k] - tCar).coerceAtLeast(0.0))
        val start = if (ahead > 1) at(ahead, fresh) else fresh
        val fm = from.maneuvers
        if (fm.size < 2 || from.polyline.size < 2) return start
        // A quiet step in hand: what was said is the next step's, looked at past it ([update]).
        val looked = old.aheadStep.takeIf { it > old.stepIndex && it <= fm.lastIndex }
        val i = looked ?: old.stepIndex.coerceIn(0, fm.lastIndex)
        if (fm[i].type == ManeuverType.DEPART) return start
        val said = (if (looked != null) old.aheadSpoken else old.spoken).ifEmpty { if (old.chainedStep == i) old.chainedBands else emptySet() }
        val chained = old.chainedStep.takeIf { it > i && it < fm.size }
        // The far band held on the way to this step goes on with it: a re-check in the jam
        // before an exit put it back to the car's crawl.
        val held = old.farHeldM.takeIf { old.farHeldStep == i && it > 0.0 }
        // An exit's two-mile line goes on with it, said or still to come: a route that starts at
        // the car is reached by a stretch only as long as the swap left.
        val early = old.earlySaidStep == i
        if (said.isEmpty() && chained == null && held == null && !early && !rampStep(fm[i])) return start
        val fCum = cumulative(from.polyline)
        val fAlong = placeSteps(from, fCum)
        val keepEarly = rampStep(fm[i]) && (old.earlyKeptStep == i || earlyStretch(fm, fAlong, i))
        if (said.isEmpty() && chained == null && held == null && !early && !keepEarly) return start
        val fCar = projectAlong(from.polyline, fCum, car, old.traveledM - 60.0, old.traveledM + 600.0, anchorM = old.traveledM).first
        // The step the engine takes up on [to]: the first one ahead of the car the voice speaks.
        var k = ahead
        while (k < tm.lastIndex && quiet(tm, k)) k++
        fun farSide(j: Int) = when {
            j + 1 < fm.size && ringExit(fm, j + 1) -> fAlong[j + 1]
            fm[j].type == ManeuverType.ROUNDABOUT -> fAlong[j] + RouteHeal.FAR_SIDE_M
            else -> fAlong[j]
        }
        fun same(a: Int, b: Int): Boolean {
            val x = fm[a]
            val y = tm[b]
            if (x.type != y.type || x.location.distanceTo(y.location) > SAME_TURN_M) return false
            if (x.roundaboutExit != null && y.roundaboutExit != null && x.roundaboutExit != y.roundaboutExit) return false
            val through = farSide(a) - fCar + SAME_TURN_M
            return RouteHeal.partsAheadM(from.polyline, fCum, fCar, to.polyline, tCum, tCar, through) == null
        }
        if (!same(i, k)) return start
        val next = if (chained != null && k < tm.lastIndex) nextSpoken(tm, k + 1).takeIf { same(chained, it) } else null
        return at(k, start).copy(
            spoken = said,
            chainedStep = next ?: -1,
            chainedBands = if (next != null) old.chainedBands else fresh.chainedBands,
            continuedStep = if (old.continuedStep == i) k else -1,
            farHeldM = held ?: 0.0,
            farHeldStep = if (held != null) k else -1,
            earlySaidStep = if (early) k else -1,
            earlyKeptStep = if (keepEarly) k else -1,
        )
    }

    /** The near approach band at [v] m/s: about 10 s out, at least 150 m (a track ride: [TRACK_NEAR_MIN_M]). */
    internal fun nearBand(v: Double, trackRide: Boolean = false) = maxOf(if (trackRide) TRACK_NEAR_MIN_M else 150.0, round50(v * 10.0))

    /** A drive's town turn: its near line is the last before the corner, so it comes
     *  [TOWN_NEAR_S] out, at least [TOWN_NEAR_MIN_M]. The 150 m floor of [nearBand] put it 12 s
     *  before the corner at 28 mph and 17 s at 20 mph. Google said town turns 93 to 160 m out on
     *  the Davis fixture drives. A near line with a "then" runs about 6 s, and at 8 s out it
     *  ended at the corner on a mock drive. */
    const val TOWN_NEAR_S = 9.0
    const val TOWN_NEAR_MIN_M = 60.0
    internal fun townNearBand(v: Double) = maxOf(TOWN_NEAR_MIN_M, round10(v * TOWN_NEAR_S))

    /** Step [i] takes [townNearBand]: a left or right on a drive in the full voice. */
    private fun townNear(ms: List<Maneuver>, i: Int, cornerQuiet: Boolean, trackRide: Boolean) =
        cornerQuiet && !trackRide && SpokenDetail.mode == SpokenDetail.Mode.FULL && i in ms.indices && ms[i].type in TOWN_TURN_TYPES

    /** A car's speed through a town turn, m/s: [upcomingPrompts] also places the next step's first
     *  line as if the turn before it were taken at this speed. */
    private const val TURN_PACE_MPS = 5.0

    /** The top of town speeds, m/s (54 km/h): the fastest a town turn's line is expected at. */
    private const val TOWN_PACE_MPS = 15.0

    /** A "then" past [CHAIN_M] means soon: never for a step further than this. */
    const val THEN_SOON_M = 500.0

    /** The next maneuver after [k] whose first prompt is due the moment [k] is made: within
     *  [dueM] (the far band plus what the car covers in BAND_MERGE_S) and [THEN_SOON_M], not the
     *  arrival or a roundabout; else -1. */
    internal fun dueNext(ms: List<Maneuver>, manAlong: DoubleArray, k: Int, dueM: Double): Int {
        var j = k + 1
        while (j < ms.size && quiet(ms, j)) j++
        if (j >= ms.size || ms[j].type == ManeuverType.ARRIVE || ms[j].type == ManeuverType.DEPART) return -1
        // A roundabout's entry and exit lines count exits and stay its own.
        val rings = setOf(ManeuverType.ROUNDABOUT, ManeuverType.EXIT_ROUNDABOUT)
        if (ms[k].type in rings || ms[j].type in rings) return -1
        val gap = manAlong[j] - manAlong[k]
        return if (gap <= dueM && gap <= THEN_SOON_M) j else -1
    }

    /** "left" for a left turn of any sharpness, "right" for a right one, null otherwise. */
    private fun turnLeftOf(type: ManeuverType): Boolean? = when (type) {
        ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT -> true
        ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT -> false
        else -> null
    }

    /**
     * The turns that close the way to [endM] along [route] (a stop's mark, or the end of the
     * line) and might be its way into a parking lot, for the map lookup that decides it
     * ([ParkingLotTurn]), in the order driven: each one's index among the maneuvers, its meters
     * along the line, and whether it is a left. A way into a lot usually ends with the turn off
     * the street and then a turn or two between the aisles, all of them bare, so the candidates
     * are the lefts and rights onto a road with no name and no number that run unbroken up to
     * [endM]: at most [LOT_DEST_TURNS] of them, none more than [LOT_DEST_BACK_M] before it. The
     * first whose way on enters a lot is the turn off the street.
     */
    fun lotTurnsBefore(route: Route, endM: Double): List<Triple<Int, Double, Boolean>> {
        val ms = route.maneuvers
        if (route.polyline.size < 2 || ms.size < 3) return emptyList()
        val man = geomFor(route).manAlong
        var k = (ms.lastIndex - 1 downTo 1).firstOrNull { man[it] <= endM } ?: return emptyList()
        val out = ArrayList<Triple<Int, Double, Boolean>>()
        while (k > 0 && out.size < LOT_DEST_TURNS) {
            if (endM - man[k] > LOT_DEST_BACK_M) break
            val m = ms[k]
            if (!quiet(ms, k)) {
                val left = turnLeftOf(m.type) ?: break
                if (!m.road.isNullOrBlank() || !m.ref.isNullOrBlank()) break
                out += Triple(k, man[k], left)
            }
            k--
        }
        return out.asReversed()
    }

    /** [lotTurnsBefore] the end of the line: the way into the destination's own lot. */
    fun destinationLotTurns(route: Route): List<Triple<Int, Double, Boolean>> {
        if (route.polyline.size < 2 || route.maneuvers.lastOrNull()?.type != ManeuverType.ARRIVE) return emptyList()
        return lotTurnsBefore(route, geomFor(route).cum.last())
    }

    /**
     * Which side of the road the stop at [stop] is on for a car driving [route] past its mark
     * [atM]: "left" or "right", from where its pin sits against the line's direction there (the
     * test the open router uses for the destination's own side), or null when that cannot be told
     * honestly: the pin is on the line (under [SIDE_MIN_OFF_M]), or the line bends more than
     * [SIDE_MAX_BEND_DEG] through the mark (a corner, a turn into the lot at the stop itself).
     */
    /**
     * [route] with a side on its arrival when the router left it out. Only OSRM and Valhalla put
     * one on their arrive step; the on-phone router and routes named from Google's line ended in a
     * bare arrival, so "Your destination is on the right" came on some drives and "You have
     * arrived" on others. The side is the destination pin [dest] against the line's last
     * [SIDE_SPAN_M], as [stopSide] reads a stop, and the step's words say it too. A pin on the line
     * says nothing of a side: then [addressAt], where the pin's looked-up address stands
     * (`Place.addressAt`), is read the same way, as Google reads an address's own house. A route
     * with a side, or with neither telling, comes back as it was. A route from Google's answer says
     * Google's side, or none where Google gives none ([googleArriveSide]); everything above is for
     * the other routers, offline and Google-free.
     */
    fun withArrivalSide(route: Route, dest: LatLng?, addressAt: LatLng? = null): Route {
        val last = route.maneuvers.lastOrNull() ?: return route
        if (last.type != ManeuverType.ARRIVE || route.legs.isEmpty()) return route
        googleArriveSide(route)?.let { g ->
            val side = g.ifEmpty { null }
            return if (side == last.side) route else arriveSaying(route, side)
        }
        // A destination mostly straight on past the end of the line (a store across its parking
        // lot, a house at the end of the road) is ahead, whichever side the router gave.
        // A side the router read against this very line stands unless the pin is clearly straight
        // on ([arriveAheadRouterDeg]). On Google's line the arrive step can carry the open router's
        // side, read at the end of its own line, another place in a lot.
        val aheadDeg = dest?.let { aheadAngle(route, it) }
        val ownSide = last.side != null && route.source in ROUTER_OWN_LINE
        val cone = if (ownSide) arriveAheadRouterDeg() else arriveAheadDeg()
        if (aheadDeg != null && aheadDeg < cone) return if (last.side == null) route else arriveSaying(route, null)
        val side = last.side ?: dest?.let { d ->
            val total = geomFor(route).cum.lastOrNull() ?: return route
            stopSide(route, d, total) ?: addressAt?.let { stopSide(route, it, total) }
        } ?: return route
        val said = side.takeUnless { drivewaySideContradicts(route, it) }
        if (said == last.side) return route
        return arriveSaying(route, said)
    }

    /** Google's side for [route]'s end: "left", "right", "" for none, or null when the route has no
     *  word from Google on it (another router, a reply without the leg's end block) or dial
     *  `googleArriveSide` (on) is off. */
    internal fun googleArriveSide(route: Route): String? {
        if (app.vela.core.config.CalibrationStore.latest.tune("googleArriveSide", 1.0) < 0.5) return null
        return route.googleLegSides.lastOrNull()
    }

    /** [route] with its arrive step saying [side] ("left", "right" or null), in its words too. */
    private fun arriveSaying(route: Route, side: String?): Route {
        val last = route.maneuvers.last()
        val text = app.vela.core.data.RouteGeometry.osrmPhrase("arrive", side, null, null, null, null)
        val arrive = last.copy(side = side, instruction = text, instructionNoRoad = text)
        val leg = route.legs.last()
        return route.copy(legs = route.legs.dropLast(1) + leg.copy(maneuvers = leg.maneuvers.dropLast(1) + arrive))
    }

    /**
     * How far off straight on [dest] lies past the end of [route]'s line, in degrees, when it lies
     * past the end and more than [SIDE_MIN_OFF_M] from it; null when it is beside or behind the
     * end. Straight on is the chord over the line's last [ARRIVE_DIR_M]: the chord over the last
     * 25 m, across a short stub into a driveway or a lot, put pins abeam of the end 30 to 40
     * degrees ahead. When those meters bend more than [SIDE_MAX_BEND_DEG] at their middle (a stub
     * shorter than them), there is no straight on to read: null.
     */
    internal fun aheadAngle(route: Route, dest: LatLng): Double? {
        val poly = route.polyline
        if (poly.size < 2) return null
        val cum = geomFor(route).cum
        val total = cum.last()
        val p = RouteProjection.pointAt(poly, cum, total)
        if (p.distanceTo(dest) < SIDE_MIN_OFF_M) return null
        val m = RouteProjection.pointAt(poly, cum, (total - ARRIVE_DIR_M).coerceAtLeast(0.0))
        val q = RouteProjection.pointAt(poly, cum, (total - ARRIVE_DIR_M / 2.0).coerceAtLeast(0.0))
        val kx = 111_320.0 * cos(Math.toRadians(p.lat))
        fun dx(u: LatLng, w: LatLng) = (w.lng - u.lng) * kx
        fun dy(u: LatLng, w: LatLng) = (w.lat - u.lat) * 111_320.0
        val hx = dx(m, p)
        val hy = dy(m, p)
        val len = hypot(hx, hy)
        if (len < 3.0) return null
        // A corner inside that last stretch (a stub shorter than it): no straight on to read.
        if (hypot(dx(m, q), dy(m, q)) >= 1.0 && hypot(dx(q, p), dy(q, p)) >= 1.0) {
            val bend = Math.toDegrees(kotlin.math.atan2(dx(m, q) * dy(q, p) - dy(m, q) * dx(q, p), dx(m, q) * dx(q, p) + dy(m, q) * dy(q, p)))
            if (kotlin.math.abs(bend) > SIDE_MAX_BEND_DEG) return null
        }
        val px = dx(p, dest)
        val py = dy(p, dest)
        val ahead = (px * hx + py * hy) / len
        if (ahead <= 0.0) return null
        return Math.toDegrees(kotlin.math.atan2(kotlin.math.abs(hx * py - hy * px) / len, ahead))
    }

    /** [ARRIVE_AHEAD_ROUTER_DEG], dial `arriveAheadRouterDeg`: 0 keeps every side a router gave,
     *  else up to [arriveAheadDeg]. */
    internal fun arriveAheadRouterDeg(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("arriveAheadRouterDeg", ARRIVE_AHEAD_ROUTER_DEG).takeIf { it.isFinite() }?.coerceIn(0.0, arriveAheadDeg()) ?: ARRIVE_AHEAD_ROUTER_DEG

    /** [ARRIVE_AHEAD_DEG], dial `arriveAheadDeg`: 0 turns the rule off, else up to 80. */
    internal fun arriveAheadDeg(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("arriveAheadDeg", ARRIVE_AHEAD_DEG).takeIf { it.isFinite() }?.coerceIn(0.0, 80.0) ?: ARRIVE_AHEAD_DEG

    /** The straight-line arrival waits while the line left to the arrival is more than this longer
     *  than the straight line to it: a corner still ahead (dial `arriveDetourM`). A bend of 90
     *  degrees spread over 40 m adds 4 m; a right-angle corner with 9 m on each side adds 5. */
    const val ARRIVE_DETOUR_M = 5.0
    /** ...unless the car is this far or more off the line: it has left it, into a lot or a driveway
     *  beside an end on the road (dial `arriveOffLineM`). The arrival's side uses the same 20 m. */
    const val ARRIVE_OFF_LINE_M = 20.0
    /** ...or this near the arrival in a straight line, the reach of the arrival along the line
     *  (dial `arriveNearM`): a car that cuts across a lot to an end its line goes round to. */
    const val ARRIVE_NEAR_M = 25.0

    /**
     * Whether the straight-line arrivals ([ARRIVE_PROX_M] moving, 60 m stopped) may end the drive
     * for a car [crowM] from the arrival with [alongM] of the line left to it, [offLineM] from the
     * line. They stand for a car that leaves the line to park beside an end that a router put on
     * the road. A car still on a line that turns before its end has not got there: Google's line
     * into a lot, asked as the place, turns off the street and often between the aisles, and 40 m
     * from its end in a straight line was the lot's entrance, or the street before the turn into
     * it. That car arrives [ARRIVE_NEAR_M] from the end, along the line or straight, or parked
     * ([PARK_STILL_FIXES]). Dial `arriveOnLine` (on) turns the rule off.
     */
    internal fun straightLineArrives(alongM: Double, crowM: Double, offLineM: Double): Boolean {
        val cal = app.vela.core.config.CalibrationStore.latest
        if (cal.tune("arriveOnLine", 1.0) < 0.5) return true
        val offM = cal.tune("arriveOffLineM", ARRIVE_OFF_LINE_M).takeIf { it.isFinite() }?.coerceIn(5.0, 60.0) ?: ARRIVE_OFF_LINE_M
        val detourM = cal.tune("arriveDetourM", ARRIVE_DETOUR_M).takeIf { it.isFinite() }?.coerceIn(0.0, 40.0) ?: ARRIVE_DETOUR_M
        val nearM = cal.tune("arriveNearM", ARRIVE_NEAR_M).takeIf { it.isFinite() }?.coerceIn(0.0, 40.0) ?: ARRIVE_NEAR_M
        return crowM <= nearM || offLineM >= offM || alongM - crowM <= detourM
    }

    /** The turns that can take a trip off its street into a driveway for [endsDownDriveway]. */
    private val DRIVEWAY_TURNS = setOf(
        ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.SHARP_LEFT, ManeuverType.SHARP_RIGHT,
        ManeuverType.SLIGHT_LEFT, ManeuverType.SLIGHT_RIGHT,
    )

    /**
     * True when the trip's last turn is onto a way with no name or number and the trip ends within
     * [DRIVEWAY_MAX_M] of it: a driveway or a private road. A turn worded into a parking lot is not.
     */
    internal fun endsDownDriveway(route: Route): Boolean {
        val ms = route.legs.lastOrNull()?.maneuvers ?: return false
        if (ms.size < 2 || ms.last().type != ManeuverType.ARRIVE) return false
        val turn = ms[ms.size - 2]
        if (turn.type !in DRIVEWAY_TURNS || turn.distanceMeters > DRIVEWAY_MAX_M) return false
        if (!turn.road.isNullOrBlank() || !turn.ref.isNullOrBlank()) return false
        val nav = nav()
        return turn.instruction != nav.intoLot(true) && turn.instruction != nav.intoLot(false)
    }

    /**
     * True when a trip that ends down a driveway ([endsDownDriveway]) would say a [side] against its
     * last turn: "Turn left. Then your destination will be on the right". Read from the driveway's
     * end, that side places the house against the driveway, while a driver hears it on the street
     * as the side of the street, so the arrival says no side. A side that agrees with the turn is
     * kept, and so is one inside a parking lot (a turn worded into a lot among the last
     * [LOT_DEST_TURNS] turns, within [LOT_DEST_BACK_M] of the end), where the place can stand
     * across the last aisle from the turn into it.
     */
    internal fun drivewaySideContradicts(route: Route, side: String): Boolean {
        if (!endsDownDriveway(route)) return false
        val ms = route.legs.last().maneuvers
        val turn = ms[ms.size - 2]
        val turnLeft = turn.type == ManeuverType.TURN_LEFT || turn.type == ManeuverType.SHARP_LEFT || turn.type == ManeuverType.SLIGHT_LEFT
        if ((side == "left") == turnLeft) return false
        val nav = nav()
        val lotWords = setOf(nav.intoLot(true), nav.intoLot(false))
        var back = 0.0
        for (i in ms.size - 2 downTo maxOf(0, ms.size - 1 - LOT_DEST_TURNS)) {
            back += ms[i].distanceMeters
            if (back > LOT_DEST_BACK_M) break
            if (ms[i].instruction in lotWords) return false
        }
        return true
    }

    fun stopSide(route: Route, stop: LatLng, atM: Double): String? {
        val poly = route.polyline
        if (poly.size < 2) return null
        val cum = geomFor(route).cum
        val total = cum.last()
        val p = RouteProjection.pointAt(poly, cum, atM)
        if (p.distanceTo(stop) < SIDE_MIN_OFF_M) return null
        val a = RouteProjection.pointAt(poly, cum, (atM - SIDE_SPAN_M).coerceAtLeast(0.0))
        val b = RouteProjection.pointAt(poly, cum, (atM + SIDE_SPAN_M).coerceAtMost(total))
        val kx = 111_320.0 * cos(Math.toRadians(p.lat))
        fun dx(u: LatLng, w: LatLng) = (w.lng - u.lng) * kx
        fun dy(u: LatLng, w: LatLng) = (w.lat - u.lat) * 111_320.0
        val inLen = hypot(dx(a, p), dy(a, p))
        val outLen = hypot(dx(p, b), dy(p, b))
        if (inLen < 3.0 && outLen < 3.0) return null
        if (inLen >= 3.0 && outLen >= 3.0) {
            val turn = Math.toDegrees(kotlin.math.atan2(dx(a, p) * dy(p, b) - dy(a, p) * dx(p, b), dx(a, p) * dx(p, b) + dy(a, p) * dy(p, b)))
            if (kotlin.math.abs(turn) > SIDE_MAX_BEND_DEG) return null
        }
        // The direction of travel through the mark, and the pin against it: positive is to the left.
        val cross = dx(a, b) * dy(p, stop) - dy(a, b) * dx(p, stop)
        return if (cross > 0) "left" else "right"
    }

    /** The active language's nav strings (spoken frame + distance + arrival), English by default. */
    /** The lines [update] speaks for the first [count] turns of [route] when they come up at
     *  starting speed (the approach bands are then their 400 m / 150 m floors): each turn's far and
     *  near approach prompts and its turn-now line, in the same wording [update] builds. The voice
     *  prepares them while the route preview is up, so the first prompts of a drive need no
     *  synthesis while the camera flies in. A line this misses (a real distance on a short step, a
     *  higher speed) is simply synthesized when spoken, as before. */
    fun startPrompts(route: Route, imperial: Boolean, count: Int = 2, trackRide: Boolean = false, cornerQuiet: Boolean = false): List<String> =
        upcomingPrompts(route, fromStep = 1, spoken = emptySet(), speedMps = 0.0, imperial = imperial, count = count, nearestFirst = false, trackRide = trackRide, cornerQuiet = cornerQuiet)

    /**
     * The lines [update] is about to speak, from the turn at [fromStep] on, for the voice to get
     * ready ahead of time during the drive: the first [count] spoken turns' far and near approach
     * prompts at [speedMps]'s band distances and their turn-now lines, in [update]'s own wording.
     * The CURRENT turn's lines lead, its turn-now line first: that is the one with no time to
     * spare, and it names no distance, so it always matches. Bands in [spoken] (already said for
     * the current turn) are left out. A turn said on the line before it ("then") has that line
     * prepared, and its own lines are the ones update still says. A line this misses (a real
     * distance on a short step, a speed that has moved a band) is synthesized when spoken.
     * [heldFarM] is the far band update holds for the current turn ([NavState.farHeldM]). A ramp's
     * two-mile line ([earlyLine]) is prepared while it is still to come; [earlySaidStep] is the step
     * it was said for ([NavState.earlySaidStep]).
     */
    fun upcomingPrompts(
        route: Route, fromStep: Int, spoken: Set<Int>, speedMps: Double, imperial: Boolean, count: Int = 2,
        nearestFirst: Boolean = true, trackRide: Boolean = false, toTurnM: Double = Double.NaN,
        chainedStep: Int = -1, chainedStepBands: Set<Int> = emptySet(), cornerQuiet: Boolean = false,
        heldFarM: Double = 0.0, earlySaidStep: Int = -1,
    ): List<String> {
        val ms = route.maneuvers
        val geom = geomFor(route)
        val manAlong = geom.manAlong
        val out = LinkedHashSet<String>()
        var taken = 0
        val far = farBand(speedMps, trackRide)
        val near = nearBand(speedMps, trackRide)
        val pace = speedMps.coerceAtLeast(MIN_PACE_MPS)
        val turnNowM = turnNowM(speedMps)
        val detail = SpokenDetail.mode
        fun bandsOf(k: Int): List<Double> {
            val f = minOf(if (k == fromStep) maxOf(far, heldFarM) else far, exitFarM(ms, k, cornerQuiet, trackRide))
            return if (detail == SpokenDetail.Mode.FULL && !cornerQuiet && oneApproach(ms, k, speedMps)) maxOf(near, round50(speedMps * FAST_APPROACH_S)).let { listOf(it, it) }
            else if (townNear(ms, k, cornerQuiet, trackRide)) listOf(f, townNearBand(speedMps))
            else listOf(f, near)
        }
        // A turn said as the "then" of the one before: the bands that line counts as said for it.
        // The drive's own ([NavState.chainedStep]) to begin with, then the ones predicted here.
        var chainedInto = chainedStep
        var chainedBands = chainedStepBands
        for (i in fromStep.coerceAtLeast(1) until ms.size) {
            if (taken >= count) break
            val m = ms[i]
            val said = when {
                // As update takes it: a step said as the "then" of the one before starts with
                // that line's bands as said, from the first fix that looks at it.
                i == fromStep -> if (spoken.isEmpty() && chainedInto == i) chainedBands else spoken
                i == chainedInto -> chainedBands
                else -> emptySet()
            }
            val chainedHere = i == chainedInto
            // The bands the "then" of the turn before took as said for this one.
            val chainSaid = if (chainedHere) chainedBands else emptySet()
            // How far from turn i the car is when update first looks at it: the step in hand a
            // second on from [toTurnM]; a later step just past the turn before it, which moves the
            // step on its advance distance short of that turn, a fix (about a second) later, at
            // this speed or, through a left or right turn, slowed to [TURN_PACE_MPS]. A short
            // step's first line says that distance, so both ends of the second are tried. A step
            // in hand whose lines have started: its next band, wherever the car is now.
            // From the step before that speaks: update looks past a quiet one ([update]).
            val prev = if (VoiceDials.lookPastQuiet()) { var p = i - 1; while (p > 0 && quiet(ms, p)) p--; p } else i - 1
            val legM = manAlong[i] - manAlong[prev]
            val entries = when {
                i != fromStep -> {
                    val v = if (turnLeftOf(ms[prev].type) != null) minOf(pace, TURN_PACE_MPS) else pace
                    val adv = advanceM(v)
                    // Past a quiet corner the first line waits until the car is clear of it.
                    if (cornerQuiet && !trackRide && driveQuiet(ms, prev)) listOf(legM - CORNER_CLEAR_M, legM - CORNER_CLEAR_M - v)
                    else listOf(legM + adv - v, legM + adv - 2 * v)
                }
                said.isNotEmpty() -> listOf(Double.POSITIVE_INFINITY)
                toTurnM.isNaN() -> listOf(legM)
                else -> listOf(toTurnM - 0.5 * pace, toTurnM - 1.5 * pace)
            }.map { it.coerceAtLeast(0.0) }.distinct()
            // The distance an approach line at [d] says: its band crossed, or where the car is.
            fun sayAt(d: Double, band: Double) = (if (d >= band * 0.85) band else round10(d)).coerceAtLeast(10.0)
            if (m.type == ManeuverType.ARRIVE) {
                // The destination's one approach line at the near distance and the line on
                // arriving, as update says them. A stop on the way has lines of its own.
                val arriveNear = if (detail == SpokenDetail.Mode.FULL) bandsOf(i)[1] else near
                val sayAhead = if (detail == SpokenDetail.Mode.FULL) 1 !in said else said.isEmpty()
                if (sayAhead && SpokenDetail.speaks(detail, m.type, speedMps)) for (e in entries) {
                    val d = minOf(e, arriveNear)
                    if (d > ARRIVE_RADIUS_M * 2) {
                        out += nav().inThen(spokenDistance(sayAt(d, arriveNear), imperial), nav().destinationWillBe(when (m.side) { "left" -> true; "right" -> false; else -> null }))
                    }
                }
                if (i == ms.lastIndex) out += m.side?.let { nav().destinationSide(left = it == "left") } ?: nav().arrived().trim().trimEnd(';')
                break
            }
            if (quiet(ms, i)) continue
            taken++
            // The turns update says on this one's lines (see update: TWO TURNS TOO CLOSE, FURTHER ON).
            val nextIdx = if (m.type == ManeuverType.DEPART) -1 else chainedNext(ms, manAlong, i, if (trackRide) TRACK_CHAIN_M else CHAIN_M)
            val laterIdx = if (nextIdx >= 0 || trackRide || m.type == ManeuverType.DEPART) -1 else dueNext(ms, manAlong, i, far + pace * BAND_MERGE_S)
            // Whether the step after is due at once depends on the speed at the line at the turn,
            // anywhere from a car slowed for it ([TURN_PACE_MPS]) to town speed ([TOWN_PACE_MPS])
            // or this speed if faster: both answers are prepared when they differ.
            fun dueAt(v: Double) = if (nextIdx >= 0 || trackRide || m.type == ManeuverType.DEPART) -1
                else dueNext(ms, manAlong, i, farBand(v, trackRide) + v * BAND_MERGE_S)
            val laterSlow = listOf(dueAt(TURN_PACE_MPS), dueAt(maxOf(pace, TOWN_PACE_MPS))).firstOrNull { it != laterIdx } ?: laterIdx
            fun gapTo(k: Int) = manAlong[k] - manAlong[i]
            if (detail != SpokenDetail.Mode.FULL) {
                // The one line the shorter modes say (see update); nothing else is worth preparing.
                if (said.isEmpty() && SpokenDetail.speaks(detail, m.type, speedMps)) {
                    val band = if (SpokenDetail.exitLike(m.type) || speedMps >= SpokenDetail.FAST_MPS) bandsOf(i)[0] else near
                    val line = if (SpokenDetail.exitLike(m.type)) nav().repeatShort(m.spokenInstruction())
                        else nav().repeatShort(m.instructionNoRoad ?: m.spokenInstruction())
                    for (e in entries) {
                        val d = minOf(e, band)
                        val joined = if (nextIdx >= 0) joinNext(m, ms[nextIdx], line, d + gapTo(nextIdx), detail, cornerQuiet).first else line
                        out += nav().inThen(spokenDistance(sayAt(d, band), imperial), joined)
                        if (joined != line) { chainedInto = nextIdx; chainedBands = setOf(0, 1) }
                    }
                }
                continue
            }
            val lane = spokenLanes(m, cornerQuiet)?.takeUnless {
                cornerQuiet && !trackRide && divergeBefore(geom, if (i == fromStep && !toTurnM.isNaN()) manAlong[i] - toTurnM else manAlong[i - 1], i, m.type)
            }
            // update's cornerQuiet: a town turn's near line names the turn after, and it says
            // nothing at the corner.
            val quiet = cornerQuiet && !trackRide && driveQuiet(ms, i)
            val quietNext = if (nextIdx >= 0) nextIdx else laterIdx.takeIf { it >= 0 && gapTo(it) <= quietThenM(ms, i, it) } ?: -1
            // update's arriveIdx: the destination close after this turn, said as its "then".
            val arriveNext = if (quiet && quietNext < 0 && i < ms.lastIndex) nextSpoken(ms, i + 1)
                .takeIf { ms[it].type == ManeuverType.ARRIVE && gapTo(it) <= ARRIVE_THEN_M } ?: -1 else -1
            var joinedArrive = false
            var joinedNear = false
            val full = (if (quiet) followSignsLine(m, lane) else null)
                ?: if (lane != null) nav().useLanesToDo(lane.side, lane.count, nav().spokenSign(m.spokenInstruction()))
                else nav().spokenSign(m.spokenInstruction())
            val brief = nav().repeatShort(m.spokenInstruction())
            // update's exit near line keeps its lanes on a drive.
            val nearBrief = if (quiet && lane != null && SpokenDetail.exitLike(m.type)) nav().useLanesToDo(lane.side, lane.count, brief) else brief
            val bands = bandsOf(i)
            // An approach line [d] out saying [sayM], as update's say() builds it: the step's first
            // line takes its lanes or the turn after it.
            var joinedFirst = false
            fun say(d: Double, sayM: Double, cueLine: CueLine, farSlot: Boolean, first: Boolean, instr: String): String {
                val cue = lightCue(m, d, cueLine)
                val wrapped = when {
                    quiet && cueLine == CueLine.NEAR && quietNext >= 0 -> {
                        val own = if (first && lane != null) instr else withLight(cue.takeIf { it == LightCue.AT_LIGHT || it == LightCue.AT_STOP }, instr)
                        joinNext(m, ms[quietNext], own, d + gapTo(quietNext), detail, cornerQuiet).first.also { if (it != own) joinedNear = true }
                    }
                    quiet && cueLine == CueLine.NEAR && arriveNext >= 0 -> {
                        val own = if (first && lane != null) instr else withLight(cue.takeIf { it == LightCue.AT_LIGHT || it == LightCue.AT_STOP }, instr)
                        nav().thenAfter(own, nav().destinationWillBe(when (ms[arriveNext].side) { "left" -> true; "right" -> false; else -> null }))
                            .also { if (it != own) joinedArrive = true }
                    }
                    first && lane != null -> instr
                    first && nextIdx >= 0 && !(quiet && cueLine != CueLine.NEAR) -> {
                        val own = withLight(cue.takeIf { it == LightCue.AT_LIGHT || it == LightCue.AT_STOP }, instr)
                        joinNext(m, ms[nextIdx], own, d + gapTo(nextIdx), detail, cornerQuiet).first.also { if (it != own) joinedFirst = true }
                    }
                    else -> withLight(cue.takeIf { it != LightCue.NEXT_STOP && !standsInForDistance(it) }, instr)
                }
                val nextStop = cue == LightCue.NEXT_STOP && !(first && (lane != null || (nextIdx >= 0 && !(quiet && cueLine != CueLine.NEAR)))) &&
                    !(quiet && cueLine == CueLine.NEAR && (quietNext >= 0 || arriveNext >= 0))
                return when {
                    nextStop -> withLight(LightCue.NEXT_STOP, instr)
                    standsInForDistance(cue) && !(first && nextIdx >= 0 && !(quiet && cueLine != CueLine.NEAR)) -> withLight(cue, instr)
                    quiet && cueLine == CueLine.NEAR &&
                        !(farSlot && mergedNeedsDistance(cue, first && lane != null, quietNext >= 0 || arriveNext >= 0)) -> wrapped
                    else -> nav().inThen(spokenDistance(sayM, imperial), wrapped)
                }
            }
            // Update's approach lines replayed from the car's first look at the step ([entries])
            // down to the turn: a line where a band is first due, at the real distance when the car
            // is already well inside it, and the bands the line counts as said.
            val lines = ArrayList<String>()
            // The "Continue on ..." line just past a fork onto a highway, as update says it there.
            if (cornerQuiet && !trackRide && i > 0) {
                var p = i - 1
                while (p > 0 && quiet(ms, p)) p--
                if (p >= 1) continueAfter(ms, manAlong, i, manAlong[p] + CORNER_CLEAR_M, speedMps, imperial, far)?.let { lines += it }
            }
            // A ramp's two-mile line, with the lanes said where it is said, while it is still to come.
            val earlyAt = VoiceDials.exitEarlyM()
            if (cornerQuiet && !trackRide && rampStep(m) && VoiceDials.exitEarly() && earlySaidStep != i && said.isEmpty() &&
                (i != fromStep || toTurnM.isNaN() || toTurnM >= earlyAt * EXIT_EARLY_SHARE) && earlyStretch(ms, manAlong, i)
            ) {
                val earlyLane = spokenLanes(m, true)?.takeUnless { divergeBefore(geom, manAlong[i] - earlyAt, i, m.type) }
                lines += earlyText(m, earlyLane, imperial)
            }
            var nearAlways = true // the near band said before the turn, wherever the car came in
            var saidSome = false
            var saidNone = false
            for (e in entries) {
                val sp = said.toMutableSet()
                fun at(d: Double) {
                    val due = bands.withIndex().filter { (slot, b) -> d <= b && slot !in sp && (m.type != ManeuverType.MERGE || slot == 1) }
                    if (due.isEmpty()) return
                    if (due.last().index == 0 && farNearHold(ms, i, cornerQuiet, trackRide, d, bands, speedMps)) return
                    val first = sp.isEmpty()
                    sp += due.map { it.index }
                    val sayM = sayAt(d, due.last().value)
                    val nearLine = due.last().index == 1 || bands[1] < sayM && (sayM - bands[1]) / pace < BAND_MERGE_S
                    val cueLine = if (nearLine) CueLine.NEAR else CueLine.FAR
                    val mergeOn = if (cornerQuiet && !trackRide && m.type == ManeuverType.MERGE) mergeContinue(ms, manAlong, i, speedMps, imperial, far) else null
                    val farSlot = due.last().index == 0
                    var line = mergeOn ?: say(d, sayM, cueLine, farSlot, first, if (first) full else nearBrief)
                    // Still playing at the line at the turn: the short form, as update cuts it.
                    if (mergeOn == null && first && (d - turnNowM) / pace < speechSeconds(line)) {
                        line = say(d, sayM, cueLine, farSlot, true, if (lane != null) nav().useLanesToDo(lane.side, lane.count, brief) else brief)
                    }
                    lines += line
                    sp += bands.withIndex().filter { (slot, b) -> slot !in sp && b < sayM && (sayM - b) / pace < BAND_MERGE_S }.map { it.index }
                }
                if (e.isFinite()) at(e)
                bands.distinct().sortedDescending().forEach { b -> if (b < e) at(b) }
                if (1 !in sp) nearAlways = false
                if (sp.isEmpty()) saidNone = true else saidSome = true
            }
            if (joinedArrive) { chainedInto = arriveNext; chainedBands = setOf(0, 1) }
            if (joinedFirst) { chainedInto = nextIdx; chainedBands = if (cornerQuiet && !trackRide && thenDropsRoad(ms[nextIdx])) setOf(0) else setOf(0, 1) }
            if (joinedNear) {
                chainedInto = quietNext
                chainedBands = if (quietNext == nextIdx) setOf(0)
                    else bandsOf(quietNext).withIndex().filter { (_, d) -> (gapTo(quietNext) - d) / pace < BAND_MERGE_S }.map { it.index }.toSet() - 1
            }
            // Its near line said wherever the car came in, a quiet town turn says nothing more.
            if (quiet && nearAlways) {
                out += (if (i == fromStep && nearestFirst) lines.reversed() else lines).distinct()
                continue
            }
            // The line at the turn repeats short once an approach line said the whole instruction.
            val nows = listOfNotNull(
                short(m, m.spokenInstruction()).takeIf { saidSome },
                nav().spokenSign(m.spokenInstruction()).takeIf { saidNone },
            ).map { withLight(lightCue(m, 0.0, CueLine.NOW), it) }.distinct()
            val idxs = if (nextIdx >= 0) listOf(nextIdx) else listOf(laterIdx, laterSlow)
                .map { k -> if (quiet && k >= 0 && gapTo(k) > quietThenM(ms, i, k)) -1 else k }.distinct()
            val ringSaid = m.type == ManeuverType.ROUNDABOUT && nearAlways && 1 !in chainSaid && idxs.all { it < 0 }
            val mergeSaid = m.type == ManeuverType.MERGE && nearAlways && idxs.all { it < 0 }
            if (TURN_NOW_SLOT !in said && TURN_NOW_SAID_SLOT !in said && !ringSaid && !mergeSaid) {
                var alwaysChained = true
                for (k in idxs) {
                    if (k < 0) { lines += nows; alwaysChained = false; continue }
                    // Whether the pair fits depends on where the fix lands, up to a fix's travel
                    // inside the turn-now point: both ends are prepared when they differ.
                    val gap = gapTo(k)
                    val joins = nows.flatMap { now ->
                        listOf(turnNowM, (turnNowM - pace).coerceAtLeast(0.0)).map { dtn ->
                            dtn to joinAtTurn(m, ms[k], now, dtn + gap, dtn + gap - turnNowM, speedMps, detail, true, cornerQuiet)
                        }
                    }
                    joins.forEach { (_, j) -> lines += j.line }
                    if (joins.none { it.second.chained }) { alwaysChained = false; continue }
                    // The step after counts its lines as said only when every form here names it.
                    if (!alwaysChained) continue
                    chainedInto = k
                    val repeats = joins.all { (dtn, j) -> j.atTurn && chainRepeatsSoon(ms, manAlong, i, k, dtn, turnNowM, speedMps, j.thenSaid) }
                    chainedBands = if (cornerQuiet && !trackRide && (driveQuiet(ms, k) || thenDropsRoad(ms[k]))) {
                        if (k == nextIdx) setOf(0) else bandsOf(k).withIndex().filter { (_, d) -> (gap - d) / pace < BAND_MERGE_S }.map { it.index }.toSet() - 1
                    } else (
                        if (k == nextIdx || ms[k].type == ManeuverType.MERGE) setOf(0, 1)
                        else bandsOf(k).withIndex().filter { (_, d) -> (gap - d) / pace < BAND_MERGE_S }.map { it.index }.toSet()
                    ) + (if (repeats) setOf(TURN_NOW_SAID_SLOT) else emptySet())
                }
                if (!alwaysChained && chainedInto in idxs) chainedInto = -1
            }
            // The turn in hand: nearest line first. A later turn: in the order it will be spoken.
            out += (if (i == fromStep && nearestFirst) lines.reversed() else lines).distinct()
        }
        return out.toList()
    }

    /** The landmark cue a line gets ([lightCue]). */
    internal enum class LightCue { GO_PAST, AT_LIGHT, AT_STOP, NEXT_STOP, NEXT_LIGHT, PAST_THEN_NEXT }

    /** A far line's light cue that is said in place of the distance. */
    private fun standsInForDistance(cue: LightCue?) = cue == LightCue.NEXT_LIGHT || cue == LightCue.PAST_THEN_NEXT

    /** Which of a step's lines a cue is asked for: an approach line said before the near one, the
     *  near approach line, the line at the turn, or the "then" of the line before. */
    internal enum class CueLine { FAR, NEAR, NOW, THEN }

    /**
     * The traffic-light or stop-sign cue for [line] of turn [m], spoken [dtn] meters short of it
     * (SPEC 4.6, Guidance). A light counts as ahead when the car has at least
     * [LIGHT_AHEAD_MIN_M] to go to it, so one already passed, or the one the car is at, never
     * counts. Nothing on a line further out than [LIGHT_SPEAK_MAX_M], as far back as lights and
     * signs are marked.
     * - A turn at a light of its own (`Maneuver.lightAtTurn`): [LightCue.AT_LIGHT], "At the light,
     *   turn left", on the near line, the line at the turn and a "then". On a far line
     *   [LightCue.NEXT_LIGHT] with no light first, and [LightCue.PAST_THEN_NEXT], "Go past this
     *   light. Then, at the next one, turn left", with exactly one, at most
     *   [PAST_THEN_NEXT_MAX_M] ahead of the car.
     * - A turn at a stop sign (`Maneuver.stopAtTurn`): [LightCue.AT_STOP] on those same lines, and
     *   on a far line [LightCue.NEXT_STOP], "At the next stop sign, turn left", when no other stop
     *   sign comes first.
     * - Otherwise, exactly one light between the car and the turn, at most [GO_PAST_MAX_M] before
     *   the turn: [LightCue.GO_PAST], "Go past this light, then turn left", on the near line.
     * A language without a phrase gets no cue of that kind; one with no "at the light" says "go
     * past" where it can.
     */
    internal fun lightCue(m: Maneuver, dtn: Double, line: CueLine): LightCue? {
        if (m.lightsBeforeM.isEmpty() && !m.lightAtTurn && m.stopsBeforeM.isEmpty() && !m.stopAtTurn) return null
        if (dtn > LIGHT_SPEAK_MAX_M) return null
        val n = nav()
        if (m.lightAtTurn && n.atLight("") != null) {
            if (line != CueLine.FAR) return LightCue.AT_LIGHT
            // Google's far line for a turn at the next light: "At the next light, use the right
            // two lanes to turn right". Not with a light before it: the distance then.
            // With one light first, close ahead: "Go past this light. Then, at the next one, turn
            // right", as Google says it. More lights, or one further off: the distance.
            val first = m.lightsBeforeM.filter { it <= dtn - LIGHT_AHEAD_MIN_M }
            return when {
                first.isEmpty() -> if (n.atNextLight("") != null) LightCue.NEXT_LIGHT else null
                first.size == 1 && dtn - first[0] <= PAST_THEN_NEXT_MAX_M && n.pastThenNextLight("") != null -> LightCue.PAST_THEN_NEXT
                else -> null
            }
        }
        if (m.stopAtTurn && !m.lightAtTurn) {
            if (line != CueLine.FAR) return if (n.atStop("") != null) LightCue.AT_STOP else null
            val stopFirst = m.stopsBeforeM.any { it <= dtn - LIGHT_AHEAD_MIN_M }
            return if (!stopFirst && n.atNextStop("") != null) LightCue.NEXT_STOP else null
        }
        if (line != CueLine.NEAR) return null
        val ahead = m.lightsBeforeM.filter { it <= dtn - LIGHT_AHEAD_MIN_M }
        return if (ahead.size == 1 && ahead[0] <= GO_PAST_MAX_M && n.passLights(1).isNotBlank()) LightCue.GO_PAST else null
    }

    /** [text] with [cue]'s words in front ([lightCue]). */
    internal fun withLight(cue: LightCue?, text: String): String = when (cue) {
        LightCue.GO_PAST -> nav().lightThen(nav().passLights(1), text)
        LightCue.AT_LIGHT -> nav().atLight(text) ?: text
        LightCue.AT_STOP -> nav().atStop(text) ?: text
        LightCue.NEXT_STOP -> nav().atNextStop(text) ?: text
        LightCue.NEXT_LIGHT -> nav().atNextLight(text) ?: text
        LightCue.PAST_THEN_NEXT -> nav().pastThenNextLight(text) ?: text
        null -> text
    }

    /** [text] with the cue [line] of [m] gets [dtn] meters short of it. */
    internal fun lightLead(m: Maneuver, dtn: Double, text: String, line: CueLine = CueLine.NEAR): String = withLight(lightCue(m, dtn, line), text)

    /** A light counts as ahead when the car has at least this far to go to it. */
    private const val LIGHT_AHEAD_MIN_M = 20.0
    /** "Go past this light" only for a light this close before the turn. */
    const val GO_PAST_MAX_M = 200.0
    /** A far line says "Go past this light. Then, at the next one" when that one light is at most
     *  this far ahead of the car; Google said it with the light about 150 m ahead. */
    const val PAST_THEN_NEXT_MAX_M = 400.0
    /** No light cue on a line spoken further out than this, how far back lights are marked
     *  (`RouteGeometry.LIGHT_APPROACH_M`). */
    const val LIGHT_SPEAK_MAX_M = 800.0

    private fun nav() = app.vela.core.i18n.NavStringsRegistry.current()

    /** Ramps, forks and keeps: their short lines keep the first route number on the sign. */
    private val SIGN_STEPS = setOf(
        ManeuverType.RAMP_LEFT, ManeuverType.RAMP_RIGHT, ManeuverType.FORK_LEFT, ManeuverType.FORK_RIGHT,
        ManeuverType.KEEP_LEFT, ManeuverType.KEEP_RIGHT,
    )

    /** The short form of [text], step [m]'s instruction, for its line at the turn and for a "then"
     *  that names it: a ramp, fork or keep keeps the route it heads for ("Keep slight right toward
     *  US 50 East"), so the voice names the road the banner shows at the moment it matters; anything
     *  else drops its sign ([NavStrings.repeatShort]). The approach repeats stay without it. */
    private fun short(m: Maneuver, text: String): String =
        if (m.type in SIGN_STEPS) nav().repeatWithRoute(text) else nav().repeatShort(text)

    /** [part], step [next]'s words in a "then", with the lanes it needs in front: "then use the left
     *  lane to keep slight left". A chained step's own approach lines, which would say them, are
     *  taken as said. */
    private fun withLanes(next: Maneuver, part: String, drive: Boolean = false): String =
        spokenLanes(next, drive)?.let { nav().useLanesToDo(it.side, it.count, part) } ?: part

    /** The lanes [m]'s lines say ([app.vela.core.model.laneGuidance]). On a drive ([drive]) a
     *  turn made from the one lane at its own edge says none, as Google's does: "turn right onto
     *  Howe Avenue", not "use the right lane to". So does a fork or keep that more than half the
     *  lanes take: Google said none at a fork 4 of 6 lanes took. Exits, other forks, and two
     *  lanes or more at a turn, keep theirs. */
    internal fun spokenLanes(m: Maneuver, drive: Boolean): app.vela.core.model.LaneGuidance? {
        val g = app.vela.core.model.laneGuidance(m.lanes) ?: return null
        if (drive && m.type in FORK_TYPES && g.count * 2 > m.lanes.size) return null
        if (!drive || m.type !in TOWN_TURN_TYPES || g.count != 1) return g
        val ownEdge = when (g.side) {
            app.vela.core.model.LaneSide.RIGHT -> m.type.name.endsWith("RIGHT")
            app.vela.core.model.LaneSide.LEFT -> m.type.name.endsWith("LEFT")
            else -> false
        }
        return if (ownEdge) null else g
    }

    /** [short] for step [next] as the "then" of [cur]'s line, without a route [cur] already named:
     *  "Keep slight left toward I 80 West, then keep slight left", not the route twice. */
    private fun thenShort(cur: Maneuver, next: Maneuver, text: String): String {
        fun route(m: Maneuver) = nav().signParts(m.spokenInstruction()).firstNotNullOfOrNull { routeKey(it) }
        val r = route(next)
        return if (r != null && r == route(cur)) nav().repeatShort(text) else short(next, text)
    }

    /**
     * [line], turn [cur]'s words, with turn [next] after it as a "then", [nextDtn] meters short of
     * [next], and the words the "then" gave [next] without its lanes or cue, which
     * [chainRepeatsSoon] compares with [next]'s own line at its turn. In the shorter settings
     * [next] loses its street name too, as its own line would. "then at the light, turn left" is
     * the full voice's only, and not with lanes to say. The joined line is [line] unchanged when
     * the language has no "then".
     */
    private fun joinNext(cur: Maneuver, next: Maneuver, line: String, nextDtn: Double, detail: SpokenDetail.Mode, separate: Boolean = false): Pair<String, String> {
        val nextText = if (detail == SpokenDetail.Mode.FULL || SpokenDetail.exitLike(next.type)) next.spokenInstruction()
        else next.instructionNoRoad ?: next.spokenInstruction()
        val plain = if (separate && thenDropsRoad(next)) next.instructionNoRoad!! else thenShort(cur, next, nextText)
        val cued = if (detail == SpokenDetail.Mode.FULL && spokenLanes(next, separate) == null)
            withLight(lightCue(next, nextDtn, CueLine.THEN), plain) else plain
        return thenJoin(line, withLanes(next, cued, separate), separate) to plain
    }

    /** [line] and the "then" [next]: Google's own sentence after it on a drive ([separate],
     *  [NavStrings.thenAfter]), else one sentence ([NavStrings.thenNext]). */
    private fun thenJoin(line: String, next: String, separate: Boolean): String =
        if (separate) nav().thenAfter(line, next) else nav().thenNext(line, next)

    /** A drive's "then" says turn [m] without its street, as Google's does: its own near line
     *  names it ([update] then keeps that line due). */
    internal fun thenDropsRoad(m: Maneuver): Boolean =
        m.type in THEN_BARE_TYPES && !m.instructionNoRoad.isNullOrBlank() && (!m.road.isNullOrBlank() || !m.ref.isNullOrBlank())

    private val THEN_BARE_TYPES = TOWN_TURN_TYPES + ManeuverType.UTURN

    /** What [joinAtTurn] said: the [line], whether it named the next turn ([chained]), the words it
     *  gave that turn ([thenSaid]), and whether they were said in full at the turn ([atTurn]). */
    private class TurnJoin(val line: String, val chained: Boolean, val thenSaid: String?, val atTurn: Boolean)

    /**
     * Turn [cur]'s line at the turn ([plain]) with turn [next] on it, [nextDtn] meters short of
     * [next] and [toNextNow] meters before [next]'s own line at its turn, at [v] m/s. [next] says
     * that line interrupting, so the pair has to be over by then: when the whole pair will not fit,
     * [cur] drops its street name ([bareOk] when it may), then [next] does, keeping its light or
     * stop sign while that fits ("Turn right, then at the light, turn left onto West Covell
     * Boulevard"). The shortest form is said even when it will not quite fit, since it still says
     * what comes next. A [cur] with no form without its street is said alone.
     */
    private fun joinAtTurn(
        cur: Maneuver, next: Maneuver, plain: String, nextDtn: Double, toNextNow: Double, v: Double,
        detail: SpokenDetail.Mode, bareOk: Boolean, separate: Boolean = false,
    ): TurnJoin {
        val (full, fullThen) = joinNext(cur, next, plain, nextDtn, detail, separate)
        if (full == plain) return TurnJoin(plain, false, null, false)
        val pace = v.coerceAtLeast(MIN_PACE_MPS)
        fun fits(line: String) = toNextNow / pace >= speechSeconds(line)
        if (fits(full)) return TurnJoin(full, true, fullThen, true)
        val bare = cur.instructionNoRoad?.takeIf { bareOk } ?: return TurnJoin(plain, true, fullThen, false)
        val nextNamed = if (separate && thenDropsRoad(next)) next.instructionNoRoad!! else thenShort(cur, next, next.spokenInstruction())
        // An exit keeps its sign: "take exit 12" without it says too little.
        val nextBare = if (SpokenDetail.exitLike(next.type)) nextNamed else nav().repeatShort(next.instructionNoRoad ?: next.spokenInstruction())
        if (detail == SpokenDetail.Mode.FULL && spokenLanes(next, separate) == null) {
            val cued = withLight(lightCue(next, nextDtn, CueLine.THEN), nextNamed)
            if (cued != nextNamed) {
                val withCue = thenJoin(bare, cued, separate)
                if (fits(withCue)) return TurnJoin(withCue, true, nextNamed, true)
            }
        }
        val named = thenJoin(bare, withLanes(next, nextNamed, separate), separate)
        if (fits(named)) return TurnJoin(named, true, nextNamed, true)
        return TurnJoin(thenJoin(bare, withLanes(next, nextBare, separate), separate), true, nextBare, true)
    }

    /** A distance phrased for SPEECH, honoring the imperial/metric preference — now localized via the
     *  active [NavStrings] (English is byte-identical to the old inline logic). */
    private fun spokenDistance(meters: Double, imperial: Boolean): String = nav().spokenDistance(meters, imperial)

    private fun avgSpeed(route: Route): Double {
        val dur = route.durationInTrafficSeconds ?: route.durationSeconds
        return if (dur > 0) (route.distanceMeters / dur).coerceAtLeast(1.0) else 13.4
    }

    /** For each intermediate [stops] waypoint, the meters-along-[route] of its nearest point on the route
     *  line — the "you're passing this stop" mark that drives the per-stop arrival cue — or null when the
     *  stop sits farther than [STOP_ON_ROUTE_M] from the line (not really on this route). Marks are
     *  NON-DECREASING: each stop is projected only onto the route AFTER the previous stop's mark, so an
     *  out-and-back route that passes a later stop's location on the way to an earlier one can't hand the
     *  later stop its first (wrong) pass and fire its cue early. Pure + testable. */
    fun stopMarks(route: Route, stops: List<LatLng>, byLeg: Boolean = stopMarksByLeg()): List<Double?> {
        if (stops.isEmpty() || route.polyline.size < 2) return stops.map { null }
        val cum = cumulative(route.polyline)
        val total = cum.lastOrNull() ?: 0.0
        var from = 0.0
        // A route with one leg time per leg ([Route.legTimes]: Google's answer through the stops, the
        // on-device chain) says about where each stop is: the stop is the point nearest its pin
        // within [STOP_LEG_WINDOW_M] of the end of its leg, when that is not the window's edge. On a divided road with the pin across
        // it, the nearest pass of the whole line was the far side, after the route had turned
        // round past the stop, and the stop was said after the U-turn.
        // A route cut at its stops (one RouteLeg per leg, `StopLegs`) says exactly where each stop
        // is: the end of its leg, where the router's own line arrives at it. The point nearest the
        // pin can be a later pass round the corner, and the stop was then said after the turn the
        // next leg starts with.
        val cut = route.legs.takeIf { byLeg && it.size == stops.size + 1 }
        val cutSum = cut?.sumOf { it.distanceMeters } ?: 0.0
        if (cut != null && cutSum > 0.0) {
            var at = 0.0
            val marks = cut.dropLast(1).map { leg -> at += leg.distanceMeters * total / cutSum; at }
            if (stops.indices.all { i -> RouteProjection.pointAt(route.polyline, cum, marks[i]).distanceTo(stops[i]) <= app.vela.core.data.RouteGeometry.STOP_ON_LINE_M }) {
                return marks
            }
        }
        val legs = route.legTimes.takeIf { byLeg && it.size == stops.size + 1 }
        val legSum = legs?.sumOf { it.distanceMeters } ?: 0.0
        val scale = if (legSum > 0.0) total / legSum else 0.0
        val window = maxOf(STOP_LEG_WINDOW_M, total * STOP_LEG_WINDOW_SHARE)
        var legEnd = 0.0
        return stops.mapIndexed { i, s ->
            // Nudge the window start past the previous mark: a segment ENDING exactly at `from` still
            // "overlaps" the window, and its projection (before `from`) would win projectAlong's
            // strictly-less tie against the true later pass. Clamp the result for the same reason —
            // ordering is what the cue logic needs; a meter of positional slack is irrelevant at
            // STOP_ARRIVE tolerances.
            var mark: Double? = null
            if (legs != null && scale > 0.0) {
                legEnd += legs[i].distanceMeters * scale
                val lo = maxOf(from + 0.5, legEnd - window)
                val hi = minOf(total, legEnd + window)
                if (hi > lo) {
                    val (m, d) = projectAlong(route.polyline, cum, s, lo, hi)
                    // At the window's edge the nearest point lies outside it: the legs do not say.
                    if (d <= STOP_ON_ROUTE_M && m > lo + 1.0 && m < hi - 1.0) mark = m
                }
            }
            if (mark == null) {
                val (m, d) = projectAlong(route.polyline, cum, s, from + 0.5, total)
                if (d <= STOP_ON_ROUTE_M) mark = m
            }
            mark?.let { from = it.coerceAtLeast(from); from }
        }
    }

    /** Where a stop's leg ends ([stopMarks]), its mark is looked for this far either side, or this
     *  share of the line when that is more. */
    const val STOP_LEG_WINDOW_M = 400.0
    const val STOP_LEG_WINDOW_SHARE = 0.03

    /** Switch `stopMarksByLeg`, on: a stop's mark is the end of its own leg on a route cut at its
     *  stops, and is found near the end of its leg when the route has one leg time per leg
     *  ([stopMarks]); off, the nearest pass of the whole line. */
    fun stopMarksByLeg(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("stopMarksByLeg", 1.0) >= 0.5

    /**
     * [marks] ([stopMarks]) with a place on [route] for each stop that has no mark, for the drive
     * bar's figures only ([NavSession.nextStop]); the cues and the counting of stops keep [marks].
     * A pin farther than [STOP_ON_ROUTE_M] from the line (the middle of a mall or a park) gets no
     * mark, though the router was asked through it and its line goes there. With one leg per stop
     * the place is the end of the stop's leg, where the router's line arrives at it: the line cut
     * at the stops ([Route.legs], `StopLegs`), else the router's leg lengths ([Route.legTimes])
     * stretched onto the line, as [legEndingAt] reads them. Without, it is the point of the line
     * nearest the pin past the mark before, when that is within `RouteGeometry.STOP_ON_LINE_M`
     * (250 m), the distance at which a router's line counts as passing a stop
     * (`RouteGeometry.stopsOnLine`). Farther, the route may not go to the stop at all (a reroute
     * that could not fit the stops) and it stays without a place. Each place lies between the
     * marks either side of it.
     */
    fun stopFigureMarks(route: Route, stops: List<LatLng>, marks: List<Double?>): List<Double?> {
        if (marks.size != stops.size || marks.none { it == null } || route.polyline.size < 2) return marks
        figureCache?.let { if (it.route === route && it.marks === marks && it.stops == stops) return it.out }
        val cum = geomFor(route).cum
        val total = cum.last()
        val n = stops.size
        val lengths = route.legs.takeIf { it.size == n + 1 }?.map { it.distanceMeters }?.takeIf { it.sum() > 0.0 }
            ?: route.legTimes.takeIf { it.size == n + 1 }?.map { it.distanceMeters }?.takeIf { it.sum() > 0.0 }
        val ends = lengths?.let { ls ->
            val k = total / ls.sum()
            var at = 0.0
            DoubleArray(n) { i -> at += ls[i] * k; at }
        }
        val out = marks.toMutableList()
        var before = 0.0
        for (i in 0 until n) {
            val m = marks[i]
            if (m != null) { before = maxOf(before, m); continue }
            val after = maxOf(before, (i + 1 until n).firstNotNullOfOrNull { marks[it] } ?: total)
            val place = if (ends != null) ends[i] else {
                val (along, off) = projectAlong(route.polyline, cum, stops[i], before + 0.5, after)
                along.takeIf { off <= app.vela.core.data.RouteGeometry.STOP_ON_LINE_M }
            }
            if (place != null) {
                out[i] = place.coerceIn(before, after)
                before = out[i]!!
            }
        }
        return out.also { figureCache = FigureMarks(route, marks, stops, it) }
    }

    private class FigureMarks(val route: Route, val marks: List<Double?>, val stops: List<LatLng>, val out: List<Double?>)
    @Volatile private var figureCache: FigureMarks? = null

    /** Switch `stopBarUnmarked`, on: the drive bar gives a stop with no mark its figures from
     *  [stopFigureMarks]; off, such a stop leaves the bar on the whole trip. */
    fun stopBarUnmarked(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("stopBarUnmarked", 1.0) >= 0.5

    /** How many of the stops the drive has passed at [traveledM], counting on from [from] ([marks]
     *  from [stopMarks], [tolM] the arrival tolerance). A stop with no mark is not on this route: it
     *  counts as passed only once a LATER stop with a mark is passed, so it never blocks the cues
     *  after it, and a list with no marks at all (a stops edit or a reroute that could not fit the
     *  stops, before the next route lands) keeps every stop instead of dropping them all. */
    fun stopsPassed(marks: List<Double?>, count: Int, from: Int, traveledM: Double, tolM: Double): Int {
        var i = from
        while (i < count) {
            val mark = marks.getOrNull(i) ?: (i + 1 until count).firstNotNullOfOrNull { marks.getOrNull(it) } ?: break
            if (traveledM >= mark - tolM) i++ else break
        }
        return i
    }

    /** Whether progress JUMPED past the next stop instead of driving to it: from [prevM] to [nowM]
     *  in one fix, more than [jumpM], with the next stop's mark (a later stop's when it has none)
     *  inside the jump. The engine adopts a far re-acquire at once when the car sits right on a
     *  later stretch of the route (a driver who kept going after a stops edit, on the road the
     *  route uses to come back), and every stop in between then counted as reached and was
     *  announced without ever being visited. */
    fun stopSkipped(marks: List<Double?>, count: Int, from: Int, prevM: Double, nowM: Double, tolM: Double, jumpM: Double): Boolean {
        if (nowM - prevM <= jumpM || from >= count) return false
        val mark = marks.getOrNull(from) ?: (from + 1 until count).firstNotNullOfOrNull { marks.getOrNull(it) } ?: return false
        return mark > prevM + tolM && mark <= nowM + tolM
    }

    /** Whether every stop the jump from [prevM] to [nowM] went past is a silent one ([silent] by
     *  stop index): a via a saved route or a camera detour was built through. The driver took
     *  another way round that stretch and is back on the route, so nothing is owed to it. A jump
     *  that also passed a stop the driver asked for is still a skip. */
    fun onlySilentSkipped(marks: List<Double?>, silent: List<Boolean>, from: Int, prevM: Double, nowM: Double, tolM: Double): Boolean {
        val jumped = (from until silent.size).filter { i -> marks.getOrNull(i)?.let { it > prevM + tolM && it <= nowM + tolM } == true }
        return jumped.isNotEmpty() && jumped.all { silent[it] }
    }

    /** The per-route geometry every [update] needs: cumulative meters at each vertex, and each
     *  maneuver's along-route mark. Both depend on the ROUTE alone, yet were rebuilt on every fix:
     *  a full-polyline pass plus a windowed projection of EVERY maneuver over the remaining line,
     *  once a second on the main thread, ~19 ms on a long route (measured 2026-09-03: over a
     *  frame budget by itself, so the puck dropped a frame per fix even with the banner fixed).
     *  One slot keyed by route identity: nav follows a single route and a reroute is a new object. */
    private class RouteGeom(
        val route: Route, val cum: DoubleArray, val manAlong: DoubleArray,
        /** The freeway ones of [Route.diverges] on the line: meters along it and side, in order. */
        val divergeAlong: DoubleArray = DoubleArray(0), val divergeLeft: BooleanArray = BooleanArray(0),
    )
    @Volatile private var geomCache: RouteGeom? = null

    /** Works out [route]'s measures ahead of the first fix, off the main thread. */
    fun prepare(route: Route) { geomFor(route) }

    /**
     * The drive's place [state] on [from], told in the steps of [to], another list for the same line: progress stays, the coming turn is found again by
     * where it is, and what was said about it counts as said. A turn already made (the last one passed on [from]) is not announced again.
     */
    fun carry(state: NavState, from: Route, to: Route): NavState {
        if (to.maneuvers.isEmpty()) return state
        val old = geomFor(from).manAlong
        val geom = geomFor(to)
        val at = geom.manAlong
        val last = to.maneuvers.lastIndex
        val target = old.getOrNull(state.stepIndex)
        var k = 0
        if (state.stepIndex > 0) {
            val done = from.maneuvers.getOrNull(state.stepIndex - 1)
            val doneAt = old.getOrNull(state.stepIndex - 1)
            val made = if (done == null || doneAt == null || done.type == ManeuverType.DEPART) -1 else
                at.indices.filter { kotlin.math.abs(at[it] - doneAt) <= CARRY_SAME_M && side(to.maneuvers[it].type) == side(done.type) }.minByOrNull { kotlin.math.abs(at[it] - doneAt) } ?: -1
            k = (made + 1..last).firstOrNull { at[it] >= state.traveledM - CARRY_BEHIND_M && to.maneuvers[it].type != ManeuverType.DEPART } ?: last
        }
        val total = geom.cum.lastOrNull() ?: 0.0
        val left = (total - state.traveledM).coerceAtLeast(0.0)
        val dtn = if (to.maneuvers[k].type == ManeuverType.ARRIVE) left else (at[k] - state.traveledM).coerceAtLeast(0.0)
        val same = target != null && kotlin.math.abs(at[k] - target) <= CARRY_SAME_M
        // What is kept by step number follows the turn to its new number; anything about another step is forgotten.
        fun moved(i: Int) = if (same && i == state.stepIndex) k else -1
        return state.copy(
            stepIndex = k,
            distanceToNextManeuver = if (state.stepIndex == 0) to.maneuvers[0].distanceMeters else dtn,
            remainingDistance = left,
            remainingDuration = if (state.traveledM <= 0.0) to.durationInTrafficSeconds ?: to.durationSeconds
                else remainingDuration(to, to.maneuvers, k, dtn, left, if (k > 0) at[k] - at[k - 1] else at[k]),
            spoken = if (same) state.spoken else emptySet(),
            chainedStep = -1, aheadStep = -1, aheadSpoken = emptySet(), stopFirstM = -1.0,
            continuedStep = moved(state.continuedStep), farHeldStep = moved(state.farHeldStep),
            earlySaidStep = moved(state.earlySaidStep), earlyKeptStep = moved(state.earlyKeptStep),
        )
    }
    private fun side(t: ManeuverType) = if (t.name.endsWith("LEFT")) -1 else if (t.name.endsWith("RIGHT")) 1 else 0
    private const val CARRY_BEHIND_M = 10.0
    private const val CARRY_SAME_M = 60.0

    private fun geomFor(route: Route): RouteGeom {
        geomCache?.let { if (it.route === route) return it }
        val cum = cumulative(route.polyline)
        // A diverge more than DIVERGE_ON_LINE_M from the line is on a road the route is not on (a
        // hybrid's open route where Google's line goes another way). Only freeway ones count: a
        // town street's side roads are not ramps.
        val freeway = route.diverges.filter { it.freeway }
        val grid = if (freeway.isEmpty() || route.polyline.size < 2) null else app.vela.core.data.RouteGeometry.SegmentGrid(route.polyline, cum)
        val on = freeway.mapNotNull { d -> grid?.along(d.at, DIVERGE_ON_LINE_M)?.let { it to d.left } }.sortedBy { it.first }
        return RouteGeom(route, cum, placeSteps(route, cum), DoubleArray(on.size) { on[it].first }, BooleanArray(on.size) { on[it].second }).also { geomCache = it }
    }

    /**
     * Whether a ramp or fork branch leaves the freeway to the same side as step [idx] ([type])
     * between [fromM] meters along the line and [DIVERGE_AT_STEP_M] before the step
     * ([Route.diverges]). The step's lane phrase waits until it is passed: on a freeway-to-freeway
     * exit, the right lane 900 m out led to the ramp for the other direction of the same freeway,
     * which split off first. A step that goes neither way has no such side.
     */
    private fun divergeBefore(geom: RouteGeom, fromM: Double, idx: Int, type: ManeuverType): Boolean {
        val left = when (type) {
            ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT,
            ManeuverType.FORK_LEFT, ManeuverType.KEEP_LEFT, ManeuverType.RAMP_LEFT -> true
            ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT,
            ManeuverType.FORK_RIGHT, ManeuverType.KEEP_RIGHT, ManeuverType.RAMP_RIGHT -> false
            else -> return false
        }
        val until = geom.manAlong.getOrNull(idx)?.minus(DIVERGE_AT_STEP_M) ?: return false
        for (k in geom.divergeAlong.indices) {
            val at = geom.divergeAlong[k]
            if (at <= fromM) continue
            if (at >= until) break
            if (geom.divergeLeft[k] == left) return true
        }
        return false
    }

    /** A diverge this close before a step is that step's own junction ([divergeBefore]). */
    const val DIVERGE_AT_STEP_M = 60.0
    /** A diverge farther than this from the route's line is not on it ([geomFor]). */
    const val DIVERGE_ON_LINE_M = 15.0

    /**
     * Where each step of [route] sits along its line, meters ([cum] its running length): its
     * location projected onto the line, in order. What the engine counts turns and distances from,
     * what [StepFit] checks a turn against and where the turn arrows are drawn ([TurnArrowGeometry]).
     *
     * With [byLeg] (dial `stepsByLeg`, on), a route cut at its stops, one [app.vela.core.model.RouteLeg]
     * per leg (`StopLegs`), is cut into the legs' stretches by their lengths, as [stopMarks] cuts it,
     * and each leg's steps are placed in order inside their own stretch ([placeByLeg]). Placed on the
     * whole line, a turn on a road driven out to a stop and back took whichever pass lay nearest its
     * point: counted on the way back, it left the way out with no turn to make.
     *
     * With [byLength] (dial `stepsByLength`, on), each step after the first is also scored from
     * where the step lengths put it: the step before's mark plus that step's
     * [app.vela.core.model.Maneuver.distanceMeters], scaled by the line's length over the lengths'
     * sum ([lengthScale]), at [stepsByLengthPenalty] a meter. A route of one leg that drives a road
     * twice (out to a U-turn and back, or the open router's route through stops, one leg with the
     * stops folded in) has no legs to cut it by: nearest past the step before, a turn on the way out
     * took the way back whenever that pass lay nearer its point, and every step after it followed.
     * A leg can drive a road twice too.
     */
    internal fun placeSteps(route: Route, cum: DoubleArray, byLeg: Boolean = stepsByLeg(), byLength: Boolean = stepsByLength()): DoubleArray {
        val total = cum.lastOrNull() ?: 0.0
        val scale = if (byLength) lengthScale(route, total) else null
        val penalty = if (scale != null) stepsByLengthPenalty() else ANCHOR_PENALTY
        if (byLeg) placeByLeg(route, cum, scale, penalty)?.let { return it }
        val maneuvers = route.maneuvers
        val manAlong = DoubleArray(maneuvers.size)
        var fromM = 0.0
        for (k in maneuvers.indices) {
            // +0.5 nudge past the previous position: a segment ENDING exactly at fromM still
            // overlaps the window and its (earlier) projection would win the strict-less tie.
            // The first step is anchored at the start: a round trip passes its start again at the
            // end, and a depart point a meter nearer the way back put every step at the end.
            val anchor = when {
                k == 0 -> 0.0
                scale != null -> fromM + scale * stepLength(maneuvers[k - 1])
                else -> null
            }
            val pen = if (k == 0) ANCHOR_PENALTY else penalty
            val (wm, wd) = projectAlong(route.polyline, cum, maneuvers[k].location, fromM + 0.5, total, anchorM = anchor, penalty = pen)
            manAlong[k] = (
                if (wd <= ON_ROUTE_M) wm
                else projectNearAnchor(route.polyline, cum, maneuvers[k].location, anchor ?: fromM, penalty = pen).first
                ).coerceAtLeast(fromM)
            fromM = manAlong[k]
        }
        return manAlong
    }

    /** Switch `stepsByLeg`, on: [placeSteps] places a route cut at its stops leg by leg; off, on
     *  the whole line. */
    fun stepsByLeg(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("stepsByLeg", 1.0) >= 0.5

    /** Switch `stepsByLength`, on: [placeSteps] scores each step from where the step lengths put
     *  it; off, the nearest pass past the step before wins. */
    fun stepsByLength(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("stepsByLength", 1.0) >= 0.5

    /** [placeSteps]' cost of a meter between a pass and where the step lengths put the step:
     *  [STEPS_BY_LENGTH_CM], dial `stepsByLengthCm`, in centimeters, 0.5 to 20. */
    internal fun stepsByLengthPenalty(): Double =
        (app.vela.core.config.CalibrationStore.latest.tune("stepsByLengthCm", STEPS_BY_LENGTH_CM).takeIf { it.isFinite() }?.coerceIn(0.5, 20.0) ?: STEPS_BY_LENGTH_CM) / 100.0

    /** [placeSteps]: a pass this many centimeters a meter farther from where the step lengths put a
     *  step has to be that much nearer the step's point to win. The pass where the lengths put a
     *  step is 600 m from the other on a 300 m out and back, 12 m at this rate; two passes of one
     *  road are a lane or two apart. */
    const val STEPS_BY_LENGTH_CM = 2.0

    /** Steps whose lengths add up to more than this share of the line's length away from it
     *  describe some other path ([lengthScale], dial `stepsByLengthSlack`). */
    const val STEPS_BY_LENGTH_SLACK = 0.5

    /** The line's meters per meter of step length, for [placeSteps]: null when the steps have no
     *  length, or when the lengths' sum is farther from the line's length than
     *  [STEPS_BY_LENGTH_SLACK] of it (dial `stepsByLengthSlack`, 0.05 to 1). */
    private fun lengthScale(route: Route, total: Double): Double? {
        val sum = route.maneuvers.sumOf { stepLength(it) }
        if (sum <= 0.0 || total <= 0.0 || route.polyline.size < 2) return null
        val slack = app.vela.core.config.CalibrationStore.latest.tune("stepsByLengthSlack", STEPS_BY_LENGTH_SLACK)
            .takeIf { it.isFinite() }?.coerceIn(0.05, 1.0) ?: STEPS_BY_LENGTH_SLACK
        return if (kotlin.math.abs(sum - total) <= slack * total) total / sum else null
    }

    /** A step's length for [placeSteps]: a negative or broken one is none. */
    private fun stepLength(m: Maneuver): Double = m.distanceMeters.takeIf { it.isFinite() && it > 0.0 } ?: 0.0

    /** [placeSteps] for a route of two or more legs: each leg's steps in order inside the leg's own
     *  stretch of the line, the first anchored at the stretch's start ([ANCHOR_PENALTY]), the rest,
     *  with [scale], where the step lengths put them ([penalty] a meter). Null for a route of one
     *  leg, or one whose legs or line have no length. */
    private fun placeByLeg(route: Route, cum: DoubleArray, scale: Double?, penalty: Double): DoubleArray? {
        val legs = route.legs
        val total = cum.lastOrNull() ?: 0.0
        val sum = legs.sumOf { it.distanceMeters }
        if (legs.size < 2 || sum <= 0.0 || total <= 0.0 || route.polyline.size < 2) return null
        val line = route.polyline
        val out = DoubleArray(route.maneuvers.size)
        var k = 0
        var from = 0.0
        var legStart = 0.0
        var acc = 0.0
        for ((j, leg) in legs.withIndex()) {
            acc += leg.distanceMeters
            val legEnd = if (j == legs.lastIndex) total else (acc * total / sum).coerceIn(legStart, total)
            for ((i, m) in leg.maneuvers.withIndex()) {
                // Past the step before and inside the leg. The half meter keeps the step before's own
                // point from winning a tie with a later pass, as on the whole line. A leg can drive a
                // road twice too: past its first step, a step is scored from where the lengths put it.
                val lo = minOf(maxOf(from, legStart) + 0.5, legEnd)
                out[k] = when {
                    i == 0 -> nearestIn(line, cum, m.location, lo, legEnd, anchorM = legStart, penalty = ANCHOR_PENALTY)
                    scale != null -> nearestIn(line, cum, m.location, lo, legEnd, anchorM = from + scale * stepLength(leg.maneuvers[i - 1]), penalty = penalty)
                    else -> nearestIn(line, cum, m.location, lo, legEnd, anchorM = null, penalty = ANCHOR_PENALTY)
                }
                from = out[k]
                k++
            }
            legStart = legEnd
        }
        return out
    }

    /** The meters along [line] of the point nearest [p] from [lo] to [hi], neither end overstepped;
     *  with [anchorM], a point that much farther from it costs [penalty] a meter. */
    private fun nearestIn(line: List<LatLng>, cum: DoubleArray, p: LatLng, lo: Double, hi: Double, anchorM: Double?, penalty: Double): Double {
        val kx = 111_320.0 * cos(Math.toRadians(p.lat))
        var best = Double.MAX_VALUE
        var bestM = lo
        for (i in 0 until line.size - 1) {
            val c0 = cum[i]
            val c1 = cum[i + 1]
            if (c1 < lo || c0 > hi || c1 <= c0) continue
            val ax = (line[i].lng - p.lng) * kx; val ay = (line[i].lat - p.lat) * 111_320.0
            val dx = (line[i + 1].lng - line[i].lng) * kx; val dy = (line[i + 1].lat - line[i].lat) * 111_320.0
            val len2 = dx * dx + dy * dy
            val t = (if (len2 == 0.0) 0.0 else -(ax * dx + ay * dy) / len2)
                .coerceIn(((lo - c0) / (c1 - c0)).coerceIn(0.0, 1.0), ((hi - c0) / (c1 - c0)).coerceIn(0.0, 1.0))
            val along = c0 + t * (c1 - c0)
            val score = hypot(ax + t * dx, ay + t * dy) + if (anchorM == null) 0.0 else penalty * kotlin.math.abs(along - anchorM)
            if (score < best) { best = score; bestM = along }
        }
        return bestM
    }

    internal fun cumulative(path: List<LatLng>): DoubleArray {
        val cum = DoubleArray(path.size)
        for (i in 1 until path.size) cum[i] = cum[i - 1] + path[i - 1].distanceTo(path[i])
        return cum
    }

    /** Nearest projection of [p] onto [path], searched only among segments overlapping the
     *  along-route window `[loM, hiM]`. Returns (meters-along-route, perpendicular-meters).
     *  Windowing is what stops a route that passes near itself from matching a far leg; a
     *  caller passes the window around the last known progress. Returns the clamped window
     *  start with a huge distance if no segment falls in the window. Nothing past [capM] is
     *  matched, not even the rest of a segment that crosses it. */
    internal fun projectAlong(
        path: List<LatLng>, cum: DoubleArray, p: LatLng, loM: Double, hiM: Double, anchorM: Double? = null,
        capM: Double = Double.POSITIVE_INFINITY,
        // The car's course while it is moving with a bearing to trust: a match more than
        // [JUMP_COURSE_M] ahead of [anchorM] must run within [JUMP_COURSE_DEG] of it. A loop ramp
        // passes back beside its own entrance: its far side, 3 m from a fix whose own road was
        // 10 m off, won the window, progress jumped 346 m and the drive rerouted on the ramp it
        // was told to take, against a road it was not on (user drive 2026-12-02).
        courseDeg: Double? = null,
        // The course the against-pass rule reads ([AGAINST_PASS_M]): a drive's, at the heading
        // term's speed (stepUpdate). Null leaves every pass scored alike.
        passCourseDeg: Double? = null,
        // Meters a meter of distance from [anchorM] costs ([placeSteps] passes its own).
        penalty: Double = ANCHOR_PENALTY,
    ): Pair<Double, Double> {
        val total = cum.lastOrNull() ?: 0.0
        var bestScore = Double.MAX_VALUE
        var bestD = Double.MAX_VALUE
        var bestAlong = loM.coerceIn(0.0, total)
        val mPerDegLat = 111_320.0
        val mPerDegLng = 111_320.0 * cos(Math.toRadians(p.lat))
        // A pass the other way of a road the route drives twice scores worse ([AGAINST_PASS_M]).
        val againstM = if (passCourseDeg != null && anchorM != null) againstPassM() else 0.0
        for (i in 0 until path.size - 1) {
            if (cum[i + 1] < loM || cum[i] > hiM) continue // segment entirely outside the window
            if (cum[i] >= capM) continue
            val a = path[i]
            val b = path[i + 1]
            val ax = (a.lng - p.lng) * mPerDegLng
            val ay = (a.lat - p.lat) * mPerDegLat
            val bx = (b.lng - p.lng) * mPerDegLng
            val by = (b.lat - p.lat) * mPerDegLat
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, tMax(cum, i, capM))
            val d = hypot(ax + t * dx, ay + t * dy)
            val along = cum[i] + t * (cum[i + 1] - cum[i])
            fun offOf(c: Double?) = if (c != null && len2 >= 4.0) {
                val segDeg = (Math.toDegrees(kotlin.math.atan2(dx, dy)) + 360.0) % 360.0
                kotlin.math.abs(((c - segDeg + 540.0) % 360.0) - 180.0)
            } else 0.0
            if (courseDeg != null && anchorM != null && along - anchorM > JUMP_COURSE_M && len2 >= 4.0 && offOf(courseDeg) > JUMP_COURSE_DEG) continue
            // With an anchor, a pass farther along has to be that much nearer to win (2 cm per
            // meter, the re-acquire's own rule): the window alone reaches 600 m ahead, and a
            // route that goes round a roundabout and comes BACK down the road it arrived on
            // lies on itself inside it.
            val score = (if (anchorM == null) d else d + penalty * kotlin.math.abs(along - anchorM)) +
                (if (againstM > 0.0 && offOf(passCourseDeg) > AGAINST_PASS_DEG) againstM else 0.0)
            if (score < bestScore) {
                bestScore = score
                bestD = d
                bestAlong = along
            }
        }
        return bestAlong to bestD
    }

    /** [AGAINST_PASS_FIXES], dial `againstPassFixes`: 1 to 5. */
    internal fun againstPassFixes(): Int =
        app.vela.core.config.CalibrationStore.latest.tune("againstPassFixes", AGAINST_PASS_FIXES.toDouble()).takeIf { it.isFinite() }?.toInt()?.coerceIn(1, 2) ?: AGAINST_PASS_FIXES

    /** Dial `againstPassSkip`: when progress lands on the pass back by the jump of the
     *  against-pass rule ([AGAINST_PASS_FIXES]), the steps from the old progress to where it landed
     *  are skipped with nothing said, as after a GPS gap, and guidance goes on with the step ahead.
     *  Without it a car that turned round short of a loop out and back heard the line of the turn
     *  at the loop's mouth, within [PASSED_SLACK_M] behind it, with its buzz. 0 turns it off. */
    internal fun passSkip(): Boolean =
        app.vela.core.config.CalibrationStore.latest.tune("againstPassSkip", 1.0) >= 0.5

    /** [AGAINST_PASS_M], dial `againstPassM`: 0 turns the rule off, else up to 100. */
    internal fun againstPassM(): Double =
        app.vela.core.config.CalibrationStore.latest.tune("againstPassM", AGAINST_PASS_M).takeIf { it.isFinite() }?.coerceIn(0.0, 100.0) ?: AGAINST_PASS_M

    /** Global projection of [p] onto [path], scored by perpendicular distance PLUS a small
     *  penalty (2 cm per meter) of along-route distance from [anchorM] — so where the route
     *  reuses the same asphalt (out-and-back, divided highway) and several passes tie on
     *  perpendicular distance, the pass NEAREST the anchor wins. A far leg must be >20 m
     *  perpendicular-closer per km of along-distance to beat a near match — impossible inside
     *  the ON_ROUTE acceptance band, so re-acquire can no longer teleport progress onto the
     *  return leg. Returns (meters-along-route, ACTUAL perpendicular meters of the winner).
     *  Nothing past [capM] is matched. [penalty]: [placeSteps] passes its own. */
    internal fun projectNearAnchor(path: List<LatLng>, cum: DoubleArray, p: LatLng, anchorM: Double, capM: Double = Double.POSITIVE_INFINITY, penalty: Double = ANCHOR_PENALTY): Pair<Double, Double> {
        val total = cum.lastOrNull() ?: 0.0
        var bestScore = Double.MAX_VALUE
        var bestD = Double.MAX_VALUE
        var bestAlong = anchorM.coerceIn(0.0, total)
        val mPerDegLat = 111_320.0
        val mPerDegLng = 111_320.0 * cos(Math.toRadians(p.lat))
        for (i in 0 until path.size - 1) {
            if (cum[i] >= capM) continue
            val a = path[i]
            val b = path[i + 1]
            val ax = (a.lng - p.lng) * mPerDegLng
            val ay = (a.lat - p.lat) * mPerDegLat
            val bx = (b.lng - p.lng) * mPerDegLng
            val by = (b.lat - p.lat) * mPerDegLat
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, tMax(cum, i, capM))
            val d = hypot(ax + t * dx, ay + t * dy)
            val along = cum[i] + t * (cum[i + 1] - cum[i])
            val score = d + penalty * kotlin.math.abs(along - anchorM)
            if (score < bestScore) {
                bestScore = score
                bestD = d
                bestAlong = along
            }
        }
        return bestAlong to bestD
    }

    /** The farthest a projection onto segment [i] may run before it passes [capM]. */
    private fun tMax(cum: DoubleArray, i: Int, capM: Double): Double =
        if (cum[i + 1] <= capM || cum[i + 1] <= cum[i]) 1.0 else ((capM - cum[i]) / (cum[i + 1] - cum[i])).coerceIn(0.0, 1.0)

    /** A route that ends where it starts (a round trip: its start within [ARRIVE_PROX_M] of its
     *  end, and the two under a third of its length apart): how far in [update] keeps progress off
     *  its last stretch, a third of the route at most [DEST_ZONE_M]. 0 for any other route, so a
     *  reroute that starts farther from the destination is matched as before. */
    internal fun loopGuardM(poly: List<LatLng>, total: Double): Double {
        if (poly.size < 2) return 0.0
        val gap = poly.first().distanceTo(poly.last())
        return if (gap <= ARRIVE_PROX_M && gap < total / 3) minOf(DEST_ZONE_M, total / 3) else 0.0
    }

}
