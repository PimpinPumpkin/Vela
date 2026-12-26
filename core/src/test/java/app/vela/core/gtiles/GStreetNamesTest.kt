package app.vela.core.gtiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GStreetNamesTest {
    private fun named(y: Int, text: String, style: Int = 14291) =
        GName(intArrayOf(), style, 0, listOf(GText(text, style)), emptyList(), null, intArrayOf(0, y, 400, y), null, null)
    private fun tile(z: Int, vararg names: GName) = GTile(z, 1, 1, 2048, emptyList(), emptyList(), names.toList())

    @Test fun `a name is not written again within 200 dp of itself, and rail and water names are no streets`() {
        val got = GStreetNames.of(tile(18, named(100, "F St"), named(500, "F St"), named(600, "G St"), named(1900, "F St"), named(900, "Line", 19451), named(950, "Creek", 19550)))
        assertEquals(listOf("F St", "G St", "F St"), got.map { it.words }) // 200 dp of a 2048 unit tile are 1600 units
        assertTrue(GStreetNames.of(tile(12, named(100, "F St"))).isEmpty())
    }

    @Test fun `the letter style says how large a street is written`() {
        assertEquals(listOf("primary", "service", "minor"), GStreetNames.of(tile(18, named(0, "A", 4476), named(10, "B", 1953), named(20, "C"))).map { it.cls })
    }

    @Test fun `a short path gets room for its letters and keeps its middle`() {
        val p = intArrayOf(0, 0, 10, 0, 10, 10)
        assertEquals(listOf(-10, 0, 10, 0, 10, 20), GStreetNames.stretch(p, 40.0).toList())
        assertEquals(GStreetNames.middle(p).toList(), GStreetNames.middle(GStreetNames.stretch(p, 40.0)).toList())
        assertEquals(listOf(-10, 0, 0, 0, 20, 0), GStreetNames.stretch(intArrayOf(0, 0, 0, 0, 10, 0), 30.0).toList())
        assertEquals(p.toList(), GStreetNames.stretch(p, 5.0).toList())
    }
}
