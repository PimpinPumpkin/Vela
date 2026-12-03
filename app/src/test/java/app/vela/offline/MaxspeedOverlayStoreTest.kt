package app.vela.offline

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaxspeedOverlayStoreTest {
    private val davis = LatLng(38.55, -121.74)

    @Test
    fun regionCoversUsesBboxWhenNoPolygonLoaded() {
        val ca = MaxspeedOverlayStore.Region("us/california", "https://example.com/ca.pmtiles", 32.5, -124.5, 42.0, -114.1)
        assertTrue(ca.covers(davis))
        assertFalse(ca.covers(LatLng(45.5, -122.6)))
    }

    @Test
    fun antimeridianSpanningBboxDoesNotCoverDavisWithoutPolygon() {
        val ak = MaxspeedOverlayStore.Region("us/alaska", "https://example.com/ak.pmtiles", 51.0, -179.9, 71.5, 179.9)
        assertFalse(ak.covers(davis))
        assertFalse(ak.covers(LatLng(55.0, -121.74)))
    }

    @Test
    fun smallestAreaRegionSortsFirst() {
        val us = MaxspeedOverlayStore.Region("us", "https://example.com/us.pmtiles", 24.5, -125.0, 49.4, -66.9)
        val ca = MaxspeedOverlayStore.Region("us/california", "https://example.com/ca.pmtiles", 32.5, -124.5, 42.0, -114.1)
        val sorted = listOf(us, ca).filter { it.covers(davis) }.sortedBy { it.area() }
        assertEquals(listOf("us/california", "us"), sorted.map { it.id })
    }
}
