package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopOfferTest {
    // Davis: a straight 870 m run east on Russell Blvd, two steps of a minute each.
    private val a = LatLng(38.5449, -121.7405)
    private val mid = LatLng(38.5449, -121.7355)
    private val b = LatLng(38.5449, -121.7305)
    private val off = LatLng(38.5600, -121.7405) // about 1.7 km north of the line

    private fun route(traffic: Double? = null, steps: Boolean = true): Route {
        val dist = a.distanceTo(mid) + mid.distanceTo(b)
        val list = if (!steps) emptyList() else listOf(
            Maneuver(ManeuverType.DEPART, "go", a, 435.0, 60.0),
            Maneuver(ManeuverType.ARRIVE, "go", mid, 435.0, 60.0),
        )
        return Route(
            polyline = listOf(a, mid, b),
            legs = listOf(RouteLeg(dist, 120.0, traffic, list)),
            distanceMeters = dist,
            durationSeconds = 120.0,
            durationInTrafficSeconds = traffic,
        )
    }

    @Test fun `the time to the stop is the share of the step it lies in`() {
        assertEquals(60.0, StopOffer.timeToStopSeconds(route(), mid)!!, 3.0)
        assertEquals(120.0, StopOffer.timeToStopSeconds(route(), b)!!, 3.0)
    }

    @Test fun `the time to the stop counts the traffic`() {
        assertEquals(120.0, StopOffer.timeToStopSeconds(route(traffic = 240.0), mid)!!, 4.0)
    }

    @Test fun `without steps the time goes by the distance`() {
        assertEquals(60.0, StopOffer.timeToStopSeconds(route(steps = false), mid)!!, 8.0)
    }

    @Test fun `a place off the priced line has no time and no line`() {
        assertNull(StopOffer.timeToStopSeconds(route(), off))
        assertTrue(StopOffer.previewLine(listOf(a, mid, b), off).isEmpty())
    }

    @Test fun `the line runs from the car to the stop`() {
        assertEquals(listOf(a, mid), StopOffer.previewLine(listOf(a, mid, b), mid))
        val beside = LatLng(mid.lat + 0.0005, mid.lng) // 56 m north of the road
        assertEquals(listOf(a, mid, beside), StopOffer.previewLine(listOf(a, mid, b), beside))
    }

    @Test fun `the frame holds the stop and the road near it, and never less than 200 m`() {
        val box = StopOffer.frameBox(mid, listOf(a, mid, b))
        assertTrue(box.minLng <= a.lng && box.maxLng >= b.lng)
        assertTrue(mid.lat in box.minLat..box.maxLat)
        val alone = StopOffer.frameBox(mid, emptyList())
        assertTrue((alone.maxLat - alone.minLat) * 111_320.0 >= 199.0)
    }
}
