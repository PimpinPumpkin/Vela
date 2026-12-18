package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * City of Sydney Scores on Doors (au-nsw-sydney-scores, a bundled positive-only list, sp-usau-1203). The fixture is a trimmed list with invented business names and real
 * street names of the central area (George, Pitt, Crown, King, Harris, Oxford and Elizabeth Streets). No network.
 */
class InspectSydneyScoresTest {
    private val fixture = javaClass.getResource("/inspect/usau_syd.tsv")!!.readText()
    private fun gz(text: String): ByteArray = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(text.toByteArray(Charsets.UTF_8)) } }.toByteArray()
    private fun source(text: String = fixture) = SydneyScoresSource { ByteArrayInputStream(gz(text)) }
    private val s = source()
    private fun ask(name: String, addr: String?, lat: Double = -33.8688, lng: Double = 151.2093) = runBlocking { s.lookup(name, addr, lat, lng) }

    @Test fun readsTheListAndTheFileMonth() {
        assertEquals(7, s.size())
        assertEquals("2026-10", s.month)
        assertEquals("Oct 2026", SydneyScoresSource.monthText("2026-10"))
        assertEquals("Jan 2027", SydneyScoresSource.monthText("2027-01"))
        assertEquals("", SydneyScoresSource.monthText("2026-13"))
        assertEquals("", SydneyScoresSource.monthText(""))
        // a row with a star outside 3 to 5, or too few fields, is not in the list
        val odd = source(fixture + "Two Star Place\t1 Pitt Street\tSYDNEY\t2000\t2\nShort Row\t1 Pitt Street\n")
        assertEquals(7, odd.size())
    }

    @Test fun theRowNamesTheStarsTheWordAndTheMonth() {
        val r = ask("Harbour Fig Cafe", "215 Pitt St, Sydney NSW 2000, Australia")!!
        assertEquals("Scores on Doors: 4 stars (Very Good), City of Sydney, Oct 2026", r.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("4", r.grade)
        assertEquals("Very Good", r.statusText)
        assertEquals("CERTIFIED", r.kind)
        assertEquals("", r.lastDate)
        assertEquals("City of Sydney, Scores on Doors", r.authority)
        assertEquals("https://www.cityofsydney.nsw.gov.au/public-health-safety-programs/scores-on-doors", r.sourceUrl)
        assertEquals(1, r.history.size)
        assertEquals("Scores on Doors: 5 stars (Excellent), City of Sydney, Oct 2026", ask("Cedar Lane Dumplings", "420 George St, Sydney NSW 2000")!!.headline)
        assertEquals("Scores on Doors: 3 stars (Good), City of Sydney, Oct 2026", ask("Twin Pines Deli", "12 Elizabeth St, Sydney NSW 2000")!!.headline)
        assertEquals(mapOf(5 to "Excellent", 4 to "Very Good", 3 to "Good"), SydneyScoresSource.LABELS)
    }

    @Test fun aStreetRangeAndAUnitPrefixReadAsTheFirstNumber() {
        assertEquals("100 Crown Street", SydneyScoresSource.firstNumber("100-104 Crown Street"))
        assertEquals("215 Pitt Street", SydneyScoresSource.firstNumber("Shop 2, 215 Pitt Street"))
        assertEquals("1 Pitt Street", SydneyScoresSource.firstNumber("1 Pitt Street"))
        assertNotNull(ask("Amber Quay Kitchen", "100-104 Crown St, Surry Hills NSW 2010", -33.8837, 151.2110))
        assertNotNull(ask("Amber Quay Kitchen", "100 Crown St, Surry Hills NSW 2010", -33.8837, 151.2110))
        assertNull(ask("Amber Quay Kitchen", "102 Crown St, Surry Hills NSW 2010", -33.8837, 151.2110))
        assertNotNull(ask("Harbour Fig Cafe", "Shop 2, 215 Pitt St, Sydney NSW 2000"))
    }

    @Test fun neverMatchesOnAnythingWeaker() {
        // the same street and number, another business
        assertNull(ask("Blue Anchor Pizzeria", "420 George St, Sydney NSW 2000"))
        // the name alone at another house number of the same street
        assertNull(ask("Cedar Lane Dumplings", "500 George St, Sydney NSW 2000"))
        // the right name and street in another postcode (a business of that name elsewhere)
        assertNull(ask("Cedar Lane Dumplings", "420 George St, Parramatta NSW 2150"))
        // an address with no house number, or none at all
        assertNull(ask("Cedar Lane Dumplings", "George St, Sydney NSW 2000"))
        assertNull(ask("Cedar Lane Dumplings", null))
        // a premises that is not on the list says nothing: no row
        assertNull(ask("Unlisted Noodle House", "99 George St, Sydney NSW 2000"))
    }

    @Test fun anAddressWithNoPostcodeIsReadBySuburbOnlyWhenItNamesNsw() {
        assertNotNull(ask("Little Mill Bakehouse", "200 King St, Newtown NSW, Australia", -33.8972, 151.1794))
        assertNull(ask("Little Mill Bakehouse", "200 King St, Newtown", -33.8972, 151.1794))
        assertNull(ask("Little Mill Bakehouse", "200 King St, Erskineville NSW, Australia", -33.8972, 151.1794))
    }

    @Test fun anAssetThatIsMissingOrBrokenIsAMiss() {
        assertNull(runBlocking { SydneyScoresSource { null }.lookup("Cedar Lane Dumplings", "420 George St, Sydney NSW 2000", -33.8688, 151.2093) })
        assertNull(runBlocking { SydneyScoresSource { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }.lookup("Cedar Lane Dumplings", "420 George St, Sydney NSW 2000", -33.8688, 151.2093) })
    }

    @Test fun coverageIsTheCouncilAreaOnly() {
        val inside = mapOf(
            "Sydney CBD" to (-33.8688 to 151.2093), "Newtown" to (-33.8972 to 151.1794), "Pyrmont" to (-33.8691 to 151.1947),
            "Darlinghurst" to (-33.8795 to 151.2200), "Surry Hills" to (-33.8837 to 151.2110), "Alexandria" to (-33.9100 to 151.1990),
        )
        for ((n, p) in inside) assertTrue(n, s.covers(p.first, p.second, null))
        val outside = mapOf(
            "Parramatta" to (-33.8150 to 151.0011), "Bondi Beach" to (-33.8915 to 151.2767), "Manly" to (-33.7971 to 151.2875), "Marrickville" to (-33.9115 to 151.1556),
            "North Sydney" to (-33.8387 to 151.2073), "Newcastle" to (-32.9283 to 151.7817), "Melbourne" to (-37.8136 to 144.9631),
        )
        for ((n, p) in outside) assertFalse(n, s.covers(p.first, p.second, null))
    }

    @Test fun theNswPenaltyRowWinsWhenBothHaveSomethingAndTheStarsShowOtherwise() {
        val penalty = object : FoodInspectionSource {
            override val id = "au-nsw-penalty"
            override fun covers(lat: Double, lng: Double, country: String?) = true
            override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? =
                if (name == "Cedar Lane Dumplings") InspectionRecord("NSW Food Authority, register of penalty notices", null, "x", "Penalty notice for a food safety breach", null, "2026-05-01", emptyList(), null, null, "PENALTY") else null
        }
        val both = FoodInspections(listOf(penalty, source()), InspectionCache(null) { 1_000_000_000_000L })
        val first = runBlocking { both.lookup("Cedar Lane Dumplings", "420 George St, Sydney NSW 2000", -33.8688, 151.2093) }!!
        assertEquals("au-nsw-penalty", first.sourceId)
        val other = runBlocking { both.lookup("Harbour Fig Cafe", "215 Pitt St, Sydney NSW 2000", -33.8688, 151.2093) }!!
        assertEquals("au-nsw-sydney-scores", other.sourceId)
        // in the full catalog the penalty list is asked before the stars
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        assertTrue(ids.indexOf("au-nsw-penalty") in 0 until ids.indexOf("au-nsw-sydney-scores"))
    }

    @Test fun theBundledAssetHoldsRatedRowsOnly() {
        val real = SydneyScoresSource()
        assertTrue(real.size() > 3000)
        assertEquals("2026-10", real.month)
        val text = java.util.zip.GZIPInputStream(SydneyScoresSource::class.java.getResourceAsStream(SydneyScoresSource.RESOURCE)!!).bufferedReader(Charsets.UTF_8).readLines()
        assertTrue(text[0], text[0].startsWith("# City of Sydney Scores on Doors") && "source=https://www.cityofsydney.nsw.gov.au/" in text[0] && "month=2026-10" in text[0])
        val rows = text.drop(1).filter { it.isNotEmpty() }.map { it.split('\t') }
        assertTrue(rows.all { it.size == 5 && it[4] in setOf("3", "4", "5") && it[3].length == 4 && it[1].any { c -> c.isDigit() } })
        assertEquals(real.size(), rows.size)
    }
}
