package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EcccPolicyTest {

    private fun square(s: Double, w: Double, n: Double, e: Double) = listOf(
        listOf(LatLng(s, w), LatLng(s, e), LatLng(n, e), LatLng(n, w), LatLng(s, w)),
    )

    private fun hazard(id: String, source: HazardSource, sev: HazardSeverity, polys: List<List<List<LatLng>>>) =
        Hazard(id = id, source = source, kind = HazardKind.WIND, severity = sev, title = id, polygons = polys)

    @Test fun coverageBoxes() {
        assertTrue(HazardPolicy.inEcccCoverage(49.7, -97.3, 50.0, -97.0))     // Winnipeg
        assertTrue(HazardPolicy.inEcccCoverage(43.5, -79.6, 43.9, -79.1))     // Toronto
        assertTrue(HazardPolicy.inEcccCoverage(63.0, -70.0, 64.0, -68.0))     // Baffin Island
        assertFalse(HazardPolicy.inEcccCoverage(38.30, -122.00, 38.90, -121.20)) // Davis / Sacramento
        assertFalse(HazardPolicy.inEcccCoverage(48.80, 2.25, 48.90, 2.45))    // Paris
    }

    @Test fun ttlIsFiveMinutes() {
        assertEquals(5 * 60 * 1000L, HazardPolicy.ttlFor(HazardSource.ECCC))
    }

    @Test fun coversPointUsesTheOuterRingAndSkipsHoles() {
        val outer = square(50.0, -100.0, 52.0, -98.0)[0]
        val hole = square(50.8, -99.2, 51.2, -98.8)[0]
        val h = hazard("a", HazardSource.ECCC, HazardSeverity.SEVERE, listOf(listOf(outer, hole)))
        assertTrue(HazardPolicy.coversPoint(h, 50.3, -99.5))
        assertFalse(HazardPolicy.coversPoint(h, 51.0, -99.0))   // inside the hole
        assertFalse(HazardPolicy.coversPoint(h, 53.0, -99.0))
        assertFalse(HazardPolicy.coversPoint(h.copy(polygons = emptyList()), 51.0, -99.0))
    }

    @Test fun polygonCapIsPerSource() {
        val poly = listOf(square(50.0, -100.0, 51.0, -99.0))
        val list = listOf(
            hazard("n1", HazardSource.NWS, HazardSeverity.SEVERE, poly),
            hazard("n2", HazardSource.NWS, HazardSeverity.SEVERE, poly),
            hazard("c1", HazardSource.ECCC, HazardSeverity.MODERATE, poly),
            hazard("c2", HazardSource.ECCC, HazardSeverity.MODERATE, poly),
        )
        val out = HazardPolicy.capForView(list, 49.0, -101.0, 52.0, -98.0, maxNwsPolygons = 1)
        assertEquals(setOf("n1", "c1"), out.map { it.id }.toSet())
    }

    @Test fun ecccHazardsSurviveTheCacheRoundTrip() {
        val h = hazard("e1", HazardSource.ECCC, HazardSeverity.SEVERE, listOf(square(50.0, -100.0, 51.0, -99.0)))
            .copy(magnitudeText = "Orange", url = "https://weather.gc.ca/en/location/index.html?coords=50.50,-99.50")
        val snap = HazardSnapshot(listOf(h), mapOf(HazardSource.ECCC to 1_700_000_000_000L))
        val back = HazardCacheCodec.decode(HazardCacheCodec.encode(snap))!!.snapshot
        assertEquals(HazardSource.ECCC, back.hazards[0].source)
        assertEquals("Orange", back.hazards[0].magnitudeText)
        assertEquals(1_700_000_000_000L, back.fetchedAtMs[HazardSource.ECCC])
    }
}
