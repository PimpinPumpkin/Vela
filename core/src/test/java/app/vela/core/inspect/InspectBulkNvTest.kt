package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** sp-foodworld2-1201: the Southern Nevada Health District (Clark County) grade index, built 2026-12-01 from the district's own restaurants.zip. */
class InspectBulkNvTest {
    private fun src() = BulkInspectionSource(InspectionBulkFeeds.all.first { it.id == "us-nv-snhd" })

    @Test fun theIndexLoadsAndOnlyClarkCountyAsksIt() {
        assertEquals(19773, src().size())
        assertTrue(src().covers(36.17, -115.14, null))
        assertFalse(src().covers(39.5, -119.8, null))
    }

    @Test fun threeRealPremisesAcrossTheValleyMatchByNameStreetAndPostcode() = runBlocking {
        val a = src().lookup("Convo Coffee", "3350 Novat St Ste 135, Las Vegas, NV 89129", 36.22, -115.30)!!
        assertEquals(InspectionStatus.PASS, a.status)
        assertEquals("Grade A", a.headline)
        assertEquals("2026-03-06", a.lastDate)
        assertEquals(4, a.history.size)
        val b = src().lookup("Moia Peruvian", "2301 W Bonanza Rd, Las Vegas, NV 89106", 36.19, -115.17)!!
        assertEquals("Grade A", b.headline)
        assertEquals("2026-05-20", b.lastDate)
        assertTrue(b.history.any { it.status == InspectionStatus.CONDITIONAL && it.date == "2026-05-14" })
        val c = src().lookup("Boulder Station Brewer's Bar", "4111 Boulder Hwy, Las Vegas, NV 89121", 36.12, -115.06)!!
        assertEquals("2026-08-19", c.lastDate)
        assertEquals("Southern Nevada Health District (Clark County), restaurant grades", c.authority)
    }

    @Test fun aDifferentBusinessOrNumberIsNotMatched() = runBlocking {
        assertNull(src().lookup("Zzyzx Qwerty Lounge", "3350 Novat St Ste 135, Las Vegas, NV 89129", 36.22, -115.30))
        assertNull(src().lookup("Convo Coffee", "3399 Novat St, Las Vegas, NV 89129", 36.22, -115.30))
    }
}
