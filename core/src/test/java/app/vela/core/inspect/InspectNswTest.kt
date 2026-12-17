package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * New South Wales penalty notices (sp-foodasia-1202), against the bundled index of 2026-12-02 and real places as the map's search returned them.
 */
class InspectNswTest {
    private fun source(day: String = "2026-12-02") = NswPenaltySource({ NswPenaltySource::class.java.getResourceAsStream(NswPenaltySource.RESOURCE) }, { LocalDate.parse(day) })
    private val src = source()
    private fun ask(name: String, addr: String, s: NswPenaltySource = src) = runBlocking { s.lookup(name, addr, -33.87, 151.2) }

    private val on = listOf(
        Triple("Indigo Double Bay", "6/15 Cross St, Double Bay NSW 2028, Australia", "INDIGO DOUBLE BAY"),
        Triple("Fujiyama Noodle Bar", "65 Albert Ave, Chatswood NSW 2067, Australia", "FUJIYAMA NOODLE BAR"),
        Triple("Top Impression Bakery Mascot", "22 John St, Mascot NSW 2020, Australia", "TOP IMPRESSION BAKERY CAFE"),
        Triple("Delicasella", "24 Roselands Ave, Roselands NSW 2196, Australia", "DELICASELLA"),
        Triple("Damee Chaowei Restaurant Campsie", "236 Beamish St, Campsie NSW 2194, Australia", "DAMEE CHAOWEI RESTAURANT CAMPSIE"),
        Triple("Shalvey Bakery", "4/483 Luxford Rd, Shalvey NSW 2770, Australia", "SHALVEY BAKERY"),
        Triple("Yemendi Restaurant", "500 King Georges Rd, Beverly Hills NSW 2209, Australia", "YEMENDI"),
    )

    @Test fun premisesWithANoticeGetTheRow() {
        for ((n, a, listed) in on) {
            InspectionMatcher.lastMatch = null
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals(listed, InspectionMatcher.lastMatch?.name)
            assertEquals("PENALTY", r!!.kind)
            assertNull(r.status)
            assertTrue(r.headline.startsWith("Fined: "))
            assertTrue(r.lastDate.startsWith("2026-") || r.lastDate.startsWith("2025-"))
        }
    }

    @Test fun anotherBusinessInTheSameBuildingGetsNothing() {
        // 17 Patrick St, Blacktown holds three listed premises (Milk Flower, Sushi Naya, Fresh Break) and other businesses without a notice
        assertNotNull(ask("Milk flower", "Shop 3032/17 Patrick St, Blacktown NSW 2148, Australia"))
        assertNotNull(ask("Sushi Naya", "Shop 3030/17 Patrick St, Blacktown NSW 2148, Australia"))
        assertNull(ask("Patrick Street Pizza", "Shop 3031/17 Patrick St, Blacktown NSW 2148, Australia"))
        // Fresh Break is the third listed premises of that address (its notice page gives 17 Patrick Street itself), so it matches too
        assertNotNull(ask("Fresh Break", "17 Patrick St, Blacktown NSW 2148, Australia"))
        assertNull(ask("Blue Lotus Cafe", "17 Patrick St, Blacktown NSW 2148, Australia"))
    }

    @Test fun theAddressMustAgreeNotOnlyTheName() {
        val addr = "65 Albert Ave, Chatswood NSW 2067, Australia"
        assertNotNull(ask("Fujiyama Noodle Bar", addr))
        assertNull(ask("Fujiyama Noodle Bar", "10 Victoria Ave, Chatswood NSW 2067, Australia"))
        assertNull(ask("Fujiyama Noodle Bar", "65 Albert Ave, Willoughby NSW 2068, Australia"))
        // another branch of the name in another suburb, an address that does not name NSW, a name with no address
        assertNull(ask("Fujiyama Noodle Bar", "4 George St, Parramatta NSW 2150, Australia"))
        assertNull(ask("Fujiyama Noodle Bar", "65 Albert Ave, Chatswood, Australia"))
        assertNull(runBlocking { src.lookup("Fujiyama Noodle Bar", null, -33.8, 151.2) })
        assertNull(runBlocking { src.lookup("Fujiyama Noodle Bar", "Chatswood NSW 2067", -33.8, 151.2) })
    }

    @Test fun aNoticeOlderThanThreeYearsIsNotShown() {
        assertNotNull(ask("Fujiyama Noodle Bar", "65 Albert Ave, Chatswood NSW 2067, Australia"))
        assertNull(ask("Fujiyama Noodle Bar", "65 Albert Ave, Chatswood NSW 2067, Australia", source("2029-12-01")))
    }

    @Test fun theRowIsEnglishAndNeutral() {
        val r = ask("Indigo Double Bay", "6/15 Cross St, Double Bay NSW 2028, Australia")!!
        for (s in listOf(r.headline, r.statusText, r.authority) + r.history.map { it.result }) assertFalse(s.any { it.code > 0x2E7F })
        assertEquals("NSW Food Authority penalty notices", r.authority)
        assertTrue(r.sourceUrl!!.startsWith("https://www.foodauthority.nsw.gov.au/offences/penalty-notices/"))
    }

    @Test fun suburbsAreReadFromTheAddress() {
        assertEquals("Double Bay", src.suburbOf("6/15 Cross St, Double Bay NSW 2028, Australia"))
        assertEquals("Chatswood", src.suburbOf("Shop 1, Chatswood NSW 2067"))
        assertNull(src.suburbOf("12 George St, Sydney, Australia"))
        assertEquals("Fail to store food under temperature control", src.plain("fail to store food under temperature control - Previous warnings given").replaceFirstChar { it.uppercase() })
    }
}
