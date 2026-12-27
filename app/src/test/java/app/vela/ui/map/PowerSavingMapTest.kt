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

    @Test fun aOneWayRoadOfEachKindStaysAndGetsItsWidth() {
        // The map look draws the one-way pieces of the wider classes on a twin layer of their own (`road_motorway-1w`).
        for (k in listOf("secondary_tertiary", "trunk_primary", "motorway", "link", "motorway_link", "minor", "service_track")) {
            val one = PowerSavingMap.roadWidthM(k, oneway = true)
            val two = PowerSavingMap.roadWidthM(k)
            for (way in listOf("road", "bridge", "tunnel")) {
                val id = "${way}_$k"
                assertTrue(id, PowerSavingMap.keeps("$id-1w"))
                assertEquals("$id-1w", one to one, PowerSavingMap.layerWidthsM("$id-1w", split = false))
                assertEquals("$id split", two to two, PowerSavingMap.layerWidthsM(id, split = true))
                assertEquals("$id whole", two to one, PowerSavingMap.layerWidthsM(id, split = false))
            }
        }
        for (id in listOf("road_motorway_casing", "road_motorway_casing-1w", "building")) {
            assertFalse(id, PowerSavingMap.keeps(id))
            assertEquals(id, null, PowerSavingMap.layerWidthsM(id, split = false))
        }
    }

    @Test fun aLongNameIsCutShortToFitItsBubble() {
        val width = { s: String -> s.length * 10f }
        assertEquals("Russell Blvd", PowerSavingMap.fitName("Russell Blvd", 0f, width))
        assertEquals("Silverado Saddle Ave", PowerSavingMap.fitName("Silverado Saddle Ave", 200f, width))
        assertEquals("Silverado Sadd\u2026", PowerSavingMap.fitName("Silverado Saddle Ave", 150f, width))
        assertEquals("Silverado S\u2026", PowerSavingMap.fitName("Silverado Saddle Ave", 0f, width))
    }

    @Test fun theBubblesTailGrowsFromItsLowerCorner() {
        val (side, tip, foot) = PowerSavingBubble.tail(42f, 0f)
        assertEquals(0f, side.first, 0.01f)
        assertEquals(33.2f, side.second, 0.01f)
        assertEquals(-5.5f, tip.first, 0.01f)
        assertEquals(46.9f, tip.second, 0.01f)
        assertEquals(7.7f, foot.first, 0.01f)
        // Inside the white edge the tip draws back and up toward the box.
        val inner = PowerSavingBubble.tail(42f, PowerSavingBubble.STROKE)[1]
        assertTrue(inner.first > tip.first && inner.second < tip.second)
    }

    @Test fun theScreenLooksDownAtATurnNearAndUntilTheCarIsPastIt() {
        assertTrue(NavFraming.nearTurn(true, 120.0, 11.0))
        assertTrue(!NavFraming.nearTurn(true, 140.0, 11.0))
        assertTrue(!NavFraming.nearTurn(false, 60.0, 11.0))
        assertTrue(!NavFraming.nearTurn(true, 100.0, 27.8))
        assertTrue(NavFraming.throughTurn(370.0, 365.0, 11.0))
        assertTrue(!NavFraming.throughTurn(380.0, 365.0, 11.0))
        assertTrue(!NavFraming.throughTurn(100.0, Double.NaN, 11.0))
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
