package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.data.google.BrowserHeaders.browserXhrHeaders
import app.vela.core.data.google.parse.SearchParser
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.PlaceNames
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Search parity with Google: each case runs Google's own first page (in Google's order) and Vela's
 * whole core search ([GoogleMapsDataSource.search], with its nearby page, ranking and other
 * locations) from the same point and the same map window, then checks the case's expectations.
 *
 *   ./gradlew :core:testDebugUnitTest --tests '*SearchParityProbeTest' -DvelaParity=true --rerun-tasks
 *
 * Writes `core/build/search-parity.md`: per case, Google's top rows, Vela's top rows, and each check.
 * Live only: skipped without -DvelaParity=true. Google's answers move, so a FAIL is a question to
 * look at, and the report is read by a person. `-DvelaParityCase=<id>` runs one case.
 *
 * Places are fixtures and major cities only (CLAUDE.md, Location hygiene).
 */
class SearchParityProbeTest {
    private val live = System.getProperty("velaParity") == "true"
    private val only = System.getProperty("velaParityCase")?.takeIf { it.isNotBlank() }

    // Points: the user stands here, and the map shows a window this tall around [view] (the user,
    // unless a case looks elsewhere).
    private object At {
        val atlanta = LatLng(33.7490, -84.3880)
        val boston = LatLng(42.3601, -71.0589)
        val bostonNorthEnd = LatLng(42.3632, -71.0560)
        val dallas = LatLng(32.7767, -96.7970)
        val parisTx = LatLng(33.6609, -95.5555)
        val parisFr = LatLng(48.8566, 2.3522)
        val davis = LatLng(38.5449, -121.7405)
        val sacramento = LatLng(38.5816, -121.4944)
        val sf = LatLng(37.7749, -122.4194)
        val goldenGate = LatLng(37.8199, -122.4783)
        val dc = LatLng(38.9072, -77.0369)
        val whiteHouse = LatLng(38.8977, -77.0365)
        val tokyo = LatLng(35.6762, 139.6503)
        val tokyoTower = LatLng(35.6586, 139.7454)
        val cafeDeFlore = LatLng(48.8542, 2.3326)
        val eiffel = LatLng(48.8584, 2.2945)
        val lucca = LatLng(43.8429, 10.5027)
    }

    /** A check on Vela's list (and, where it needs it, Google's). */
    private class Expect(val text: String, val test: (vela: List<Place>, google: List<Place>, user: LatLng) -> Boolean)

    private class Case(
        val id: String,
        val query: String,
        val user: LatLng,
        val spanM: Double = 5_000.0,
        val view: LatLng = user,
        /** Vela's first row is Google's first row. Off where Vela re-sorts on purpose. */
        val sameTop: Boolean = true,
        val note: String = "",
        val expect: List<Expect> = emptyList(),
        /** Checks the typed suggestions (the rows under the search box) instead of a submitted search. */
        val suggest: Boolean = false,
    )

    private fun km(a: LatLng, b: LatLng) = a.distanceTo(b) / 1000.0

    private fun topNear(point: LatLng, maxKm: Double, label: String) =
        Expect("first result within $maxKm km of $label") { v, _, _ -> v.firstOrNull()?.let { km(it.location, point) <= maxKm } == true }

    private fun inTopNear(n: Int, point: LatLng, maxKm: Double, label: String) =
        Expect("a result within $maxKm km of $label in the top $n") { v, _, _ -> v.take(n).any { km(it.location, point) <= maxKm } }

    private fun onlyNear(point: LatLng, maxKm: Double, label: String) =
        Expect("no other place listed beside $label (Google shows it alone)") { v, _, _ -> v.size == 1 && km(v[0].location, point) <= maxKm }

    private fun topNameHasText(text: String) =
        Expect("first result's name has \"$text\"") { v, _, _ -> v.firstOrNull()?.name?.contains(text, ignoreCase = true) == true }

    private fun nearestFirst(n: Int) =
        Expect("the first $n are nearest first (within 1 km slack)") { v, _, u ->
            val d = v.take(n).map { km(it.location, u) }
            d.zipWithNext().all { (a, b) -> a <= b + 1.0 }
        }

