package app.vela.core.area

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Google Travel's "When to visit" module (rpcs H028ib and JnCqBe), replies for November. */
class TravelWhenToVisitTest {
    private fun res(n: String) = javaClass.getResource("/area/travel/$n.txt")!!.readText()

    /** City, fixture name, Google's peak line and off line as the Google app prints them. */
    private val cities = listOf(
        listOf("Manila", "Manila", "Oct, Dec–Feb", "Apr–Jul"),
        listOf("Baghdad", "Baghdad", "Feb, Oct–Dec", "Apr–Jul"),
        listOf("Port Moresby", "PortMoresby", "Mar, Sep, Nov–Dec", "Apr–Jul"),
        listOf("Cartagena", "Cartagena", "Dec–Mar", "Apr–Jul"),
        listOf("Stockholm", "Stockholm", "Jun–Sep", "Jan–Apr"),
        listOf("Helsinki", "Helsinki", "Jun–Sep", "Jan–Apr"),
        listOf("Reykjavik", "Reykjavik", "Jul–Oct", "Mar–Jun"),
    )

    @Test fun everyCityShowsGooglesPeakAndOffLines() {
        for ((name, file, peak, off) in cities) {
            val s = TravelWhenToVisit.parse(res("$file-when"))
            assertNotNull(name, s)
            assertEquals(name, peak, AreaSeasons.range(s!!.peakMonths))
            assertEquals(name, off, AreaSeasons.range(s.offMonths))
        }
    }

    @Test fun theDotsAreTheModulesOwnLevelsAndThreeIsThePeak() {
        for ((name, file) in cities) {
            val s = TravelWhenToVisit.parse(res("$file-when"))!!
            assertEquals(name, 12, s.popularity.size)
            assertEquals(name, s.peakMonths, s.popularity.filterValues { it == 3 }.keys.sorted())
            assertTrue(name, s.offMonths.all { s.popularity[it] == 1 })
        }
        // The Google app's Reykjavik card: 2 dots Nov to Feb, 1 Mar to Jun, 3 Jul to Oct.
        val rey = TravelWhenToVisit.parse(res("Reykjavik-when"))!!
        assertEquals(mapOf(11 to 2, 12 to 2, 1 to 2, 2 to 2, 3 to 1, 4 to 1, 5 to 1, 6 to 1, 7 to 3, 8 to 3, 9 to 3, 10 to 3), rey.popularity)
    }

    @Test fun theDestinationLookupFindsTheCityAndNotAnotherOne() {
        assertEquals("/m/0195pd", TravelWhenToVisit.parseMid(res("Manila-ac"), "Manila"))
        assertEquals("/m/0h45n", TravelWhenToVisit.parseMid(res("Cartagena-ac"), "Cartagena"))
        assertEquals("/m/0fs0v", TravelWhenToVisit.parseMid(res("PortMoresby-ac"), "Port Moresby"))
        assertEquals("/m/06flg", TravelWhenToVisit.parseMid(res("Reykjavik-ac"), "Reykjavik"))   // Google spells it Reykjavik with an accent
        assertNull(TravelWhenToVisit.parseMid(res("Manila-ac"), "Newtown"))
        // A neighborhood has no candidate of its own: the answer is empty.
        assertNull(TravelWhenToVisit.parseMid(")]}'\n\n40\n[[\"wrb.fr\",\"H028ib\",\"[]\",null,null,null,\"generic\"]]", "Newtown"))
    }

    @Test fun seasonLinesParseToMonths() {
        assertEquals(listOf(1, 2, 10, 12), TravelWhenToVisit.monthsOf("Oct, Dec – Feb"))
        assertEquals(listOf(3, 9, 11, 12), TravelWhenToVisit.monthsOf("Mar, Sep, Nov - Dec"))
        assertEquals(listOf(7), TravelWhenToVisit.monthsOf("Jul"))
        assertTrue(TravelWhenToVisit.monthsOf("Peak").isEmpty())
        assertTrue(TravelWhenToVisit.monthsOf(null).isEmpty())
    }

    @Test fun queriesCarryTheCountryThenTheBareName() {
        assertEquals(listOf("Cartagena, Colombia", "Cartagena"), TravelWhenToVisit.autocompleteQueries("Cartagena", "Bolivar, Colombia"))
        assertEquals(listOf("Manila, Philippines", "Manila"), TravelWhenToVisit.autocompleteQueries("Manila", "Philippines"))
        assertEquals(listOf("Manila"), TravelWhenToVisit.autocompleteQueries("Manila", null))
        assertEquals(listOf("Davis, USA", "Davis"), TravelWhenToVisit.autocompleteQueries("Davis", "Davis, CA 95616, USA"))
    }

    @Test fun queryNameCarriesCountryAndRegion() {
        assertEquals("Cartagena, Bolivar, Colombia", TravelWhenToVisit.queryName("Cartagena", "Bolivar, Colombia"))
        assertEquals("Newtown, NSW, Australia", TravelWhenToVisit.queryName("Newtown", "Newtown, NSW, Australia"))
        assertEquals("Manila, Philippines", TravelWhenToVisit.queryName("Manila", "Philippines"))
        assertEquals("Manila", TravelWhenToVisit.queryName("Manila", null))
        assertEquals("Davis", TravelWhenToVisit.queryName("Davis", "123 Main St, Davis, CA 95616"))
    }

    @Test fun wrongShapeHasNoSeasons() {
        assertNull(TravelWhenToVisit.parse(")]}'\n\n12\n[[\"e\",4]]"))
        assertNull(TravelWhenToVisit.parse(""))
        assertNull(TravelWhenToVisit.parse(")]}'\n\n40\n[[\"wrb.fr\",\"JnCqBe\",\"[]\",null,null,null,\"generic\"]]"))
        assertNull(TravelWhenToVisit.parseMid("", "Manila"))
    }

    @Test fun requestBodiesCarryTheRpcAndItsArguments() {
        val a = java.net.URLDecoder.decode(TravelWhenToVisit.autocompleteBody("Manila, Philippines"), "UTF-8")
        assertEquals("f.req=[[[\"H028ib\",\"[\\\"Manila, Philippines\\\",[1,2,3,4],null,[1,1,1],4]\",null,\"generic\"]]]&", a)
        val w = java.net.URLDecoder.decode(TravelWhenToVisit.whenBody("/m/0195pd", 11), "UTF-8")
        assertEquals("f.req=[[[\"JnCqBe\",\"[null,\\\"/m/0195pd\\\",11]\",null,\"generic\"]]]&", w)
    }
}
