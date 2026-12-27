package app.vela.core.source

import app.vela.core.config.Calibration
import app.vela.core.model.LatLng
import app.vela.core.model.MenuItem
import app.vela.core.model.MenuSection
import app.vela.core.model.Place
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

/** The directories on recorded replies, cut to size, reviewers' names taken out (`source/directory/cases.tsv`), and on damaged ones. */
class DirectorySourcesTest {
    @get:Rule val tmp = TemporaryFolder()
    private var now = Instant.parse("2026-12-22T18:00:00Z").toEpochMilli()
    private val asked = ArrayList<String>()

    @Before fun fresh() = SourceHealth.reset()

    private fun res(name: String) = checkNotNull(javaClass.getResource("/source/$name")) { name }.readText()

    private inner class Case(val c: List<String>) {
        val key = c[0]
        val files = c[1].split('|').map { it.substringBeforeLast('=') to res("directory/" + it.substringAfterLast('=')) }
        val place = Place("p", c[2], LatLng(c[3].toDouble(), c[4].toDouble()), category = c[5], address = c[6], phone = c[7].ifEmpty { null }, countryCode = c.getOrNull(17))
        fun read(place: Place = this.place, only: String? = key, need: Set<SourceNeed> = EACH, change: (String) -> String = { it }): SourcePlace? {
            SourceHealth.reset()
            val http = SourceHttp { url, _ ->
                asked += url
                files.firstOrNull { it.first in url }?.let { SourceAnswer.Page(200, "", change(it.second)) } ?: SourceAnswer.Page(404, "", "")
            }
            return ask(http, place, only, need).singleOrNull()
        }
    }

    private fun ask(http: SourceHttp, place: Place, only: String?, need: Set<SourceNeed>, lowData: Boolean = false, dir: java.io.File = tmp.newFolder()) = runBlocking {
        PlaceSources(http, dir, { now }, { Calibration.DEFAULT }).details(SourceAsk(place, need, false, lowData) { only == null || it == only }).toList()
    }

    private val cases by lazy { res("directory/cases.tsv").lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { Case(it.split('\t')) } }
    private fun case(key: String, n: Int = 0) = cases.filter { it.key == key }[n]

    @Test fun `every real reply gives what a person reads in it`() {
        assertEquals(11, cases.map { it.key }.toSet().size)
        for (case in cases) {
            val c = case.c
            val p = checkNotNull(case.read()) { c[1] }
            val first = p.reviews.firstOrNull()
            assertEquals(
                c[1], c.subList(8, 17),
                listOf(p.rating?.value, p.rating?.best, p.rating?.count, p.phone?.filter { it.isDigit() }, p.reviews.size, first?.date, first?.rating, p.photos.size)
                    .map { it?.toString().orEmpty().removeSuffix(".0") } + p.facts?.lines?.joinToString("; ").orEmpty(),
            )
            assertTrue(c[1], p.reviews.all { it.author == "Reviewer ${p.reviews.indexOf(it) + 1}" && it.text.isNotEmpty() })
        }
        assertEquals("https://www.just-eat.co.uk/restaurants-dalchini-new-cardiff/menu", case("justeat").read()!!.page)
        assertEquals("https://caloo.jp/hospitals/detail/1360000036", case("caloo").read()!!.page)
        assertEquals("https://www.greatschools.org/colorado/denver/473-Morey-Middle-School/", case("greatschools").read()!!.page)
        assertEquals("Mass times (MassTimes, Jan 2025)", case("masstimes", 2).read()!!.facts!!.title)
    }

    /** Nothing in [a] that is not in the undamaged [b]. */
    private fun within(a: SourcePlace?, b: SourcePlace): Boolean = a == null ||
        (a.rating == null || a.rating!!.value == b.rating?.value && (a.rating!!.count == null || a.rating!!.count == b.rating?.count)) && (a.phone == null || a.phone == b.phone) &&
        b.photos.containsAll(a.photos) && a.reviews.all { r -> b.reviews.any { it.text.endsWith(r.text) && (r.rating == null || it.rating == r.rating) } } &&
        a.facts?.lines.orEmpty().all { it in b.facts!!.lines || it.substringBefore(':') in DAY_NAMES }

