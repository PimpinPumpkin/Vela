package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled national indexes (Norway Smilefjes, Denmark Smiley), built from the official files on 2026-11-30. */
class InspectBulkTest {
    private fun src(id: String) = BulkInspectionSource(InspectionBulkFeeds.all.first { it.id == id })

    @Test fun theBundledIndexesLoadWithTheMeasuredSizes() {
        assertEquals(8673, src("no-smilefjes").size())
        assertEquals(24134, src("dk-smiley").size())
        assertEquals(32991, src("us-ca-lacounty").size())
    }

    @Test fun streetAndNumberAreTurnedAroundForTheMatcher() {
        assertEquals("37 Karl Johans gate", streetFirst("Karl Johans gate 37, 0162 Oslo, Norway"))
        assertEquals("4 Per Henrik Lings Allé", streetFirst("Per Henrik Lings Allé 4 8."))
        assertEquals("5 Storgata", streetFirst("Storgata 5B"))
        assertEquals("22 Rue des Ecouffes", streetFirst("22 Rue des Ecouffes, Paris"))
        assertNull(streetFirst(null))
    }

    @Test fun norwayMatchesByNameStreetAndPostcodeAndKeepsTheHistory() = runBlocking {
        val r = src("no-smilefjes").lookup("Alta Bistro", "Svaneveien 7, 9512 Alta, Norway", 69.97, 23.27)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Smiley: happy face", r.headline)
        assertEquals("2026-11-06", r.lastDate)
        assertEquals(4, r.history.size)
        assertTrue(r.history.any { it.status == InspectionStatus.CONDITIONAL && it.date == "2026-11-04" })
        assertEquals("Norwegian Food Safety Authority", r.authority)
        assertNull(src("no-smilefjes").lookup("Alta Bistro", "Svaneveien 9, 9512 Alta, Norway", 69.97, 23.27))
        // a postcode of the same area (first two digits) still finds the one premises with that house number, street and name (sp-inspect5; was null)
        assertNotNull(src("no-smilefjes").lookup("Alta Bistro", "Svaneveien 7, 9511 Alta, Norway", 69.97, 23.27))
        assertNull(src("no-smilefjes").lookup("Alta Bistro", "Svaneveien 7, 0155 Oslo, Norway", 69.97, 23.27))
        assertNull(src("no-smilefjes").lookup("Alta Bistro", null, 69.97, 23.27))
    }

    @Test fun denmarkMatchesTheTradeNameWithItsLegalSuffix() = runBlocking {
        val r = src("dk-smiley").lookup("Geranium", "Per Henrik Lings Allé 4, 2100 København Ø, Denmark", 55.703, 12.57)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Smiley 1: no remarks", r.headline)
        assertEquals("2026-09-10", r.lastDate)
        assertEquals("https://findsmiley.dk/666190", r.sourceUrl)
        assertNull(src("dk-smiley").lookup("Geranium", "Per Henrik Lings Allé 6, 2100 København Ø, Denmark", 55.703, 12.57))
    }

    @Test fun losAngelesCountyMatchesByNameStreetAndZipAndShowsTheScore() = runBlocking {
        val r = src("us-ca-lacounty").lookup("Casa del Sol", "5550 Pearblossom Hwy, Palmdale, CA 93552, USA", 34.58, -117.9)!!
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Grade A (98)", r.headline)
        assertEquals("2026-03-22", r.lastDate)
        assertEquals(2, r.history.size)
        assertNull(src("us-ca-lacounty").lookup("Casa del Sol", "5551 Pearblossom Hwy, Palmdale, CA 93552, USA", 34.58, -117.9))
    }

    @Test fun coverageBoxes() {
        assertTrue(src("no-smilefjes").covers(59.91, 10.75, "NO"))
        assertFalse(src("no-smilefjes").covers(55.68, 12.57, "DK"))
        assertTrue(src("dk-smiley").covers(55.68, 12.57, "DK"))
        assertNotNull(InspectionBulkFeeds.all.firstOrNull { it.id == "dk-smiley" })
    }

    @Test fun aMissingResourceMeansNoRecordNotACrash() = runBlocking {
        val s = BulkInspectionSource(InspectionBulkFeeds.all.first()) { null }
        assertNull(s.lookup("Alta Bistro", "Svaneveien 7, 9512 Alta", 69.97, 23.27))
    }
}
