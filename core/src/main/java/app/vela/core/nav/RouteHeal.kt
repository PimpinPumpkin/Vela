package app.vela.core.nav

import app.vela.core.model.Route
import app.vela.core.model.RouteSource

/**
 * When a drive's route is short of something a later answer can supply, and when a re-checked
 * route on the same course may quietly take its place. Three things can be short: the steps
 * (Google's abbreviated ones, adopted while the open router was down), the street names (a
 * stretch named from its bends alone because the naming services did not answer in time,
 * [Route.namesShort]) and live traffic.
 */
object RouteHeal {
    /** [r] is short of steps, names or traffic: the drive re-checks it on the fast interval. */
    fun degraded(r: Route): Boolean = !r.hasRealSteps || !r.hasLiveTraffic || r.namesShort

    /** [r] is not Google's line: the open router's own route or an on-device one. A drive takes
     *  one when every Google route turned the car round, when Google was out, or when a reroute
     *  could not name Google's line in time ([Route.standIn]), and goes back to Google's line once
     *  a re-check brings it (the "line" gain, or [standIn] on another course). */
    fun offGoogleLine(r: Route): Boolean =
        r.source == RouteSource.OSRM || r.source == RouteSource.OBF || r.source == RouteSource.GRAPHHOPPER

    /**
     * What [candidate] would put right in [current], as words for the trip note ("steps",
     * "names", "traffic", "line", joined by "+"), or null when it brings nothing or would take
     * any of the three away. The caller has already found the two on the same course. [lineOk]:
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
        val traffic = !current.hasLiveTraffic && candidate.hasLiveTraffic
        val line = lineOk && googleLine && offGoogleLine(current) && candidate.hasRealSteps && !candidate.namesShort
        // Abbreviated steps are a fraction of the turns: every turn with some of them bare is
        // still the better list, so names only count as lost against real steps.
        val loses = (current.hasRealSteps && !candidate.hasRealSteps) ||
            (current.hasLiveTraffic && !candidate.hasLiveTraffic) ||
            (current.hasRealSteps && !current.namesShort && candidate.namesShort)
        if (loses || !(steps || names || traffic || line)) return null
        return listOfNotNull("steps".takeIf { steps }, "names".takeIf { names }, "traffic".takeIf { traffic }, "line".takeIf { line }).joinToString("+")
    }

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
     * It switches at once, near turn or not, as Google does: waiting sent the car down the
     * stand-in's turn, which Google's route does not take. It waits ([StandIn.WAIT]) only when
     * the candidate's first turn is already out of reach ([firstTurnOutOfReach], the reroute's
     * own test, [NavSession.turnOutOfReach]), or when it sets off against the car or behind it
     * where it is ([turnsRoundHere]): a re-check asks without a heading, so at a corner its route
     * can begin on the cross street the other way, and asked again past the corner it goes the
     * car's way. [lineOk]: the caller drives a car and found that [candidate] does not turn it
     * round. The same roads come back through [gains].
     */
    fun standIn(current: Route, candidate: Route, lineOk: Boolean, firstTurnOutOfReach: Boolean, turnsRoundHere: Boolean = false): StandIn {
        if (!(current.isOffline || current.standIn) || !googleLine(candidate) || !candidate.drivable) return StandIn.NO
        if (!candidate.hasRealSteps || candidate.namesShort || !candidate.hasLiveTraffic) return StandIn.NO
        if (turnsRoundHere) return StandIn.WAIT
        if (!lineOk) return StandIn.NO
        return if (firstTurnOutOfReach) StandIn.WAIT else StandIn.SWITCH
    }
}
