package app.vela.core.inspect

import app.vela.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Matcher faults found by the hit-rate harness (sp-inspect5): each test is one general pattern, the premises are fixtures. */
class InspectMatcherFixesTest {
    private val pin = LatLng(37.7749, -122.4194)
    private fun at(name: String, address: String?) = Premises(name, address, pin.lat, pin.lng, name)

    @Test fun nordicGermanPolishAndIcelandicLettersFoldToAscii() {
        assertTrue(InspectionMatcher.sameBusiness("Bøf & Ost", "Bof & Ost"))
        assertTrue(InspectionMatcher.sameBusiness("Smørrebrød Huset", "Smorrebrod Huset"))
        assertTrue(InspectionMatcher.sameBusiness("Café Æble", "Cafe Aeble"))
        assertTrue(InspectionMatcher.sameBusiness("Straßenbahn Café", "Strassenbahn"))
        assertTrue(InspectionMatcher.sameBusiness("Łazienki Krolewskie", "Lazienki Krolewskie"))
        assertTrue(InspectionMatcher.sameBusiness("Þrír Frakkar", "Thrir Frakkar"))
        assertTrue(InspectionMatcher.sameBusiness("Sægreifinn Reykjavik", "Saegreifinn"))
        assertTrue(InspectionMatcher.sameBusiness("Åpent Bakeri", "Apent Bakeri"))
        assertTrue(InspectionMatcher.sameBusiness("Ðe Luxe", "De Luxe"))
        assertEquals("kobenhavn", InspectionMatcher.fold("København"))
    }

    @Test fun possessiveAndSplitSpellings() {
        assertTrue(InspectionMatcher.sameBusiness("Truluck's", "TRULUCKS'S"))
        assertTrue(InspectionMatcher.sameBusiness("Truluck's Seafood Steak and Crab House", "TRULUCKS'S"))
        assertTrue(InspectionMatcher.sameBusiness("The Press Room", "Pressroom"))
        assertTrue(InspectionMatcher.sameBusiness("Pressroom Bar", "THE PRESS ROOM"))
        assertTrue(InspectionMatcher.sameBusiness("Joe's Crab Shack", "JOES CRAB SHACK"))
        assertFalse(InspectionMatcher.sameBusiness("The Press Room", "Pressure Cooker Room Service"))
        assertNotNull(InspectionMatcher.match("Truluck's", "400 Main St, Austin, TX", pin, listOf(at("TRULUCKS'S", "400 MAIN ST"))))
    }

    @Test fun htmlAmpersandInAFeedNameIsAnAnd() {
        assertTrue(InspectionMatcher.sameBusiness("Svinninge Pizzaria & Steakhouse", "SVINNINGE PIZZARIA &amp; STEAKHOUSE"))
    }

    @Test fun compassWordsAndStreetTypesInAddressKeys() {
        assertTrue(InspectionMatcher.sameAddress("1200 SE Main Street, Portland", "1200 Southeast Main St"))
        assertTrue(InspectionMatcher.sameAddress("45 NW Cedar Blvd", "45 Northwest Cedar Boulevard"))
        assertTrue(InspectionMatcher.sameAddress("9 Ocean Parkway", "9 OCEAN PKWY"))
        assertTrue(InspectionMatcher.sameAddress("700 Saint Charles Avenue", "700 St Charles Ave"))
        assertFalse(InspectionMatcher.sameAddress("1200 SE Main Street", "1201 SE Main Street"))
        assertFalse(InspectionMatcher.sameAddress("1200 SE Main Street", "1200 SE Oak Street"))
    }

    @Test fun anAddressWithTheNumberAfterTheStreetStillKeys() {
        assertEquals(InspectionMatcher.addressKey("Sejong-daero 110"), InspectionMatcher.addressKey("110 Sejong-daero"))
        assertEquals("110" to "sejong", InspectionMatcher.addressKey("110 Sejong-daero"))
    }

    @Test fun nativeScriptNamesTokenizeByLetters() {
        assertEquals(listOf("스타벅스", "강남점"), InspectionMatcher.nameTokens("스타벅스 강남점"))
        assertEquals(listOf("डोमिनोस", "पिज्जा"), InspectionMatcher.nameTokens("डोमिनो'स पिज्जा"))
        assertEquals(listOf("кафе", "пушкин"), InspectionMatcher.nameTokens("Кафе Пушкин"))
        assertTrue(InspectionMatcher.sameBusiness("스타벅스 강남점", "스타벅스"))
        assertTrue(InspectionMatcher.sameBusiness("전통 대전면가 명동점", "대전면가"))
        assertTrue(InspectionMatcher.sameBusiness("寿司 青木", "青木 寿司"))
        assertFalse(InspectionMatcher.sameBusiness("스타벅스 강남점", "이디야 강남점"))
        assertFalse(InspectionMatcher.sameBusiness("Кафе Пушкин", "Кафе Тургенев"))
    }

    @Test fun aSiblingUnitAtTheSameAddressIsNotTheSameBusiness() {
        // a hotel's record for the restaurant inside it, a market's for a stall: same address, other business
        val hotel = listOf(Premises("GRAND HOTEL SAN FRANCISCO", "400 MAIN ST", pin.lat, pin.lng, "h"))
        assertNull(InspectionMatcher.match("Harvest Table", "400 Main St, San Francisco, CA", pin, hotel))
        val market = listOf(Premises("PIKE PLACE MARKET", "85 PIKE ST", pin.lat, pin.lng, "m"))
        assertNull(InspectionMatcher.match("Lowell's Seafood Stall", "85 Pike St, Seattle", pin, market))
        // two brands under one roof are matched only by their own name
        val roof = listOf(Premises("PORTILLO'S HOT DOGS", "100 W ONTARIO ST", pin.lat, pin.lng, "b"))
        assertNull(InspectionMatcher.match("Portillo's & Barnelli's Chicago", "100 W Ontario St, Chicago, IL", pin, roof))
        assertNotNull(InspectionMatcher.match("Portillo's Hot Dogs", "100 W Ontario St, Chicago, IL", pin, roof))
    }

