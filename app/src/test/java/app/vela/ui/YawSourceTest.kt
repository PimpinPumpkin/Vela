package app.vela.ui

import app.vela.core.replay.TripNavTrace
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The drive arrow's yaw source: the gyroscope, or with the adb dial `gyroTrace` a recorded nav
 *  trace played on the mock drive's clock (SPEC 11.5). */
class YawSourceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val trace = "# a trip's nav trace\n${TripNavTrace.COLUMNS}\n" +
        "1000,10.0,8.00,40,90.0,90.0,90.0,,16.7,,\n" +
        "1016,10.1,8.00,40,90.0,90.0,90.0,,16.7,12.5,\n" +
        "1033,10.2,8.00,40,90.0,90.2,90.0,,16.7,-3.0,\n"

    @Test fun `with the dial unset the arrow reads the gyroscope`() {
        val gyro = flowOf(1f, 2f)
        assertSame(gyro, YawSource.rates(gyro, null))
        assertNull(YawSource.load(null) { error("nothing is looked up") })
        assertNull(YawSource.load("  ") { error("nothing is looked up") })
        assertNull("a name that finds no file", YawSource.load("gone.csv") { null })
        assertNull("a file that is not a trace", YawSource.load("x.csv") { tmp.newFile("x.csv").apply { writeText("META,trip\n") } })
    }

    @Test fun `with a trace the arrow reads its rate on the mock drive's clock`() = runBlocking {
        val file = tmp.newFile("gyro.csv").apply { writeText(trace) }
        var asked: String? = null
        val played = YawSource.load(" gyro.csv ") { asked = it; file }!!
        assertEquals("gyro.csv", asked)
        var now = 0L
        var zero: Double? = null
        // Step the clock between readings: unset, then 16 ms and 33 ms into the trace's second.
        val seen = ArrayList<Float>()
        YawSource.rates(flowOf(99f), played, zero = { zero }, clock = { now }, periodMs = 1).take(4).collect { r ->
            seen += r
            when (seen.size) {
                1 -> { zero = 5000.0; now = 6016 } // MockDrive set gyroTraceAt: trace time 0 at 5000
                2 -> now = 6033
                3 -> now = 5500 // before the trace's first row
            }
        }
        assertTrue("no clock yet: the arrow follows the road", seen[0].isNaN())
        assertEquals(12.5f, seen[1], 0f)
        assertEquals(-3.0f, seen[2], 0f)
        assertTrue(seen[3].isNaN())
    }
}
