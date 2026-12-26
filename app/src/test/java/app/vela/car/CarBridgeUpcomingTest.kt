package app.vela.car

import app.vela.core.model.LatLng
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarBridgeUpcomingTest {
    private val routeA = listOf(LatLng(38.54, -121.74), LatLng(38.55, -121.74))
    private val routeB = listOf(LatLng(38.54, -121.74), LatLng(38.55, -121.74))

    @After fun reset() { CarBridge.upcomingSpeedLimit.value = null }

    @Test fun `the car measures the distance to the change on its own route`() {
        CarBridge.upcomingSpeedLimit.value = CarBridge.UpcomingLimit(routeA, 50.0, 800.0)
        assertEquals(50.0 to 300.0, CarBridge.upcomingFor(routeA, 500.0))
        assertEquals(50.0 to 50.0, CarBridge.upcomingFor(routeA, 750.0))
    }

    @Test fun `a change already passed or on another route line shows nothing`() {
        CarBridge.upcomingSpeedLimit.value = CarBridge.UpcomingLimit(routeA, 50.0, 800.0)
        assertNull(CarBridge.upcomingFor(routeA, 800.0))
        assertNull(CarBridge.upcomingFor(routeA, 900.0))
        // An equal copy is another route object: a value left by a closed phone screen stays off it.
        assertNull(CarBridge.upcomingFor(routeB, 500.0))
        CarBridge.upcomingSpeedLimit.value = null
        assertNull(CarBridge.upcomingFor(routeA, 500.0))
    }
}