    @Test fun `a damaged reply gives less, never something else`() {
        for (case in cases) {
            val whole = case.read()!!
            for (i in 0..14) assertTrue("${case.c[1]} cut at $i/15", within(case.read { it.take(it.length * i / 15) }, whole))
            val rules = SourceDefaults.ALL.getValue(case.key).filterKeys { !it.startsWith("url") && it !in setOf("kinds", "tidy", "written", "mark", "markOwn") }
            for (n in rules.values.flatMap { it.split('|', ',') }.map { it.substringAfterLast('.') }.filter { it.matches(Regex("[A-Za-z_]+")) }.toSet()) {
                assertTrue("${case.c[1]} without $n", within(case.read { it.replace("\"$n\":", "\"new_$n\":") }, whole))
            }
        }
        assertEquals("two readings disagree", null, case("greatschools").read { it.replace("\"ratingValue\":3.4", "\"ratingValue\":2.4") }!!.rating)
        assertEquals("no score of eleven in ten", null, case("firmy").read { it.replace("\"ratingValue\":\"90\"", "\"ratingValue\":\"190\"") }!!.rating)
        assertEquals("a day to come", null, case("justeat").read { it.replace("2026-12-06T", "2027-12-06T") }!!.reviews[0].date)
        assertEquals("three years without a word from the parish", null, case("masstimes", 2).read { it.replace("/2025 ", "/2023 ") })
    }

    @Test fun `a refusal pauses the source at once, a strange page counts as one failure`() {
        val walls = listOf(res("wall_cloudflare.html"), res("wall_datadome.html"), "<html><title></title><script>window.awsWafCookieDomainList = []</script>captcha</html>")
        for (case in cases) for ((body, paused) in walls.map { it to true } + listOf("", "<html>Hello</html>", "[1,2").map { it to false }) {
            assertEquals(null, case.read { body })
            assertEquals("${case.key}: ${body.take(60)}", !paused, SourceHealth.canTry(PlaceSources.READERS.first { it.key == case.key }.breaker, now))
        }
    }

    @Test fun `each answers only for its own countries, kinds and names, and only for the place itself`() {
        for (case in cases) {
            asked.clear()
            if (case.key != "masstimes") assertEquals(case.key, null, case.read(case.place.copy(location = LatLng(48.8566, 2.3522), address = "Paris, France")))
            assertEquals(case.key, null, case.read(case.place.copy(category = "Car wash")).takeIf { case.key != "firmy" })
            assertEquals(case.key + " asked for nothing", emptyList<String>(), asked.filter { case.key != "firmy" })
            // The same name 700 m on, without the phone: another branch.
            val away = case.place.copy(location = LatLng(case.place.location.lat + 0.0063, case.place.location.lng), phone = null, address = "")
            if (case.key !in setOf("onthesnow", "safaribookings")) assertEquals(case.c[1], null, case.read(away))
        }
        asked.clear()
        assertEquals("a Japanese site does not know the English name", null, case("caloo").read(case("caloo").place.copy(name = "Toyo Hospital")))
        assertEquals(emptyList<String>(), asked)
        assertEquals("the wrong state", null, case("onthesnow").read(case("onthesnow").place.copy(address = "Keystone, UT 80435")))
        assertEquals("the wrong country", null, case("safaribookings").read(case("safaribookings").place.copy(countryCode = "NA")))
        // The town only makes it the place when the address says so; the phone settles it alone.
        assertEquals(null, case("jalan").read(case("jalan").place.copy(address = "北海道札幌市中央区")))
    }

    @Test fun `the menu is asked for only when it is wanted, and comes by section with the lowest price of each dish`() {
        val case = case("justeat")
        val plan = """{"ItemsUrl":"items_1.json","Menus":[{"Categories":[{"Name":"Starters","ItemIds":["1","2","9"]},{"Name":"Empty","ItemIds":[]}]}]}"""
        val items = """{"Items":[{"Id":"1","Name":"Bhaji","Description":"Onion","Variations":[{"BasePrice":4.5},{"BasePrice":3.2}]},{"Id":"2","Name":"Naan"}]}"""
        val http = SourceHttp { url, _ ->
            asked += url
            when {
                "bypostcode" in url -> SourceAnswer.Page(200, "", res("directory/justeat_dalchini.json"))
                "_uk_manifest.json" in url -> SourceAnswer.Page(200, "", plan)
                "items_1.json" in url -> SourceAnswer.Page(200, "", items)
                else -> SourceAnswer.Page(404, "", "")
            }
        }
        asked.clear()
        val got = ask(http, case.place, "justeat", setOf(SourceNeed.MENU)).single()
        assertEquals(listOf(MenuSection("Starters", listOf(MenuItem("Bhaji", "Onion", "\u00a33.20"), MenuItem("Naan")))), got.menu)
        assertEquals(3, asked.size)
        SourceHealth.reset()
        asked.clear()
        ask(http, case.place, "justeat", setOf(SourceNeed.RATING))
        assertEquals("no menu request for a rating", 1, asked.size)
    }

