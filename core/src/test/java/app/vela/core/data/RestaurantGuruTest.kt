package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SiteRating
import app.vela.core.model.SiteReview
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import java.io.IOException
import java.time.LocalDate

/** Restaurant Guru's search and page, and what happens when the site refuses (SPEC 5.11). The fixtures
 *  are the site's markup with a made-up restaurant in Davis, made-up people and made-up texts. */
class RestaurantGuruTest {
    private fun file(name: String) = checkNotNull(javaClass.getResource("/restaurantguru/$name")).readText()
    private val search = file("search.json")
    private val page = file("page.html")
    private val url = "https://restaurantguru.com/Cafe-Amapola-Davis"
    private val day = LocalDate.of(2026, 12, 5)

    private val cafe = Place("a", "Caf\u00e9 Amapola", LatLng(38.5435, -121.7402), category = "Restaurant", address = "1100 3rd St, Davis, CA 95616")
    private var now = 0L
    private val sent = mutableListOf<Request>()

    @Before fun setUp() {
        RestaurantGuru.source = { Calibration.DEFAULT }
        RestaurantGuru.clock = { now }
        RestaurantGuru.today = { day }
        RestaurantGuru.reset()
    }

    @After fun tearDown() {
        RestaurantGuru.source = { CalibrationStore.latest }
        RestaurantGuru.clock = { System.nanoTime() / 1_000_000 }
        RestaurantGuru.today = { LocalDate.now() }
        RestaurantGuru.reset()
    }

    /** [answer] by host: a status and a body for the search and for the page. */
    private fun site(location: String? = null, answer: (search: Boolean) -> Pair<Int, String>) = OkHttpClient.Builder().addInterceptor { chain ->
        sent += chain.request()
        val (code, body) = answer(chain.request().url.host == RestaurantGuru.SEARCH_HOST)
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").apply { location?.let { header("Location", it) } }
            .body(body.toResponseBody("text/html".toMediaType())).build()
    }.build()

    private val good = site { if (it) 200 to search else 200 to page }

    // ---- reading ----

    @Test fun theSearchGivesTheSitesOwnPagesOnly() {
        val cards = RestaurantGuru.parseSearch(search)
        assertEquals(3, cards.size) // the fourth has no page yet, only a form on another host
        assertEquals(RestaurantGuru.Card("Caf\u00e9 Amapola", url, "1100 Third St"), cards[0])
        assertTrue(RestaurantGuru.parseSearch("not json").isEmpty())
        assertTrue(RestaurantGuru.parseSearch("{\"html\":\"\"}").isEmpty())
    }

    @Test fun thePageSaysWhereItIs() {
        val p = RestaurantGuru.parsePage(page, url, day)
        assertEquals(38.5435, p.at!!.lat, 1e-6)
        assertEquals(-121.7402, p.at!!.lng, 1e-6)
        assertEquals("1100 Third St", p.street)
        assertEquals("+15305550142", p.phone)
    }

    @Test fun eachSitesRatingIsPutOnFiveStars() {
        val r = RestaurantGuru.parseRatings(page).associateBy { it.site }
        // Not Zomato's, not Facebook's single vote, and not the page's own 5 out of 5.
        assertEquals(setOf("Foursquare", "Google", "Tripadvisor", "OpenTable"), r.keys)
        assertEquals(4.3, r.getValue("Foursquare").stars, 1e-9) // 8.6 out of 10
        assertEquals(1134, r.getValue("Foursquare").count)
        assertEquals(SiteRating("Tripadvisor", 4.2, 1082), r.getValue("Tripadvisor"))
        assertEquals(SiteRating("OpenTable", 4.7, 8350), r.getValue("OpenTable"))
        assertTrue(RestaurantGuru.parseRatings("<html></html>").isEmpty())
    }

    @Test fun reviewsKeepTheSiteTheyWereWrittenOnAndTheirDay() {
        val r = RestaurantGuru.parseReviews(page, url, day)
        assertEquals(2, r.size) // the one with stars alone is left out
        assertEquals(
            SiteReview("Google", "Test A.", 5, "Nov 6, 2026", "The soup was hot and the bread still warm. We sat by the window and nobody hurried us.", url, "Restaurant Guru",
                portrait = "https://lh3.googleusercontent.com/a/test-a=s120"),
            r[0],
        )
        assertEquals("https://img.restaurantguru.com/test-c.jpg", r[1].portrait)
        assertEquals(listOf("https://img.restaurantguru.com/test-1.jpg", "https://img.restaurantguru.com/test-2.jpg"), r[1].photos) // not the site's own sign
        assertEquals("Facebook", r[1].site)
        assertEquals(2, r[1].stars)
        assertEquals("Oct 5, 2026", r[1].date)
    }

