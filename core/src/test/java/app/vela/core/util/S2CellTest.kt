package app.vela.core.util

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot

class S2CellTest {
    private fun km(a: LatLng, b: LatLng): Double {
        val dy = (a.lat - b.lat) * 111.0
        val dx = (a.lng - b.lng) * 111.0 * cos(Math.toRadians(a.lat))
        return hypot(dx, dy)
    }

    @Test fun `a feature id's cell lands by its place`() {
        // The Uffizi in Florence: the cell from its Google link against the museum's door.
        val uffizi = S2Cell.center(java.lang.Long.parseUnsignedLong("132a54008dc59081", 16))!!
        assertTrue(km(uffizi, LatLng(43.7678, 11.2553)) < 0.5)
        // A fixture id in the test files: the cell is in the same town as the fixture pin.
        val coop = S2Cell.center(java.lang.Long.parseUnsignedLong("8085299a7b6c6f0b", 16))!!
        assertTrue(km(coop, LatLng(38.5449, -121.7405)) < 5.0)
        assertEquals(30, S2Cell.level(java.lang.Long.parseUnsignedLong("132a54008dc59081", 16)))
    }

    @Test fun `a face cell and a bad id`() {
        // Face 0's whole cell is centered on the equator at longitude 0.
        val face0 = S2Cell.center(1L shl 60)!!
        assertEquals(0.0, face0.lat, 1e-9)
        assertEquals(0.0, face0.lng, 1e-9)
        assertEquals("1", S2Cell.toToken(1L shl 60))
        assertNull(S2Cell.center(0L))
    }

    @Test fun `cellId roundtrips across all six faces and level 10 tokens`() {
        val points = listOf(
            LatLng(0.0, 0.0),          // face 0 (+x)
            LatLng(10.0, 90.0),        // face 1 (+y)
            LatLng(85.0, 0.0),         // face 2 (+z)
            LatLng(10.0, 180.0),       // face 3 (-x)
            LatLng(38.5449, -121.7405),// face 4 (-y, Davis fixture)
            LatLng(-80.0, -45.0),      // face 5 (-z)
        )
        for (p in points) {
            val id30 = S2Cell.cellId(p.lat, p.lng, 30)
            assertEquals(30, S2Cell.level(id30))
            val c = S2Cell.center(id30)!!
            assertTrue("roundtrip mismatch for $p vs $c", km(p, c) < 0.01)
            val id10 = S2Cell.cellId(p.lat, p.lng, 10)
            assertEquals(10, S2Cell.level(id10))
            val tok = S2Cell.toToken(id10)
            assertTrue(tok.length in 1..16)
        }
        val boxTokens = S2Cell.cellsInBox(38.50, -121.80, 38.60, -121.70, level = 10)
        assertTrue(boxTokens.isNotEmpty())
        assertTrue(S2Cell.toToken(S2Cell.cellId(38.5449, -121.7405, 10)) in boxTokens)
    }
}
