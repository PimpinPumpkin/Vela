package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Belgium by location, then by name (sp-beee-1203). The page is the agency's location search (the 10 operators nearest a point, nearest first) trimmed to the card markup,
 * with invented operator names on real Brussels street names.
 */
class InspectBelgiumLocationTest {
    private val page = InspectBelgiumLocationTest::class.java.getResourceAsStream("/app/vela/core/inspect/be_location_fixture.html")!!.bufferedReader(Charsets.UTF_8).readText()
    private val gets = ArrayList<String>()
    private val src = FasfcSource { url -> gets.add(url); page }
    private fun ask(name: String, addr: String?, lat: Double = 50.8467, lng: Double = 4.3525) = runBlocking { src.lookup(name, addr, lat, lng) }

    @Test fun theOperatorAtTheAddressIsFoundByLocationWhenTheNameAgrees() {
        gets.clear()
        val r = ask("Glacier Eta", "Grand-Place 22, 1000 Brussels, Belgium")
        assertNotNull(r)
        assertEquals("Food hygiene rating: Very good", r!!.headline)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals(1, gets.size)
        assertEquals("https://fhr.favv-afsca.be/en?q=&location=on&latitude=50.846700&longitude=4.352500", gets[0])
        assertEquals("GLACIER ETA", InspectionMatcher.lastMatch?.name)
    }

    @Test fun oneOperatorAtTheAddressUnderAnotherNameGetsNothing() {
        // a new business at an address where the register still holds the previous one must not inherit its rating: the location step finds nothing, the name request runs and finds nothing
        gets.clear()
        assertNull(ask("Frozen Delights", "Grand-Place 22, 1000 Brussels, Belgium"))
        assertEquals(2, gets.size)
        assertEquals("https://fhr.favv-afsca.be/en?q=&location=on&latitude=50.846700&longitude=4.352500", gets[0])
        assertEquals("https://fhr.favv-afsca.be/en?q=Delights%201000&location=off", gets[1])
    }

    @Test fun twoAtTheAddressTheNameChoosesTheRightOne() {
        val r = ask("Café Kappa", "Grand-Place 37, 1000 Brussels, Belgium")
        assertNotNull(r)
        assertEquals("Food hygiene rating: To be improved", r!!.headline)
        assertEquals(InspectionStatus.FAIL, r.status)
        assertTrue(r.sourceUrl!!.endsWith("000000000010"))
        // the sibling registration that has no rating shows nothing
        assertNull(ask("Patisserie Iota", "Grand-Place 37, 1000 Brussels, Belgium"))
    }

    @Test fun twoAtTheAddressAndNoNameAgreesShowsNothing() {
        assertNull(ask("Brasserie Omega", "Grand-Place 37, 1000 Brussels, Belgium"))
        assertNull(ask("Frozen Delights", "Grand-Place 37, 1000 Brussels, Belgium"))
    }

    @Test fun theTargetOnTheFirstPageAtRankFourIsFound() {
        assertEquals(3, src.cards(page).indexOfFirst { it.name == "Taverne Delta" })
        // the register holds Grand-Place 24-25; the place sheet reads 24 and 25
        for (n in listOf(24, 25)) {
            val r = ask("Taverne Delta", "Grand-Place $n, 1000 Brussels, Belgium")
            assertNotNull("number $n", r)
            assertEquals("Food hygiene rating: Very good", r!!.headline)
        }
    }

    @Test fun aNameAloneNeverMatches() {
        assertNull(ask("Taverne Delta", "Grand-Place 30, 1000 Brussels, Belgium"))
        assertNull(ask("Taverne Delta", "Grand-Place 24, 1050 Ixelles, Belgium"))
        assertNull(ask("Taverne Delta", "Grand-Place, 1000 Brussels, Belgium"))
        // an operator with no rating at the address shows nothing
        assertNull(ask("Cave Zeta", "Rue des Harengs 16, 1000 Brussels, Belgium"))
        assertNull(ask("Brasserie Gamma", "Grand-Place 34, 1000 Brussels, Belgium"))
    }

    @Test fun aLocationHitSendsNoSecondRequest() {
        gets.clear()
        assertNotNull(ask("Glacier Eta", "Grand-Place 22, 1000 Brussels, Belgium"))
        assertEquals(1, gets.size)
        assertEquals("location", InspectionMatcher.lastMatch?.rule)
    }

    @Test fun aLocationMissAsksByNameAndTheNameAnswers() {
        // the location reply does not hold the place (it is not among the 10 nearest); the name request does, and the name and the address agree
        val replies = ArrayList<String>()
        val s = FasfcSource { url ->
            replies.add(url)
            if ("location=on" in url) "<html></html>" else page
        }
        val r = runBlocking { s.lookup("Taverne Delta", "Grand-Place 24, 1000 Brussels, Belgium", 50.8467, 4.3525) }
        assertNotNull(r)
        assertEquals("Food hygiene rating: Very good", r!!.headline)
        assertEquals(2, replies.size)
        assertTrue("location=on" in replies[0])
        assertEquals("https://fhr.favv-afsca.be/en?q=Taverne%201000&location=off", replies[1])
        assertEquals("name", InspectionMatcher.lastMatch?.rule)
        // a shared address where no name agrees is a location miss too, and the name request then finds the same: nothing
        assertNull(runBlocking { s.lookup("Brasserie Omega", "Grand-Place 37, 1000 Brussels, Belgium", 50.8467, 4.3525) })
        assertEquals(4, replies.size)
    }

    @Test fun aFailedLocationRequestIsNothingAndTheNameRequestRuns() {
        val urls = ArrayList<String>()
        val s = FasfcSource { url ->
            urls.add(url)
            if ("location=on" in url) throw InspectionFetchException("http 500") else page
        }
        assertNotNull(runBlocking { s.lookup("Taverne Delta", "Grand-Place 24, 1000 Brussels, Belgium", 50.8467, 4.3525) })
        assertEquals(2, urls.size)
    }

    @Test fun noCoordinatesAsksByNameAndPostcode() {
        for ((lat, lng) in listOf(Double.NaN to Double.NaN, 0.0 to 0.0)) {
            gets.clear()
            val r = ask("Taverne Delta", "Grand-Place 24, 1000 Brussels, Belgium", lat, lng)
            assertNotNull(r)
            assertEquals(1, gets.size)
            assertEquals("https://fhr.favv-afsca.be/en?q=Taverne%201000&location=off", gets[0])
        }
        // by name the name must agree as well
        assertNull(ask("Frozen Delights", "Grand-Place 22, 1000 Brussels, Belgium", Double.NaN, Double.NaN))
    }
}
