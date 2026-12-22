package app.vela.core.hazard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What shows: every product at Moderate or worse; never a statement, an outlook or an end notice. */
class HazardShownTest {

    private fun h(event: String, source: HazardSource = HazardSource.NWS) =
        Hazard(
            id = "$source-$event",
            source = source,
            kind = NwsAlertsParser.kindForEvent(event),
            severity = HazardSeverity.SEVERE,
            title = event,
        )

    @Test fun everyProductAtModerateOrWorseShows() {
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

    @Test fun theNwsIsAskedForTheStatesAndWatersInTheView() {
        assertEquals(listOf("CA", "PZ"), HazardPolicy.nwsAreas(HazardPolicy.Box(38.3, -122.0, 38.9, -121.2))) // Davis and Sacramento
        assertEquals(listOf("AN", "DE", "MD", "NJ", "PA"), HazardPolicy.nwsAreas(HazardPolicy.Box(39.72, -75.6, 39.8, -75.5)))
        assertTrue(HazardPolicy.nwsAreas(HazardPolicy.Box(48.8, 2.25, 48.9, 2.45)).isEmpty()) // Paris
    }
}
