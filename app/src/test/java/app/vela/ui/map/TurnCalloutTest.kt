package app.vela.ui.map

import app.vela.core.config.TuneOverride
import app.vela.core.data.AlprCamera
import app.vela.core.data.TrafficControl
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The blue turn bubble: its tail on the corner, the bubble reaching away from the turn. */
class TurnCalloutTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val k = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / k)

    /** North 300 m, then [type] 200 m: west for a left, east for a right. */
    private fun line(left: Boolean) = (0..30).map { pt(0.0, it * 10.0) } + (1..20).map { pt(if (left) -it * 10.0 else it * 10.0, 300.0) }

    private fun turn(type: ManeuverType) = Maneuver(type, "Turn onto Oak Avenue", pt(0.0, 300.0), 200.0, 20.0, road = "Oak Avenue")
    private fun light(e: Double, n: Double) = TrafficControl(pt(e, n), TrafficControl.Kind.SIGNAL)
    private fun stop(e: Double, n: Double) = TrafficControl(pt(e, n), TrafficControl.Kind.STOP)

    @Test fun `a left turn's bubble reaches right from the corner`() {
        val c = turnCalloutFor(turn(ManeuverType.TURN_LEFT), line(left = true), "Oak Avenue", emptyList(), emptyList())!!
        assertEquals(TurnCallout.RIGHT, c.side)
        assertTrue(c.at.distanceTo(pt(0.0, 300.0)) < 1.0)
        assertEquals(TurnCallout.LEFT, turnCalloutFor(turn(ManeuverType.SHARP_RIGHT), line(left = false), "Oak Avenue", emptyList(), emptyList())!!.side)
    }

    @Test fun `a camera on the corner keeps the tail there and nudges the bubble along the cross street away from the turn`() {
        val cam = listOf(AlprCamera(pt(0.0, 300.0)))
        val c = turnCalloutFor(turn(ManeuverType.TURN_LEFT), line(left = true), "Oak Avenue", emptyList(), cam)!!
        // The new street runs west; the bubble is moved east on screen, a few dp, at any zoom.
        assertTrue(c.at.distanceTo(pt(0.0, 300.0)) < 1.0)
        assertEquals(90.0, c.nudgeDeg!!, 1.0)
        val r = turnCalloutFor(turn(ManeuverType.TURN_RIGHT), line(left = false), "Oak Avenue", emptyList(), cam)!!
        assertEquals(270.0, r.nudgeDeg!!, 1.0)
        // Clear of anything, no nudge.
        assertEquals(null, turnCalloutFor(turn(ManeuverType.TURN_LEFT), line(left = true), "Oak Avenue", emptyList(), emptyList())!!.nudgeDeg)
    }

    @Test fun `a turn at a light shows it in the bubble, and the corner's drawn light is the one it shows`() {
        val at = turn(ManeuverType.TURN_LEFT).copy(lightAtTurn = true)
        val c = turnCalloutFor(at, line(left = true), "Oak Avenue", listOf(light(6.0, 292.0), light(0.0, 340.0)), emptyList())!!
        assertEquals(TurnCallout.LIGHT, c.control)
        assertEquals(pt(6.0, 292.0), c.controlAt)
        // Not drawn on the map, so not dodged: the tail on the corner and no nudge.
        assertEquals(null, c.nudgeDeg)
        assertTrue(c.at.distanceTo(pt(0.0, 300.0)) < 1.0)
    }

    @Test fun `a light the map does not draw on the corner leaves the bubble plain`() {
        val at = turn(ManeuverType.TURN_LEFT).copy(lightAtTurn = true)
        // 40 m back is another junction's light, and it stays on the map.
        val c = turnCalloutFor(at, line(left = true), "Oak Avenue", listOf(light(0.0, 260.0)), emptyList())!!
        assertEquals(null, c.control)
        assertEquals(null, c.controlAt)
        assertEquals(null, turnCalloutFor(at, line(left = true), "Oak Avenue", emptyList(), emptyList())!!.control)
    }

    @Test fun `a corner the route marks at a light and a stop sign but the map draws only the sign shows the sign`() {
        val at = turn(ManeuverType.TURN_RIGHT).copy(lightAtTurn = true, stopAtTurn = true)
        val c = turnCalloutFor(at, line(left = false), "Oak Avenue", listOf(stop(0.0, 290.0)), emptyList())!!
        assertEquals(TurnCallout.STOP, c.control)
        assertEquals(pt(0.0, 290.0), c.controlAt)
    }

    @Test fun `a light or stop sign drawn on the corner shows in the bubble with no mark on the route, a slight turn's too`() {
        for (type in listOf(ManeuverType.TURN_LEFT, ManeuverType.SLIGHT_LEFT)) {
            val c = turnCalloutFor(turn(type), line(left = true), "Oak Avenue", listOf(light(0.0, 300.0)), emptyList())!!
            assertEquals(TurnCallout.LIGHT, c.control)
            assertEquals(pt(0.0, 300.0), c.controlAt)
            assertEquals(null, c.nudgeDeg)
        }
        // A stop sign a few meters short of the corner, and one on its node.
        for (n in listOf(289.0, 303.0)) {
            val s = turnCalloutFor(turn(ManeuverType.TURN_RIGHT), line(left = false), "Oak Avenue", listOf(stop(0.0, n)), emptyList())!!
            assertEquals(TurnCallout.STOP, s.control)
            assertEquals(pt(0.0, n), s.controlAt)
        }
    }

    @Test fun `an unmarked stop sign past the corner is the new street's and stays on the map`() {
        val c = turnCalloutFor(turn(ManeuverType.TURN_RIGHT), line(left = false), "Oak Avenue", listOf(stop(12.0, 300.0)), emptyList())!!
        assertEquals(null, c.control)
        assertEquals(null, c.controlAt)
        assertEquals(270.0, c.nudgeDeg!!, 1.0)
    }

    @Test fun `an unmarked light nearer the step before's corner is that corner's`() {
        fun route(prevN: Double) = Route(
            line(left = true),
            listOf(app.vela.core.model.RouteLeg(500.0, 50.0, null, listOf(
                Maneuver(ManeuverType.DEPART, "Head north", pt(0.0, 0.0), prevN, 5.0),
                Maneuver(ManeuverType.TURN_RIGHT, "Turn right", pt(0.0, prevN), 300.0 - prevN, 5.0, road = "Elm Street"),
                turn(ManeuverType.TURN_LEFT),
            ))),
            500.0, 50.0, null,
        )
        val near = listOf(light(0.0, 278.0))
        assertEquals(null, turnCalloutFor(route(275.0), 2, "Oak Avenue", near, emptyList())!!.control)
        assertEquals(TurnCallout.LIGHT, turnCalloutFor(route(100.0), 2, "Oak Avenue", near, emptyList())!!.control)
    }

    @Test fun `a stop sign at the turn shows in the bubble, and a light wins over it`() {
        val atStop = turn(ManeuverType.TURN_RIGHT).copy(stopAtTurn = true)
        val s = turnCalloutFor(atStop, line(left = false), "Oak Avenue", listOf(stop(0.0, 290.0)), emptyList())!!
        assertEquals(TurnCallout.STOP, s.control)
        assertEquals(pt(0.0, 290.0), s.controlAt)
        assertEquals(null, s.nudgeDeg)
        // Both: the light, as the voice says it; the sign stays drawn and the bubble steps off it.
        val both = turnCalloutFor(atStop.copy(lightAtTurn = true), line(left = false), "Oak Avenue", listOf(stop(0.0, 290.0), light(0.0, 300.0)), emptyList())!!
        assertEquals(TurnCallout.LIGHT, both.control)
        assertEquals(pt(0.0, 300.0), both.controlAt)
        assertEquals(270.0, both.nudgeDeg!!, 1.0)
    }

    @Test fun `a camera on the corner still moves a bubble that shows the light`() {
        val at = turn(ManeuverType.TURN_LEFT).copy(lightAtTurn = true)
        val c = turnCalloutFor(at, line(left = true), "Oak Avenue", listOf(light(0.0, 300.0)), listOf(AlprCamera(pt(3.0, 303.0))))!!
        assertEquals(TurnCallout.LIGHT, c.control)
        assertEquals(90.0, c.nudgeDeg!!, 1.0)
    }

    @Test fun `the sign's tile sits at the tail's end, or where the language starts reading over a centered tail`() {
        assertTrue(turnTileLeft(TurnCallout.RIGHT, rtl = false))
        assertTrue(turnTileLeft(TurnCallout.RIGHT, rtl = true))
        assertFalse(turnTileLeft(TurnCallout.LEFT, rtl = false))
        assertFalse(turnTileLeft(TurnCallout.LEFT, rtl = true))
        assertTrue(turnTileLeft(TurnCallout.CENTER, rtl = false))
        assertFalse(turnTileLeft(TurnCallout.CENTER, rtl = true))
    }

    @Test fun `the dial at 0 keeps the bubble plain and stepping off the corner's light`() {
        TuneOverride.reader = { key -> if (key == "lightInBubble") 0.0 else null }
        try {
            val at = turn(ManeuverType.TURN_LEFT).copy(lightAtTurn = true)
            val c = turnCalloutFor(at, line(left = true), "Oak Avenue", listOf(light(0.0, 300.0)), emptyList())!!
            assertEquals(null, c.control)
            assertEquals(null, c.controlAt)
            assertEquals(90.0, c.nudgeDeg!!, 1.0)
        } finally {
            TuneOverride.reader = null
        }
    }

    @Test fun `a roundabout exit keeps its bubble over its tail, stepping into the new street`() {
        val c = turnCalloutFor(turn(ManeuverType.EXIT_ROUNDABOUT), line(left = false), "Oak Avenue", listOf(light(0.0, 300.0)), emptyList())!!
        assertEquals(TurnCallout.CENTER, c.side)
        assertTrue("${c.at}", c.at.lng > pt(0.0, 300.0).lng)
    }

    // The room check (user drive 2026-12-02): a 1080 px map, a 300 px bubble, 20 px to the edge.
    private val R = TurnCallout.RIGHT
    private val L = TurnCallout.LEFT
    private fun side(own: String, shown: String, x: Float) = turnCalloutSide(own, shown, x, 1080f, 300f, 20f, 40f)

    @Test fun `a left turn's bubble reaches right while it fits`() {
        assertEquals(R, side(R, R, 500f))
        assertEquals(R, side(R, R, 760f))
    }

    @Test fun `near the right edge it goes left, and comes back once there is room to spare`() {
        assertEquals(L, side(R, R, 900f))
        assertEquals(L, side(R, L, 740f)) // fits by 20 px, not by the 40 px slack: stays left
        assertEquals(R, side(R, L, 700f))
    }

    @Test fun `a right turn's bubble near the left edge goes right`() {
        assertEquals(L, side(L, L, 400f))
        assertEquals(R, side(L, L, 150f))
    }

    @Test fun `no room either side, a corner off screen, or a centered bubble keeps what is shown`() {
        assertEquals(R, turnCalloutSide(R, R, 500f, 600f, 590f, 20f, 40f))
        assertEquals(L, side(R, L, 1200f))
        assertEquals(L, side(R, L, -5f))
        assertEquals(TurnCallout.CENTER, side(TurnCallout.CENTER, TurnCallout.CENTER, 1000f))
    }
}
