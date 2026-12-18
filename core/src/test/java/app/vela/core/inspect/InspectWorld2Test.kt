package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-foodworld2-1201: every feed added in round two is read from trimmed real replies (fetched live 2026-12-01, three places per feed in
 * different parts of its area). world2_cases.json holds the place asked, the fixture(s) the fake server answers and what the sheet must show.
 */
class InspectWorld2Test {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val cases = (Json.parseToJsonElement(text("world2_cases.json")) as JsonArray).map { it as JsonObject }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.d(k: String) = (this[k] as JsonPrimitive).doubleOrNull!!
    private fun src(id: String, http: InspectionHttp) = GenericInspectionSource(InspectionAuthorities.all.first { it.id == id }, http) { "2026-12-01" }

    @Test fun everyCaseMatchesItsPlaceAndShowsTheAuthoritysOwnWords() = runBlocking {
        assertTrue(cases.size >= 18)
        for (c in cases) {
            val id = c.s("id")!!
            val calls = ArrayList<String>()
            val http = InspectionHttp { url -> calls.add(url); if (calls.size == 1) text(c.s("fixture")!!) else text(c.s("fixture2")!!) }
            val s = src(id, http)
            val lat = c.d("lat")
            val lng = c.d("lng")
            assertTrue("$id covers", s.covers(lat, lng, null))
            val r = s.lookup(c.s("name")!!, c.s("address"), lat, lng)
            assertNotNull("$id ${c.s("fixture")} matched", r)
            r!!
            assertEquals("$id headline", c.s("headline"), r.headline)
            assertEquals("$id date", c.s("lastDate"), r.lastDate)
            assertEquals("$id kind", c.s("kind"), r.kind)
            assertEquals("$id status", c.s("status"), r.status?.name)
            assertEquals("$id requests", if (c.s("fixture2") != null) 2 else 1, calls.size)
        }
    }

    @Test fun aDifferentBusinessAtTheSameSpotIsNotMatched() = runBlocking {
        for (c in cases) {
            val http = InspectionHttp { _ -> text(c.s("fixture")!!) }
            val s = src(c.s("id")!!, http)
            assertNull("${c.s("fixture")} other name", s.lookup("Zzyzx Qwerty Lounge", c.s("address"), c.d("lat"), c.d("lng")))
        }
    }

    @Test fun everyNewFeedIsAskedOnlyInsideItsOwnArea() {
        for (id in cases.map { it.s("id")!! }.distinct()) {
            val s = src(id, InspectionHttp { null })
            assertFalse("$id in the middle of the Atlantic", s.covers(0.0, -30.0, null))
            assertFalse("$id in Tokyo", s.covers(35.68, 139.76, null))
        }
    }

    @Test fun countFeedsNeverCarryAColorOrAPassWord() = runBlocking {
        for (c in cases.filter { it.s("kind") == "COUNT" }) {
            val r = src(c.s("id")!!, InspectionHttp { _ -> text(c.s("fixture")!!) }).lookup(c.s("name")!!, c.s("address"), c.d("lat"), c.d("lng"))!!
            assertNull(r.status)
            assertTrue(r.history.all { it.status == null })
            assertFalse(r.headline.lowercase().let { "pass" in it || "fail" in it })
        }
    }

    @Test fun aRatingWithoutADateIsStillShown() = runBlocking {
        val c = cases.first { it.s("id") == "au-qld-brisbane" }
        val log = ArrayList<String>()
        val r = src("au-qld-brisbane", InspectionHttp { u -> log.add(u); text(c.s("fixture")!!) }).lookup(c.s("name")!!, c.s("address"), c.d("lat"), c.d("lng"))!!
        assertEquals("", r.lastDate)
        assertEquals("CERTIFIED", r.kind)
        assertEquals(1, r.history.size)
        assertTrue(log[0], "search%28business_name" in log[0])
        assertFalse(log[0], "order_by" in log[0])
    }

    @Test fun anUnratedBrisbanePremisesHasNoRecord() = runBlocking {
        val body = """{"results":[{"index":"2442","business_name":"Pancake Manor (The)","business_address_line_1":"10 Charlotte Street","business_address_suburb":"Brisbane City","eat_safe_rating":null}]}"""
        assertNull(src("au-qld-brisbane", InspectionHttp { body }).lookup("Pancake Manor", "10 Charlotte St, Brisbane City QLD 4000", -27.4698, 153.0251))
    }

    // ---------- the Netherlands (NVWA) ----------

