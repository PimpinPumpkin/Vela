package app.vela.ui.map

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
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

    @Test fun `a left turn's bubble reaches right from the corner`() {
        val c = turnCalloutFor(turn(ManeuverType.TURN_LEFT), line(left = true), "Oak Avenue", emptyList())!!
        assertEquals(TurnCallout.RIGHT, c.side)
        assertTrue(c.at.distanceTo(pt(0.0, 300.0)) < 1.0)
        assertEquals(TurnCallout.LEFT, turnCalloutFor(turn(ManeuverType.SHARP_RIGHT), line(left = false), "Oak Avenue", emptyList())!!.side)
    }

    @Test fun `a light on the corner keeps the tail there and nudges the bubble along the cross street away from the turn`() {
        val c = turnCalloutFor(turn(ManeuverType.TURN_LEFT), line(left = true), "Oak Avenue", listOf(pt(0.0, 300.0)))!!
        // The new street runs west; the bubble is moved east on screen, a few dp, at any zoom.
        assertTrue(c.at.distanceTo(pt(0.0, 300.0)) < 1.0)
        assertEquals(90.0, c.nudgeDeg!!, 1.0)
        val r = turnCalloutFor(turn(ManeuverType.TURN_RIGHT), line(left = false), "Oak Avenue", listOf(pt(0.0, 300.0)))!!
        assertEquals(270.0, r.nudgeDeg!!, 1.0)
        // Clear of anything, no nudge.
        assertEquals(null, turnCalloutFor(turn(ManeuverType.TURN_LEFT), line(left = true), "Oak Avenue", emptyList())!!.nudgeDeg)
    }

    @Test fun `a roundabout exit keeps its bubble over its tail, stepping into the new street`() {
        val c = turnCalloutFor(turn(ManeuverType.EXIT_ROUNDABOUT), line(left = false), "Oak Avenue", listOf(pt(0.0, 300.0)))!!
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
