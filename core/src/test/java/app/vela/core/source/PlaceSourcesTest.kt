package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.SourceHealth.Site as Source
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/** Recorded replies, cut to size and with the reviewers' names replaced (`source/cases.tsv` names the place, the files and what a person reads in them), and damaged ones. */
class PlaceSourcesTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = Instant.parse("2026-12-22T18:00:00Z").toEpochMilli()
    private val asked = ArrayList<String>()

    @Before fun fresh() = SourceHealth.reset()

    private fun res(name: String) = if (name.isEmpty()) "" else checkNotNull(javaClass.getResource("/source/$name")) { name }.readText()
    private fun table(name: String) = res(name).lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
    private fun blank(s: String) = s.ifEmpty { null }

    private inner class Case(val c: List<String>) {
        val place = Place("p", c[3], LatLng(c[4].toDouble(), c[5].toDouble()), category = c[6], address = c[7], phone = blank(c[8]), featureId = blank(c[9]))
        val find = res(c[1]); val page = res(c[2]); val more = res(c.getOrNull(18).orEmpty()); val links = c.getOrNull(19).orEmpty().split('|')
        fun read(find: String = this.find, page: String = this.page, cal: Calibration = Calibration.DEFAULT, more: String = this.more): SourcePlace? =
            ask(web(find, page, more), place, tmp.newFolder().also { SourceHealth.reset() }, c[0], cal, links = links).singleOrNull()
    }

    private val cases by lazy { table("cases.tsv").map { Case(it) } }
    private fun case(page: String) = cases.first { it.c[2] == page }

    private val searches = listOf("autocomplete", "smartyv2", "?text=", "/place/list?", "mapsearch", "30668/search", "?center=")
    private val thirds = listOf("selfserveprop", "tab/reviews", "getCommentCollapseList", "/images/")

    private fun web(find: String, page: String, more: String = "") = SourceHttp { url, _ ->
        asked += url
        SourceAnswer.Page(200, "", if (searches.any { it in url }) find else if (thirds.any { it in url }) more else page)
    }

    private fun ask(http: SourceHttp, place: Place, dir: File, only: String? = null, cal: Calibration = Calibration.DEFAULT, withoutGoogle: Boolean = false, need: Set<SourceNeed> = SourceNeed.values().toSet(), links: List<String> = emptyList()) =
        runBlocking { PlaceSources(http, dir, { now }, { cal }).details(SourceAsk(place, need, withoutGoogle, links = links) { only == null || it == only }).toList() }

    @Test fun `every real reply gives what a person reads in it`() {
        for (case in cases) {
            val c = case.c
            val p = checkNotNull(case.read()) { c[2] }
            val first = p.reviews.firstOrNull()
            assertEquals(
                c.subList(10, 18).map { it.removeSuffix(".0") },
                listOf(
                    p.rating?.value, p.rating?.best, p.rating?.count, p.hours.firstOrNull(), p.phone?.filter { it.isDigit() }, p.reviews.size, first?.date,
                    p.photos.size,
                ).map { it?.toString().orEmpty().removeSuffix(".0") },
            )
            assertTrue(c[2], p.reviews.all { r -> r.text.isNotEmpty() && (r.rating ?: 1.0) in 1.0..5.0 })
        }
        assertEquals("ru", case("yandex_us_reviews.html").read()!!.reviews[0].language)
        assertTrue(case("yandex_us_reviews.html").read()!!.reviews[0].translation!!.isNotEmpty())
        // Wanderlog's list says true to what the ramen shop has not as well; only the first half is taken.
        val has = case("wanderlog_ichiran.json").read()!!.amenities
        assertTrue(has.toString(), "Takeout" in has && "Restroom" in has && listOf("Rooftop seating", "Fireplace", "Cash-only", "Valet parking").none { it in has })
    }

    /** Nothing in [a] that is not in the undamaged [b]. */
    private fun within(a: SourcePlace?, b: SourcePlace): Boolean = a == null ||
        (a.rating == null || a.rating!!.value == b.rating?.value && (a.rating!!.count == null || a.rating!!.count == b.rating?.count)) &&
        (a.hours.isEmpty() || b.hours.isEmpty() || a.hours == b.hours) && (a.phone == null || a.phone!!.filter { it.isDigit() } == b.phone?.filter { it.isDigit() }) &&
        b.photos.containsAll(a.photos) && b.amenities.containsAll(a.amenities) && b.reviews.map { it.text }.containsAll(a.reviews.map { it.text })

    @Test fun `a damaged reply gives less, never something else`() {
        for (case in cases) {
            val whole = case.read()!!
            for (i in 0..19) assertTrue("${case.c[2]} cut at $i/20", within(case.read(page = case.page.take(case.page.length * i / 20)), whole))
            val names = SourceDefaults.ALL.getValue(case.c[0]).values.flatMap { it.split('|') }.map { it.substringAfterLast('.') }.filter { it.matches(Regex("[A-Za-z_]+")) }
            for (n in names.toSet()) {
                fun renamed(s: String) = s.replace("\"$n\":", "\"new_$n\":")
                assertTrue("${case.c[2]} without $n", within(case.read(renamed(case.find), renamed(case.page), more = renamed(case.more)), whole))
            }
        }
        val de = case("kayak_de.html")
        assertEquals(null, de.read(page = de.page.replace("\"overallScore\":91", "\"overallScore\":62"))!!.rating) // the two ways disagree
        val us = case("yandex_us_reviews.html")
        assertEquals(emptyList<String>(), us.read(us.find.replace("Mon-Thu 8:00", "Mon-Thu 9:00"), us.page)!!.hours)
        assertEquals("Monday: 8 AM–11 PM", us.read(us.find.replace("Mon-Thu", "Пн-Чт"), us.page)!!.hours.first()) // another language: the week itself is left
        val uk = case("wanderlog_uk.json")
        assertEquals(null, uk.read(page = uk.page.replace("2026-11-16", "2027-11-16"))!!.reviews[0].date)
        assertEquals(null, uk.read(page = uk.page.replace("\"rating\":4.9", "\"rating\":49"))!!.rating)
    }

    @Test fun `a refusal is never read and pauses the source at once, an empty or strange reply counts as one failure`() {
        val walls = listOf(res("wall_cloudflare.html"), res("wall_datadome.html"), "<html><title>Oops!</title><form action=\"/checkcaptcha\">", "<html><title>Sign in</title><input type=\"password\">")
        for (case in cases) for ((body, paused) in walls.map { it to true } + listOf("", "{}", "<html>Hello</html>", "[1,2").map { it to false }) {
            val source = PlaceSources.READERS.first { it.key == case.c[0] }.breaker
            assertEquals(null, case.read(body, body))
            assertEquals("${case.c[0]}: $body".take(200), !paused, SourceHealth.canTry(source, now))
        }
    }

    @Test fun `the health record pauses ten minutes, an hour, a day, a refusal an hour at least, and outlives a restart`() {
        val file = File(tmp.root, "health")
        SourceHealth.keepIn(file)
        // minute, event (f failure, r refusal, s success, x restart), minutes until the next try is allowed
        val steps = listOf(0 to "f" to 0, 0 to "f" to 0, 0 to "f" to 10, 5 to "f" to 5, 11 to "r" to 60, 12 to "x" to 59, 80 to "f" to 0, 80 to "r" to 1440, 2000 to "r" to 1440, 4000 to "s" to 0, 4001 to "r" to 60, 4070 to "r" to 1440)
        for ((step, wait) in steps) {
            val (minute, event) = step
            val t = now + minute * 60_000L
            when (event) {
                "s" -> SourceHealth.recordSuccess(Source.YANDEX)
                "x" -> { SourceHealth.reset(); SourceHealth.keepIn(file) }
                else -> SourceHealth.recordFailure(Source.YANDEX, t, hardBlock = event == "r")
            }
            assertTrue("$step", SourceHealth.canTry(Source.YANDEX, t + wait * 60_000L) && (wait == 0 || !SourceHealth.canTry(Source.YANDEX, t + wait * 60_000L - 1)))
            assertTrue(SourceHealth.canTry(Source.KAYAK, t))
        }
        assertTrue("clock set back", SourceHealth.canTry(Source.YANDEX, now - 400 * 86_400_000L))
    }

    @Test fun `the next source takes over, and a kept answer serves offline`() {
        val us = case("yandex_us_reviews.html"); val dir = tmp.newFolder(); val hours = setOf(SourceNeed.HOURS)
        val broken = SourceHttp { url, h -> if ("wanderlog" in url) SourceAnswer.Failed else web(us.find, us.page).get(url, h) }
        assertEquals(listOf("Yandex Maps"), ask(broken, us.place, dir, need = hours).map { it.label })
        assertEquals(1, SourceHealth.failuresOf(Source.WANDERLOG))
        now += 30 * 86_400_000L
        val offline = ask({ _, _ -> SourceAnswer.Offline }, us.place, dir, need = hours).single()
        assertEquals(30L, (now - offline.readAt) / 86_400_000L)
        assertEquals(0, SourceHealth.failuresOf(Source.YANDEX))
        asked.clear()
        ask(web("", ""), us.place, tmp.newFolder(), withoutGoogle = true)
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.none { "wanderlog" in it || "kayak" in it }) // Google's data; not a hotel
    }

    @Test fun `Wanderlog stands in whether Google is limited or refuses, and the log says who was asked, who was not and why`() {
        val lines = ArrayList<String>()
        val out = SourceLog.out
        SourceLog.out = { lines += it }
        try {
            val uk = cases.first { it.c[1] == "wanderlog_find_uk.json" } // a place no Google id is known for, as after a refusal
            val google = case("wanderlog_uk.json") // the same place with its id
            for (place in listOf(google.place, uk.place)) {
                lines.clear()
                val dir = tmp.newFolder()
                fun read(need: Set<SourceNeed>, wanderlog: Boolean = true) = runBlocking {
                    PlaceSources(web(uk.find, uk.page), dir, { now }, { Calibration.DEFAULT })
                        .details(SourceAsk(place, need, false, most = 1, why = { "Google has it" }) { it == "wanderlog" && wanderlog }).toList()
                }
                // Limited, the rating is there and hours and photos are not; refused, all are missing.
                val got = read(if (place === google.place) setOf(SourceNeed.HOURS, SourceNeed.PHOTOS) else setOf(SourceNeed.RATING, SourceNeed.HOURS, SourceNeed.PHOTOS)).single()
                assertEquals(listOf("Google", 4.9, 541, 7, 3), listOf(got.origin, got.rating!!.value, got.rating!!.count, got.hours.size, got.photos.size))
                assertTrue(lines.toString(), lines.last().let { it.startsWith("asked wanderlog kind=Dentist need=") && it.endsWith("found ms=0 requests=" + if (place === google.place) 1 else 2) })
                assertEquals("the reviews came in the same reply", 3, read(setOf(SourceNeed.REVIEWS)).single().reviews.size)
                assertTrue(lines.last(), lines.last().endsWith("need=reviews kept ms=0 requests=0"))
                lines.clear()
                assertEquals(0, read(setOf(SourceNeed.HOURS), wanderlog = false).size)
                assertTrue(lines.single(), "wanderlog=Google has it" in lines.single() && "Bupa" !in lines.single())
            }
        } finally { SourceLog.out = out }
    }

    @Test fun `room is kept for what a source can bring, not for one that rests`() {
        val us = case("yandex_us_reviews.html")
        fun likely(place: Place, need: Set<SourceNeed>) = PlaceSources(web("", ""), tmp.newFolder(), { now }, { Calibration.DEFAULT }).likely(SourceAsk(place, need, withoutGoogle = true) { it == "yandex" || it == "kayak" })
        val all = setOf(SourceNeed.RATING, SourceNeed.HOURS, SourceNeed.PHOTOS)
        assertEquals(setOf(SourceNeed.RATING, SourceNeed.HOURS, SourceNeed.PHOTOS), likely(us.place, all))
        SourceHealth.recordFailure(Source.YANDEX, now, hardBlock = true)
        assertEquals(emptySet<SourceNeed>(), likely(us.place, all))
        assertEquals(setOf(SourceNeed.RATING, SourceNeed.PHOTOS), likely(case("kayak_de.html").place, all))
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun `the app's limit on sources holds, and a page that has everything is not asked for twice`() {
        val us = case("yandex_us_reviews.html"); val uk = case("wanderlog_uk.json"); val dir = tmp.newFolder()
        fun details(place: Place, http: SourceHttp, need: SourceNeed, most: Int) = runBlocking {
            PlaceSources(http, dir, { now }, { Calibration.DEFAULT }).details(SourceAsk(place, setOf(need), false, most = most, every = true)).toList().map { it.label }
        }
        asked.clear()
        assertEquals(emptyList<String>(), details(us.place, web("", ""), SourceNeed.REVIEWS, 0))
        assertEquals(emptyList<String>(), asked)
        assertEquals(listOf("Wanderlog"), details(uk.place, web(uk.find, uk.page), SourceNeed.RATING, 1))
        val before = asked.size
        assertEquals(listOf("Wanderlog"), details(uk.place, web(uk.find, uk.page), SourceNeed.REVIEWS, 1))
        assertEquals("the reviews came with the rating", before, asked.size)
    }

    @Test fun `the calibration repairs a renamed field and cannot send a reader elsewhere`() {
        val us = case("yandex_us_reviews.html")
        fun moved(s: String) = s.replace("ratingValue", "stars")
        val cal = Calibration.DEFAULT.copy(sources = mapOf("yandex" to mapOf("rating" to "ratingData.stars", "urlFind" to "https://elsewhere.example/?text={NAME}")))
        assertEquals(null, us.read(moved(us.find), moved(us.page))!!.rating)
        asked.clear()
        assertEquals(4.6, us.read(moved(us.find), moved(us.page), cal)!!.rating!!.value, 0.0)
        assertTrue(asked.toString(), asked.size == 2 && asked.all { it.startsWith("https://yandex.com/") })
    }

    @Test fun `a site's number comes from the place's own link, and a phone shared with a neighbor is no match`() {
        val mall = case("tripadvisor_ae.js")
        assertEquals(null, mall.read(page = res("tripadvisor_unknown.js")))
        assertEquals(null, mall.read(page = case("tripadvisor_gb.js").page)) // the box of another number
        assertTrue(mall.read()!!.reviews.all { it.rating == null && it.link!!.startsWith("https://www.tripadvisor.com/ShowUserReviews-") })
        val beach = Place("p", "Haeundae Beach", LatLng(35.1587, 129.1604), category = "Beach", phone = "+82 51-749-5700")
        val office = SourceHit("해운대관광안내소", LatLng(35.1592, 129.1603), phones = listOf("+82 51-749-5700"))
        assertEquals(0.0, SourceMatch.score(beach, office, top = false), 0.0)
        val post = SourceRules.of("trip", Calibration.DEFAULT).json("postFind", "NAME" to "The \"Old\" Mill")
        assertTrue(post, post.startsWith("{\"keyword\":\"The \\\"Old\\\" Mill\",") && post.endsWith("}}"))
    }

    @Test fun `only the same place is a match`() {
        for (r in table("match.tsv")) {
            val at = LatLng(40.0, 20.0)
            val place = Place("p", r[0], at, category = r[1], address = r[2], phone = blank(r[3]), featureId = blank(r[9])?.let { "0x1:0x2" })
            val hit = SourceHit(r[4], LatLng(40.0 + r[5].toDouble() / 111_195, 20.0), blank(r[6]), listOfNotNull(blank(r[7])), blank(r[8]), blank(r[9])?.let { if (it == "yes") "0x1:0x2" else "0x1:0x3" })
            assertEquals(r.toString(), r[10] == "yes", SourceMatch.score(place, hit) > 0.0)
        }
    }
}