    private val cases = listOf(
        // A far place typed by its whole name: Google answers with that place.
        Case("far-name-1", "neptune oyster", At.atlanta, expect = listOf(topNear(At.bostonNorthEnd, 2.0, "Boston's North End"))),
        Case("far-name-2", "union oyster house", At.atlanta, expect = listOf(topNear(At.bostonNorthEnd, 2.0, "Boston's North End"))),
        Case("far-landmark", "golden gate bridge", At.atlanta, expect = listOf(topNear(At.goldenGate, 3.0, "the Golden Gate Bridge"))),
        Case("far-landmark-2", "eiffel tower", At.davis, expect = listOf(topNear(At.eiffel, 3.0, "the Eiffel Tower"))),
        // Town and city names.
        // Google Maps' site opens Paris, France for "paris" from Atlanta, from Dallas and from inside
        // Paris, TX, and shows the city alone. The town nearby leads only the typed suggestions.
        Case("city-famous", "paris", At.atlanta, expect = listOf(topNear(At.parisFr, 30.0, "Paris, France"), onlyNear(At.parisFr, 30.0, "Paris, France"))),
        Case("city-famous-close-zoom", "paris", At.atlanta, spanM = 1_500.0, note = "zoomed in, so Vela's nearby page does not run",
            expect = listOf(topNear(At.parisFr, 30.0, "Paris, France"), onlyNear(At.parisFr, 30.0, "Paris, France"))),
        Case("city-near-small-namesake", "paris", At.dallas, spanM = 20_000.0, expect = listOf(topNear(At.parisFr, 30.0, "Paris, France"))),
        Case("city-inside-small-namesake", "paris", At.parisTx, expect = listOf(topNear(At.parisFr, 30.0, "Paris, France"))),
        Case("suggest-small-namesake-inside", "paris", At.parisTx, suggest = true, expect = listOf(topNear(At.parisTx, 15.0, "Paris, TX"))),
        Case("suggest-small-namesake-near", "paris", At.dallas, spanM = 20_000.0, suggest = true, expect = listOf(inTopNear(3, At.parisTx, 15.0, "Paris, TX"))),
        Case("suggest-famous", "paris", At.atlanta, suggest = true, expect = listOf(topNear(At.parisFr, 30.0, "Paris, France"))),
        Case("city-vs-local-name", "lucca", At.atlanta, expect = listOf(topNear(At.lucca, 15.0, "Lucca, Italy"))),
        Case("town-near", "davis", At.sacramento, spanM = 20_000.0, expect = listOf(topNear(At.davis, 10.0, "Davis"))),
        // Chains.
        Case("chain-near", "olive garden", At.davis, spanM = 20_000.0, sameTop = false, note = "nearest first is deliberate (SPEC 5.6)",
            expect = listOf(nearestFirst(3), inTopNear(1, At.davis, 40.0, "Davis"))),
        Case("chain-plus-town", "olive garden sacramento", At.davis, spanM = 20_000.0, expect = listOf(topNear(At.sacramento, 20.0, "Sacramento"))),
        Case("chain-none-near", "din tai fung", At.davis, spanM = 20_000.0, sameTop = false,
            expect = listOf(inTopNear(1, At.sf, 90.0, "the Bay Area"))),
        Case("chain-dense", "starbucks", At.boston, sameTop = false, note = "nearest first is deliberate",
            expect = listOf(inTopNear(1, At.boston, 2.0, "the user"))),
        // Categories.
        Case("category", "pizza", At.davis, sameTop = false, note = "nearest first is deliberate", expect = listOf(inTopNear(1, At.davis, 5.0, "the user"))),
        Case("category-near-town", "pizza near sacramento", At.davis, spanM = 60_000.0, sameTop = false, note = "Google's site at 11z lists Sacramento's",
            expect = listOf(topNear(At.sacramento, 15.0, "Sacramento"))),
        Case("category-in-town", "coffee in davis", At.sacramento, spanM = 20_000.0, sameTop = false, expect = listOf(topNear(At.davis, 8.0, "Davis"))),
        Case("name-with-in", "jack in the box", At.davis, spanM = 20_000.0, sameTop = false, note = "a chain whose name holds \"in\"",
            expect = listOf(topNameHasText("Jack in the Box"), inTopNear(1, At.davis, 15.0, "the user"))),
        Case("category-phrase", "nearest gas station", At.davis, sameTop = false, expect = listOf(inTopNear(1, At.davis, 5.0, "the user"))),
        // Addresses and codes.
        // Google answers a business's address with the business there; the map screen then puts the
        // geocoded address row first (MapViewModel), which this core-level probe does not run.
        Case("address-full", "1451 W Covell Blvd, Davis, CA", At.sacramento, spanM = 20_000.0, expect = listOf(topNear(At.davis, 5.0, "Davis"))),
        Case("address-partial", "1451 w covell", At.davis, expect = listOf(inTopNear(1, At.davis, 5.0, "Davis"))),
        Case("postal-code", "95616", At.sacramento, spanM = 20_000.0, expect = listOf(topNear(At.davis, 10.0, "Davis"))),
        Case("coordinates", "38.5449,-121.7405", At.atlanta, expect = listOf(topNear(At.davis, 0.2, "the typed point"))),
        // Spelling and scripts.
        Case("misspelling", "nepture oyster", At.boston, sameTop = false, note = "Google's site corrects the spelling and opens Neptune Oyster", expect = listOf(topNear(At.bostonNorthEnd, 2.0, "Neptune Oyster"))),
        Case("accents-dropped", "cafe de flore", At.parisFr, note = "Google's site: Café de Flore, then Flor de cafe", expect = listOf(topNear(At.cafeDeFlore, 0.5, "Café de Flore"))),
        Case("non-latin", "東京タワー", At.tokyo, spanM = 20_000.0, expect = listOf(topNear(At.tokyoTower, 1.0, "Tokyo Tower"))),
        Case("landmark-local", "white house", At.dc, expect = listOf(topNear(At.whiteHouse, 1.0, "the White House"))),
    )

