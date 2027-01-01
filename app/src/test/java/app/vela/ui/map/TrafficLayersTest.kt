package app.vela.ui.map

import app.vela.core.traffic.TrafficLines
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficLayersTest {
    @Test fun `every road's line only grows as the map zooms in, and shows from its first level`() {
        for (rank in 0..5) for (z in TrafficLines.FROM[rank] until 20) {
            val a = TrafficLayers.width(rank, z); val b = TrafficLayers.width(rank, z + 1)
            assertTrue("rank $rank at $z: $a to $b", b >= a && a >= 0.4f)
        }
    }

    /** A tile that stands in for a closer one draws its lines as they are a level further out. */
    @Test fun `a level changes a line's width and place by about a pixel at most`() {
        for (rank in 0..5) for (z in TrafficLines.FROM[rank] until 20) {
            assertTrue(TrafficLayers.width(rank, z + 1) - TrafficLayers.width(rank, z) <= TrafficLayers.STEP_DP + 1e-3f)
            for (oneWay in listOf(false, true)) {
                val step = abs(TrafficLayers.aside(rank, z + 1, oneWay) - TrafficLayers.aside(rank, z, oneWay))
                assertTrue("rank $rank at $z, one way $oneWay: $step", step <= TrafficLayers.STEP_DP + 1e-3f)
            }
        }
    }

    @Test fun `the two directions of a road never lie on each other`() {
        for (rank in 0..5) for (z in TrafficLines.FROM[rank]..20) {
            assertTrue(2 * TrafficLayers.aside(rank, z, oneWay = false) >= TrafficLayers.width(rank, z))
        }
    }

    @Test fun `a bigger road's line is never thinner`() {
        for (z in 5..20) for (rank in 0 until 5) assertTrue(TrafficLayers.width(rank, z) >= TrafficLayers.width(rank + 1, z))
    }
}
