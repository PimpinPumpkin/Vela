package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** A marine zone across the antimeridian (the Bering Sea, 171W to 180) is a small shape there and nowhere else. */
class HazardAntimeridianTest {
    private fun alert(id: String, ring: List<LatLng>, severity: HazardSeverity) = Hazard(
        id = id, source = HazardSource.NWS, kind = HazardKind.WIND, severity = severity, title = "Gale Warning", polygons = listOf(listOf(ring)),
    )

    // As NWS marine zones are written: some points east of 180, some west of it.
    private val bering = alert(
        "bering", listOf(LatLng(52.0, 179.0), LatLng(52.0, -171.0), LatLng(58.0, -171.0), LatLng(58.0, 179.0), LatLng(52.0, 179.0)), HazardSeverity.SEVERE,
    )
    private val sacramento = alert(
        "sac", listOf(LatLng(38.3, -121.9), LatLng(38.3, -121.1), LatLng(38.9, -121.1), LatLng(38.9, -121.9), LatLng(38.3, -121.9)), HazardSeverity.MODERATE,
    )

    @Test fun coversOnlyPointsInsideTheZone() {
        assertTrue(HazardPolicy.coversPoint(bering, 55.0, -175.0))
        assertTrue(HazardPolicy.coversPoint(bering, 55.0, 179.5))
        assertFalse(HazardPolicy.coversPoint(bering, 38.55, -121.74)) // Davis
        assertFalse(HazardPolicy.coversPoint(bering, 48.85, 2.35)) // Paris
        assertTrue(HazardPolicy.coversPoint(sacramento, 38.55, -121.74))
    }

    @Test fun theCenterStaysAtTheDateLine() {
        assertTrue(abs(HazardPolicy.largestRingCentroid(bering.polygons)!!.lng) > 170.0)
    }

    @Test fun aWarningInTheViewComesBeforeAWorseOneAcrossTheOcean() {
        val davis = HazardPolicy.capForView(listOf(bering, sacramento), 38.2, -122.2, 38.9, -121.2)
        assertEquals(listOf("sac", "bering"), davis.map { it.id })
        val sea = HazardPolicy.capForView(listOf(sacramento, bering), 50.0, 170.0, 60.0, 180.0)
        assertEquals(listOf("bering", "sac"), sea.map { it.id })
    }
}