    @Test fun agesBecomeDays() {
        fun d(s: String) = RestaurantGuru.dayOf(s, day)?.toString()
        assertEquals("2026-12-05", d("3 hours ago"))
        assertEquals("2026-12-04", d("yesterday"))
        assertEquals("2026-11-06", d("29 days ago"))
        assertEquals("2026-11-28", d("a week ago"))
        assertEquals("2026-11-05", d("a month ago"))
        assertEquals("2024-12-05", d("2 years ago"))
        assertNull(d("Dec 2019"))
        assertNull(d(""))
    }

    // ---- asking ----

    @Test fun aRestaurantCostsOneSearchAndOnePageADay() = runBlocking<Unit> {
        val r = RestaurantGuru.fetch(good, cafe)!!
        assertEquals("Restaurant Guru", r.via)
        assertEquals(url, r.url)
        assertEquals(2, sent.size)
        assertEquals("https://search.restaurantguru.com/term?q=Caf%C3%A9%20Amapola&type=short&geo_point=38.5435,-121.7402", sent[0].url.toString())
        assertEquals(url, sent[1].url.toString())
        assertTrue(sent.all { it.header("Cookie") == null && it.header("User-Agent") == Calibration.DEFAULT.userAgent })
        // Again, and as another listing of the same restaurant: nothing is sent.
        assertNotNull(RestaurantGuru.fetch(good, cafe))
        assertNotNull(RestaurantGuru.fetch(good, cafe.copy(id = "b")))
        assertEquals(2, sent.size)
        now += RestaurantGuru.KEEP_MS
        assertNotNull(RestaurantGuru.fetch(good, cafe))
        assertEquals(4, sent.size)
    }

    @Test fun twoCallersAtOnceShareOneAnswer() = runBlocking<Unit> {
        val r = listOf(async { RestaurantGuru.fetch(good, cafe) }, async { RestaurantGuru.fetch(good, cafe) }).awaitAll()
        assertTrue(r.all { it != null })
        assertEquals(2, sent.size)
    }

    @Test fun onlyPlacesThatServeFoodAreAsked() = runBlocking<Unit> {
        for (p in listOf(cafe.copy(category = "Hospital"), cafe.copy(category = "Supermarket"), cafe.copy(id = "pin:1"), cafe.copy(permanentlyClosed = true), cafe.copy(category = null)))
            assertNull(RestaurantGuru.fetch(good, p))
        assertTrue(sent.isEmpty())
    }

    @Test fun aRestaurantTheSiteDoesNotListCostsOneRequest() = runBlocking<Unit> {
        val other = cafe.copy(name = "Nothing Like Any Card")
        assertNull(RestaurantGuru.fetch(good, other))
        assertNull(RestaurantGuru.fetch(good, other))
        assertEquals(1, sent.size)
        // That was an answer, so the next restaurant is asked about.
        assertNotNull(RestaurantGuru.fetch(good, cafe))
    }

    @Test fun aPageOfAnotherRestaurantIsNotShownUntilThePhoneSettlesIt() = runBlocking<Unit> {
        // About 1 km off, on another street, and the name is on two cards.
        val off = cafe.copy(location = LatLng(38.5525, -121.7402), address = "9 Elm St, Davis")
        assertNull(RestaurantGuru.fetch(good, off))
        assertEquals(3, sent.size) // the search and the pages of both cards
        assertNotNull(RestaurantGuru.fetch(good, off.copy(phone = "(530) 555-0142")))
        assertEquals(3, sent.size)
    }

