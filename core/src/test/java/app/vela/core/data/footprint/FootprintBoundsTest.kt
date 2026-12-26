package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FootprintBoundsTest {
    private fun box(s: Double, w: Double, n: Double, e: Double) =
        listOf(LatLng(s, w), LatLng(s, e), LatLng(n, e), LatLng(n, w))

    @Test fun fijiAcrossTheLineIsFramedAroundLongitude180() {
        // Viti Levu side east of the line, Taveuni / Lau side west of it (-179.x), as OSM splits it.
        val b = FootprintBounds.of(listOf(box(-18.3, 177.3, -16.0, 180.0), box(-18.0, -180.0, -16.0, -178.0)))!!
        assertEquals(-18.3, b.south, 1e-9); assertEquals(-16.0, b.north, 1e-9)
        assertEquals(177.3, b.west, 1e-9); assertEquals(182.0, b.east, 1e-9)
        assertTrue("center near 180, not near 0", b.center.lng in 178.0..181.0)
    }

    @Test fun oneRingThatItselfCrossesTheLineIsUnwrapped() {
        val ring = listOf(LatLng(-1.0, 179.0), LatLng(-1.0, -179.0), LatLng(1.0, -179.0), LatLng(1.0, 179.0))
        val b = FootprintBounds.of(listOf(ring))!!
        assertEquals(179.0, b.west, 1e-9); assertEquals(181.0, b.east, 1e-9)
    }

    @Test fun chathamIslandsDoNotPullNewZealandsFrame() {
        val nz = listOf(box(-47.3, 166.4, -40.5, 174.3), box(-41.6, 172.6, -34.4, 178.6))
        val chatham = box(-44.4, -177.3, -43.7, -176.1)
        val b = FootprintBounds.of(nz + listOf(chatham))!!
        assertEquals(166.4, b.west, 1e-9); assertEquals(178.6, b.east, 1e-9)
    }

    @Test fun chukotkaIsFramedWithRussiaInsteadOfWrappingTheGlobe() {
        val siberia = box(41.0, 27.0, 77.0, 180.0)
        val chukotka = box(62.0, -180.0, 69.0, -169.5)
        val b = FootprintBounds.of(listOf(siberia, chukotka))!!
        assertEquals(27.0, b.west, 1e-9); assertEquals(190.5, b.east, 1e-9)
    }

    @Test fun aleutiansDoNotPullTheUnitedStatesFrame() {
        val lower48 = box(24.5, -125.0, 49.4, -66.9)
        val alaska = box(54.0, -170.0, 71.4, -130.0)
        val aleutians = box(51.2, 172.4, 52.9, 180.0)
        val b = FootprintBounds.of(listOf(lower48, alaska, aleutians))!!
        assertEquals(-170.0, b.west, 1e-9); assertEquals(-66.9, b.east, 1e-9)
    }

    @Test fun anOrdinaryAreaAndNothingAtAll() {
        val b = FootprintBounds.of(listOf(box(10.0, 20.0, 12.0, 25.0)))!!
        assertEquals(20.0, b.west, 1e-9); assertEquals(25.0, b.east, 1e-9)
        assertNull(FootprintBounds.of(emptyList()))
    }
}
