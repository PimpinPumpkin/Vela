package app.vela.core.nav

import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.distanceTo

/**
 * What the turn card says before the car has moved: which way to set off. The engine passes the departure step without a word, so the
 * card opened on the first turn, which can be a kilometer away while the driver still wonders which way to leave the parking spot.
 */
object FirstCard {
    /** The card holds until this many meters of the route are driven. */
    const val HOLD_M = 26.0
    /** With the first turn this near, the card names the road it enters and not the one the car is on. */
    const val CLOSE_TURN_M = 300.0
    /** Google's first step counts only when both routes leave the start the same way, compared this far along. */
    private const val SAME_WAY_M = 40.0
    private const val SAME_LINE_M = 25.0

    /** [road] alone is the road to drive along; with [toward] it is a road ahead ("toward 4th St"). [sign] is the road's number and way
     *  ("I 80 E"), shown in place of the name on a freeway. */
    data class Face(val road: String, val toward: Boolean, val sign: String? = null)

    /**
     * The first card of a drive or walk over [steps], or null once [stepIndex] is past the first turn, after [HOLD_M], and on a route
     * whose start says nothing: the next cross street when Google's first step heads for one ([Maneuver.departToward]), the road the
     * route starts on when the first turn is far, else the road the first turn enters.
     */
    fun of(steps: List<Maneuver>?, stepIndex: Int, traveledM: Double): Face? {
        val first = steps?.firstOrNull()?.takeIf { it.type == ManeuverType.DEPART } ?: return null
        if (steps.size < 2 || stepIndex > 1 || traveledM >= HOLD_M) return null
        first.departToward?.takeIf { it.isNotBlank() }?.let { return Face(it.trim(), true) }
        val turn = steps[1].takeIf { it.type != ManeuverType.ARRIVE } ?: return null
        if (first.distanceMeters > CLOSE_TURN_M && CardRoad.byNumber(steps, 0, first.road, first.ref)) {
            return Face(first.road?.trim().orEmpty().ifEmpty { first.ref!! }, false, first.shieldRef?.takeIf { it != first.ref } ?: CardRoad.withWay(first.ref!!, steps))
        }
        if (first.distanceMeters > CLOSE_TURN_M) first.road?.takeIf { it.isNotBlank() }?.let { return Face(it.trim(), false) }
        return turn.road?.takeIf { it.isNotBlank() }?.let { Face(it.trim(), true) }
    }

    /** [route] with the cross street the first of Google's steps heads for ("Head toward 4th St", [Route.stepHeads]) on its own
     *  departure. A step that names the road it starts on has none. */
    fun headed(route: Route, google: Route): Route {
        val head = google.stepHeads.firstOrNull()?.takeIf { it.on == null } ?: return route
        val street = head.toward?.substringBefore(", ")?.trim()?.takeIf { it.isNotEmpty() } ?: return route
        val leg = route.legs.firstOrNull() ?: return route
        val first = leg.maneuvers.firstOrNull()?.takeIf { it.type == ManeuverType.DEPART } ?: return route
        if (route.polyline.size < 2 || google.polyline.size < 2 || head.at.distanceTo(google.polyline.first()) > SAME_LINE_M) return route
        if (route.polyline !== google.polyline) {
            val p = RouteProjection.pointAt(google.polyline, RouteProjection.cumulative(google.polyline), SAME_WAY_M)
            val at = RouteProjection.alongMeters(route.polyline, RouteProjection.cumulative(route.polyline), p, SAME_LINE_M) ?: return route
            if (at > SAME_WAY_M * 3) return route
        }
        return route.copy(legs = listOf(leg.copy(maneuvers = listOf(first.copy(departToward = street)) + leg.maneuvers.drop(1))) + route.legs.drop(1))
    }
}
