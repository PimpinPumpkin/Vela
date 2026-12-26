package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardRideTest {
    // A San Francisco stop, and rides boarding at it or a few blocks off.
    private val stop = LatLng(37.7694, -122.4292)
    private val here = LatLng(37.7695, -122.4291)
    private val blocksAway = LatLng(37.7760, -122.4400)

    private fun ride(name: String, board: LatLng, first: String) = TransitStep(
        mode = TransitMode.TRAM,
        line = TransitLine(name = name, mode = TransitMode.TRAM),
        boardStop = TransitStopTime(name = "Board", location = board),
        intermediateStops = listOf(TransitStopTime(name = first)),
    )

    @Test
    fun `the tapped line wins over a nearer ride of another line`() {
        val other = ride("J", here, "J stop")
        val same = ride("N-Judah", blocksAway, "N stop")
        assertEquals(same, BoardRide.pick("N", stop, listOf(other, same)))
    }

    @Test
    fun `among legs of the tapped line the one boarding here wins`() {
        val away = ride("N", blocksAway, "outbound")
        val near = ride("N", here, "inbound")
        assertEquals(near, BoardRide.pick("N", stop, listOf(away, near)))
    }

    @Test
    fun `no leg of the tapped line gives no stop list`() {
        val rides = listOf(ride("J", here, "J stop"), ride("KT", here, "KT stop"))
        assertNull(BoardRide.pick("N", stop, rides))
    }

    @Test
    fun `a board line with no label matches nothing`() {
        assertNull(BoardRide.pick(null, stop, listOf(ride("N", here, "N stop"))))
        assertNull(BoardRide.pick(" ", stop, listOf(ride("N", here, "N stop"))))
    }

    @Test
    fun `a label matches the whole name or its first token only`() {
        assertTrue(BoardRide.labelMatches("N", "N-Judah"))
        assertTrue(BoardRide.labelMatches("n", "N Judah"))
        assertTrue(BoardRide.labelMatches("42", "42"))
        assertTrue(BoardRide.labelMatches("KT", "KT/Ingleside"))
        assertFalse(BoardRide.labelMatches("1", "10"))
        assertFalse(BoardRide.labelMatches("1", "10 Townsend"))
        assertFalse(BoardRide.labelMatches("Judah", "N-Judah"))
        assertFalse(BoardRide.labelMatches("N", null))
    }
}
