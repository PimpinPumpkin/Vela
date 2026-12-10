package app.vela.core.model

import app.vela.core.config.Calibration
import app.vela.core.config.TuneOverride
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A route's traffic grade (SPEC 4.2, Traffic grade): the live time over the typical one, with a
 * floor on the seconds it adds, so a short trip a few seconds slow is not amber.
 */
class TrafficGradeTest {
    @After fun noOverride() {
        TuneOverride.reader = null
    }

    private fun route(typicalS: Double, liveS: Double?) =
        Route(listOf(LatLng(38.5449, -121.7405), LatLng(38.5560, -121.7405)), emptyList(), 1200.0, typicalS, liveS)

    @Test fun `a short trip 40 s slow is light`() {
        // 3 minutes typical, 1.21 times: amber by the ratio alone.
        val r = route(190.0, 230.0)
        assertEquals(1.21, r.trafficRatio!!, 0.01)
        assertEquals(40.0, r.trafficDelaySeconds!!, 1e-9)
        assertEquals(TrafficGrade.LIGHT, r.trafficGrade)
    }

    @Test fun `the same ratio on a long trip is moderate`() {
        assertEquals(TrafficGrade.MODERATE, route(1800.0, 1800.0 * 1.21).trafficGrade)
        assertEquals(TrafficGrade.HEAVY, route(1800.0, 1800.0 * 1.5).trafficGrade)
    }

    @Test fun `each grade needs both its ratio and its delay`() {
        // Over 1.4 with 3 minutes added: moderate, not heavy.
        assertEquals(TrafficGrade.MODERATE, TrafficGrade.of(1.6, 180.0))
        // Five minutes added at 1.4 or under: moderate.
        assertEquals(TrafficGrade.MODERATE, TrafficGrade.of(1.4, 600.0))
        assertEquals(TrafficGrade.HEAVY, TrafficGrade.of(1.41, 300.0))
        assertEquals(TrafficGrade.MODERATE, TrafficGrade.of(1.41, 299.0))
        assertEquals(TrafficGrade.MODERATE, TrafficGrade.of(1.16, 120.0))
        assertEquals(TrafficGrade.LIGHT, TrafficGrade.of(1.16, 119.0))
        assertEquals(TrafficGrade.LIGHT, TrafficGrade.of(1.15, 900.0))
        // A 2 minute trip that takes 7: heavy.
        assertEquals(TrafficGrade.HEAVY, route(120.0, 420.0).trafficGrade)
    }

    @Test fun `no live traffic has no grade`() {
        assertNull(route(600.0, null).trafficGrade)
        assertNull(route(0.0, 30.0).trafficGrade)
        assertNull(TrafficGrade.of(1.5, null))
        assertNull(TrafficGrade.of(null, 400.0))
    }

    @Test fun `the floors are dials, clamped`() {
        assertEquals(120.0, TrafficGrade.moderateDelayDial(), 0.0)
        assertEquals(300.0, TrafficGrade.heavyDelayDial(), 0.0)
        val dials = mutableMapOf("trafficModerateDelaySec" to 60.0, "trafficHeavyDelaySec" to 200.0)
        TuneOverride.reader = { dials[it] }
        assertEquals(TrafficGrade.MODERATE, route(190.0, 260.0).trafficGrade)
        assertEquals(TrafficGrade.HEAVY, route(400.0, 600.0).trafficGrade)
        dials["trafficModerateDelaySec"] = -5.0
        dials["trafficHeavyDelaySec"] = 99_999.0
        assertEquals(0.0, TrafficGrade.moderateDelayDial(), 0.0)
        assertEquals(1800.0, TrafficGrade.heavyDelayDial(), 0.0)
        // The heavy floor never sits under the moderate one.
        dials["trafficModerateDelaySec"] = 600.0
        dials["trafficHeavyDelaySec"] = 100.0
        assertEquals(600.0, TrafficGrade.heavyDelayDial(), 0.0)
        // A pushed bundle is clamped the same way.
        TuneOverride.reader = null
        assertEquals(900.0, TrafficGrade.moderateDelayDial(Calibration.DEFAULT.copy(tuning = mapOf("trafficModerateDelaySec" to 5000.0))), 0.0)
    }
}
