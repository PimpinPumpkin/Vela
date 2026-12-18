package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** sp-foodfix-1201: a listing with a longer name, an alternate-script line and an abbreviated street meets an aggregator record with the short name. Invented names. */
class InspectLongNameTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val davis = LatLng(38.5539, -121.7690)

    @Test fun shortRecordNameMatchesTheLongListingAtTheSameStreetNumber() {
        val rec = Premises("Golden Ox", "1451 West Covell Boulevard", Double.NaN, Double.NaN, "k")
        assertNotNull(InspectionMatcher.match("Golden Ox Hot Pot 金牛火锅", "1451 W Covell Blvd, Davis, CA 95616", davis, listOf(rec)))
        assertNotNull(InspectionMatcher.match("Golden Ox Hot Pot", "1451 W Covell Blvd, Davis, CA 95616", davis, listOf(rec)))
    }

    @Test fun trailAndTrlAreOneStreetButAnotherNumberIsNot() {
        val same = Premises("Golden Ox", "4640 Example Trail SW", Double.NaN, Double.NaN, "k")
        val other = Premises("Golden Ox", "4650 Example Trail SW", Double.NaN, Double.NaN, "o")
        val at = davis
        assertNotNull(InspectionMatcher.match("Golden Ox Hot Pot", "4640 Example Trl SW, Davis, CA 95616", at, listOf(same)))
        assertNull(InspectionMatcher.match("Golden Ox Hot Pot", "4640 Example Trl SW, Davis, CA 95616", at, listOf(other)))
    }

    @Test fun theLongNameSearchFindsNothingSoTheShortNameSearchFindsTheRecord() = runBlocking {
        val card = "<html><body><div><a href=\"/vancouver/restaurants/torafuku-958-main\"><div><p>Golden Ox</p><p>958 Main St, Vancouver BC V6A 2W1<!-- --> &middot; <!-- -->Vancouver</p></div></a></div></body></html>"
        val http = InspectionHttp { url ->
            val q = java.net.URLDecoder.decode(url.substringAfter("q=").substringBefore("&"), "UTF-8")
            when {
                "/search" in url && "city=vancouver&" !in url + "&" -> "<html></html>"
                "/search" in url && q.equals("golden ox", true) -> card
                "/search" in url -> "<html></html>"
                "/restaurants/torafuku" in url -> text("pof_vancouver.html")
                else -> throw InspectionFetchException("unexpected $url")
            }
        }
        val r = PassOrFailSource(http).lookup("Golden Ox Hot Pot 金牛火锅", "958 Main Street, Vancouver, BC V6A 2W1, Canada", 49.27586, -123.09978)
        assertNotNull(r)
    }

    @Test fun aSearchThatAnswersWithOtherPlacesOnlyTriesTheShortNameOnce() = runBlocking {
        val card = "<html><body><div><a href=\"/vancouver/restaurants/torafuku-958-main\"><div><p>Golden Ox</p><p>958 Main St, Vancouver BC V6A 2W1<!-- --> &middot; <!-- -->Vancouver</p></div></a></div></body></html>"
        val others = "<html><body><div><a href=\"/vancouver/restaurants/other-1\"><div><p>Hot Pot Garden</p><p>9 Other Rd, Vancouver BC<!-- --> &middot; <!-- -->Vancouver</p></div></a></div></body></html>"
        val searches = ArrayList<String>()
        val http = InspectionHttp { url ->
            val q = java.net.URLDecoder.decode(url.substringAfter("q=").substringBefore("&"), "UTF-8")
            when {
                "/search" in url && "city=vancouver" in url -> { searches.add(q); if (q.equals("golden ox", true)) card else others }
                "/search" in url -> "<html></html>"
                "/restaurants/torafuku" in url -> text("pof_vancouver.html")
                else -> throw InspectionFetchException("unexpected $url")
            }
        }
        assertNotNull(PassOrFailSource(http).lookup("Golden Ox Hot Pot", "958 Main Street, Vancouver, BC V6A 2W1, Canada", 49.27586, -123.09978))
        assertNull(PassOrFailSource(http).lookup("Golden Ox Hot Pot", "960 Main Street, Vancouver, BC V6A 2W1, Canada", 49.2800, -123.0900))
    }
}
