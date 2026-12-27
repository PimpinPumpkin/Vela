package app.vela.ui.map

import app.vela.core.data.AlprCamera
import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import app.vela.ui.AppTune

/**
 * The blue bubble naming the street the next turn enters (SPEC 4.9, Street callouts): where the tip
 * of its tail goes ([at]) and which way the bubble reaches from it ([side]). The tail sits on the
 * corner and the bubble reaches away from the turn, over the cross street the car does not take:
 * centered on the corner or on the new street, it covered the turn arrow's head.
 *
 * [control] is the light or stop sign the turn is at ([LIGHT] or [STOP]), drawn in a white tile at
 * the bubble's tail end (`turnCardBitmap`), and [controlAt] the map's own glyph for it on the
 * corner, which the map leaves out while the bubble is up.
 */
class TurnCallout(
    val at: LatLng, val label: String, val side: String, val nudgeDeg: Double? = null,
    val control: String? = null, val controlAt: LatLng? = null,
) {
    companion object {
        /** A left turn: the bubble reaches right of its tail. */
        const val RIGHT = "right"
        /** A right turn: the bubble reaches left of its tail. */
        const val LEFT = "left"
        /** Neither (a roundabout's exit): the bubble stands over its tail. */
        const val CENTER = "center"
        /** The bubble shows a traffic light ([turnControl]). */
        const val LIGHT = "light"
        /** The bubble shows a stop sign ([turnControl]). */
        const val STOP = "stop"
    }
}

/**
 * Whether the light or stop sign's tile sits at the bubble's left end: the tail's end, as Google
 * draws it, so the glyph stands over the corner it marks. A bubble reaching right ([side]
 * [TurnCallout.RIGHT]) has its tail on the left; one reaching left has it on the right. A bubble
 * over its tail puts the tile where the app's language starts reading, the right in a
 * right-to-left one ([rtl]).
 */
