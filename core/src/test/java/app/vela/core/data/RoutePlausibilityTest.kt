package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutePlausibilityTest {
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)
    private val seattle = LatLng(47.6062, -122.3321)
    private val rome = LatLng(41.9028, 12.4964)
    private val lisbonCoast = LatLng(38.7807, -9.4977)

    private fun route(from: LatLng, to: LatLng, meters: Double) = Route(
        polyline = listOf(from, LatLng((from.lat + to.lat) / 2, (from.lng + to.lng) / 2), to),
        legs = emptyList(), distanceMeters = meters, durationSeconds = meters / 25.0, durationInTrafficSeconds = null, source = RouteSource.OSRM,
    )

    @Test fun anOriginSnappedAcrossAnOceanIsRejected() {
        // What the open router answers for Davis to Rome: Lisbon to Rome, about 2,550 km.
        val snapped = route(lisbonCoast, rome, 2_552_000.0)
        assertFalse(RoutePlausibility.plausible(snapped, davis, rome, TravelMode.DRIVE))
        assertFalse(RoutePlausibility.plausible(snapped, davis, rome, TravelMode.WALK))
        assertFalse(RoutePlausibility.plausible(snapped, davis, rome, TravelMode.BICYCLE))
        assertTrue(RoutePlausibility.filter(listOf(snapped, snapped), davis, rome, TravelMode.DRIVE).isEmpty())
    }

    @Test fun aDestinationSnappedAcrossAnOceanIsRejected() {
        assertFalse(RoutePlausibility.plausible(route(davis, lisbonCoast, 2_000_000.0), davis, rome, TravelMode.DRIVE))
    }

    @Test fun aRouteShorterThanTheStraightLineIsRejectedEvenWithGoodEnds() {
        // Ends match, but the length claims 3,000 km for a 9,800 km straight line.
        assertFalse(RoutePlausibility.plausible(route(davis, rome, 3_000_000.0), davis, rome, TravelMode.DRIVE))
    }

    @Test fun aLongRealRoadTripIsKept() {
        val lisbon = LatLng(38.7223, -9.1393)
        val vladivostok = LatLng(43.1155, 131.8855)
        assertTrue(RoutePlausibility.plausible(route(lisbon, vladivostok, 13_500_000.0), lisbon, vladivostok, TravelMode.DRIVE))
    }

    @Test fun aRouteFasterThanACarOverTheStraightLineIsRejected() {
        val r = route(davis, rome, 12_000_000.0).copy(durationSeconds = 20.0 * 3600)
        assertFalse(RoutePlausibility.plausible(r, davis, rome, TravelMode.DRIVE))
    }

    @Test fun normalDrivesAreKept() {
        assertTrue(RoutePlausibility.plausible(route(davis, seattle, 1_150_000.0), davis, seattle, TravelMode.DRIVE))
        assertTrue(RoutePlausibility.plausible(route(davis, sacramento, 24_000.0), davis, sacramento, TravelMode.DRIVE))
        assertEquals(2, RoutePlausibility.filter(listOf(route(davis, seattle, 1_150_000.0), route(davis, seattle, 1_200_000.0)), davis, seattle, TravelMode.DRIVE).size)
    }

    @Test fun aSmallSnapToTheNearestRoadIsKept() {
        // Origin 300 m off the road, destination 1 km off: a route starts and ends on roads.
        val o = LatLng(davis.lat + 0.0027, davis.lng)
        val d = LatLng(sacramento.lat + 0.009, sacramento.lng)
        assertTrue(RoutePlausibility.plausible(route(davis, sacramento, 24_000.0), o, d, TravelMode.DRIVE))
        assertTrue(RoutePlausibility.plausible(route(davis, sacramento, 24_000.0), o, d, TravelMode.WALK))
    }

    @Test fun transitAndLinelessRoutesAreNotJudged() {
        assertTrue(RoutePlausibility.plausible(route(lisbonCoast, rome, 1.0), davis, rome, TravelMode.TRANSIT))
        assertTrue(RoutePlausibility.plausible(route(lisbonCoast, rome, 1.0).copy(polyline = emptyList()), davis, rome, TravelMode.DRIVE))
    }
}
