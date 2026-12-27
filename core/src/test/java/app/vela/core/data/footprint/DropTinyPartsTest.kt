package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

class DropTinyPartsTest {
    private fun sq(lat: Double, lng: Double, d: Double) = RemoteArea(
        listOf(LatLng(lat, lng), LatLng(lat, lng + d), LatLng(lat + d, lng + d), LatLng(lat + d, lng)),
    )

    @Test fun specksNextToTheMainlandAreDroppedAndTheMainlandStays() {
        val parts = listOf(sq(64.0, -22.0, 6.0), sq(67.0, -18.0, 0.02), sq(66.5, -16.0, 1.0))
        assertEquals(2, PlaceFootprint().dropTinyParts(parts).size)
    }

    @Test fun aSinglePartIsNeverDropped() {
        assertEquals(1, PlaceFootprint().dropTinyParts(listOf(sq(0.0, 0.0, 0.001))).size)
    }
}
