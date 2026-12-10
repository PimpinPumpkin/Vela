package app.vela.data

import app.vela.core.model.LatLng
import app.vela.offline.CellStore
import app.vela.offline.RoutingRegion
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the posted limit is read: a downloaded region's routing file, or the streamed archives. */
class RoadLimitTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val california = RoutingRegion("us-california", "California", "", 0, 32.5, -124.5, 42.0, -114.1)
    private val delaware = RoutingRegion("us-delaware", "Delaware", "", 0, 38.4, -75.8, 39.9, -75.0)
    private val never: () -> Boolean = { error("the router is asked only with no catalog") }

    @Test fun anInstalledRegionHoldingThePointAnswersFromThePhone() {
        assertTrue(RoadLimit.holdsRoads(davis, emptyList(), listOf(california, delaware), setOf("us-california"), never))
    }

    @Test fun aRegionNotInstalledOrElsewhereLeavesItToTheStreamedArchives() {
        assertFalse(RoadLimit.holdsRoads(davis, emptyList(), listOf(california, delaware), emptySet(), never))
        assertFalse(RoadLimit.holdsRoads(davis, emptyList(), listOf(california, delaware), setOf("us-delaware"), never))
    }

    @Test fun aGridCellHoldsItsBox() {
        val cell = CellStore.Installed("c1", "us-california", "California", 38.5, -121.8, 38.6, -121.7, 1, 2.0)
        assertTrue(RoadLimit.holdsRoads(davis, listOf(cell), listOf(california), emptySet(), never))
    }

    @Test fun withNoCatalogTheRouterDecides() {
        assertTrue(RoadLimit.holdsRoads(davis, emptyList(), emptyList(), emptySet()) { true })
        assertFalse(RoadLimit.holdsRoads(davis, emptyList(), emptyList(), emptySet()) { false })
    }
}
