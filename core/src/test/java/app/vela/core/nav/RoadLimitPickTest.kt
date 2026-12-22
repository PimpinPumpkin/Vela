package app.vela.core.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoadLimitPickTest {
    private val freeway = LimitedRoad(100.0, 4.0, 0.0) // runs north, 4 m from the fix
    private val under = LimitedRoad(20.0, 0.5, 90.0) // a cycleway that passes under the bridge

    @Test fun `a road that crosses under the car loses to the one it drives on, both ways`() {
        assertEquals(100.0, RoadLimitPick.pick(listOf(under, freeway), 2.0, 20.0)!!, 0.0)
        assertEquals(100.0, RoadLimitPick.pick(listOf(under, freeway), 182.0, 20.0)!!, 0.0)
    }

    @Test fun `a cycleway beside the road loses to it`() {
        val beside = LimitedRoad(20.0, 3.3, 5.0)
        val ramp = LimitedRoad(60.0, 8.0, 3.0) // the car is in the far lane, so the cycleway is nearer
        assertEquals(60.0, RoadLimitPick.pick(listOf(beside, ramp), 4.0, 20.0)!!, 0.0)
    }

    @Test fun `a slow street with nothing faster near keeps its limit`() {
        val lane = LimitedRoad(20.0, 2.0, 0.0)
        assertEquals(20.0, RoadLimitPick.pick(listOf(lane, LimitedRoad(60.0, 18.0, 0.0)), 0.0, 6.0)!!, 0.0)
    }

    @Test fun `standing or without a course the nearest road counts`() {
        val side = LimitedRoad(40.0, 1.0, 90.0)
        val main = LimitedRoad(50.0, 4.0, 0.0)
        assertEquals(40.0, RoadLimitPick.pick(listOf(side, main), 2.0, 0.5)!!, 0.0)
        assertEquals(40.0, RoadLimitPick.pick(listOf(side, main), null, 20.0)!!, 0.0)
    }

    @Test fun `only crossing roads give no limit, a road of unknown direction does`() {
        assertNull(RoadLimitPick.pick(listOf(under), 2.0, 20.0))
        assertNull(RoadLimitPick.pick(emptyList(), 2.0, 20.0))
        assertEquals(30.0, RoadLimitPick.pick(listOf(LimitedRoad(30.0, 3.0, null)), 90.0, 10.0)!!, 0.0)
    }

    @Test fun `two roads are at most 90 degrees apart`() {
        assertEquals(10.0, RoadLimitPick.angle(5.0, 175.0), 1e-9)
        assertEquals(90.0, RoadLimitPick.angle(0.0, 90.0), 1e-9)
        assertEquals(0.0, RoadLimitPick.angle(45.0, 225.0), 1e-9)
    }
}
