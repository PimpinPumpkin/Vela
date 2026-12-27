package app.vela.core.nav

import app.vela.core.model.LatLng
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RampBendTest {
    // North along a line in Davis, then straight on, or off to the north east.
    private val fork = LatLng(38.5500, -121.7400)
    private val before = LatLng(38.5480, -121.7400)

    private fun bend(after: LatLng): Double? {
        val line = listOf(before, fork, after)
        return RampBend.bendAt(line, RouteProjection.cumulative(line), fork)
    }

    @Test
    fun `a line that runs on is a fork, one that turns off is not`() {
        assertTrue(RampBend.isFork(bend(LatLng(38.5520, -121.7399))))
        assertFalse(RampBend.isFork(bend(LatLng(38.5520, -121.7380))))
    }

    @Test
    fun `a point off the line has no bend`() {
        val line = listOf(before, fork)
        assertNull(RampBend.bendAt(line, RouteProjection.cumulative(line), LatLng(38.5600, -121.7000)))
    }
}
