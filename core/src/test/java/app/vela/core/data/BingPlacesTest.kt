package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SiteReview
import app.vela.core.util.OpeningHours
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime

/** Bing as a second source for empty place details (SPEC 5.9). The fixtures are trimmed replies for
 *  places in Davis and Sacramento. */
class BingPlacesTest {
    private fun page(name: String) = checkNotNull(javaClass.getResource("/bing/$name.html")).readText()

    private val coop = Place("coop", "Davis Food Co-op", LatLng(38.54931, -121.74002), address = "620 G St, Davis, CA 95616")
    private var now = 0L
    private val sent = mutableListOf<Request>()

    @Before fun setUp() {
        BingPlaces.source = { Calibration.DEFAULT }
        BingPlaces.clock = { now }
        BingPlaces.resetPause()
    }

    @After fun tearDown() {
        BingPlaces.source = { CalibrationStore.latest }
        BingPlaces.clock = { System.nanoTime() / 1_000_000 }
        BingPlaces.resetPause()
    }

    private fun answering(code: Int, body: String) = OkHttpClient.Builder().addInterceptor { chain ->
        sent += chain.request()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
            .body(body.toResponseBody("text/html".toMediaType())).build()
    }.build()

    @Test fun aPlacesCardGivesItsFieldsAndItsWeekFromMonday() {
        val b = BingPlaces.parse(page("one_place")).single()
        assertEquals("Davis Food Co-op", b.name)
        assertEquals("620 G St, Davis, CA 95616", b.address)
        assertEquals("+1 530-758-2667", b.phone)
        assertEquals("http://davisfood.coop/", b.website)
        assertEquals(4.0, b.rating!!, 0.0)
        assertEquals(305, b.ratingCount)
        assertEquals("Yelp", b.ratingFrom)
        assertEquals(7, b.hours.size)
        assertEquals("Monday: 7 AM\u201310 PM", b.hours[0])
        assertEquals("Thursday: 7 AM\u20131 PM", b.hours[3])
    }

    @Test fun theHoursReadAsVelasOwn() {
        val hours = BingPlaces.parse(page("one_place")).single().hours
        assertEquals(true, OpeningHours.statusAt(hours, LocalDateTime.of(2026, 11, 23, 12, 0))?.open) // a Monday
        assertEquals(false, OpeningHours.statusAt(hours, LocalDateTime.of(2026, 11, 23, 23, 0))?.open)
    }

    @Test fun aPlaceOpenAllDayHasSevenLines() {
        val b = BingPlaces.parse(page("all_day")).first()
        assertEquals("UC Davis Medical Center", b.name)
        assertEquals(7, b.hours.size)
        assertTrue(b.hours.all { it.endsWith(": Open 24 hours") })
    }

    @Test fun aListGivesEveryCandidateAndNoWeek() {
        val all = BingPlaces.parse(page("list"))
        assertEquals(4, all.size)
        assertTrue(all.all { it.hours.isEmpty() || it.hours.size == 7 })
    }

    /** The card with a reviews block in Bing's shape; the people and texts are made up. */
    private fun withReviews(vararg values: String) = page("one_place") + "<div revData=\"" +
        """{"Provider":{"Name":"Yelp"},"Reviews":{"Values":[${values.joinToString(",")}]}}""".replace("\"", "&quot;") + "\"></div>"

    private fun review(text: String = "Good bread.", ten: String = "9", by: String = "Test A.", url: String = "https://www.yelp.com/biz/x?hrid=1", site: String = "\"Tripadvisor\"") =
        """{"Text":"$text","Rating":{"ReviewRating":$ten,"ProviderName":$site,"ReviewerName":"$by","ReviewTimeStamp":"Nov 9, 2026"},"FullReviewLink":{"Url":"$url"}}"""

    @Test fun reviewsKeepTheirSiteStarsAndLink() {
        val got = BingPlaces.parse(withReviews(review(), review(site = "null", ten = "2"))).single().reviews
        assertEquals(SiteReview("Tripadvisor", "Test A.", 5, "Nov 9, 2026", "Good bread.", "https://www.yelp.com/biz/x?hrid=1"), got[0])
        assertEquals("Yelp", got[1].site) // no site of its own: the block's
        assertEquals(1, got[1].stars)
    }

