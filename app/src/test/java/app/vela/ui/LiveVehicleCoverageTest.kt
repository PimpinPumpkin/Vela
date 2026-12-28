package app.vela.ui

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which Transitous vehicles a view shows beside the direct GPS feeds in it. A rail-only feed (a commuter rail
 * operator over a city center) used to switch Transitous off for the whole view, hiding every bus, tram and metro.
 */
class LiveVehicleCoverageTest {
    @After fun clean() {
        LiveVehicles.feedClasses.remove("t-rail")
        LiveVehicles.feedClasses.remove("t-bus")
        LiveVehicles.feedClasses.remove("t-all")
    }

    @Test fun `classes by kind`() {
        assertEquals(1, LiveVehicles.classBit(VehicleKind.BUS))
        assertEquals(2, LiveVehicles.classBit(VehicleKind.TRAM))
        assertEquals(2, LiveVehicles.classBit(VehicleKind.LRV))
        assertEquals(4, LiveVehicles.classBit(VehicleKind.METRO))
        assertEquals(8, LiveVehicles.classBit(VehicleKind.RAIL))
        assertEquals(16, LiveVehicles.classBit(VehicleKind.FERRY))
    }

    @Test fun `a rail only feed leaves buses trams and metro to Transitous`() {
        LiveVehicles.feedClasses["t-rail"] = 8
        val m = LiveVehicles.coverMask(listOf("t-rail"))
        assertFalse(LiveVehicles.wholeNetwork(m))
        assertEquals(0, m and LiveVehicles.classBit(VehicleKind.BUS))
        assertEquals(0, m and LiveVehicles.classBit(VehicleKind.METRO))
        assertTrue((m and LiveVehicles.classBit(VehicleKind.RAIL)) != 0)
    }

    @Test fun `a bus only feed leaves the trains to Transitous as before`() {
        LiveVehicles.feedClasses["t-bus"] = 1
        val m = LiveVehicles.coverMask(listOf("t-bus"))
        assertFalse(LiveVehicles.wholeNetwork(m))
        assertTrue((m and LiveVehicles.classBit(VehicleKind.BUS)) != 0)
        assertEquals(0, m and LiveVehicles.classBit(VehicleKind.TRAM))
    }

    @Test fun `a feed of buses and light rail is a whole network and Transitous is not asked`() {
        LiveVehicles.feedClasses["t-all"] = 1 or 2
        assertTrue(LiveVehicles.wholeNetwork(LiveVehicles.coverMask(listOf("t-all"))))
    }

    @Test fun `fixes of unknown type stand in for nothing`() {
        assertEquals(0, LiveVehicles.classesOf(listOf(null, null)))
        assertEquals(8, LiveVehicles.classesOf(listOf(null, 2, 109)))
        assertEquals(1 or 2, LiveVehicles.classesOf(listOf(3, 0, null)))
    }

    @Test fun `a feed not polled yet counts as buses`() {
        assertEquals(1, LiveVehicles.coverMask(listOf("t-never-polled")))
        assertEquals(0, LiveVehicles.coverMask(emptyList()))
    }
}
