package app.vela.ui.place

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.weather.SeaConditions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private fun sea(
    waterC: Double? = 18.9,
    waterMinC: Double? = 16.2,
    waterMaxC: Double? = 18.7,
    waveM: Double? = 2.18,
    wavePeriodS: Double? = 9.2,
    swellM: Double? = 2.04,
    swellPeriodS: Double? = 7.6,
) = SeaConditions(waterC, waterMinC, waterMaxC, waveM, wavePeriodS, swellM, swellPeriodS, 36.958336, -122.04166)

private fun beach(id: String = "p1", category: String? = "Beach") =
    Place(id = id, name = "Santa Cruz Main Beach", location = LatLng(36.96, -122.03), category = category)

/** The sea row's pure helpers: labels in the reader's units, and the row only for its own beach. */
class SeaSheetTest {

    @Test fun `row carries water and waves in metric`() {
        val args = seaRowArgs(sea(), useF = false, imperial = false)!!
        assertEquals("19°", args.water)
        assertEquals("2.2 m", args.wave)
    }

    @Test fun `row follows imperial units`() {
        val args = seaRowArgs(sea(), useF = true, imperial = true)!!
        assertEquals("66°", args.water)
        assertEquals("7.2 ft", args.wave)
    }

    @Test fun `row without waves reads water only`() {
        val args = seaRowArgs(sea(waveM = null), useF = false, imperial = false)!!
        assertEquals("19°", args.water)
        assertNull(args.wave)
    }

    @Test fun `no reading gives no row`() {
        assertNull(seaRowArgs(sea(waterC = null), useF = false, imperial = false))
    }

    @Test fun `today needs the modeled pair`() {
        assertEquals("16°" to "19°", seaTodayArgs(sea(), useF = false))
        assertNull(seaTodayArgs(sea(waterMinC = null), useF = false))
        assertNull(seaTodayArgs(sea(waterMaxC = null), useF = false))
    }

    @Test fun `swell falls back to the wave period`() {
        assertEquals("2.0 m" to "8 s", seaSwellArgs(sea(), imperial = false))
        assertEquals("2.0 m" to "9 s", seaSwellArgs(sea(swellPeriodS = null), imperial = false))
        assertNull(seaSwellArgs(sea(swellM = null), imperial = false))
    }

    @Test fun `row shows only for its own beach`() {
        val reading = sea()
        assertEquals(reading, seaForSheet("p1" to reading, beach()))
        assertNull(seaForSheet(null, beach()))
        assertNull(seaForSheet("p2" to reading, beach()))
        assertNull(seaForSheet("p1" to sea(waterC = null), beach()))
        assertNull(seaForSheet("p1" to reading, beach(category = "Restaurant")))
        assertNull(seaForSheet("p1" to reading, beach(category = null)))
    }
}
