package app.vela.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.GZIPInputStream

/** [PaintedRoads.build] gives identical marks for the same streets whatever order the ways and nodes arrive in. */
class PaintedRoadsDeterminismTest {
    private fun check(city: String, country: String) {
        val r = PaintedRoads.parse(GZIPInputStream(checkNotNull(javaClass.getResourceAsStream("/streetpaint/$city.json.gz"))))
        val ways = r.ways.map { it.way }.take(400); val nodes = r.nodes.map { it.node }
        val first = PaintedRoads.build(ways, nodes, country = country)
        assertTrue("$city: marks", first.size > 20)
        repeat(2) { assertEquals("$city repeat", first, PaintedRoads.build(ways, nodes, country = country)) }
        PaintedRoads.canonicalOrder = true
        try {
            val canon = PaintedRoads.build(ways, nodes, country = country)
            for (seed in 1L..3L) {
                val rnd = java.util.Random(seed)
                assertEquals("$city seed $seed", canon, PaintedRoads.build(ways.shuffled(rnd), nodes.shuffled(rnd), country = country))
            }
        } finally { PaintedRoads.canonicalOrder = false }
    }

    @Test fun davis() = check("davis", "US")
    @Test fun london() = check("london", "GB")
}
