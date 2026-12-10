package app.vela.core.data.google

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.google.BrowserHeaders.browserHeaders
import app.vela.core.data.google.BrowserHeaders.browserXhrHeaders
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.search.OpenSoon
import app.vela.core.util.OpeningHours
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * How much of Google's plain search answer the Open now filter can judge (SPEC 5.6, #1027): per
 * reply, how many places carry a status text and weekly hours, and how many the filter keeps at
 * a few times of day with and without the 30 minute window.
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*OpenSoonProbeTest' -DvelaLive=true -DvelaOpenSoon=<dir> --rerun-tasks
 *
 * Live, it asks six pages from the Davis and Sacramento fixtures, 6 s apart, and saves each raw
 * reply in `<dir>` (outside the repository: replies carry reviews). Without -DvelaLive=true it
 * reads the replies saved there and asks nothing; with no `<dir>` it is skipped.
 */
class OpenSoonProbeTest {
    private val live = System.getProperty("velaLive") == "true"
    private val dir = System.getProperty("velaOpenSoon")?.takeIf { it.isNotBlank() }?.let(::File)

    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    private class Ask(val id: String, val query: String, val at: LatLng, val offset: Int = 0, val hl: String = "en")

    private val asks = listOf(
        Ask("coffee-davis-p1", "coffee", davis),
        Ask("coffee-davis-p2", "coffee", davis, offset = 20),
        Ask("coffee-davis-p3", "coffee", davis, offset = 40),
        Ask("coffee-open-now-davis", "coffee open now", davis),
        Ask("restaurants-sacramento", "restaurants", sacramento),
        Ask("coffee-davis-fr", "coffee", davis, hl = "fr"),
    )

    private fun calibration(): Calibration {
        val f = listOf(File("../calibration.json"), File("calibration.json")).first { it.exists() }
        return CalibrationStore.parseBundle(f.readText()) ?: error("calibration.json did not parse")
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .cookieJar(object : CookieJar {
            private val store = HashMap<String, List<Cookie>>()
            @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                store[url.host] = (store[url.host].orEmpty().associateBy { it.name } + cookies.associateBy { it.name }).values.toList()
            }
            @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> = store[url.host].orEmpty()
        })
        .build()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun fetch(cal: Calibration, a: Ask): String {
        val url = "${cal.searchEndpoint}&q=${enc(a.query)}&pb=${enc(SearchPb.build(a.query, a.at, cal.searchPb, 8_000.0, a.offset))}"
            .replace("hl=en", "hl=${a.hl}")
        val req = Request.Builder().url(url).browserXhrHeaders(cal.userAgent, cal.secChUa, MAPS_REFERER).build()
        http.newCall(req).execute().use { r ->
            check(r.isSuccessful && !GoogleRefusal.refused(r.code, r.request.url)) { "Google refused: HTTP ${r.code}" }
            return r.body?.string().orEmpty()
        }
    }

    private fun parse(cal: Calibration, a: Ask, raw: String): List<Place> {
        val was = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag(a.hl)) // parseOpenNow reads the request language
        try {
            return SearchParser.parse(a.query, GoogleResponse.parse(raw), a.at, cal.paths).places
        } finally {
            Locale.setDefault(was)
        }
    }

    @Test
    fun plainRepliesCarryEnoughToJudge() {
        val out = dir
        assumeTrue("set -DvelaOpenSoon=<dir> (and -DvelaLive=true to ask Google)", out != null)
        out!!.mkdirs()
        val cal = calibration()
        if (live) {
            BrowserViewport.set(1920, 945)
            runCatching {
                http.newCall(Request.Builder().url(cal.sessionWarmUrl).browserHeaders(cal.userAgent, cal.secChUa).build()).execute().use { it.body?.string() }
            }
            for (a in asks) {
                Thread.sleep(6_000) // CLAUDE.md, Network: a desk-side tool waits at least 5 s between requests
                val raw = runCatching { fetch(cal, a) }.onFailure { println("OPENSOON|${a.id}|failed|${it.message}") }.getOrNull() ?: continue
                File(out, "${a.id}.txt").writeText(raw)
            }
            BrowserViewport.set(1024, 768)
        }
        val now = LocalDateTime.now().withSecond(0).withNano(0)
        println("OPENSOON|asked|${now.dayOfWeek} ${now.toLocalTime()}")
        val coffee = mutableListOf<Place>()
        val page1 = HashMap<String, List<Place>>()
        for (a in asks) {
            val f = File(out, "${a.id}.txt").takeIf { it.exists() } ?: continue
            val places = parse(cal, a, f.readText())
            if (a.id.startsWith("coffee-davis-p")) coffee += places
            if (a.id == "coffee-davis-p1" || a.id == "coffee-davis-fr") page1[a.hl] = places
            val status = places.count { !it.statusText.isNullOrBlank() }
            val read = places.count { it.openNow != null }
            val hours = places.count { it.hours.isNotEmpty() }
            val parsed = places.count { OpeningHours.statusAt(it.hours, now) != null }
            val neither = places.count { it.openNow == null && OpeningHours.statusAt(it.hours, now) == null }
            println(
                "OPENSOON|${a.id}|${places.size} places|status ${status}|status read ${read} (open ${places.count { it.openNow == true }})|" +
                    "hours ${hours}|hours parse ${parsed}|neither ${neither}|" +
                    "kept now ${places.count { OpenSoon.keeps(it, now, 0) }}, with 30 min ${places.count { OpenSoon.keeps(it, now, 30) }}",
            )
            // The shapes, with names left out: what a status and the first hours line look like.
            places.mapNotNull { it.statusText }.distinct().take(6).forEach { println("OPENSOON|${a.id}|status|$it") }
            places.mapNotNull { it.hours.firstOrNull() }.distinct().take(3).forEach { println("OPENSOON|${a.id}|hours[0]|$it") }
            places.firstOrNull { it.hours.size >= 2 }?.let { println("OPENSOON|${a.id}|hours[1]|${it.hours[1]}") }
        }
        // The plain coffee pages through a day, from their weekly hours alone (no status: that is
        // Google's word for the moment the reply was made).
        val byId = coffee.distinctBy { it.id }.map { it.copy(openNow = null, statusText = null) }
        val day = LocalDate.now()
        for (t in listOf("05:45", "06:30", "06:45", "07:15", "10:00", "16:45", "21:00", "22:30", "23:45")) {
            val at = day.atTime(java.time.LocalTime.parse(t))
            val open = byId.count { OpenSoon.keeps(it, at, 0) }
            val soon = byId.count { OpenSoon.keeps(it, at, 30) }
            println("OPENSOON|coffee-davis by hours|$t|${byId.size} places|open $open|with 30 min $soon")
        }
        // The same first page in English and in French, status text kept, later the same morning
        // (asked after midnight, the status names this morning's opening): English reads the
        // weekly hours, French the status text's time against today's hours line.
        if (now.hour < 4) for (t in listOf("05:45", "06:45", "07:15")) {
            val at = now.toLocalDate().atTime(java.time.LocalTime.parse(t))
            val counts = listOf("en", "fr").joinToString("|") { hl ->
                val p = page1[hl].orEmpty()
                "$hl ${p.size} places, open soon ${p.count { OpenSoon.opensWithin(it, at, 30) }}"
            }
            println("OPENSOON|coffee-davis page 1 by status|$t|$counts")
        }
    }
}
