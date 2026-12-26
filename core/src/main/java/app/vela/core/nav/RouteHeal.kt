package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode

/**
 * When a drive's route is short of something a later answer can supply, and when a re-checked
 * route on the same course may quietly take its place. Four things can be short: the steps
 * (Google's abbreviated ones, adopted while the open router was down), the street names (a
 * stretch named from its bends alone because the naming services did not answer in time,
 * [Route.namesShort]), the lanes on the stretches a reroute matched in a hurry
 * ([Route.lanesShort], dial `lanesHeal`) and live traffic.
 */
object RouteHeal {
    /** Switch `lanesHeal`, on: a route short of lanes is re-checked and healed as one short of names is. */
    fun lanesHeal(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("lanesHeal", 1.0) >= 0.5

    /** [r] is short of steps, names, lanes or traffic: the drive re-checks it on the fast interval.
     *  Traffic counts on a drive only: a walk or a ride never carries it, so missing it is nothing a
     *  re-check can bring, and every walk read as degraded and asked again on each network tick. */
    fun degraded(r: Route, mode: TravelMode = TravelMode.DRIVE): Boolean =
        !r.hasRealSteps || (mode == TravelMode.DRIVE && !r.hasLiveTraffic) || r.namesShort || (r.lanesShort && lanesHeal())

    /** [r] is not Google's line: the open router's own route, one snapped through points of
     *  Google's line (which goes its own way between them), the other open service's car route
     *  (an avoid with Google silent, or the way round a farm track), or an on-device one. A drive
     *  takes one when every Google route turned the car round, when Google was out, when a reroute
     *  could not name Google's line in time ([Route.standIn]), or when Google's line could not be
     *  built, and goes back to Google's line once a re-check brings it (the "line" gain, or
     *  [standIn] on another course). A ride's route (the bike-safe one is `VALHALLA` too) is never
     *  asked to: its caller drives a car or passes no `lineOk`. */
    fun offGoogleLine(r: Route): Boolean =
        r.source == RouteSource.OSRM || r.source == RouteSource.OSRM_VIA_SNAP || r.source == RouteSource.VALHALLA ||
            r.source == RouteSource.OBF || r.source == RouteSource.GRAPHHOPPER

    /**
     * What [candidate] would put right in [current], as words for the trip note ("steps",
     * "names", "lanes", "traffic", "line", joined by "+"), or null when it brings nothing or would
     * take any of them away. The caller has already found the two on the same course. [lineOk]:
     * the caller drives a car and found that [candidate] does not turn it round, so Google's line
     * may replace a route that is not (a reroute that took the open router's route, because every
     * Google route turned the car round, kept the open router's way into the destination, a
     * street off, to the end of a real drive on 2026-11-17).
     */
    fun gains(current: Route, candidate: Route, lineOk: Boolean = false): String? {
        val steps = !current.hasRealSteps && candidate.hasRealSteps
        // Names only from a route that is Google's line: a re-check that could not build the
        // hybrid answers with the open router's own route, which runs through whatever Google
        // went around, and the same-course test samples too few points to see a short detour.
        val googleLine = googleLine(candidate)
        val names = current.namesShort && !candidate.namesShort && candidate.hasRealSteps && googleLine
        // Lanes the same way: from Google's line built with its lane detail.
        val lanes = lanesHeal() && current.lanesShort && !candidate.lanesShort && candidate.hasRealSteps && googleLine
        val traffic = !current.hasLiveTraffic && candidate.hasLiveTraffic
        val line = lineOk && googleLine && offGoogleLine(current) && candidate.hasRealSteps && !candidate.namesShort
        if (loses(current, candidate) || !(steps || names || lanes || traffic || line)) return null
        return listOfNotNull("steps".takeIf { steps }, "names".takeIf { names }, "lanes".takeIf { lanes }, "traffic".takeIf { traffic }, "line".takeIf { line }).joinToString("+")
    }

    /** [candidate] would take steps, names, lanes or live traffic away from [current]. Abbreviated
     *  steps are a fraction of the turns: every turn with some of them bare is still the better
     *  list, so names and lanes only count as lost against real steps. */
    fun loses(current: Route, candidate: Route): Boolean =
        (current.hasRealSteps && !candidate.hasRealSteps) ||
            (current.hasLiveTraffic && !candidate.hasLiveTraffic) ||
            (current.hasRealSteps && !current.namesShort && candidate.namesShort) ||
            (current.hasRealSteps && !current.lanesShort && candidate.lanesShort)

    /**
     * Whether [candidate], which brings [current] these [gains], may take its place quietly as far
     * as the roads go. One that brings only names or lanes has to run on [current]'s roads to the
     * end ([app.vela.core.data.RouteGeometry.sameRoad]): the drive's route is not traded for
     * another way into the destination over how a turn is worded. A gain of steps, traffic or
     * Google's line is worth the difference the course test lets through. Dial `healSameRoads`, a
     * switch, on by default.
     */
    fun keepsRoads(gains: String, current: Route, candidate: Route): Boolean =
        gains.split('+').any { it != "names" && it != "lanes" } || !sameRoadsHeal() ||
            app.vela.core.data.RouteGeometry.sameRoad(current.polyline, candidate.polyline)

    private fun sameRoadsHeal(): Boolean = app.vela.core.config.CalibrationStore.latest.tune("healSameRoads", 1.0) >= 0.5

    /** Google's own route in a re-check's reply, with live traffic, from [car] to [dest] on
     *  [current]'s roads all the way. */
    fun onSameRoads(current: Route, reply: Route, car: LatLng, dest: LatLng): Boolean =
        reply.source == RouteSource.GOOGLE_PROVISIONAL && reply.hasLiveTraffic &&
            NavSession.onCourseAlternate(listOf(reply), current, car, dest) != null &&
            app.vela.core.data.RouteGeometry.sameRoad(current.polyline, reply.polyline)

    private fun googleLine(r: Route): Boolean =
        r.source == RouteSource.GOOGLE_HYBRID || r.source == RouteSource.GOOGLE_LINE_NAMED

    /**
     * Whether the open router's [route], in a reroute's answer that does not lead with Google's
     * line, stands in for it ([Route.standIn]): Google gave no route in time ([googleBack] false),
     * its best route goes another way that was not named in time ([googleElsewhere]), or [route]
     * loops off its road and back ([app.vela.core.data.RouteGeometry.loopsBack]). A route taken
     * because every Google route turned the car round is not one unless it loops: the reroute
     * chose it.
     */
    fun reroutesStandIn(route: Route, googleBack: Boolean, googleElsewhere: Boolean): Boolean =
        offGoogleLine(route) && (!googleBack || googleElsewhere ||
            app.vela.core.data.RouteGeometry.loopsBack(route, route.legs.firstOrNull()?.distanceMeters ?: Double.MAX_VALUE))

    /** What a re-check's [candidate] does for [current] when [current] is a stand-in. */
    enum class StandIn { NO, WAIT, SWITCH }

    /**
     * A STAND-IN is a route planned on the phone ([Route.isOffline]) because the network failed
     * while the route was fetched (leaving home Wi-Fi) or while the car was off its route in a
     * dead spot, or the open router's route a reroute took in place of Google's line
     * ([Route.standIn]: Google late, its line not named in time, or a route that loops off its
     * road and back). Google's route takes its place on other roads too ([StandIn.SWITCH]): the
     * driver never chose the stand-in, a reroute leads with Google's line whenever it has one, and
     * a much longer Google route most often goes round something the open map does not know is shut.
     * It switches at once, a near turn or not, as long as the candidate keeps to the stand-in's
     * line through the swap horizon ([partsNear], checked by the caller as for [gains]). It waits
     * ([StandIn.WAIT]) when the candidate's first turn is already out of reach
     * ([firstTurnOutOfReach], the reroute's own test, [NavSession.turnOutOfReach]), or when it
     * sets off against the car or behind it where it is ([turnsRoundHere]): a re-check asks
     * without a heading, so at a corner its route can begin on the cross street the other way,
     * and asked again past the corner it goes the car's way. [lineOk]: the caller drives a car and
     * found that [candidate] does not turn it round. The same roads come back through [gains].
     */
    fun standIn(current: Route, candidate: Route, lineOk: Boolean, firstTurnOutOfReach: Boolean, turnsRoundHere: Boolean = false): StandIn {
        if (!(current.isOffline || current.standIn) || !googleLine(candidate) || !candidate.drivable) return StandIn.NO
        if (!candidate.hasRealSteps || candidate.namesShort || !candidate.hasLiveTraffic) return StandIn.NO
        if (turnsRoundHere) return StandIn.WAIT
        if (!lineOk) return StandIn.NO
        return if (firstTurnOutOfReach) StandIn.WAIT else StandIn.SWITCH
    }

    /**
     * Meters ahead of [car] at which [candidate], a re-check's route from the car, leaves the line
     * of [current], the route being driven, inside [swapHorizonM]; null when it keeps to that line
     * the whole way. A re-check never swaps such a candidate in ([gains], [standIn]): the driver
     * has been told, or is being told, the current route's way through that stretch, and a swap
     * there changes the instruction too close to follow. [nav]: the drive's state on [current];
     * [speedMps]: the car's speed.
     */
    fun partsNear(current: Route, nav: NavState, candidate: Route, car: LatLng, speedMps: Double): Double? {
        val cur = current.polyline
        val cand = candidate.polyline
        if (cur.size < 2 || cand.size < 2) return null
        val curCum = RouteProjection.cumulative(cur)
        val candCum = RouteProjection.cumulative(cand)
        val curAt = NavEngine.projectAlong(cur, curCum, car, nav.traveledM - 60.0, nav.traveledM + 600.0, anchorM = nav.traveledM).first
        val candAt = NavEngine.projectAlong(cand, candCum, car, 0.0, NavSession.CAR_ON_CANDIDATE_ALONG_M).first
        val horizon = swapHorizonM(current, NavEngine.placeSteps(current, curCum), nav, curAt, speedMps)
        return partsAheadM(cur, curCum, curAt, cand, candCum, candAt, horizon)
    }

    /**
     * How far ahead of the car a re-check's route has to keep to the line being driven before it
     * may take its place: [SWAP_MIN_M] at least, [SWAP_MIN_S] at [speedMps], and the far side of the
     * step the car is being guided to plus [FAR_SIDE_M]. That step is the next one the voice speaks,
     * counted once it is inside its far band ([NavEngine.farBand]: its first line said or due), and
     * the step its lines named as their "then" ([NavState.chainedStep]). A roundabout's far side is
     * its exit step when the route has one. [manAlong]: where [current]'s steps sit
     * ([NavEngine.placeSteps]); [carAlongM]: the car on [current].
     */
    fun swapHorizonM(current: Route, manAlong: DoubleArray, nav: NavState, carAlongM: Double, speedMps: Double): Double {
        val ms = current.maneuvers
        var h = maxOf(SWAP_MIN_M, SWAP_MIN_S * speedMps)
        if (ms.size < 2 || manAlong.size != ms.size) return h
        fun farSide(i: Int) = manAlong[if (i + 1 < ms.size && NavEngine.ringExit(ms, i + 1)) i + 1 else i] - carAlongM + FAR_SIDE_M
        var k = nav.stepIndex.coerceIn(1, ms.lastIndex)
        while (k < ms.lastIndex && (NavEngine.quiet(ms, k) || manAlong[k] < carAlongM)) k++
        if (manAlong[k] - carAlongM <= NavEngine.farBand(speedMps)) h = maxOf(h, farSide(k))
        val c = nav.chainedStep
        if (c > k && c < ms.size) h = maxOf(h, farSide(c))
        return h
    }

    /**
     * Meters ahead of the car at which [candidate] leaves [current]: read every [PART_STEP_M] along
     * [candidate] from [candAlongM] (the car on it), each point taken against [current] near the
     * car's progress there (from [curAlongM]), the first one more than [PART_TOL_M] off it. Null
     * when [candidate] keeps to [current] for [upToM], or to its own end.
     */
    fun partsAheadM(
        current: List<LatLng>, curCum: DoubleArray, curAlongM: Double,
        candidate: List<LatLng>, candCum: DoubleArray, candAlongM: Double, upToM: Double,
    ): Double? {
        if (current.size < 2 || candidate.size < 2) return 0.0
        var prog = curAlongM
        var d = 0.0
        while (d <= upToM) {
            val m = candAlongM + d
            if (m > candCum.last()) return null
            val p = RouteProjection.pointAt(candidate, candCum, m)
            val (a, off) = NavEngine.projectAlong(current, curCum, p, prog - PART_BACK_M, prog + PART_AHEAD_M, anchorM = prog)
            if (off > PART_TOL_M) return d
            prog = maxOf(prog, a)
            d += PART_STEP_M
        }
        return null
    }

    /** The swap horizon's floor ([swapHorizonM]): twice the near band's 150 m floor, so at town
     *  speed the stretch covers the next junction and the one after it. */
    const val SWAP_MIN_M = 300.0
    /** ...and the time at the car's speed: the near band (10 s) for the new route's first line,
     *  with the 5 s a reroute needs to make a turn ([NavSession.REACH_S]) and about 5 s for the
     *  re-check to land and a line already playing to end. */
    const val SWAP_MIN_S = 20.0
    /** Past a step's place to its far side: the way round a single-lane roundabout to its last
     *  exit (inscribed diameter up to 55 m, a path of about 100 m), more than any plain junction. */
    const val FAR_SIDE_M = 100.0
    /** The two lines are read this often and part this far apart ([partsAheadM]). */
    const val PART_STEP_M = 5.0
    const val PART_TOL_M = 15.0
    private const val PART_BACK_M = 10.0
    private const val PART_AHEAD_M = 50.0
}
