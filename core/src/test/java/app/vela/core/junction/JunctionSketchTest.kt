package app.vela.core.junction

import app.vela.core.model.Lane
import app.vela.core.model.ManeuverType
import app.vela.core.model.RoundaboutGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JunctionSketchTest {
    private fun lane(valid: Boolean, vararg ind: String) = Lane(ind.toList(), valid)
    private val four = listOf(lane(false, "left"), lane(false, "straight"), lane(false, "straight"), lane(true, "right"))

    @Test fun noLanesNoCard() {
        assertNull(JunctionSketcher.build(ManeuverType.TURN_RIGHT, emptyList(), null, false, false))
    }

    @Test fun plainTwoLaneTurnNoCard() {
        val two = listOf(lane(false, "straight"), lane(true, "straight", "right"))
        assertNull(JunctionSketcher.build(ManeuverType.TURN_RIGHT, two, null, false, false))
    }

    @Test fun twoLanesWithDedicatedTurnLaneGetsCard() {
        val two = listOf(lane(false, "straight"), lane(true, "right"))
        assertNotNull(JunctionSketcher.build(ManeuverType.TURN_RIGHT, two, null, false, false))
    }

    @Test fun threeLanesGetCardAndExitBearing() {
        val s = JunctionSketcher.build(ManeuverType.TURN_RIGHT, four, null, false, false)!!
        assertEquals(4, s.lanes.size)
        assertEquals(90.0, s.exitBearingDeg, 0.0)
        assertTrue(s.lanes[3].valid)
        assertEquals(listOf(ArrowDir.RIGHT), s.lanes[3].arrows)
        assertFalse(s.leftHand)
        assertEquals(listOf(ArmKind.THROUGH, ArmKind.EXIT), s.arms.map { it.kind })
    }

    @Test fun highwayExitWithTwoLanesGetsCardOnlyAsHighway() {
        val two = listOf(lane(false, "straight"), lane(true, "slight right"))
        assertNotNull(JunctionSketcher.build(ManeuverType.RAMP_RIGHT, two, null, true, false))
        val plain = listOf(lane(false, "straight", "slight right"), lane(true, "straight", "slight right"))
        assertNull(JunctionSketcher.build(ManeuverType.RAMP_RIGHT, plain, null, false, false))
    }

    @Test fun mergeStraightArriveNeverGetACard() {
        for (t in listOf(ManeuverType.MERGE, ManeuverType.STRAIGHT, ManeuverType.CONTINUE, ManeuverType.ARRIVE, ManeuverType.UTURN)) {
            assertNull("$t", JunctionSketcher.build(t, four, null, true, false))
        }
    }

    @Test fun leftHandTrafficFromRouter() {
        assertTrue(JunctionSketcher.build(ManeuverType.TURN_LEFT, four, null, false, true)!!.leftHand)
    }

    @Test fun roundaboutNeedsItsShapeAndDrawsARing() {
        assertNull(JunctionSketcher.build(ManeuverType.ROUNDABOUT, four, null, false, false))
        val s = JunctionSketcher.build(ManeuverType.ROUNDABOUT, four, RoundaboutGeometry(90.0, true), false, null)!!
        assertTrue(s.ring)
        assertTrue(s.ringClockwise)
        assertTrue(s.leftHand) // clockwise circulation is left-hand traffic
        assertEquals(90.0, s.exitBearingDeg, 0.0)
        assertEquals(listOf(ArmKind.EXIT), s.arms.map { it.kind })
    }

    @Test fun unknownIndicationDrawsNoArrow() {
        assertNull(JunctionSketcher.arrowOf("unknown"))
        assertNull(JunctionSketcher.arrowOf("none"))
        assertEquals(ArrowDir.LEFT, JunctionSketcher.arrowOf("sharp left"))
    }

    @Test fun noneLaneDrawsAThroughArrowAndFreewayExitIsFlagged() {
        val l = listOf(lane(false, "none"), lane(false, "none"), lane(true, "slight right"), lane(true, "slight right"))
        val s = JunctionSketcher.build(ManeuverType.RAMP_RIGHT, l, null, true, false)!!
        assertEquals(listOf(ArrowDir.STRAIGHT), s.lanes[0].arrows)
        assertTrue(s.freeway)
        assertEquals(2, s.arms.first { it.kind == ArmKind.EXIT }.lanesEachWay) // the exit takes as many lanes as the data marks valid
        assertFalse(JunctionSketcher.build(ManeuverType.TURN_RIGHT, four, null, true, false)!!.freeway)
    }

    @Test fun keyChangesWithLanes() {
        val a = JunctionSketcher.build(ManeuverType.TURN_RIGHT, four, null, false, false)!!
        val b = JunctionSketcher.build(ManeuverType.TURN_RIGHT, four.reversed(), null, false, false)!!
        assertFalse(a.key == b.key)
    }

    @Test fun itComesTwelveSecondsBeforeBetween200And300Meters() {
        assertEquals(200.0, JunctionGate.showM(null), 0.0)
        assertEquals(200.0, JunctionGate.showM(13.0), 0.0)
        assertEquals(240.0, JunctionGate.showM(20.0), 0.0)
        assertEquals(300.0, JunctionGate.showM(30.0), 0.0)
        assertTrue(JunctionGate.visible(looking = false, offRoute = false, distanceM = 190.0, speedMps = 10.0, dismissed = false))
        assertFalse(JunctionGate.visible(looking = false, offRoute = false, distanceM = 480.0, speedMps = 29.0, dismissed = false))
        assertFalse(JunctionGate.visible(looking = true, offRoute = false, distanceM = 100.0, speedMps = 10.0, dismissed = false))
        assertFalse(JunctionGate.visible(looking = false, offRoute = true, distanceM = 100.0, speedMps = 10.0, dismissed = false))
        assertFalse(JunctionGate.visible(looking = false, offRoute = false, distanceM = 100.0, speedMps = 10.0, dismissed = true))
    }

    @Test fun aRoundaboutSaysWhichSideTrafficKeeps() {
        fun step(r: RoundaboutGeometry?) = app.vela.core.model.Maneuver(ManeuverType.TURN_LEFT, "", app.vela.core.model.LatLng(38.5, -121.7), 100.0, 10.0, roundabout = r)
        assertTrue(JunctionGate.leftHand(listOf(step(null), step(RoundaboutGeometry(90.0, true))), "US"))
        assertFalse(JunctionGate.leftHand(listOf(step(RoundaboutGeometry(90.0, false))), "GB"))
        assertTrue(JunctionGate.leftHand(listOf(step(null)), "gb"))
        assertFalse(JunctionGate.leftHand(listOf(step(null)), null))
    }
}