    // ---- plumbing ------------------------------------------------------------------------------

    private fun cookieJar() = object : CookieJar {
        // The consent cookies the app's own jar seeds (CoreModule), so a European exit is not bounced.
        private val store = HashMap<String, List<Cookie>>().apply {
            val consent = listOf(
                Cookie.Builder().domain("google.com").name("SOCS").value("CAESHAgBEhIaAB").path("/").build(),
                Cookie.Builder().domain("google.com").name("CONSENT").value("YES+").path("/").build(),
            )
            for (h in listOf("www.google.com", "google.com")) put(h, consent)
        }
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            store[url.host] = (store[url.host].orEmpty().associateBy { it.name } + cookies.associateBy { it.name }).values.toList()
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> = store[url.host].orEmpty()
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .cookieJar(cookieJar())
        .build()

    /** Defaults for every call: an empty preference file and a stub for the parts search never uses. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> stub(vararg types: Class<*>): T = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, types) { proxy, m, args ->
        when (m.name) {
            "edit", "putBoolean", "putString", "putInt", "putLong", "putFloat", "putStringSet", "remove", "clear" -> proxy
            "commit", "equals" -> false
            "getBoolean", "getString", "getInt", "getLong", "getFloat", "getStringSet" -> args?.getOrNull(1)
            "contains" -> false
            "getAll" -> emptyMap<String, Any>()
            "hashCode" -> 0
            "toString" -> "stub"
            else -> null
        }
    } as T

    private fun context(dir: File): Context {
        val prefs: SharedPreferences = stub(SharedPreferences::class.java, SharedPreferences.Editor::class.java)
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private fun repoFile(name: String) = listOf(File("../$name"), File(name)).first { it.exists() }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun googleFirstPage(cal: Calibration, c: Case): List<Place> {
        val url = "${cal.searchEndpoint}&q=${enc(c.query)}&pb=${enc(SearchPb.build(c.query, c.view, cal.searchPb, c.spanM, 0))}"
        val req = Request.Builder().url(url).browserXhrHeaders(cal.userAgent, cal.secChUa, MAPS_REFERER).build()
        val raw = http.newCall(req).execute().use { r ->
            check(r.isSuccessful && "/sorry/" !in r.request.url.toString()) { "Google refused: HTTP ${r.code}" }
            r.body?.string().orEmpty()
        }
        // No ranking point: the rows stay in the order Google sent them.
        return SearchParser.parse(c.query, GoogleResponse.parse(raw), null, cal.paths).places
    }

    /** Google's suggestion rows for [c], place rows in Google's order (what the dropdown lists). */
    private fun googleSuggest(cal: Calibration, c: Case): List<Place> {
        val pb = cal.suggestPb.replace("{SPAN}", c.spanM.toString()).replace("{LNG}", c.view.lng.toString()).replace("{LAT}", c.view.lat.toString())
            .replace("{W}", BrowserViewport.width.toString()).replace("{H}", BrowserViewport.height.toString())
        val url = "${cal.suggestEndpoint}&pb=${enc(pb)}&q=${enc(c.query)}&tch=1&ech=${RequestShape.nextEch()}"
        val req = Request.Builder().url(url).browserXhrHeaders(cal.userAgent, cal.secChUa, MAPS_REFERER).build()
        val raw = http.newCall(req).execute().use { r -> check(r.isSuccessful) { "Google refused: HTTP ${r.code}" }; r.body?.string().orEmpty() }
        return SuggestParser.parse(raw, cal.suggestPaths).places
    }

    /** One more try after a pause: after some 40 quick requests Google answers a 400 for a while. */
    private fun <T> withRetry(block: () -> T): Result<T> = runCatching(block).recoverCatching { Thread.sleep(8_000); block() }

    private fun samePlace(a: Place, b: Place) =
        (a.featureId != null && a.featureId == b.featureId) ||
            (PlaceNames.normalized(a.name) == PlaceNames.normalized(b.name) && a.location.distanceTo(b.location) < 150.0)

    private fun row(p: Place, user: LatLng) =
        "${p.name} · ${"%.0f".format(km(p.location, user))} km" + (p.category?.let { " · $it" } ?: "") +
            (p.address?.takeIf { it.isNotBlank() }?.let { " · ${it.take(40)}" } ?: "") +
            (p.placeType?.removePrefix("SearchResult.")?.let { " · $it" } ?: "")

    @Test
    fun searchMatchesGoogle() {
        assumeTrue("set -DvelaParity=true to reach Google", live)
        BrowserViewport.set(1920, 945)
        val dir = createTempDirectory()
        repoFile("calibration.json").copyTo(File(dir, "calibration.json"), overwrite = true)
        repoFile("calibration.json.sig").copyTo(File(dir, "calibration.json.sig"), overwrite = true)
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val cal = store.current()
        check(cal.version > 1) { "the repo's calibration did not load (signature?)" }
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), stub(RouteEngine::class.java))

