package app.vela.core.nav

import app.vela.core.data.RouteGeometry
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.distanceTo

/**
 * A drive that begins on the line the planner shows, before the plan is finished (measured 2026-12-25: a tap on Start waited 2.4 to 3.5 s for the open router's
 * lanes and names on a 350 mile trip; Google Maps' drive stands after 0.5). Where Google's answer has its whole line and its steps at its own turn points, that
 * is a route to drive. What the plan adds (lanes, exit signs, checked names, the drawn line on the map's roads) is laid over it when it comes: [laidOver] keeps
 * the line and the times, so nothing jumps and no minute changes. Abbreviated steps are never driven.
 */
object DriveFirst {
    /** Turns of another router's route this far from the driven line belong to another way. */
    private const val ON_LINE_M = 40.0
    private const val SAME_ROAD_M = 60.0

    /** Whether the planner's [route], still provisional, can be driven as it stands: a whole line, and steps with seconds of their own (steps read from the
     *  markup have none and are placed by share of length; the thinned first look has no steps at all). */
    fun ready(route: Route): Boolean =
        route.provisional && route.hasRealSteps && route.polyline.size >= 5 && route.maneuvers.isNotEmpty() && route.maneuvers.any { it.durationSeconds > 0.0 }

    /** [route] to drive now, or null when it has to be named first. Google's list ends with its last turn; the engine takes the last step for the arrival. */
    fun begin(route: Route): Route? {
        if (!ready(route)) return null
        val line = route.polyline
        val ms = ArrayList<Maneuver>(route.maneuvers.size + 2)
        if (route.maneuvers.first().type != ManeuverType.DEPART) ms += Maneuver(ManeuverType.DEPART, RouteGeometry.osrmPhrase("depart", null, null, null, null, null), line.first(), 0.0, 0.0)
        ms += route.maneuvers
        if (ms.last().type != ManeuverType.ARRIVE) ms += Maneuver(ManeuverType.ARRIVE, RouteGeometry.osrmPhrase("arrive", null, null, null, null, null), line.last(), 0.0, 0.0)
        return route.copy(
            provisional = false, source = RouteSource.GOOGLE_NAMED,
            legs = listOf(RouteLeg(route.distanceMeters, route.durationSeconds, route.durationInTrafficSeconds, ms)),
        )
    }

    /**
     * What the finished plan's [full] knows, on the line and with the times of [driven]: its steps, lanes, signs and drawn line. Null when it is no better
     * (placeholder or abbreviated steps) or leads another way: then the drive keeps what it has. Walks the lines: not for the main thread.
     */
    fun laidOver(driven: Route, full: Route): Route? {
        val ms = full.maneuvers
        if (!full.drivable || !full.hasRealSteps || ms.size < 2 || full.polyline.size < 2) return null
        if (ms.first().type != ManeuverType.DEPART || ms.last().type != ManeuverType.ARRIVE) return null
        val same = full.polyline === driven.polyline || full.polyline == driven.polyline
        if (!same) {
            if (full.polyline.last().distanceTo(driven.polyline.last()) > SAME_ROAD_M * 2) return null
            val here = RouteGeometry.SegmentGrid(driven.polyline, NavEngine.cumulative(driven.polyline))
            val theirs = RouteGeometry.SegmentGrid(full.polyline, NavEngine.cumulative(full.polyline))
            if ((1 until ms.lastIndex).any { here.along(ms[it].location, ON_LINE_M) == null }) return null
            val every = (driven.polyline.size / 200).coerceAtLeast(1)
            if ((every until driven.polyline.size - every step every).any { theirs.along(driven.polyline[it], SAME_ROAD_M) == null }) return null
        }
        // The plan's step times are another router's: brought to the driven time, or the minutes left would move as they land.
        val sum = ms.sumOf { it.durationSeconds }
        val by = if (sum > 0.0 && driven.durationSeconds > 0.0) driven.durationSeconds / sum else 1.0
        return full.copy(
            legs = full.legs.map { l -> l.copy(maneuvers = l.maneuvers.map { it.copy(durationSeconds = it.durationSeconds * by) }) },
            polyline = driven.polyline,
            drawPolyline = full.drawPolyline ?: full.polyline.takeIf { !same } ?: driven.drawPolyline,
            distanceMeters = driven.distanceMeters,
            durationSeconds = driven.durationSeconds,
            durationInTrafficSeconds = driven.durationInTrafficSeconds,
            trafficSpans = driven.trafficSpans,
        )
    }
}