    private fun nvwa(pages: Map<String, String>, log: MutableList<String> = ArrayList()) =
        NvwaSource(InspectionHttp { u -> log.add(u); pages.entries.firstOrNull { it.key in u }?.value })

    @Test fun nvwaFindsAPremisesByNameAndPostcodeThenReadsItsPage() = runBlocking {
        val log = ArrayList<String>()
        val s = nvwa(mapOf("zoekresultaten" to text("nvwa_search_febo.html"), "engelander-febo-koestraat" to text("nvwa_detail_purmerend.html")), log)
        assertTrue(s.covers(52.50, 4.95, null))
        assertFalse(s.covers(51.5, -0.12, null))
        val r = s.lookup("Febo", "Koestraat 4, 1441 CV Purmerend", 52.5, 4.95)!!
        assertEquals(2, log.size)
        assertTrue(log[0], log[0].startsWith("https://openbare-inspectieresultaten.nvwa.nl/zoekresultaten?keys=febo%201441CV"))
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("Meets the requirements", r.headline)
        assertEquals("2025-01-14", r.lastDate)
        assertEquals("https://openbare-inspectieresultaten.nvwa.nl/bedrijfsinspecties/horeca-ambacht-en-retail/engelander-febo-koestraat", r.sourceUrl)
    }

    @Test fun nvwaImprovementPointsAreAmber() = runBlocking {
        val search = """<ul class="lijst-resultaten bedrijven"><li><h2 class="index-title"><a href="/bedrijfsinspecties/horeca-ambacht-en-retail/borj-restaurant-bv-2" hreflang="nl">BORJ+ Restaurant B.V.</a></h2><p class="field-content inspection-result">Verbeterpunten vastgesteld</p></li></ul>"""
        val s = nvwa(mapOf("zoekresultaten" to search, "borj-restaurant-bv-2" to text("nvwa_detail_zwolle.html")))
        val r = s.lookup("Borj Restaurant", "Thomas a Kempisstraat 79, 8021 BK Zwolle", 52.5, 6.1)!!
        assertEquals(InspectionStatus.CONDITIONAL, r.status)
        assertEquals("Points for improvement found", r.headline)
        assertEquals("2026-11-11", r.lastDate)
    }

    @Test fun nvwaPrivateInspectorPagesAndNoDataAreNoResult() = runBlocking {
        val search = """<ul><li><h2 class="index-title"><a href="/bedrijfsinspecties/horeca-ambacht-en-retail/asb-thodn-de-pizzabakkers-pannekoekstraat" hreflang="nl">ASB t.h.o.d.n. De Pizzabakkers Pannekoekstraat</a></h2><p class="field-content inspection-result">Voldoet</p></li>
            <li><h2 class="index-title"><a href="/bedrijfsinspecties/horeca-ambacht-en-retail/x" hreflang="nl">De Pizzabakkers Other</a></h2><p class="field-content inspection-result">Geen recente gegevens</p></li></ul>"""
        val log = ArrayList<String>()
        val s = nvwa(mapOf("zoekresultaten" to search, "pannekoekstraat" to text("nvwa_detail_rotterdam.html")), log)
        // the page says the verdict rests on a private inspection body: no NVWA date, so no inspection result is shown
        assertNull(s.lookup("De Pizzabakkers", "Pannekoekstraat 68 A, 3011 LK Rotterdam", 51.92, 4.48))
        assertEquals(2, log.size)
    }

    @Test fun nvwaReadsTheMaastrichtPage() {
        val h = NvwaSource.Hit("/bedrijfsinspecties/horeca-ambacht-en-retail/boutique-hotel-maastricht", "Boutique Hotel Maastricht", "Voldoet")
        val (p, r) = NvwaSource(InspectionHttp { null }).detail(text("nvwa_detail_maastricht.html"), h)!!
        assertTrue(p.address!!, p.address!!.startsWith("Grote Gracht 56, 6211SX Maastricht"))
        assertEquals("2025-08-25", r.lastDate)
        assertEquals(InspectionStatus.PASS, r.status)
    }

    @Test fun nvwaSearchTermIsTheLongestWordBesideThePostcode() {
        val s = NvwaSource(InspectionHttp { null })
        assertEquals("pannekoek 3011LK", s.searchTerm("Pannekoek Huis", "Pannekoekstraat 68, 3011 LK Rotterdam"))
        assertEquals("kantine Utrecht", s.searchTerm("Kantine", "Oudegracht 1, Utrecht"))
    }
}