    @Test fun `the place is found behind a hundred others of its postcode`() {
        val others = (1..100).joinToString("") { "{\"id\":\"9$it\",\"address\":{\"location\":{\"coordinates\":[-3.1780,51.4927]},\"firstLine\":\"$it City Road\"},\"name\":\"Shop $it\"}," }
        assertEquals(412, case("justeat").read { it.replaceFirst("\"restaurants\":[", "\"restaurants\":[$others") }!!.rating!!.count)
    }

    @Test fun `the question is asked the way the site asks it`() {
        asked.clear()
        case("jalan", 1).read(); case("justeat").read(); case("cms", 3).read(); case("onthesnow", 1).read(); case("safaribookings", 1).read(); case("firmy", 1).read()
        for (part in listOf("kw_%258B%259E%2593%2573", "bypostcode/CF244RQ", "4pq5-n9py/0?limit=60", "=60614", "/british-columbia/whistler-blackcomb/reviews", ".com/masai-mara", "?q=Syndenta%20Brno"))
            assertTrue(part + " in " + asked, asked.any { part in it })
    }

    @Test fun `a beach is called unpatrolled only when the site says so`() {
        val coast = case("beachsafe", 2)
        fun unpatrolled(change: (String) -> String) = coast.read(change = change)?.facts?.lines.orEmpty().any { it == "Not patrolled by lifesavers" }
        assertEquals(false, unpatrolled { it })
        assertEquals(false, unpatrolled { it.replace("\"flag\":", "\"new_flag\":") })
        assertEquals(true, unpatrolled { it.replace(Regex("\"flag\": ?true"), "\"flag\":false").replace(Regex("\"status\": ?\"[^\"]*\""), "\"status\":\"Unpatrolled\"") })
    }

    @Test fun `what is true for a day is not kept for six`() {
        val bondi = case("beachsafe"); val dir = tmp.newFolder(); var up = true
        val http = SourceHttp { url, _ -> asked += url; if (up) SourceAnswer.Page(200, "", bondi.files[0].second) else SourceAnswer.Offline }
        fun open() = ask(http, bondi.place, "beachsafe", setOf(SourceNeed.FACTS), dir = dir).singleOrNull()?.facts
        asked.clear()
        assertTrue(open()!!.lines.contains("Patrolled today 6 AM–7 PM"))
        now += 3_600_000L; open()
        assertEquals("kept for the hour", 1, asked.size)
        now += 3 * 3_600_000L; open()
        assertEquals("asked again after three", 2, asked.size)
        up = false; now += 86_400_000L
        assertEquals("yesterday's patrol is not shown offline", null, open())
    }

    @Test fun `Commons gives only pictures that name the place, each with author and license`() {
        val at = LatLng(51.5194, -0.1270)
        fun shots(file: String, name: String, category: String, change: (String) -> String = { it }) =
            ask({ _, _ -> SourceAnswer.Page(200, "", change(res("directory/commons_$file.json"))) }, Place("p", name, at, category = category), "commons", setOf(SourceNeed.PHOTOS)).singleOrNull()
        val museum = shots("museum", "British Museum", "Museum")!!
        assertEquals(4, museum.photos.size)
        assertTrue(museum.photos.all { "Pollock" !in it && it.startsWith("https://") })
        assertEquals("Photographer 1, CC BY 2.0", museum.credits[museum.photos[0]])
        assertEquals(1, shots("hospital", "Northwestern Memorial Hospital", "Hospital")!!.photos.size)
        assertEquals(2, shots("krakow", "St. Mary's Basilica", "Basilica")!!.photos.size)
        assertEquals("a shop's name in a caption is chance", null, shots("museum", "British Museum", "Clothing store"))
        assertEquals("no license, no picture", null, shots("museum", "British Museum", "Museum") { it.replace("LicenseShortName", "x") })
        assertEquals("no author, no picture", null, shots("museum", "British Museum", "Museum") { it.replace("Artist", "x") })
        assertEquals(null, shots("museum", "British Museum", "Museum") { "{\"error\":{\"code\":\"cirrussearch-too-busy-error\"}}" })
    }

    private companion object {
        val EACH = setOf(SourceNeed.RATING, SourceNeed.REVIEWS, SourceNeed.PHONE, SourceNeed.PHOTOS, SourceNeed.FACTS)
        val DAY_NAMES = setOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Weekdays")
    }
}
