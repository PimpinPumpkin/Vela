package app.vela.core.inspect

import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import app.vela.core.safety.SafetyReply
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Test

/** sp-foodfix-1201: two listings with no inspection row (audit rb2, P45 Austin and P46 Toronto). */
class InspectFoodFixTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()

    @Test fun torontoVenueListedUnderItsLegalNameIsFoundByStreetAddress() = runBlocking {
        val urls = ArrayList<String>()
        val http = SafetyHttp { url, _, _ ->
            val q = java.net.URLDecoder.decode(url, "UTF-8").substringAfter("&q=")
            urls.add(q)
            SafetyReply(200, text(if (q.startsWith("pai")) "toronto_pai_by_name.json" else "toronto_pai_by_address.json"))
        }
        val r = TorontoSource(SafetyFetcher(http)).lookup("PAI Northern Thai Kitchen", "18 Duncan St, Toronto, ON M5H 3G8", 43.6478, -79.3883)
        assertNotNull(r)
        assertEquals("2026-10-16", r!!.lastDate)
        assertEquals(listOf("pai northern", "18 duncan"), urls)
    }

    @Test fun aShortNameAtTheSameAddressMatchesItsLongerListing() {
        val at = app.vela.core.model.LatLng(43.6478, -79.3883)
        val feed = Premises("PAI RESTAURANT", "18 Duncan St None M5H 3G8", 43.64783517, -79.38834, "k")
        assertEquals(feed, InspectionMatcher.match("PAI Northern Thai Kitchen", "18 Duncan St, Toronto, ON M5H 3G8", at, listOf(feed)))
    }

    @Test fun siblingsAtTheSameAddressStayApart() {
        val at = app.vela.core.model.LatLng(43.6478, -79.3883)
        val hotel = Premises("Apotek Hotel", "18 Duncan St", 43.6478, -79.3883, "h")
        val inn = Premises("Pai Inn", "18 Duncan St", 43.6478, -79.3883, "g")
        assertNull(InspectionMatcher.match("Apotek Restaurant", "18 Duncan St, Toronto", at, listOf(hotel)))
        assertNull(InspectionMatcher.match("Pai Northern Thai Kitchen", "18 Duncan St, Toronto", at, listOf(inn)))
    }

    @Test fun austinVenueGeocodedAtAnOldAddressIsFoundByItsUniqueName() = runBlocking {
        val urls = ArrayList<String>()
        val http = SafetyHttp { url, _, _ ->
            urls.add(java.net.URLDecoder.decode(url, "UTF-8"))
            SafetyReply(200, if (urls.size == 1) "[]" else text("austin_franklin_by_name.json"))
        }
        val r = AustinSource(SafetyFetcher(http)).lookup("Franklin Barbecue", "900 E 11th St, Austin, TX 78702", 30.2701, -97.7314)
        assertNotNull(r)
        assertEquals("2025-05-21", r!!.lastDate)
        assertEquals(2, urls.size)
    }

    @Test fun aCategoryInTheListingsOwnScriptIsAFoodPlace() {
        assertTrue(InspectionFoodPlace.isFoodPlace(listOf("火鍋餐廳"), null))
        assertTrue(InspectionFoodPlace.isFoodPlace(listOf("ラーメン店"), null))
        assertTrue(InspectionFoodPlace.isFoodPlace(listOf("Hot pot"), null))
        assertFalse(InspectionFoodPlace.isFoodPlace(listOf("理髒店"), null))
    }

    @Test fun twoPremisesOfOneNameInTheCityStayUnmatched() = runBlocking {
        val one = text("austin_franklin_by_name.json").trim()
        val two = one.substring(0, one.length - 1) + "," + one.substring(1).replace("10523909", "10999999")
        val http = SafetyHttp { url, _, _ -> SafetyReply(200, if ("within_circle" in java.net.URLDecoder.decode(url, "UTF-8")) "[]" else two) }
        assertNull(AustinSource(SafetyFetcher(http)).lookup("Franklin Barbecue", "900 E 11th St, Austin, TX 78702", 30.2701, -97.7314))
    }
}