internal fun turnTileLeft(side: String, rtl: Boolean): Boolean = when (side) {
    TurnCallout.RIGHT -> true
    TurnCallout.LEFT -> false
    else -> !rtl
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
/** A drawn light or stop sign this near the corner is the turn's: the radius that makes a light
 *  the turn's own and a stop sign the one held at the turn (`RouteGeometry.LIGHT_CLUSTER_M`,
 *  `STOP_AT_TURN_M`). */
private const val TURN_CALLOUT_CONTROL_M = 30.0

/** A stop sign the route does not mark counts for a turn up to this far past its corner: on the
 *  junction's own node, which the route's corner can miss by a couple of meters
 *  (`RouteProjection.STOP_JUNCTION_NODE_M`). Further on it stands on the new street. */
private const val TURN_CALLOUT_STOP_PAST_M = 5.0

/**
 * The light or stop sign turn [m] is at, for its bubble. First the ones the route marks
 * (`Maneuver.lightAtTurn`, then `stopAtTurn`, the voice's order in `NavEngine.lightCue`) that the
 * map also draws within [TURN_CALLOUT_CONTROL_M] of [corner], with the nearest such drawn one. A
 * mark with nothing of its kind drawn there shows nothing: a signal node the route counts beside
 * the junction can sit where the map draws only the stop sign, and the bubble must not show a
 * light on a corner with a stop sign.
 *
 * Then, on a turn to a side, a light or stop sign the map draws at the corner with no mark: the
 * marks are the voice's, which has none on a slight turn, in a parking lot or in a language with no
 * light phrase, and the sign drawn there would sit half under the bubble. It must be nearer this
 * corner than the steps' before and after ([others]), and a stop sign not past the corner
 * ([past]), where it holds other traffic. None while the `lightInBubble` dial is 0.
 */
private fun turnControl(
    m: Maneuver, corner: LatLng, controls: List<TrafficControl>, others: List<LatLng> = emptyList(), past: (LatLng) -> Boolean = { false },
): Pair<String, TrafficControl>? {
    // The dial puts the bubble back as it was: plain, and stepping off the corner's light.
    if (!AppTune.on("lightInBubble", true)) return null
    fun drawn(kind: TrafficControl.Kind) = controls.filter { it.kind == kind && it.loc.distanceTo(corner) < TURN_CALLOUT_CONTROL_M }
    val light = TurnCallout.LIGHT to TrafficControl.Kind.SIGNAL
    val stop = TurnCallout.STOP to TrafficControl.Kind.STOP
    for ((control, kind) in listOfNotNull(light.takeIf { m.lightAtTurn }, stop.takeIf { m.stopAtTurn })) {
        drawn(kind).minByOrNull { it.loc.distanceTo(corner) }?.let { return control to it }
    }
    if (sideOf(m) == TurnCallout.CENTER) return null
    for ((control, kind) in listOf(light, stop)) {
        drawn(kind).filter { c ->
            val d = c.loc.distanceTo(corner)
            others.none { it.distanceTo(c.loc) < d } && (kind != TrafficControl.Kind.STOP || d <= TURN_CALLOUT_STOP_PAST_M || !past(c.loc))
        }.minByOrNull { it.loc.distanceTo(corner) }?.let { return control to it }
    }
    return null
}

/** Which way turn [m]'s bubble reaches from its tail: away from the turn, or over it. */
private fun sideOf(m: Maneuver): String = when (m.type) {
    ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT, ManeuverType.SHARP_LEFT -> TurnCallout.RIGHT
    ManeuverType.TURN_RIGHT, ManeuverType.SLIGHT_RIGHT, ManeuverType.SHARP_RIGHT -> TurnCallout.LEFT
    else -> TurnCallout.CENTER
}

/** The callout for [route]'s step [step], with the corners of the steps either side of it, so a
 *  light that belongs to one of them stays on the map. */
internal fun turnCalloutFor(route: Route?, step: Int, label: String, controls: List<TrafficControl>, cameras: List<AlprCamera>): TurnCallout? {
    val steps = route?.maneuvers ?: return null
    val others = listOfNotNull(steps.getOrNull(step - 1)?.takeIf { it.type != ManeuverType.DEPART }, steps.getOrNull(step + 1)).map { it.location }
    return turnCalloutFor(steps.getOrNull(step), route.polyline, label, controls, cameras, others)
}

/**
 * The callout for turn [m] on route line [poly], named [label], kept clear of the drawn [controls]
 * and [cameras]. A turn at a light or a stop sign shows it in the bubble ([turnControl], which
 * leaves the ones nearer [others], the corners either side, alone; [TurnCallout.control]); its
 * drawn glyph is [TurnCallout.controlAt], which the map leaves out and the bubble does not dodge. A left or right turn's tail stays on the corner; with other furniture
 * there it gets [TurnCallout.nudgeDeg], the new street's direction mirrored through the corner,
 * along which the map moves the bubble a few dp, so it never lands on the arrow. Any other turn
 * steps into the new street, as before.
 */
internal fun turnCalloutFor(m: Maneuver?, poly: List<LatLng>, label: String, controls: List<TrafficControl>, cameras: List<AlprCamera>, others: List<LatLng> = emptyList()): TurnCallout? {
    if (m == null) return null
    val side = sideOf(m)
    val cum = if (poly.size < 2) null else RouteProjection.cumulative(poly)
    val at = cum?.let { RouteProjection.alongMeters(poly, it, m.location, 120.0) }
    if (cum == null || at == null) {
        val c = turnControl(m, m.location, controls, others)
        return TurnCallout(m.location, label, side, control = c?.first, controlAt = c?.second?.loc)
    }
    val corner = RouteProjection.pointAt(poly, cum, at)
    val before = RouteProjection.pointAt(poly, cum, at - TURN_CALLOUT_SIDE_CLEAR_M)
    val after = RouteProjection.pointAt(poly, cum, at + TURN_CALLOUT_SIDE_CLEAR_M)
    val c = turnControl(m, corner, controls, others) { it.distanceTo(after) < it.distanceTo(before) }
    val control = c?.first
    val shown = c?.second?.loc
    val furniture = controls.mapNotNull { f -> f.loc.takeIf { f !== c?.second } } + cameras.map { it.loc }
    fun spot(s: Double): LatLng {
        if (s <= 0.0) return corner
        val ahead = RouteProjection.pointAt(poly, cum, at + s)
        return if (side == TurnCallout.CENTER) ahead else LatLng(2 * corner.lat - ahead.lat, 2 * corner.lng - ahead.lng)
    }
    if (side != TurnCallout.CENTER) {
        if (furniture.none { it.distanceTo(corner) < TURN_CALLOUT_SIDE_CLEAR_M }) return TurnCallout(corner, label, side, control = control, controlAt = shown)
        val away = spot(20.0)
        val deg = Math.toDegrees(Math.atan2((away.lng - corner.lng) * Math.cos(Math.toRadians(corner.lat)), away.lat - corner.lat))
        return TurnCallout(corner, label, side, (deg + 360.0) % 360.0, control, shown)
    }
    val p = TURN_CALLOUT_STEPS_M.asSequence().map(::spot).firstOrNull { q -> furniture.none { it.distanceTo(q) < TURN_CALLOUT_CLEAR_M } } ?: corner
    return TurnCallout(p, label, side, control = control, controlAt = shown)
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