    /** [answer] by the whole address, for the ways that need more than one page. */
    private fun byUrl(answer: (String) -> Pair<Int, String>) = OkHttpClient.Builder().addInterceptor { chain ->
        sent += chain.request()
        val (code, body) = answer(chain.request().url.toString())
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody("text/html".toMediaType())).build()
    }.build()

    private fun json(html: String, next: String = "", sites: String = "") =
        JsonObject(mapOf("html" to JsonPrimitive(html), "link_next" to JsonPrimitive(next), "agency_selector" to JsonPrimitive(sites))).toString()

    private val elsewhere = page.replace("38.54350000", "38.60000000").replace("1100 Third St", "900 K St").replace("+15305550142", "+19165550142")

    @Test fun theSecondPageIsOpenedWhenTheFirstIsAnotherRestaurant() = runBlocking<Unit> {
        // The place has no street, so the nearest card goes first.
        val bare = cafe.copy(address = null)
        val http = byUrl { u -> if ("search." in u) 200 to search else if (u == url) 200 to elsewhere else 200 to page }
        assertEquals(url.replace("Davis", "Sacramento-2"), RestaurantGuru.fetch(http, bare)!!.url)
        assertEquals(3, sent.size)
        assertNotNull(RestaurantGuru.fetch(http, bare))
        assertEquals(3, sent.size)
    }

    @Test fun theShorterNameIsSearchedOnceWhenTheWholeOneFindsNothing() = runBlocking<Unit> {
        val long = cafe.copy(name = "Caf\u00e9 Amapola & Garden Rooms of Davis")
        val http = byUrl { u -> if ("Garden" in u) 200 to "{\"html\":\"Nothing found\"}" else if ("search." in u) 200 to search else 200 to page }
        assertNotNull(RestaurantGuru.fetch(http, long))
        assertEquals(listOf("Caf\u00e9 Amapola & Garden Rooms of Davis", "Caf\u00e9 Amapola", null), sent.map { it.url.queryParameter("q") })
    }

    @Test fun aPlaceThatWasNotFoundIsAskedAboutAgainOnceItHasAnAddress() = runBlocking<Unit> {
        val other = search.replace("Caf\u00e9 Amapola", "Copper Bakery").replace("Cafe Amapola", "Copper Bakery").replace("Street Brewing Company", "Kitchen Garden Rooms")
        val http = byUrl { u -> if ("search." in u) 200 to other else 200 to page }
        val place = cafe.copy(name = "Amapola", address = null)
        assertNull(RestaurantGuru.fetch(http, place))
        assertNull(RestaurantGuru.fetch(http, place))
        assertEquals(1, sent.size)
        assertNotNull(RestaurantGuru.fetch(http, place.copy(address = "1 Elm Street, Davis"))) // the third card stands there
        assertEquals(3, sent.size)
    }

    // ---- the lists of more reviews ----

    private fun card(by: String, text: String, stamp: String = "a week ago") = "<div data-id=\"1\" data-score=\"4\" class=\"o_review\"><a class=\"user_info__name\">$by</a>" +
        "<span class=\"gray\">$stamp</span><div class=\"text\"><span class=\"text_full\">$text</span></div></div>"

    private val openTable = "$url/reviews/opentable"
    private val foursquare = "$url/reviews/foursquare"

    private fun lists(more: (String) -> Pair<Int, String>) = byUrl { u -> if ("search." in u) 200 to search else if (u == url) 200 to page else more(u) }

    @Test fun theListsAreOneTapEachAndTheSitesTakeTurns() = runBlocking<Unit> {
        val http = lists { u ->
            when (u) {
                openTable -> 200 to json(card("Test D.", "Dinner at seven."), next = "$openTable/2")
                foursquare -> 200 to json(card("Test E.", "The patio."))
                "$openTable/2" -> 200 to json(card("Test F.", "Lunch at noon."))
                else -> 200 to json("") // Zomato has none
            }
        }
        assertTrue(RestaurantGuru.fetch(http, cafe)!!.more)
        assertEquals("nothing before the tap", 2, sent.size)
        val one = RestaurantGuru.more(http, cafe, google = false)!!
        assertEquals(3, sent.size)
        assertEquals("XMLHttpRequest", sent[2].header("X-Requested-With"))
        assertEquals(url, sent[2].header("Referer"))
        assertNull(sent[2].header("Cookie"))
        assertEquals(SiteReview("OpenTable", "Test D.", 4, "Nov 28, 2026", "Dinner at seven.", url, "Restaurant Guru"), one.reviews.last())
        assertEquals("Foursquare", RestaurantGuru.more(http, cafe, google = false)!!.reviews.last().site)
        val three = RestaurantGuru.more(http, cafe, google = false)!! // Zomato's is empty, so the next one is asked for too
        assertEquals(listOf(openTable, foursquare, "$url/reviews/zomato", "$openTable/2"), sent.drop(2).map { it.url.toString() })
        assertEquals("Test F.", three.reviews.last().author)
        assertFalse(three.more)
        RestaurantGuru.more(http, cafe, google = false)
        assertEquals(6, sent.size)
        // Kept with the answer: opened again, all of them are there and nothing is sent.
        assertEquals(three, RestaurantGuru.fetch(http, cafe))
        assertEquals(6, sent.size)
    }

    @Test fun withoutGoogleTheListOfAllIsReadTenPagesAtMost() = runBlocking<Unit> {
        val http = lists { u ->
            val n = u.substringAfterLast('/').toIntOrNull() ?: 1
            200 to json(card("Test $n", "Text number $n.", "a week ago on Google"), next = "$url/reviews/${n + 1}")
        }
        RestaurantGuru.fetch(http, cafe)
        repeat(14) { RestaurantGuru.more(http, cafe, google = true) }
        val r = RestaurantGuru.fetch(http, cafe)!!
        assertEquals(10, sent.count { "/reviews" in it.url.toString() })
        assertEquals(12, r.reviews.size)
        assertFalse(r.moreOfGoogle)
        assertEquals("$url/reviews", sent[2].url.toString())
    }

    @Test fun aListNeverLeadsOffThePage() = runBlocking<Unit> {
        val http = lists { 200 to json(card("Test D.", "Dinner.", "a week ago on Google"), next = "https://example.org/reviews/2") }
        RestaurantGuru.fetch(http, cafe)
        repeat(3) { RestaurantGuru.more(http, cafe, google = true) }
        assertTrue(sent.all { it.url.host.endsWith("restaurantguru.com") })
        // Only the lists of this page are taken from it, and Google's is not one of them.
        assertEquals(listOf(openTable, foursquare, "$url/reviews/zomato"), RestaurantGuru.parseLists(page + "<a href=\"https://restaurantguru.com/Other/reviews/yelp\">", url))
    }

    @Test fun aRowTakesWhatIsInHandAndNeverAsks() = runBlocking<Unit> {
        assertNull(RestaurantGuru.known(cafe))
        assertTrue(sent.isEmpty())
        RestaurantGuru.fetch(good, cafe)
        assertEquals(4.3, RestaurantGuru.fillRating(cafe, RestaurantGuru.known(cafe.copy(id = "row"))!!).rating!!, 1e-9)
        assertEquals(2, sent.size)
        now += RestaurantGuru.KEEP_MS
        assertNull(RestaurantGuru.known(cafe))
    }

    // ---- the site refuses ----

    private val human = "<html><title>One moment</title><body>We noticed suspicious activity. Please confirm that you are human.</body></html>"

    /** Refused at the search: one request in all, nothing shown, and nobody is asked for until the pause is over. */
    private fun refusedAtTheSearch(code: Int, body: String, location: String? = null) = runBlocking<Unit> {
        RestaurantGuru.reset(); sent.clear()
        val refusing = site(location) { code to body }
        assertNull("$code", RestaurantGuru.fetch(refusing, cafe))
        assertEquals("$code sends nothing more", 1, sent.size)
        assertNull(RestaurantGuru.fetch(good, cafe))
        assertNull(RestaurantGuru.fetch(good, cafe.copy(name = "Cafe Amapola", location = LatLng(38.5450, -121.7402))))
        now += 60 * 60_000L - 1
        assertNull(RestaurantGuru.fetch(good, cafe))
        assertEquals("$code pauses", 1, sent.size)
        now += 1
        assertNotNull("$code is asked again after the pause", RestaurantGuru.fetch(good, cafe))
        assertEquals(3, sent.size)
    }

    @Test fun a403Stops() = refusedAtTheSearch(403, "{\"error\":\"invalid_token\"}")
    @Test fun a429Stops() = refusedAtTheSearch(429, "")
    @Test fun a503Stops() = refusedAtTheSearch(503, human)
    @Test fun aPageThatAsksForAHumanStops() = refusedAtTheSearch(200, human)
    @Test fun aHumanCheckInsideTheAnswerStops() = refusedAtTheSearch(200, "{\"html\":\"<div class='g-recaptcha'>Please confirm that you are human.</div>\"}")
    @Test fun aRedirectToSuchAPageIsNotFollowed() = refusedAtTheSearch(302, "", "https://restaurantguru.com/captcha")

    /** Refused at the page: the search was answered, and no other card, address or list is tried. */
    @Test fun aRefusedPageStopsTheSame() = runBlocking<Unit> {
        for ((code, body) in listOf(403 to "", 429 to "", 503 to "", 200 to human, 302 to "")) {
            RestaurantGuru.reset(); sent.clear()
            val refusing = site(if (code == 302) "https://restaurantguru.com/captcha" else null) { if (it) 200 to search else code to body }
            assertNull("$code", RestaurantGuru.fetch(refusing, cafe))
            assertEquals("$code", listOf(RestaurantGuru.SEARCH_HOST, "restaurantguru.com"), sent.map { it.url.host })
            assertNull(RestaurantGuru.fetch(good, cafe))
            assertNull(RestaurantGuru.fetch(good, cafe.copy(name = "Cafe Amapola", location = LatLng(38.5450, -121.7402))))
            assertEquals("$code pauses", 2, sent.size)
        }
    }

    /** Refused at a list: what is on the page stays, and neither the next list nor another restaurant is asked for. */
    @Test fun aRefusedListStopsTheSame() = runBlocking<Unit> {
        for ((code, body) in listOf(403 to "", 429 to "", 503 to "", 200 to human, 200 to json("<div class='g-recaptcha'></div>"), 302 to "")) {
            RestaurantGuru.reset(); sent.clear()
            val http = lists { code to body }
            val before = RestaurantGuru.fetch(http, cafe)!!
            val after = RestaurantGuru.more(http, cafe, google = false)!!
            assertEquals("$code sends nothing more", 3, sent.size)
            assertEquals(before.reviews, after.reviews)
            assertFalse(after.more || after.moreOfGoogle)
            RestaurantGuru.more(good, cafe, google = false)
            RestaurantGuru.more(good, cafe, google = true)
            assertNull(RestaurantGuru.fetch(good, cafe.copy(name = "Cafe Amapola", location = LatLng(38.5450, -121.7402))))
            assertEquals("$code pauses", 3, sent.size)
        }
    }

    /** Refused at the second search or the second page: that ends it as well. */
    @Test fun aRefusalOnTheSecondWayStopsTheSame() = runBlocking<Unit> {
        val long = cafe.copy(name = "Caf\u00e9 Amapola & Garden Rooms of Davis")
        assertNull(RestaurantGuru.fetch(byUrl { u -> if ("Garden" in u) 200 to "{\"html\":\"Nothing found\"}" else 403 to "" }, long))
        assertEquals(2, sent.size)
        assertNull(RestaurantGuru.fetch(good, cafe))
        assertEquals(2, sent.size)
        RestaurantGuru.reset(); sent.clear()
        // The first search refused: the shorter name is not tried.
        assertNull(RestaurantGuru.fetch(byUrl { 503 to "" }, long))
        assertEquals(1, sent.size)
        RestaurantGuru.reset(); sent.clear()
        // The first page refused: the second card is not opened.
        assertNull(RestaurantGuru.fetch(byUrl { u -> if ("search." in u) 200 to search else 429 to "" }, cafe))
        assertEquals(2, sent.size)
        RestaurantGuru.reset(); sent.clear()
        assertNull(RestaurantGuru.fetch(byUrl { u -> if ("search." in u) 200 to search else if (u == url) 200 to elsewhere else 503 to "" }, cafe.copy(address = null)))
        assertEquals(3, sent.size)
        assertNull(RestaurantGuru.fetch(good, cafe))
        assertEquals(3, sent.size)
    }

    @Test fun aLostConnectionIsNoRefusalAndIsNotRepeated() = runBlocking<Unit> {
        val dead = OkHttpClient.Builder().addInterceptor { sent += it.request(); throw IOException("gone") }.build()
        assertNull(RestaurantGuru.fetch(dead, cafe))
        assertNull(RestaurantGuru.fetch(good, cafe)) // this restaurant waits an hour
        assertEquals(1, sent.size)
        assertNotNull(RestaurantGuru.fetch(good, cafe.copy(name = "Cafe Amapola"))) // another one does not
        now += RestaurantGuru.KEEP_FAILED_MS
        assertNotNull(RestaurantGuru.fetch(good, cafe))
    }

    @Test fun thePauseAndTheOffSwitchAreDials() = runBlocking<Unit> {
        fun dial(k: String, v: Double) = Calibration.DEFAULT.copy(tuning = mapOf(k to v))
        assertEquals(60 * 60_000L, RestaurantGuru.pauseMs(Calibration.DEFAULT))
        assertEquals(10 * 60_000L, RestaurantGuru.pauseMs(dial("restaurantGuruPauseMin", 0.0))) // never none
        RestaurantGuru.source = { dial("restaurantGuruOff", 1.0) }
        assertNull(RestaurantGuru.fetch(good, cafe))
        assertTrue(sent.isEmpty())
    }

    @Test fun aPushedPathNeverLeavesTheSite() {
        fun pushed(path: String) = CalibrationStore.parseBundle("""{"version": 99, "restaurantGuruPath": "$path"}""")!!
        assertEquals("https://search.restaurantguru.com/find?n=Caf%C3%A9%20Amapola&at=38.5435,-121.7402", RestaurantGuru.searchUrl(pushed("/find?n={QUERY}&at={LAT},{LNG}"), cafe.name, cafe))
        assertEquals(RestaurantGuru.SEARCH_HOST, RestaurantGuru.searchUrl(pushed("/@example.org/?q={QUERY}{LAT}{LNG}"), cafe.name, cafe).toHttpUrl().host)
        for (bad in listOf("https://example.org/?q={QUERY}{LAT}{LNG}", "@example.org/?q={QUERY}{LAT}{LNG}", "/term?q={QUERY}", "")) {
            assertEquals(bad, RestaurantGuru.DEFAULT_PATH, pushed(bad).restaurantGuruPath)
        }
    }

    // ---- showing ----

    @Test fun googlesRatingFillsOnlyAPlaceThatHasNoneAndSaysWhere() {
        val r = RestaurantGuru.parsePage(page, url, day).reviews
        val filled = RestaurantGuru.fillRating(cafe, r)
        assertEquals(4.3, filled.rating!!, 1e-9)
        assertEquals(2665, filled.reviewCount)
        assertEquals("Restaurant Guru (Google)", filled.detailsFrom)
        assertEquals("Bing, Restaurant Guru (Google)", RestaurantGuru.fillRating(cafe.copy(detailsFrom = "Bing"), r).detailsFrom)
        val rated = cafe.copy(rating = 4.6, reviewCount = 3000)
        assertSame(rated, RestaurantGuru.fillRating(rated, r))
        assertSame(cafe, RestaurantGuru.fillRating(cafe, r.withoutGoogle))
    }

    @Test fun besideGoogleItsCopiesAreLeftOut() {
        val r = RestaurantGuru.parsePage(page, url, day).reviews.withoutGoogle
        assertEquals(listOf("Foursquare", "Tripadvisor", "OpenTable"), r.ratings.map { it.site })
        assertEquals(listOf("Facebook"), r.reviews.map { it.site })
    }

    private fun review(site: String, text: String, via: String? = "Restaurant Guru") = SiteReview(site, "Test A.", 4, null, text, "https://example.org/", via)

    @Test fun reviewsStandUnderTheirOwnSiteInOneOrder() {
        val listed = listOf(review("Tripadvisor", "A long enough text about the soup of the day.", via = null))
        val carried = listOf(
            review("Foursquare", "The patio is the reason to come here in summer."), review("Google", "Everything arrived at once and it was all warm."),
            review("tripadvisor", "Another opinion entirely, on the coffee this time."), review("Facebook", "Loud on Fridays, calm on every other evening."),
        )
        val by = RestaurantGuru.bySite(listed, carried, emptyList())
        assertEquals(listOf("Google", "Tripadvisor", "Facebook", "Foursquare"), by.map { it.first })
        assertEquals(2, by[1].second.size)
        assertNull(by[1].second[0].via) // the one with a link of its own first
    }

    @Test fun noReviewIsShownTwice() {
        val full = "The bread was still warm and the soup tasted of the garden, and we stayed until they closed the kitchen around us."
        val cut = review("Yelp", full.take(60) + "...", via = null)
        // Google has it on the page already, written with other punctuation.
        assertTrue(RestaurantGuru.bySite(emptyList(), listOf(review("Facebook", full)), listOf(full.uppercase().replace(",", " -"))).isEmpty())
        // The one cut off gets its words back, and keeps its own link.
        val one = RestaurantGuru.bySite(listOf(cut), listOf(review("Yelp", full)), emptyList()).single().second.single()
        assertEquals(cut.copy(text = full), one)
        // "Great food!" is written by many.
        assertEquals(2, RestaurantGuru.bySite(listOf(review("Yelp", "Great food!", via = null)), listOf(review("Yelp", "Great food!")), listOf("Great food!")).single().second.size)
    }

    @Test fun aNormalAnswerIsNoRefusal() {
        assertFalse(RestaurantGuru.refused(200, search, json = true))
        assertFalse(RestaurantGuru.refused(200, page, json = false))
        assertFalse(RestaurantGuru.refused(200, "{\"html\":\"Nothing found\"}", json = true))
        assertFalse(RestaurantGuru.refused(404, null, json = false))
        assertTrue(RestaurantGuru.refused(500, null, json = false))
    }
}
