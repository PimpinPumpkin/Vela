package app.vela.data

import org.junit.Assert.assertEquals
import org.junit.Test

class RoadFeaturesTest {
    @Test fun theNewestGoesLastAndTheOldestLeaves() {
        val held = mapOf("a" to 1, "b" to 2, "c" to 3)
        assertEquals(listOf("b", "c", "a"), held.withNewest("a", 1, 3).keys.toList())
        assertEquals(mapOf("b" to 2, "c" to 3, "d" to 4), held.withNewest("d", 4, 3))
    }

    @Test fun aReadUnderWayKeepsItsRegions() {
        val held = mapOf("a" to 1)
        val reading = held.values.iterator()
        held.withNewest("a", 2, 1)
        assertEquals(1, reading.next())
    }
}
