package app.vela.core.data

import net.osmand.binary.BinaryMapRouteReaderAdapter.RouteRegion
import net.osmand.binary.RouteDataObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class ObfTimedLimitTest {
    private val afternoon = LocalDateTime.of(2026, 10, 5, 14, 0)
    private val evening = afternoon.withHour(22)

    @Test fun timedLimitOverridesDirectionalLimits() {
        val region = RouteRegion()
        region.initRouteEncodingRule(1, "maxspeed:forward", "100")
        region.initRouteEncodingRule(2, "maxspeed:backward", "80")
        region.initRouteEncodingRule(3, "maxspeed:conditional", "130 @ (19:00-06:00)")
        val road = RouteDataObject(region).apply { types = intArrayOf(1, 2, 3) }

        assertEquals(100.0, ObfRouteEngine.obfKmh(road, forward = true, at = afternoon)!!, 0.1)
        assertEquals(80.0, ObfRouteEngine.obfKmh(road, forward = false, at = afternoon)!!, 0.1)
        assertEquals(130.0, ObfRouteEngine.obfKmh(road, forward = true, at = evening)!!, 0.1)
        assertEquals(130.0, ObfRouteEngine.obfKmh(road, forward = false, at = evening)!!, 0.1)
    }

    @Test fun timedLimitWithoutPlainLimit() {
        val region = RouteRegion()
        region.initRouteEncodingRule(1, "maxspeed:conditional", "130 @ (19:00-06:00)")
        val road = RouteDataObject(region).apply { types = intArrayOf(1) }

        assertNull(ObfRouteEngine.obfKmh(road, forward = true, at = afternoon))
        assertEquals(130.0, ObfRouteEngine.obfKmh(road, forward = true, at = evening)!!, 0.1)
    }
}