    @Test fun nameSearchesAskForTheTwoLongestWords() {
        val s = GenericInspectionSource(InspectionAuthorities.all.first { it.id == "us-md-montgomery" }, object : InspectionHttp {
            override suspend fun get(url: String): String? = null
        })
        assertEquals(listOf("MARIACHI", "GRILL"), s.nameWords("Mi Mariachi Bar & Grill"))
        assertEquals(listOf("TRULUCK"), s.nameWords("Truluck's"))
        assertEquals(listOf("스타벅스", "강남점"), s.nameWords("스타벅스 강남점"))
        assertEquals(listOf("RODE"), s.nameWords("Røde"))
        val url = java.net.URLDecoder.decode(s.queryUrl("Mi Mariachi Bar & Grill", "11301 Fern St, Silver Spring, MD 20902", 39.0, -77.0)!!, "UTF-8")
        assertTrue(url, url.contains("(upper(business_name) like '%MARIACHI%' OR upper(business_name) like '%GRILL%') AND upper(address) like '%11301%'"))
    }

    @Test fun theCityOfTheAddressIsNotPartOfTheName() {
        val none = Double.NaN
        fun one(name: String, addr: String) = listOf(Premises(name, addr, none, none, "k"))
        assertNotNull(InspectionMatcher.match("Izgara Oslo", "Brugata 3, 0186 Oslo, Norway", pin, one("Izgara Tyrkisk Restaurant", "3 Brugata 0186")))
        assertNotNull(InspectionMatcher.match("Harbour City Halifax", "1990 Barrington St, Halifax, NS B3J 1P2, Canada", pin, one("HARBOUR CITY BAR & GRILL", "1990 BARRINGTON, HALIFAX")))
        assertNotNull(InspectionMatcher.match("Pura Vida - Brickell Millecento", "1104 S Miami Ave, Miami, FL 33130", pin, one("PURA VIDA MIAMI", "1104 S MIAMI AVE 33130")))
        assertNotNull(InspectionMatcher.match("La Hacienda San Rafael", "3815 Redwood Hwy, San Rafael, CA 94903", pin, one("LA HACIENDA TAQUERIA", "3815 REDWOOD HWY, SAN RAFAEL, CA 94903")))
        // the city never makes two other names one, and a street word in the name is not a city word
        assertNull(InspectionMatcher.match("Oslo Burger", "Brugata 3, 0186 Oslo, Norway", pin, one("Oslo Sushi", "3 Brugata 0186")))
        assertEquals(setOf("oslo", "norway"), InspectionMatcher.cityWords("Brugata 3, 0186 Oslo, Norway"))
        assertEquals(setOf("seattle", "wa"), InspectionMatcher.cityWords("Armory, 305 Harrison St, Seattle, WA 98109"))
    }

    @Test fun streetTypesOrdinalsAndDigitNamesInNames() {
        assertTrue(InspectionMatcher.sameBusiness("Jackson Street Tavern", "Jackson St Tavern"))
        assertTrue(InspectionMatcher.sameBusiness("Thai On 1 - Belltown", "THAI ON 1ST"))
        assertTrue(InspectionMatcher.sameBusiness("Ø12 Coffee & Eatery", "Ø12"))
        assertFalse(InspectionMatcher.sameBusiness("Thai On 2 - Belltown", "THAI ON 1ST"))
    }

    @Test fun anAddressWithTheNumberAfterTheStreetAndAPostcodeStillKeys() {
        assertEquals("3" to "brugata", InspectionMatcher.addressKey("Brugata 3, 0186 Oslo, Norway"))
        assertEquals("305" to "harrison", InspectionMatcher.addressKey("Armory, 305 Harrison St, Seattle, WA 98109"))
    }

    @Test fun switchedOffSourcesStayInTheCodeButOutOfTheCatalog() {
        val fetcher = app.vela.core.safety.SafetyFetcher(app.vela.core.safety.OkHttpSafetyHttp())
        val on = FoodInspections.catalog(fetcher).map { it.id }
        val all = FoodInspections.all(fetcher, OkInspectionHttp()).map { it.id }
        for (id in InspectionOff.reasons.keys) {
            assertTrue(id, id in all)
            assertFalse(id, id in on)
        }
        assertTrue("uk-fsa" in on)
        assertTrue(InspectionOff.reasons.values.all { it.length > 20 })
    }

    @Test fun aHotelOrMarketRecordIsNotTheRestaurantInsideIt() {
        assertFalse(InspectionMatcher.sameBusiness("Apotek Restaurant", "Apotek Hotel"))
        assertFalse(InspectionMatcher.sameBusiness("Harvest Table", "Harvest Table Market"))
        // a restaurant listed under its hotel keeps its own name in the record: still the same business
        assertTrue(InspectionMatcher.sameBusiness("Corinne Austin", "Corinne Marriott Hotel Austin"))
        assertTrue(InspectionMatcher.sameBusiness("Wild Swann Restaurant", "THE WILD SWANN AT THE GRADY HOTEL"))
        assertTrue(InspectionMatcher.sameBusiness("Grand Hotel Cafe", "Grand Hotel"))
    }
}
