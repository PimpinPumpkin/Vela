package app.vela.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceStreetsTest {
    @Test fun `walking and bus streets are drawn with the service roads, on the ground and on bridges`() {
        for (bridge in listOf(false, true)) {
            val filter = serviceStreetsFilter(bridge).toString()
            for (name in listOf("service", "track", "busway", "bus_guideway", "pedestrian")) assertTrue(name, "\"$name\"" in filter)
            assertFalse("construction" in filter)
            assertTrue(filter.startsWith("[\"all\""))
        }
    }
}
