package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The directions request with a departure in it (SPEC 4.9b). */
class DirectionsPbTest {
    private val pb = DirectionsPb.build(LatLng(38.5449, -121.7405), LatLng(38.5816, -121.4944), TravelMode.DRIVE, Calibration.DEFAULT.directionsPb)

    @Test fun `the departure goes in as a group of two and the block around it counts three more`() {
        val at = DirectionsPb.withDeparture(pb, 1_798_128_000L)!!
        assertTrue(at, "!17m1!3e1!19m2!2e2!3j1798128000!20m5" in at)
        val count = Regex("""!6m(\d+)(?=!1m5!18b1)""")
        assertEquals(count.find(pb)!!.groupValues[1].toInt() + 3, count.find(at)!!.groupValues[1].toInt())
        // Nothing else moves.
        assertEquals(pb, at.replace("!19m2!2e2!3j1798128000", "").replace(count.find(at)!!.value, count.find(pb)!!.value))
    }

    @Test fun `a template without its place has none`() {
        assertNull(DirectionsPb.withDeparture("!1m4!3m2!3d1!4d2!6e2", 1L))
        assertNull(DirectionsPb.withDeparture(pb.replace("!20m5", "!20m6"), 1L))
    }
}
