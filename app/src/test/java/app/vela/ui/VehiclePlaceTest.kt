package app.vela.ui

import app.vela.core.model.LatLng
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The placement fix in [LiveVehicles]: a fix with no shape snaps to a street, a shape rides on the driving side. Davis, California (right-hand traffic). */
class VehiclePlaceTest {
    private val lat0 = 38.5449
    private val mLat = 111_320.0
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(38.5449))
    private val street = listOf(LatLng(lat0, -121.80), LatLng(lat0, -121.70)) // east-west

    @After fun reset() {
        LiveVehicles.placeOn = false
        VehicleRoads.setLinesForTest(emptyList(), emptyList())
        LiveVehicles.glides.clear()
    }

    private fun run(typeCode: Int, shape: List<LatLng>?, block: (LiveVehicles.Feed) -> Unit) {
        val feed = LiveVehicles.Feed("davis-place", 38.3, -122.0, 38.9, -121.2, "", "")
        LiveVehicles.glides.clear()
        try {
            LiveVehicles.indexes[feed.id] = mapOf("t1" to LiveVehicles.TripInfo("5", typeCode, "Davis", if (shape != null) "s1" else null))
            if (shape != null) {
                val (cum, total) = VehicleTrack.trackLengths(shape)
                LiveVehicles.shapeIndexes[feed.id] = mapOf("s1" to LiveVehicles.ShapeTrack(shape, cum.toDoubleArray(), total))
            }
            block(feed)
        } finally {
            LiveVehicles.indexes.remove(feed.id); LiveVehicles.shapeIndexes.remove(feed.id)
        }
    }

    private fun fix(dNorthM: Double) = LiveVehicles.Fix("v1", "t1", "5", lat0 + dNorthM / mLat, -121.75, 1000L)

    @Test fun aShapelessBusFixSnapsOntoTheNearestStreet() = run(3, null) { feed ->
        LiveVehicles.placeOn = true
        VehicleRoads.setLinesForTest(listOf(street), emptyList())
        LiveVehicles.acceptInto(feed, listOf(fix(12.0)), 1000L, 1_000L, 1000.0)
        val g = LiveVehicles.glides.getValue("v1")
        assertEquals(lat0, g.toLat, 1e-7)
        assertEquals(lat0, g.fromLat, 1e-7)
    }

    @Test fun theFixStandsWhenNoStreetIsNearOrTheDialIsOff() = run(3, null) { feed ->
        VehicleRoads.setLinesForTest(listOf(street), emptyList())
        LiveVehicles.acceptInto(feed, listOf(fix(12.0)), 1000L, 1_000L, 1000.0) // dial off (JVM default)
        assertEquals(lat0 + 12.0 / mLat, LiveVehicles.glides.getValue("v1").toLat, 1e-9)
        LiveVehicles.glides.clear()
        LiveVehicles.placeOn = true
        LiveVehicles.acceptInto(feed, listOf(fix(40.0)), 1000L, 1_000L, 1000.0) // 40 m: past the 20 m radius
        assertEquals(lat0 + 40.0 / mLat, LiveVehicles.glides.getValue("v1").toLat, 1e-9)
    }

    @Test fun aMetroNeverTakesAStreet() = run(1, null) { feed ->
        LiveVehicles.placeOn = true
        VehicleRoads.setLinesForTest(listOf(street), emptyList())
        LiveVehicles.acceptInto(feed, listOf(fix(8.0)), 1000L, 1_000L, 1000.0)
        assertEquals(lat0 + 8.0 / mLat, LiveVehicles.glides.getValue("v1").toLat, 1e-9)
    }

    @Test fun aBusOnAShapeRidesOnItsRightHandSide() = run(3, street) { feed ->
        LiveVehicles.placeOn = true
        LiveVehicles.acceptInto(feed, listOf(fix(0.0)), 1000L, 1_000L, 1000.0)
        val g = LiveVehicles.glides.getValue("v1")
        val track = LiveVehicles.drawTrackOf(g)
        assertNotNull(track)
        // The shape runs east, so the right of travel is south: 1.75 m.
        assertEquals(-1.75, (track!!.pts[0].lat - lat0) * mLat, 0.01)
        assertTrue(track.pts.size == street.size && track.totalM == g.shape!!.totalM)
        LiveVehicles.placeOn = false
        assertTrue(LiveVehicles.drawTrackOf(g) === g.shape)
    }
}