    @Test fun aPlainLinkIsOpenedSecurely() {
        val got = BingPlaces.parse(withReviews(review(url = "http://www.tripadvisor.com/r1"))).single().reviews.single()
        assertEquals("https://www.tripadvisor.com/r1", got.url)
    }

    @Test fun aReviewMissingAPartIsLeftOut() {
        val bad = arrayOf(review(text = " "), review(ten = "null"), review(ten = "0"), review(by = ""), review(url = "javascript:1"))
        assertEquals(1, BingPlaces.parse(withReviews(*bad, review())).single().reviews.size)
        assertTrue(BingPlaces.parse(page("one_place")).single().reviews.isEmpty())
        // A block that cannot be read costs the reviews, not the place.
        val broken = BingPlaces.parse(page("one_place") + "<div revData=\"{&quot;Reviews\"></div>").single()
        assertEquals("Davis Food Co-op", broken.name)
        assertTrue(broken.reviews.isEmpty())
    }

    @Test fun aWeekWithAMissingDayIsNoWeek() {
        val six = page("one_place").replaceFirst(Regex("(?s)<tr>.*?</tr>"), "")
        assertTrue(BingPlaces.parse(six).single().hours.isEmpty())
    }

    @Test fun unreadableRepliesGiveNothing() {
        assertTrue(BingPlaces.parse("").isEmpty())
        assertTrue(BingPlaces.parse("<html>please wait</html>").isEmpty())
        assertTrue(BingPlaces.parse("data-entity=\"{&quot;entity&quot;:\"").isEmpty())
    }

    @Test fun hourRangesAreRewritten() {
        assertEquals("7 AM\u201310 PM", BingPlaces.range("7 a.m. - 10 p.m."))
        assertEquals("10:30 AM\u201312 PM", BingPlaces.range("10:30 a.m. - noon"))
        assertEquals("12 AM\u20135 PM", BingPlaces.range("midnight - 5 p.m."))
        assertEquals("Open 24 hours", BingPlaces.range("Open 24 hours"))
        assertEquals("Closed", BingPlaces.range("closed"))
        assertEquals("By appointment", BingPlaces.range("By appointment"))
    }

    @Test fun onlyTheSamePlaceIsTaken() {
        assertNotNull(BingPlaces.best(coop, BingPlaces.parse(page("one_place"))))
        // Bing answers the station with the bike parking beside it.
        val station = Place("s", "Davis Amtrak Station", LatLng(38.54343, -121.73768))
        assertNull(BingPlaces.best(station, BingPlaces.parse(page("other_thing"))))
        // The same name in another part of town is another branch.
        assertNull(BingPlaces.best(coop.copy(location = LatLng(38.5600, -121.7400), address = null), BingPlaces.parse(page("one_place"))))
    }

    @Test fun theSameHouseMayBeFartherOff() {
        val off = coop.copy(location = LatLng(38.5520, -121.7400)) // about 300 m
        assertNotNull(BingPlaces.best(off, BingPlaces.parse(page("one_place"))))
        assertNull(BingPlaces.best(off.copy(address = "700 G St, Davis"), BingPlaces.parse(page("one_place"))))
        assertTrue(BingPlaces.sameHouse("620 G St, Davis", "620 G Street"))
        assertTrue(BingPlaces.sameHouse("100 N Main St", "100 Main St"))
        assertFalse(BingPlaces.sameHouse("100 N Main St", "100 N Elm St"))
        assertFalse(BingPlaces.sameHouse("G St", "G St"))
        assertFalse(BingPlaces.sameHouse(null, null))
    }

