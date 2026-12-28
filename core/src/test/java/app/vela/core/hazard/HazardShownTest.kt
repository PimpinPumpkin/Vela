package app.vela.core.hazard

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What shows: every NWS product at Moderate or worse; the other old sources never. */
class HazardShownTest {

    private fun h(event: String, source: HazardSource = HazardSource.NWS, polys: List<List<List<LatLng>>> = emptyList()) =
        Hazard(
            id = "$source-$event",
            source = source,
            kind = NwsAlertsParser.kindForEvent(event),
            severity = HazardSeverity.SEVERE,
            title = event,
            polygons = polys,
        )

    @Test fun everyNwsProductAtModerateOrWorseShows() {
        // NWS follows the one national-feed rule.
        for (event in listOf(
            "Flood Warning", "Flash Flood Warning", "  flood warning ", "Flood Watch", "Coastal Flood Warning",
            "Wind Advisory", "High Wind Warning", "Winter Weather Advisory", "Winter Storm Warning",
            "Gale Warning", "Dense Fog Advisory", "Heat Advisory", "Tornado Warning", "Red Flag Warning",
        )) {
            assertTrue(event, HazardPolicy.isShown(h(event)))
        }
        // Minor products, statements and end notices stay out.
        assertFalse(HazardPolicy.isShown(h("Small Craft Advisory").copy(severity = HazardSeverity.MINOR)))
        assertFalse(HazardPolicy.isShown(h("Coastal Flood Advisory").copy(severity = HazardSeverity.MINOR)))
        assertFalse(HazardPolicy.isShown(h("Special Weather Statement")))
        assertFalse(HazardPolicy.isShown(h("Rip Current Statement")))
        assertFalse(HazardPolicy.isShown(h("Flood Warning").copy(severity = HazardSeverity.UNKNOWN)))
    }

    @Test fun otherSourcesNeverShow() {
        assertFalse(HazardPolicy.isShown(h("Flood Warning", HazardSource.ECCC)))
        assertFalse(HazardPolicy.isShown(h("Flood Warning", HazardSource.GDACS)))
        assertFalse(HazardPolicy.isShown(h("Flood", HazardSource.EONET)))
    }

    @Test fun onlyNwsIsFetchedAndOnlyWhereItCovers() {
        assertEquals(listOf(HazardSource.NWS), HazardPolicy.sourcesToFetch(inUs = true))
        assertTrue(HazardPolicy.sourcesToFetch(inUs = false).isEmpty())
    }

    @Test fun areaLabelIsTheFirstCounty() {
        assertEquals("Chaves County", HazardPolicy.areaLabel("Chaves, NM"))
        assertEquals("Alamosa County", HazardPolicy.areaLabel("Alamosa, CO; Rio Grande, CO"))
        assertEquals("Coastal Volusia", HazardPolicy.areaLabel("Coastal Volusia; Coastal Indian River"))
        assertNull(HazardPolicy.areaLabel(null))
        assertNull(HazardPolicy.areaLabel("  "))
    }

    @Test fun routeCrossesSeesALongSegmentThroughAThinOutline() {
        // A thin box 0.002 deg wide (about 170 m), crossed by one 20 km straight segment (no vertex inside).
        val ring = listOf(
            LatLng(38.40, -121.401), LatLng(38.40, -121.399), LatLng(38.60, -121.399),
            LatLng(38.60, -121.401), LatLng(38.40, -121.401),
        )
        val hazard = h("Flood Warning", polys = listOf(listOf(ring)))
        val across = listOf(LatLng(38.50, -121.50), LatLng(38.50, -121.30))
        val clear = listOf(LatLng(38.50, -121.60), LatLng(38.50, -121.45))
        val above = listOf(LatLng(38.70, -121.50), LatLng(38.70, -121.30))
        assertTrue(HazardPolicy.routeCrosses(hazard, across))
        assertFalse(HazardPolicy.routeCrosses(hazard, clear))
        assertFalse(HazardPolicy.routeCrosses(hazard, above))
        assertFalse(HazardPolicy.routeCrosses(hazard, listOf(LatLng(38.5, -121.4))))
        assertFalse(HazardPolicy.routeCrosses(h("Flood Warning"), across))
    }
}
