package app.vela.core

import app.vela.core.data.RouteGeometry
import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A ferry leg on a walk or a ride says so (issue #824). The open foot router marks the leg with
 * mode "ferry", the bicycle router with the intersection class "ferry" and mode "pushing bike";
 * both reach Vela as a "notification" step named after the ferry, which read "Turn straight onto
 * <ferry name>" and looked like a walk across the river.
 */
class FerryStepTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private fun east(m: Double) = LatLng(lat, lng0 + m / (111_320.0 * Math.cos(Math.toRadians(lat))))

    private fun step(type: String, mod: String, at: LatLng, dist: Double, mode: String, name: String = "Elm St", classes: String = "") =
        """{"maneuver":{"type":"$type","modifier":"$mod","location":[${at.lng},${at.lat}]},"name":"$name","mode":"$mode","distance":$dist,"duration":60.0,"intersections":[{"classes":[$classes]}]}"""

    private fun route(walkMode: String, ferryMode: String, ferryClasses: String): List<Pair<ManeuverType, String>> {
        val poly = (0..3).map { east(it * 400.0) }
        val json = """{"distance":1200.0,"duration":180.0,"geometry":"${PolylineCodec.encode(poly, 6)}","legs":[{"steps":[
            ${step("depart", "right", poly[0], 400.0, walkMode)},
            ${step("notification", "straight", poly[1], 400.0, ferryMode, "River Ferry", ferryClasses)},
            ${step("notification", "straight", poly[2], 400.0, walkMode, "Elm St")},
            ${step("arrive", "left", poly[3], 0.0, walkMode)}]}]}"""
        return RouteGeometry.parseOsrmRoute(Json.parseToJsonElement(json).jsonObject)!!.maneuvers.map { it.type to it.instruction }
    }

    @Test fun `a walk across a ferry says to take the ferry`() {
        val steps = route("walking", "ferry", "")
        assertEquals(ManeuverType.STRAIGHT to "Take the ferry", steps[1])
        // Leaving the ferry is no turn: a silent continue, folded into the ferry step.
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.ARRIVE), steps.map { it.first })
    }

    @Test fun `a ride across a ferry says to take the ferry`() {
        val steps = route("cycling", "pushing bike", "\"ferry\"")
        assertEquals(ManeuverType.STRAIGHT to "Take the ferry", steps[1])
    }

    @Test fun `pushing the bike on a footway is not a ferry`() {
        val steps = route("cycling", "pushing bike", "")
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), steps.map { it.first })
        assertEquals("Continue onto River Ferry", RouteGeometry.osrmPhrase("notification", "straight", "River Ferry", null, null, null))
    }
    // ---- The on-phone router (ObfRouteEngine): OsmAnd's segments, a ferry way tagged route=ferry ----

    private fun turn(value: Int, angle: Float) = net.osmand.router.TurnType.valueOf(value, false).also { it.turnAngle = angle }

    private fun seg(turn: net.osmand.router.TurnType?, ferry: Boolean, road: String, at: LatLng, dist: Double) =
        app.vela.core.data.ObfRouteEngine.Seg(turn, ferry, road, null, null, at, dist, dist / 5.0)

    /** Road, ferry, road ashore, a right turn: [boardTurn] and [ashoreTurn] are OsmAnd's turns there. */
    private fun obfSteps(boardTurn: net.osmand.router.TurnType?, ashoreTurn: net.osmand.router.TurnType?, ferrySteps: Boolean = true): List<app.vela.core.model.Maneuver> {
        val poly = (0..4).map { east(it * 300.0) }
        val segs = listOf(
            seg(net.osmand.router.TurnType.straight(), false, "Elm St", poly[0], 300.0),
            seg(boardTurn, true, "River Ferry", poly[1], 300.0),
            seg(ashoreTurn, false, "Elm St", poly[2], 300.0),
            seg(turn(net.osmand.router.TurnType.TR, 90f), false, "Oak Ave", poly[3], 300.0),
        )
        return app.vela.core.data.ObfRouteEngine.maneuversOf(segs, poly, ferrySteps)
    }

    @Test fun `the on-phone router's straight-on ferry says to take the ferry`() {
        // OsmAnd puts no turn on a crossing that goes straight on: the ferry went unsaid.
        val ms = obfSteps(boardTurn = null, ashoreTurn = null)
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), ms.map { it.type })
        val ferry = ms[1]
        assertEquals("Take the ferry", ferry.instruction)
        assertEquals("Take the ferry", ferry.instructionNoRoad)
        assertEquals("River Ferry", ferry.road)
        assertEquals(east(300.0), ferry.location)
        // Leaving is a silent continue folded into the ferry step, its road kept as a rename.
        assertEquals(600.0, ferry.distanceMeters, 1e-9)
        assertEquals(listOf(300.0 to "Elm St"), ferry.renames.map { it.atMeters to it.road })
        assertEquals("Turn right onto Oak Ave", ms[2].instruction)
    }

    @Test fun `the on-phone router's ferry from a pier is no U-turn`() {
        // A ferry boarded from a pier came out "Make a U-turn onto <ferry name>".
        val ms = obfSteps(boardTurn = turn(net.osmand.router.TurnType.TU, 180f), ashoreTurn = null)
        assertEquals(ManeuverType.STRAIGHT to "Take the ferry", ms[1].type to ms[1].instruction)
        assertEquals(null, ms[1].roundaboutExit)
    }

    @Test fun `a turn ashore stays a turn and a turn on board is dropped`() {
        val ashore = obfSteps(boardTurn = null, ashoreTurn = turn(net.osmand.router.TurnType.TL, 85f))
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.TURN_LEFT, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), ashore.map { it.type })
        assertEquals("Turn left onto Elm St", ashore[2].instruction)
        assertEquals(300.0, ashore[1].distanceMeters, 1e-9)
        // Two ferry ways in a row (a crossing mapped in pieces): one step, the turn between them unsaid.
        val poly = (0..3).map { east(it * 300.0) }
        val ms = app.vela.core.data.ObfRouteEngine.maneuversOf(
            listOf(
                seg(null, false, "Elm St", poly[0], 300.0),
                seg(null, true, "River Ferry", poly[1], 300.0),
                seg(turn(net.osmand.router.TurnType.TR, 60f), true, "River Ferry", poly[2], 300.0),
            ),
            poly,
            ferrySteps = true,
        )
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.STRAIGHT, ManeuverType.ARRIVE), ms.map { it.type })
        assertEquals(600.0, ms[1].distanceMeters, 1e-9)
    }

    @Test fun `the obfFerry switch off keeps OsmAnd's own steps`() {
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.ARRIVE), obfSteps(null, null, ferrySteps = false).map { it.type })
        val pier = obfSteps(turn(net.osmand.router.TurnType.TU, 180f), null, ferrySteps = false)
        assertEquals(ManeuverType.UTURN, pier[1].type)
    }

    // The online bicycle router is Valhalla: its ferry entry (type 28) was folded away silently.
    @Test fun `a Valhalla ferry entry says to take the ferry`() {
        val (type, mod) = app.vela.core.data.ValhallaRouter.osrmGrammar(28, "River Ferry", false)
        assertEquals("Take the ferry", RouteGeometry.osrmPhrase(type, mod, "River Ferry", null, null, null))
        assertEquals(ManeuverType.STRAIGHT, RouteGeometry.osrmType(type, mod))
        assertEquals("continue" to "straight", app.vela.core.data.ValhallaRouter.osrmGrammar(29, "Elm St", false))
    }
}
