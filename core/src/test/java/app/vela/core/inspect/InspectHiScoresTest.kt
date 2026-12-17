package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * San Antonio on the scored healthinspections.us site (us-tx-sanantonio, sp-hyg-b1-1206). The fixtures are the site's replies saved 2026-12-06 (head and menus trimmed);
 * the places are San Antonio restaurants. No network: the transport is a fake that counts requests.
 */
class InspectHiScoresTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    private val gets = ArrayList<String>()
    private val http = InspectionHttp { url ->
        gets.add(url)
        when {
            "search.cfm" in url && "kw2=Jefferson" in url -> text("sa_search_jefferson.html")
            "search.cfm" in url && "kw2=Alamo" in url -> text("sa_search_alamo.html")
            "search.cfm" in url && "kw2=Commerce" in url -> text("sa_search_commerce.html")
            "search.cfm" in url && "kw2=River" in url -> text("sa_search_riverwalk.html")
            "estab.cfm?licenseID=1389171" in url -> text("sa_estab_texan_sizzle.html")
            "estab.cfm?licenseID=1039197" in url -> text("sa_estab_nonna.html")
            else -> null
        }
    }
    private val src = HealthScoresSource(HsSites.all.first { it.id == "us-tx-sanantonio" }, http) { LocalDate.of(2026, 12, 6) }

    private fun ask(name: String, addr: String, lat: Double = 29.4241, lng: Double = -98.4936) = runBlocking { src.lookup(name, addr, lat, lng) }

    @Test fun aRestaurantUnderItsOwnNameShowsItsLatestScoreInTwoRequests() {
        gets.clear()
        val r = ask("Texan Sizzle", "124 Jefferson, San Antonio, TX 78205", 29.4259, -98.4932)!!
        assertNull(r.status)
        assertEquals("COUNT", r.kind)
        assertEquals("Inspection score 97 of 100", r.headline)
        assertEquals("2026-09-18", r.lastDate)
        assertEquals(listOf("2026-09-18", "2025-10-06", "2025-05-07"), r.history.take(3).map { it.date })
        assertEquals("Inspection score 98 of 100", r.history[1].result)
        assertEquals("San Antonio Metropolitan Health District (Texas)", r.authority)
        assertEquals("https://sanantonio-tx.healthinspections.us/san%20antonio/estab.cfm?licenseID=1389171", r.sourceUrl)
        assertEquals(2, gets.size)
        assertEquals(
            "https://sanantonio-tx.healthinspections.us/san%20antonio/search.cfm?1=1&sd=12/06/2021&ed=12/06/2026&kw1=124&kw2=Jefferson&kw3=&rel1=A.address_full_core&rel2=A.address_full_core&rel3=L.licenseName&zc=&dtRng=NO&pre=similar&smoking=all",
            gets[0],
        )
        assertEquals("https://sanantonio-tx.healthinspections.us/san%20antonio/estab.cfm?licenseID=1389171", gets[1])
    }

    @Test fun theSiblingPermitOfTheSameStreetIsNotTaken() {
        gets.clear()
        val r = ask("Nonna Osteria", "401 S Alamo St, San Antonio, TX 78205", 29.4170, -98.4890)!!
        // the permit is "NONNA OSTERIA/SILO PRIME"; "HOLA TAPAS" two blocks down the same street is another business
        assertEquals("Inspection score 93 of 100", r.headline)
        assertEquals("2026-03-16", r.lastDate)
        assertEquals("NONNA OSTERIA/SILO PRIME", InspectionMatcher.lastMatch?.name)
        assertTrue(gets[1], "licenseID=1039197" in gets[1])
    }

    @Test fun aPermitUnderTheOwnersNameIsNotThisRestaurant() {
        gets.clear()
        // "Tokyo Cowboy" at 135 E Commerce St stands in the register as "HUGMAN'S OASIS MANAGEMENT, LLC": the address agrees and the name does not
        assertNull(ask("Tokyo Cowboy", "135 E Commerce St, San Antonio, TX 78205", 29.4237, -98.4893))
        assertEquals(1, gets.size)
    }

    @Test fun aNumberNoPermitHoldsShowsNothing() {
        assertNull(ask("Iron Cactus Mexican Restaurant and Margarita Bar", "9999 River Walk Suite 100, San Antonio, TX 78205", 29.4244, -98.4868)) // no such number
        assertNull(ask("Amorino Gelato", "9999 River Walk, San Antonio, TX 78205", 29.4244, -98.4868))
    }

    @Test fun anAddressWithNoNumberAsksNothing() {
        gets.clear()
        assertNull(ask("Texan Sizzle", "Jefferson, San Antonio, TX 78205"))
        assertEquals(0, gets.size)
    }

    @Test fun theSearchTermsAreTheHouseNumberAndTheFirstStreetWord() {
        assertEquals("203" to "Marys", src.query("203 S St Mary's St, San Antonio, TX 78205"))
        assertEquals("401" to "Alamo", src.query("401 S Alamo St, San Antonio, TX 78205"))
        assertEquals("200" to "River", src.query("200 River Walk Suite 100, San Antonio, TX 78205"))
        assertEquals("320" to "Bonham", src.query("320 Bonham Ste 2, San Antonio, TX 78205"))
        assertEquals("306" to "Market", src.query("306 W Market St, San Antonio, TX 78205"))
        assertNull(src.query("Jefferson, San Antonio, TX"))
        assertNull(src.query(null))
    }

    @Test fun theSearchPageAndThePermitPageAreReadFromTheSavedReplies() {
        val e = src.entries(text("sa_search_commerce.html"))
        assertEquals(4, e.size)
        assertEquals("1778077", e[1].key)
        assertEquals("HUGMAN'S OASIS MANAGEMENT, LLC", e[1].name)
        assertEquals("135 COMMERCE ST E, San Antonio, TX 78205", e[1].address)
        val v = src.visits(text("sa_estab_texan_sizzle.html"))
        assertEquals(97, v[0].score)
        assertEquals("2026-09-18", v[0].date)
        assertTrue(v.size >= 3)
    }

    @Test fun sanAntonioCoverageIsTheCityNotItsNeighbors() {
        assertTrue(src.covers(29.4241, -98.4936, null))
        assertFalse(src.covers(30.2672, -97.7431, null)) // Austin
        assertFalse(src.covers(29.7604, -95.3698, null)) // Houston
        assertFalse(src.covers(29.8833, -97.9414, null)) // San Marcos
    }
}
