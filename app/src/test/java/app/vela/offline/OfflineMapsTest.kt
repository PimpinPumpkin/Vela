package app.vela.offline

import org.junit.Assert.assertEquals
import org.junit.Test

/** The map along the route: one strip at a time, the newest route's. */
class OfflineMapsTest {
    @Test fun theNewestStripFinishingDeletesTheOlderOnes() {
        assertEquals(listOf(3L, 5L), OfflineMaps.stripsToDelete(7, listOf(3, 5, 7)))
    }

    @Test fun anOlderStripFinishingAfterARerouteDeletesItselfNotTheNewerOne() {
        // The first route's strip (5) is still downloading when a reroute starts strip 7, then
        // finishes first: 7 stays.
        assertEquals(listOf(5L), OfflineMaps.stripsToDelete(5, listOf(5, 7)))
    }

    @Test fun aStripAloneDeletesNothing() {
        assertEquals(emptyList<Long>(), OfflineMaps.stripsToDelete(4, listOf(4)))
    }
}
