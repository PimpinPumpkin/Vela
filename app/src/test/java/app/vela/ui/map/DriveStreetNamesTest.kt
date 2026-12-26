package app.vela.ui.map

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class DriveStreetNamesTest {
    private fun at(eastM: Double, northM: Double) = LatLng(38.5 + northM / 111_320.0, -121.7 + eastM / 87_120.0)

    @Test fun theFilterChangesOnceInABlock() {
        assertEquals(listOf(0, 0, 0, 1, 2), listOf(Double.NaN, 0.0, 7_999.0, 8_000.0, 17_000.0).map(DriveStreetNames::block))
    }

    @Test fun aStraightRoadIsItsTwoEndsAndABendStays() {
        val straight = (0..100).map { at(it * 20.0, 0.0) }
        assertTrue(DriveStreetNames.corridor(straight, 0).size <= 3)
        val bend = straight + (1..100).map { at(2_000.0, it * 20.0) }
        val thin = DriveStreetNames.corridor(bend, 0)
        assertTrue("corner lost: $thin", at(2_000.0, 0.0) in thin)
        assertEquals(bend.first(), thin.first())
        assertEquals(bend.last(), thin.last())
    }

    @Test fun aLongRouteIsCutToTheBlockAndWhatFollows() {
        val route = (0..500).map { at(it * 100.0, 0.0) } // 50 km
        val second = DriveStreetNames.corridor(route, 1)
        assertTrue(second.first().lng in at(7_300.0, 0.0).lng..at(7_600.0, 0.0).lng)
        assertTrue(second.last().lng in at(19_900.0, 0.0).lng..at(20_300.0, 0.0).lng)
        assertTrue(DriveStreetNames.corridor(emptyList(), 0).isEmpty())
    }

    @Test fun `a line moved into its lane is the same road, another street is not`() {
        val road = (0..50).map { LatLng(38.54, -121.74 + it * 0.001) }
        val lane = road.map { LatLng(it.lat + 0.00005, it.lng) }
        assertTrue(DriveStreetNames.sameRoad(road, lane))
        assertFalse(DriveStreetNames.sameRoad(road, road.mapIndexed { i, p -> if (i in 20..30) LatLng(p.lat + 0.002, p.lng) else p }))
        assertFalse("another destination", DriveStreetNames.sameRoad(road, road.take(30)))
        assertFalse(DriveStreetNames.sameRoad(emptyList(), road))
    }
}