        val out = StringBuilder()
        out.appendLine("# Search parity with Google").appendLine()
        out.appendLine("calibration v${cal.version}, ${java.time.LocalDateTime.now().withNano(0)}. Distances are from the user.").appendLine()
        val summary = mutableListOf<String>()
        for (c in cases.filter { only == null || it.id == only }) {
            val google = withRetry { if (c.suggest) googleSuggest(cal, c) else googleFirstPage(cal, c) }
            Thread.sleep(1_500)
            val rankFrom = c.user.takeIf { it.distanceTo(c.view) < 50_000.0 } // MapViewModel.rankBias
            // The map searches what is left after the filler ("nearest gas station" -> "gas station").
            val asked = (app.vela.core.search.QueryIntents.parse(c.query, "en") as? app.vela.core.search.QueryIntent.Search)?.query ?: c.query
            val vela = withRetry {
                runBlocking { if (c.suggest) source.suggest(c.query, c.view, c.spanM, null).places else source.search(asked, c.view, c.spanM, rankFrom).places }
            }
            Thread.sleep(2_500)
            val g = google.getOrDefault(emptyList())
            val v = vela.getOrDefault(emptyList())
            val checks = buildList {
                if (c.sameTop) add("same first result as Google" to (g.isNotEmpty() && v.isNotEmpty() && samePlace(g[0], v[0])))
                for (e in c.expect) add(e.text to runCatching { e.test(v, g, c.user) }.getOrDefault(false))
            }
            val pass = checks.all { it.second } && google.isSuccess && vela.isSuccess
            summary += "${if (pass) "PASS" else "FAIL"}  ${c.id}  \"${c.query}\""
            out.appendLine("## ${c.id}: \"${c.query}\"${if (c.suggest) " (suggestions)" else ""} ${if (pass) "PASS" else "FAIL"}").appendLine()
            if (c.note.isNotBlank()) out.appendLine("_${c.note}_").appendLine()
            google.exceptionOrNull()?.let { out.appendLine("- Google request failed: ${it.message}") }
            vela.exceptionOrNull()?.let { out.appendLine("- Vela search failed: ${it.javaClass.simpleName} ${it.message}") }
            for ((text, ok) in checks) out.appendLine("- ${if (ok) "ok" else "**no**"}: $text")
            out.appendLine()
            out.appendLine("| # | Google (its order) | Vela (shown order) |").appendLine("|---|---|---|")
            for (i in 0 until maxOf(minOf(g.size, 5), minOf(v.size, 5))) {
                out.appendLine("| ${i + 1} | ${g.getOrNull(i)?.let { row(it, c.user) } ?: ""} | ${v.getOrNull(i)?.let { row(it, c.user) } ?: ""} |")
            }
            out.appendLine().appendLine("Google ${g.size} rows, Vela ${v.size} rows.").appendLine()
            println("PARITY|${summary.last()}")
        }
        out.appendLine("## Summary").appendLine()
        summary.forEach { out.appendLine("- $it") }
        val report = File("build/search-parity.md").apply { parentFile.mkdirs(); writeText(out.toString()) }
        println("PARITY|report ${report.absolutePath}")
    }

    private fun createTempDirectory(): File = kotlin.io.path.createTempDirectory("vela-parity").toFile().apply { deleteOnExit() }
}
