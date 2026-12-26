package app.vela.ui.place

import app.vela.core.weather.LakeChain
import app.vela.core.weather.LakeReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** The lake row keeps the sea row's wording and only adds a date once the value is over a day old. */
class SeaLakeRowTest {
    private val now = Instant.parse("2026-11-30T18:30:00Z").toEpochMilli()

    private fun cond(observed: Long) =
        LakeChain.asConditions(LakeReading(9.0, "USGS water services", observed, 44.476, -73.222, "LAKE CHAMPLAIN AT BURLINGTON, VT"), 44.48, -73.22)

    @Test fun freshLakeValueHasNoDateAndNoWaves() {
        val a = seaRowArgs(cond(now - 30 * 60_000L), useF = false, imperial = false, nowMs = now)!!
        assertEquals("9°", a.water)
        assertNull(a.wave)
        assertNull(a.date)
    }

    @Test fun oldLakeValueCarriesItsDate() {
        val a = seaRowArgs(cond(now - 30 * 3600_000L), useF = false, imperial = false, nowMs = now)!!
        assertEquals(true, a.date != null)
    }

    @Test fun lakeSourceLineIsKept() {
        assertEquals("USGS water services, LAKE CHAMPLAIN AT BURLINGTON, VT", cond(now).sourceLine)
    }
}