    @Test fun fillTakesOnlyWhatIsEmptyAndNamesTheSource() {
        val b = BingPlaces.parse(page("one_place")).single()
        val filled = BingPlaces.fill(coop, b)
        assertEquals("+1 530-758-2667", filled.phone)
        assertEquals(7, filled.hours.size)
        assertEquals(4.0, filled.rating!!, 0.0)
        assertEquals("Bing, Yelp", filled.detailsFrom)

        val rated = coop.copy(phone = "own", rating = 4.6, reviewCount = 900)
        val kept = BingPlaces.fill(rated, b)
        assertEquals("own", kept.phone)
        assertEquals(4.6, kept.rating!!, 0.0)
        assertEquals(900, kept.reviewCount)
        assertEquals("Bing", kept.detailsFrom)
        // A rating Restaurant Guru gave a result row keeps its credit.
        assertEquals("Bing, Restaurant Guru (Google)", BingPlaces.fill(rated.copy(detailsFrom = "Restaurant Guru (Google)"), b).detailsFrom)
    }

    @Test fun aCompletePlaceIsNeitherAskedAboutNorCredited() {
        val b = BingPlaces.parse(page("one_place")).single()
        val full = coop.copy(phone = "p", website = "w", hours = b.hours, rating = 4.6)
        assertFalse(BingPlaces.wanted(full))
        assertSame(full, BingPlaces.fill(full, b))
        assertTrue(BingPlaces.wanted(coop))
        assertFalse(BingPlaces.wanted(coop.copy(id = "pin:1")))
        assertFalse(BingPlaces.wanted(coop.copy(permanentlyClosed = true)))
    }

    @Test fun theRequestCarriesThePlaceAndNoCookie() = runBlocking {
        assertNotNull(BingPlaces.fetch(answering(200, page("one_place")), coop))
        val url = sent.single().url
        assertEquals("www.bing.com", url.host)
        assertEquals("Davis Food Co-op 620 G St, Davis, CA 95616", url.queryParameter("q"))
        assertEquals("38.549310,-121.740020", url.queryParameter("bmpoint"))
        assertFalse(url.toString().contains('{'))
        assertNull(sent.single().header("Cookie"))
    }

    @Test fun aRefusalPausesAndAFailureDoesNot() = runBlocking {
        assertNull(BingPlaces.fetch(answering(429, ""), coop))
        assertNull(BingPlaces.fetch(answering(200, page("one_place")), coop))
        assertEquals(1, sent.size)
        now += 30 * 60_000L
        assertNotNull(BingPlaces.fetch(answering(200, page("one_place")), coop))
        assertNull(BingPlaces.fetch(answering(404, ""), coop))
        assertNotNull(BingPlaces.fetch(answering(200, page("one_place")), coop))
        assertEquals(4, sent.size)
    }

    @Test fun theDialTurnsItOff() = runBlocking {
        BingPlaces.source = { Calibration.DEFAULT.copy(tuning = mapOf("bingPlacesOff" to 1.0)) }
        assertNull(BingPlaces.fetch(answering(200, page("one_place")), coop))
        assertTrue(sent.isEmpty())
    }

    @Test fun aPushedPathNeverLeavesBing() {
        fun pushed(path: String) = CalibrationStore.parseBundle("""{"version": 99, "bingPlacePath": "$path"}""")!!
        val c = pushed("/new?q={QUERY}&at={LAT},{LNG}")
        assertEquals("https://www.bing.com/new?q=Davis%20Food%20Co-op%20620%20G%20St%2C%20Davis%2C%20CA%2095616&at=38.549310,-121.740020",
            BingPlaces.requestUrl(c, coop))
        for (tricky in listOf("//example.org/?q={QUERY}{LAT}{LNG}", "/@example.org/?q={QUERY}{LAT}{LNG}")) {
            assertEquals(tricky, "www.bing.com", BingPlaces.requestUrl(pushed(tricky), coop).toHttpUrl().host)
        }
        for (bad in listOf("https://example.org/?q={QUERY}{LAT}{LNG}", "@example.org/?q={QUERY}{LAT}{LNG}", "/new?q={QUERY}", "/a b?q={QUERY}{LAT}{LNG}", "")) {
            assertEquals(bad, BingPlaces.DEFAULT_PATH, pushed(bad).bingPlacePath)
        }
    }
}
