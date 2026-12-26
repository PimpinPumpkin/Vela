package app.vela.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PowerSavingMapTest {
    @Test fun aStreetIsAsWideAsOnTheGround() {
        assertEquals(30.3, PowerSavingMap.groundDp(PowerSavingMap.roadWidthM("minor"), 17.3, 38.55), 0.2)
        assertEquals(PowerSavingMap.roadWidthM("minor"), PowerSavingMap.roadWidthM("street"), 0.0) // a bridge does not pinch its street
        // It doubles with each zoom level, so the style's two stops carry every zoom.
        assertEquals(1024.0, PowerSavingMap.groundDp(14.5, 20.0, 51.0) / PowerSavingMap.groundDp(14.5, 10.0, 51.0), 1e-9)
    }

    @Test fun oneHalfOfADividedRoadIsNarrower() {
        for (k in listOf("secondary_tertiary", "trunk_primary", "motorway", "link", "motorway_link"))
            assertTrue(k, PowerSavingMap.roadWidthM(k, oneway = true) < PowerSavingMap.roadWidthM(k))
        assertEquals(PowerSavingMap.roadWidthM("minor"), PowerSavingMap.roadWidthM("minor", oneway = true), 0.0)
        assertTrue(PowerSavingMap.roadWidthM("service_track") < PowerSavingMap.roadWidthM("service_track", alley = true))
    }

    @Test fun onlyTheDriveStaysOnTheBlackMap() {
        for (id in listOf("background", "road_minor", "bridge_motorway", "vela-route-cut", "vela-route-ahead-ol", "vela-me-arrow", "vela-turn-arrows", "vela-ms-0", MapLayerOrder.NAV_TURN))
            assertTrue(id, PowerSavingMap.keeps(id))
        for (id in listOf("building", "building-3d", "poi_r1", "water", "road_minor_casing", "vela-route-bubbles", "vela-satellite", "highway-name-minor"))
            assertFalse(id, PowerSavingMap.keeps(id))
    }

    @Test fun theMapIsCappedOnTheScreenAndWhereTheSettingSaysSo() {
        val s = app.vela.ui.PowerSaving
        try {
            assertFalse(s.capped(navigating = true))
            s.active.value = true
            assertTrue(s.capped(navigating = true))
            assertFalse(s.capped(navigating = false))
            s.active.value = false
            s.frameRate.intValue = 1
            assertTrue(s.capped(navigating = true))
            assertFalse(s.capped(navigating = false))
            s.frameRate.intValue = 2
            assertTrue(s.capped(navigating = false))
        } finally {
            s.active.value = false
            s.frameRate.intValue = 0
        }
        assertEquals(15, HeatCap.wanted(drive = true, hot = true, saving = true))
        assertEquals(HeatCap.HOT_NAV_MAX_FPS, HeatCap.wanted(drive = true, hot = true, saving = false))
    }
}
