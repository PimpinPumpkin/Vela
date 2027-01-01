package app.vela.core.data.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** The sweep that finds stops near each other gives the groups the plain walk over all pairs gives. */
class StopGroupingSweepTest {
    private val streets = listOf("Market St", "Mission Street", "5th Ave", "Powell St", "K St", "Capitol Mall", "Geary Blvd", "Van Ness Ave", "J St", "Folsom St")
    private val modes = listOf(listOf("BUS"), listOf("BUS"), listOf("TRAM"), listOf("SUBWAY"), listOf("REGIONAL_RAIL", "BUS"), listOf("LONG_DISTANCE"), emptyList())

    private fun city(count: Int, seed: Long): List<Transitous.MapStop> {
        val r = Random(seed)
        val out = ArrayList<Transitous.MapStop>()
        while (out.size < count) {
            val lat = 37.74 + r.nextDouble() * 0.06; val lon = -122.45 + r.nextDouble() * 0.08
            val a = streets[r.nextInt(streets.size)]; val b = streets[r.nextInt(streets.size)]
            // A corner has up to four stops of one to three feeds, some at one spot, some under a parent.
            val parent = if (r.nextInt(4) == 0) "p${out.size}" else null
            repeat(1 + r.nextInt(4)) {
                val feed = "feed${r.nextInt(3)}"
                val name = when (r.nextInt(4)) { 0 -> "$a & $b"; 1 -> "$b/$a"; 2 -> "$a Station"; else -> a }
                val off = if (r.nextInt(3) == 0) 0.0 else (r.nextDouble() - 0.5) * 0.002
                out += Transitous.MapStop(name = name, stopId = "${feed}_${1000000 + r.nextInt(400)}", parentId = parent?.let { "${feed}_$it" }, lat = lat + off, lon = lon + off, modes = modes[r.nextInt(modes.size)])
            }
        }
        return out
    }

    @Test fun `the sweep groups stops as the walk over all pairs does`() {
        for (seed in 1L..12L) {
            val stops = city(900, seed)
            val walk = Transitous.grouped(stops, nameMatch = true, osm = null, sweepFrom = Int.MAX_VALUE)
            val sweep = Transitous.grouped(stops, nameMatch = true, osm = null, sweepFrom = 2)
            assertEquals("city $seed", walk, sweep)
            assertTrue(sweep.size in 50 until stops.size)
        }
    }

    @Test fun `stops at one spot and in one line are all found`() {
        val same = List(80) { Transitous.MapStop(name = "Stop $it", stopId = "a_$it", lat = 38.58, lon = -121.49, modes = listOf("BUS")) }
        assertEquals(1, Transitous.grouped(same, osm = null).size)
        val north = List(80) { Transitous.MapStop(name = "Stop $it", stopId = "a_$it", lat = 38.58 + it * 0.01, lon = -121.49, modes = listOf("BUS")) }
        assertEquals(80, Transitous.grouped(north, osm = null).size)
    }

    @Test fun `a full table of names is emptied and fills again`() {
        repeat(9_000) { assertEquals("stop $it", Transitous.stopKey("Stop $it")) }
        assertEquals("market st|powell st", Transitous.stopKey("Powell St & Market St"))
        assertEquals("market st|powell st", Transitous.stopKey("Powell St & Market St"))
    }
}
