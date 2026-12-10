package app.vela.core.replay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A nav trace's yaw rate, played back by time for a mock drive (SPEC 11.5 `gyroTrace`). */
class GyroPlaybackTest {

    private val tripTrace = """
        # Vela nav smoothness trace for one trip. No position data: bearings, along-route
        # distance, speed and frame timings. t_ms counts from the trip's start (its META time).
        ${TripNavTrace.COLUMNS}
        1000,10.0,8.00,40,90.0,90.0,90.0,,16.7,,
        1016,10.1,8.00,40,90.0,90.0,90.0,,16.7,12.5,
        1033,10.2,8.00,40,90.0,90.2,90.0,,16.7,-3.0,
        1050,10.3,8.00,40,90.0,90.2,90.0,,16.7,,
        900,10.4,8.00,40,90.0,90.2,90.0,,16.7,99.0,
        2000,20.0,8.00,40,90.0,90.2,90.0,,16.7,4.0,
    """.trimIndent()

    @Test fun `the rate at a time is the row at or before it`() {
        val g = GyroPlayback.parse(tripTrace.lineSequence())!!
        assertEquals("a row out of order is dropped", 5, g.rows)
        assertEquals(1000L, g.firstMs); assertEquals(2000L, g.lastMs)
        assertTrue("before the first row", g.at(999).isNaN())
        assertTrue("a frame the arrow followed the road", g.at(1000).isNaN())
        assertEquals(12.5f, g.at(1016), 0f)
        assertEquals(12.5f, g.at(1030), 0f)
        assertEquals(-3.0f, g.at(1033), 0f)
        assertTrue(g.at(1049).let { it == -3.0f })
        assertTrue(g.at(1050).isNaN())
        assertTrue("a gap in the drawing", g.at(1050 + GyroPlayback.GAP_MS + 1).isNaN())
        assertEquals(4.0f, g.at(2000 + GyroPlayback.GAP_MS), 0f)
        assertTrue("past the end", g.at(2000 + GyroPlayback.GAP_MS + 1).isNaN())
    }

    @Test fun `the shared export reads in seconds and stops at its events`() {
        val export = """
            # Vela nav smoothness trace. No position data: bearings, along-route
            t_s,progress_m,speed_mps,window_m,chord_deg,display_deg,camera_deg,frame_dt_s,gyro_dps
            0.0,1.0,5.0,40.0,10.0,10.0,10.0,0.016,
            0.5,2.0,5.0,40.0,10.0,10.0,10.0,0.016,7.25

            # events
            t_s,event
            0.6,reroute adopted
        """.trimIndent()
        val g = GyroPlayback.parse(export.lineSequence())!!
        assertEquals(2, g.rows)
        assertEquals(7.25f, g.at(600), 0f)
    }

    @Test fun `a file with no yaw column or no rows is not a trace`() {
        assertNull(GyroPlayback.parse("t_ms,progress_m\n1,2\n".lineSequence()))
        assertNull(GyroPlayback.parse("${TripNavTrace.COLUMNS}\n".lineSequence()))
        assertNull(GyroPlayback.parse("".lineSequence()))
    }
}
