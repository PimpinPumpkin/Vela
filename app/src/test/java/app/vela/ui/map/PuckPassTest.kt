package app.vela.ui.map

import app.vela.core.config.TuneOverride
import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The arrow's snap onto a route that drives a street both ways on one line (SPEC 4.7, the drawn
 * arrow): out 267 m north to a U-turn and back the same way, Davis fixture. Both passes are the
 * same distance from a car on that street, and the nearest the search meets first is the way out.
 */
class PuckPassTest {

    private val start = LatLng(38.5449, -121.7405)
    private val turn = LatLng(38.5473, -121.7405)
    private val outAndBack = listOf(start, turn, start)
    private val oneWay = listOf(start, turn)

    private fun cum(line: List<LatLng>): DoubleArray {
        val c = DoubleArray(line.size)
        for (i in 1 until line.size) c[i] = c[i - 1] + line[i - 1].distanceTo(line[i])
        return c
    }

    private val car = LatLng(38.5460, -121.7405)

    @Test
    fun returningToTheMapAcquiresTheCurrentLegOnceEvenWithoutACourse() {
        val c = cum(outAndBack)
        val puck = NavPuck().apply {
            engaged = true
            stoppedAt = start
            kalman.update(14.0)
            settleToM = 5.0
        }
        val traveled = c.last() - start.distanceTo(car)
        // The old composition can run before collection delivers the latest location.
        assertFalse(puck.resumeAt(start, 0.0))
        assertFalse(puck.resumeAt(null, 0.0))
        assertTrue(puck.resumeAt(car, traveled))
        assertTrue(puck.jump && !puck.engaged && puck.settleToM.isNaN())
        assertEquals(0.0, puck.kalman.speed, 0.0)
        assertEquals(traveled, puck.progressM, 0.0)
        val snap = snapToRouteWindowed(car, null, outAndBack, c, puck.targetM - 25, puck.targetM + 150)
        assertEquals(traveled, snap!!.third, 0.01)
        assertFalse(puck.resumeAt(car.copy(), traveled + 1))
    }

    @Test
    fun aPausedDriveConsumesTheNewFixWithoutJumpingAgainWhenGuidanceResumes() {
        val puck = NavPuck().apply { stoppedAt = start }
        assertFalse(puck.takeResume(start))
        assertTrue(puck.takeResume(car))
        assertFalse(puck.jump)
        assertFalse(puck.resumeAt(turn, 267.0))
    }

    @Test
    fun theWindowIncludesBothEdgesEvenWithRepeatedVertices() {
        val line = listOf(start, turn, turn, turn, turn, turn, start)
        val c = cum(line)
        val edge = c[1]
        assertEquals(0f, snapToRouteWindowed(car, null, line, c, edge, edge)!!.second, 0.01f)
        assertEquals(180f, snapToRouteWindowed(car, 180f, line, c, edge, edge)!!.second, 0.01f)
        assertNull(snapToRouteWindowed(car, null, line, c, c.last() + 1, Double.POSITIVE_INFINITY))
    }

    @After
    fun clear() {
        TuneOverride.reader = null
    }

    @Test
    fun aCarOnTheWayBackIsDrawnOnTheWayBack() {
        val c = cum(outAndBack)
        val snap = snapToRouteWindowed(car, 180f, outAndBack, c, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)
        assertNotNull("the way back runs the car's way", snap)
        assertTrue("on the way back, past the U-turn: ${snap!!.third}", snap.third > c[1])
        assertEquals(180f, snap.second, 1f)
    }

    @Test
    fun aCarOnTheWayOutStaysOnTheWayOut() {
        val c = cum(outAndBack)
        val snap = snapToRouteWindowed(car, 0f, outAndBack, c, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)
        assertNotNull(snap)
        assertTrue("on the way out: ${snap!!.third}", snap.third < c[1])
    }

    @Test
    fun theDriveWindowFindsTheWayBackToo() {
        // Engaged at the U-turn, the window runs 25 m behind it and on ahead: both passes are in it.
        val c = cum(outAndBack)
        val snap = snapToRouteWindowed(car, 180f, outAndBack, c, c[1] - 25.0, c[1] + 150.0)
        assertNotNull(snap)
        assertTrue(snap!!.third > c[1])
    }

    @Test
    fun aCarThatTurnedOffIsStillFreed() {
        // Across the street, 90 degrees off both passes: not the other pass, a car leaving the route.
        val c = cum(outAndBack)
        assertNull(snapToRouteWindowed(car, 90f, outAndBack, c, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY))
    }

    @Test
    fun aCarAgainstARouteWithNoWayBackIsFreed() {
        val c = cum(oneWay)
        assertNull(snapToRouteWindowed(car, 180f, oneWay, c, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY))
    }

    @Test
    fun theDialOffFreesTheArrowAsBefore() {
        TuneOverride.reader = { key -> if (key == "puckPassByHeading") 0.0 else null }
        val c = cum(outAndBack)
        assertNull(snapToRouteWindowed(car, 180f, outAndBack, c, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY))
    }
}
