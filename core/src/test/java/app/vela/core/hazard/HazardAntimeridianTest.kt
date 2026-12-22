package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** A marine zone across the antimeridian (the Bering Sea, 171W to 180) is a small shape there and nowhere else. */
class HazardAntimeridianTest {

    private fun alert(id: String, ring: List<LatLng>) = Hazard(
        id = id, source = HazardSource.NWS, kind = HazardKind.WIND, severity = HazardSeverity.SEVERE,
        title = "Gale Warning", polygons = listOf(listOf(ring)),
    )

    // Ring written as NWS marine zones are: one vertex run east of 180, one run west of it.
    private val bering = alert(
        "bering",
        listOf(LatLng(52.0, 179.0), LatLng(52.0, -171.0), LatLng(58.0, -171.0), LatLng(58.0, 179.0), LatLng(52.0, 179.0)),
    )

    private val flood = Hazard(
        id = "sac", source = HazardSource.NWS, kind = HazardKind.FLOOD, severity = HazardSeverity.SEVERE,
        title = "Flood Warning",
        polygons = listOf(listOf(listOf(LatLng(38.3, -121.9), LatLng(38.3, -121.1), LatLng(38.9, -121.1), LatLng(38.9, -121.9), LatLng(38.3, -121.9)))),
    )

    private fun peek(view: HazardPolicy.Box, vararg hs: Hazard) =
        HazardPolicy.peekAlerts(hs.toList(), view, null, 0L).map { it.id }

    @Test fun inViewForABeringSeaViewport() {
        assertEquals(listOf("bering"), peek(HazardPolicy.Box(50.0, -179.0, 60.0, -172.0), bering))
        assertEquals(listOf("bering"), peek(HazardPolicy.Box(50.0, 170.0, 60.0, 180.0), bering))
    }

    @Test fun notInViewForWesternEuropeOrDavis() {
        assertTrue(peek(HazardPolicy.Box(40.0, -5.0, 52.0, 10.0), bering).isEmpty()) // Paris, London
        assertTrue(peek(HazardPolicy.Box(38.2, -122.2, 38.9, -121.2), bering).isEmpty()) // Davis
    }

    @Test fun coversOnlyPointsInsideTheZone() {
        assertTrue(HazardPolicy.coversPoint(bering, 55.0, -175.0))
        assertTrue(HazardPolicy.coversPoint(bering, 55.0, 179.5))
        assertFalse(HazardPolicy.coversPoint(bering, 38.55, -121.74)) // Davis
        assertFalse(HazardPolicy.coversPoint(bering, 48.85, 2.35)) // Paris
        assertTrue(HazardPolicy.coveringPoint(listOf(bering), 38.55, -121.74, 0L).isEmpty())
    }

    @Test fun centroidStaysAtTheDateLine() {
        val c = HazardPolicy.largestRingCentroid(bering.polygons)!!
        assertTrue(abs(c.lng) > 170.0)
    }

    @Test fun anOrdinaryAlertStillShowsWhereItShould() {
        assertEquals(listOf("sac"), peek(HazardPolicy.Box(38.2, -122.2, 38.9, -121.2), bering, flood))
        assertTrue(HazardPolicy.coversPoint(flood, 38.55, -121.74))
    }
}
