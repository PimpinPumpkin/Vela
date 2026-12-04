package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection

/**
 * The blue bubble naming the street the next turn enters (SPEC 4.9, Street callouts): where the tip
 * of its tail goes ([at]) and which way the bubble reaches from it ([side]). The tail sits on the
 * corner and the bubble reaches away from the turn, over the cross street the car does not take:
 * centered on the corner or on the new street, it covered the turn arrow's head.
 */
class TurnCallout(val at: LatLng, val label: String, val side: String, val nudgeDeg: Double? = null) {
    companion object {
        /** A left turn: the bubble reaches right of its tail. */
        const val RIGHT = "right"
        /** A right turn: the bubble reaches left of its tail. */
        const val LEFT = "left"
        /** Neither (a roundabout's exit): the bubble stands over its tail. */
        const val CENTER = "center"
    }
}

/** Steps away from the corner, tried in order, until no drawn light, stop sign or camera is
 *  within [TURN_CALLOUT_CLEAR_M] of the tail: a centered bubble stands over its tail and must
 *  clear the icon with its body. */
private val TURN_CALLOUT_STEPS_M = doubleArrayOf(0.0, 15.0, 30.0, 45.0, 60.0)
private const val TURN_CALLOUT_CLEAR_M = 30.0
/** A bubble reaching to one side keeps its tail on the corner. With a drawn light, stop sign or
 *  camera this near the corner it is moved on screen instead ([TurnCallout.nudgeDeg]), a fixed
 *  number of dp: stepped in meters along the street, the tail went 20 m out, which at the zoom
 *  the camera takes at a stop put the bubble off the screen's edge. */
private const val TURN_CALLOUT_SIDE_CLEAR_M = 15.0

/**
 * The callout for turn [m] on route line [poly], named [label], kept clear of [furniture] (the
 * drawn lights, stop signs and cameras). A left or right turn's tail stays on the corner; with
 * furniture there it gets [TurnCallout.nudgeDeg], the new street's direction mirrored through the
 * corner, along which the map moves the bubble a few dp, so it never lands on the arrow. Any other
 * turn steps into the new street, as before.
 */
internal fun turnCalloutFor(m: Maneuver?, poly: List<LatLng>, label: String, furniture: List<LatLng>): TurnCallout? {
    if (m == null) return null
    val side = when (m.type) {
        ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT -> TurnCallout.RIGHT
        ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT -> TurnCallout.LEFT
        else -> TurnCallout.CENTER
    }
    if (poly.size < 2) return TurnCallout(m.location, label, side)
    val cum = RouteProjection.cumulative(poly)
    val at = RouteProjection.alongMeters(poly, cum, m.location, 120.0) ?: return TurnCallout(m.location, label, side)
    val corner = RouteProjection.pointAt(poly, cum, at)
    fun spot(s: Double): LatLng {
        if (s <= 0.0) return corner
        val ahead = RouteProjection.pointAt(poly, cum, at + s)
        return if (side == TurnCallout.CENTER) ahead else LatLng(2 * corner.lat - ahead.lat, 2 * corner.lng - ahead.lng)
    }
    if (side != TurnCallout.CENTER) {
        if (furniture.none { it.distanceTo(corner) < TURN_CALLOUT_SIDE_CLEAR_M }) return TurnCallout(corner, label, side)
        val away = spot(20.0)
        val deg = Math.toDegrees(Math.atan2((away.lng - corner.lng) * Math.cos(Math.toRadians(corner.lat)), away.lat - corner.lat))
        return TurnCallout(corner, label, side, (deg + 360.0) % 360.0)
    }
    val p = TURN_CALLOUT_STEPS_M.asSequence().map(::spot).firstOrNull { q -> furniture.none { it.distanceTo(q) < TURN_CALLOUT_CLEAR_M } } ?: corner
    return TurnCallout(p, label, side)
}

/**
 * Which way a side bubble reaches now, from its corner at screen x [x] on a map [w] px wide: its
 * own side ([own], [TurnCallout.RIGHT] or [TurnCallout.LEFT]) when the bubble ([bubbleW] px) fits
 * there with [edge] px to spare, else the other side when that fits, else its own. Once moved
 * ([shown] is the other side) it goes back only with [slack] more room, so it does not flap at
 * the edge. A corner off the screen keeps what is shown.
 */
internal fun turnCalloutSide(own: String, shown: String, x: Float, w: Float, bubbleW: Float, edge: Float, slack: Float): String {
    if (own == TurnCallout.CENTER || w <= 0f || x < 0f || x > w) return shown
    val other = if (own == TurnCallout.RIGHT) TurnCallout.LEFT else TurnCallout.RIGHT
    fun room(side: String) = if (side == TurnCallout.RIGHT) w - edge - x else x - edge
    val need = if (shown == own) bubbleW else bubbleW + slack
    return when {
        room(own) >= need -> own
        room(other) >= bubbleW -> other
        else -> own
    }
}
