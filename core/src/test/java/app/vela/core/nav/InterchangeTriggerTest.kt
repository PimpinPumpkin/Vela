package app.vela.core.nav

import app.vela.core.model.ManeuverType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The interchange window on synthetic distances: ramp, fork, keep and merge maneuvers open it
 * from the speed based start distance until 100 m past, everything else stays shut.
 */
class InterchangeTriggerTest {
    @Test
    fun rampOpensAtTownSpeed() {
        // 12 m/s opens 300 m out: active at 300, shut at 301.
        assertTrue(InterchangeTrigger.isActive(ManeuverType.RAMP_RIGHT, 300.0, 12.0))
        assertFalse(InterchangeTrigger.isActive(ManeuverType.RAMP_RIGHT, 301.0, 12.0))
    }

    @Test
    fun divergeOpensAtFreewaySpeed() {
        // 28 m/s opens 700 m out: active at 700, shut at 701.
        assertTrue(InterchangeTrigger.isActive(ManeuverType.FORK_RIGHT, 700.0, 28.0))
        assertFalse(InterchangeTrigger.isActive(ManeuverType.FORK_RIGHT, 701.0, 28.0))
    }

    @Test
    fun startDistanceFollowsSpeed() {
        assertEquals(300.0, InterchangeTrigger.startDistance(0.0), 0.0)
        assertEquals(300.0, InterchangeTrigger.startDistance(8.0), 0.0)
        assertEquals(300.0, InterchangeTrigger.startDistance(12.0), 0.0)
        assertEquals(343.75, InterchangeTrigger.startDistance(13.0), 0.0)
        assertEquals(650.0, InterchangeTrigger.startDistance(20.0), 0.0)
        assertEquals(700.0, InterchangeTrigger.startDistance(25.0), 0.0)
        assertEquals(700.0, InterchangeTrigger.startDistance(40.0), 0.0)
    }

    @Test
    fun highwayOpensAbout650mOut() {
        // 20 m/s opens 650 m out: active at 650, shut at 651.
        assertTrue(InterchangeTrigger.isActive(ManeuverType.FORK_RIGHT, 650.0, 20.0))
        assertFalse(InterchangeTrigger.isActive(ManeuverType.FORK_RIGHT, 651.0, 20.0))
    }

    @Test
    fun closeup2ReferenceMomentsAreActive() {
        // vref-1016 (Hillcrest to Lakeside exit, 20 m/s): the reference is already in its
        // close-up about 600 m and 530 m before the exit, where the old 25 s window stayed shut.
        assertTrue(InterchangeTrigger.isActive(ManeuverType.RAMP_RIGHT, 600.0, 20.0))
        assertTrue(InterchangeTrigger.isActive(ManeuverType.RAMP_RIGHT, 530.0, 20.0))
    }

    @Test
    fun staysOpenPastTheManeuver() {
        assertTrue(InterchangeTrigger.isActive(ManeuverType.MERGE, 0.0, 20.0))
        assertTrue(InterchangeTrigger.isActive(ManeuverType.MERGE, -100.0, 20.0))
        assertFalse(InterchangeTrigger.isActive(ManeuverType.MERGE, -101.0, 20.0))
    }

    @Test
    fun allTriggerTypesOpen() {
        for (t in InterchangeTrigger.TRIGGER_TYPES) {
            assertTrue(t.name, InterchangeTrigger.isActive(t, 100.0, 15.0))
        }
    }

    @Test
    fun mainlineTurnsAndRoundaboutsStayShut() {
        val shut = listOf(
            ManeuverType.CONTINUE,
            ManeuverType.STRAIGHT,
            ManeuverType.TURN_LEFT,
            ManeuverType.TURN_RIGHT,
            ManeuverType.SLIGHT_LEFT,
            ManeuverType.SLIGHT_RIGHT,
            ManeuverType.SHARP_LEFT,
            ManeuverType.SHARP_RIGHT,
            ManeuverType.ROUNDABOUT,
            ManeuverType.EXIT_ROUNDABOUT,
            ManeuverType.UTURN,
            ManeuverType.DEPART,
            ManeuverType.ARRIVE,
            ManeuverType.UNKNOWN,
        )
        for (t in shut) {
            assertFalse(t.name, InterchangeTrigger.isActive(t, 100.0, 25.0))
            assertFalse(t.name, InterchangeTrigger.isActive(t, 0.0, 25.0))
        }
    }

    @Test
    fun nanAheadStaysShut() {
        assertFalse(InterchangeTrigger.isActive(ManeuverType.RAMP_RIGHT, Double.NaN, 20.0))
    }

    @Test
    fun targetMatchesActive() {
        assertEquals(1.0, InterchangeTrigger.target(ManeuverType.KEEP_RIGHT, 200.0, 15.0), 0.0)
        assertEquals(0.0, InterchangeTrigger.target(ManeuverType.TURN_RIGHT, 200.0, 15.0), 0.0)
    }
}
