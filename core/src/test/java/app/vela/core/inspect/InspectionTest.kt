package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.safety.SafetyFetcher
import app.vela.core.safety.SafetyHttp
import app.vela.core.safety.SafetyReply
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InspectionTest {
    private fun res(name: String) = Json.parseToJsonElement(javaClass.getResource("/inspect/$name")!!.readText())

    private fun P(name: String, lat: Double, lng: Double, addr: String? = null) = Premises(name, addr, lat, lng, name)

    // ---- matcher

    @Test fun nameSimilarityIgnoresPunctuationAccentsAndFiller() {
        assertEquals(1.0, InspectionMatcher.nameSimilarity("McDonald's", "MCDONALDS"), 1e-9)
        assertEquals(1.0, InspectionMatcher.nameSimilarity("Café Nero", "CAFFE NERO".replace("FF", "F")), 1e-9)
        assertTrue(InspectionMatcher.nameSimilarity("Joe's Pizza & Pasta", "JOES PIZZA AND PASTA LTD") > 0.99)
        assertTrue(InspectionMatcher.nameSimilarity("Pizza Nova", "Pizza Pizza") < 0.6)
    }

    @Test fun nearMissesAreRejected() {
        val at = LatLng(38.5449, -121.7405)
        // right name, 200 m away
        assertNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(P("BURGERS AND BREW", 38.5467, -121.7405))))
        // different name at the same spot
        assertNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(P("TACO SHOP", 38.5449, -121.7405))))
        // one shared generic word is not a match
        assertNull(InspectionMatcher.match("Golden Dragon Restaurant", null, at, listOf(P("GOLDEN GATE BAKERY", 38.5449, -121.7405))))
        // a feed row with no position and no address cannot match
        assertNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(P("BURGERS AND BREW", Double.NaN, Double.NaN))))
        // right name, wrong street number
        assertNull(InspectionMatcher.match("Burgers and Brew", "123 Main St", at, listOf(P("BURGERS AND BREW", Double.NaN, Double.NaN, "125 Main Street"))))
    }

    @Test fun nearbyAndAddressMatchesAreAccepted() {
        val at = LatLng(38.5449, -121.7405)
        assertNotNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(P("BURGERS & BREW", 38.54495, -121.7405))))
        assertNotNull(InspectionMatcher.match("Burgers and Brew", "123 Main St", at, listOf(P("BURGERS AND BREW", Double.NaN, Double.NaN, "123 MAIN STREET"))))
        assertTrue(InspectionMatcher.sameAddress("1005 N 1st Street", "1005 North 1st St"))
        assertFalse(InspectionMatcher.sameAddress("1005 N 1st Street", "1005 N 2nd Street"))
    }

    @Test fun distanceLimitIsSixtyMetersUnlessTheNameIsTheOnlyTwin() {
        val at = LatLng(38.5449, -121.7405)
        val near = P("BURGERS AND BREW", 38.5449 + 0.00050, -121.7405) // about 56 m
        val far = P("BURGERS AND BREW", 38.5449 + 0.00060, -121.7405) // about 67 m
        assertNotNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(near)))
        // past 60 m an identical name that is the only one in range is still taken (a hotel door against a street pin), out to 150 m
        assertNotNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(far)))
        assertNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(P("BURGERS AND BREW", 38.5449 + 0.00160, -121.7405)))) // about 178 m
        // a second branch in range means the closer one must win on the normal rules
        assertNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(far, P("BURGERS AND BREW", 38.5449 - 0.00080, -121.7405))))
        // a different name never rides the twin rule
        assertNull(InspectionMatcher.match("Burgers and Brew", null, at, listOf(P("TACO SHOP", 38.5449 + 0.00060, -121.7405))))
    }

    // ---- parsers on trimmed real replies

    @Test fun londonFsaRating() {
        val list = UkFsaSource(SafetyFetcher(SafetyHttp { _, _, _ -> null })).parse(res("fsa_london.json"))
        val rec = InspectionMatcher.match("Caffe Nero", "60 Trafalgar Square", LatLng(51.507232, -0.1284841), list.map { it.first })
            .let { p -> list.first { it.first === p }.second }
        assertEquals("Food hygiene rating 5", rec.headline)
        assertEquals("5", rec.grade)
        assertEquals(InspectionStatus.PASS, rec.status)
        assertEquals(1, rec.history.size)
        assertTrue(rec.sourceUrl!!.startsWith("https://ratings.food.gov.uk/business/"))
        assertNull(InspectionMatcher.match("Pret A Manger", null, LatLng(51.507232, -0.1284841), list.map { it.first }))
    }

    @Test fun newYorkGradeAndHistory() {
        val src = NycSource(SafetyFetcher(SafetyHttp { _, _, _ -> null }))
        val p = InspectionMatcher.match("Times Square Cafe", "1535 Broadway", LatLng(40.75826, -73.98547), src.premises(res("nyc_premises.json")))!!
        assertEquals("40750264", p.key)
        val rec = src.history(res("nyc_history.json"), p.key)!!
        assertEquals("Grade A", rec.headline)
        assertEquals("A", rec.grade)
        assertEquals("2025-07-22", rec.lastDate)
        assertEquals(2, rec.history.first().violations)
        assertTrue(rec.history.size >= 3)
        assertTrue(rec.history.zipWithNext().all { (a, b) -> a.date >= b.date })
        // the unscored June visit still counts, by its score
        assertEquals("Score 19", rec.history.first { it.date == "2025-06-12" }.result)
        assertNull(InspectionMatcher.match("Joe's Pizza", null, LatLng(40.75826, -73.98547), src.premises(res("nyc_premises.json"))))
    }

    @Test fun chicagoPassAndConditions() {
        val src = ChicagoSource(SafetyFetcher(SafetyHttp { _, _, _ -> null }))
        val p = InspectionMatcher.match("Dunkin' Donuts", "39 W Jackson Blvd", LatLng(41.878058, -87.629269), src.premises(res("chicago_premises.json")))!!
        assertEquals("15491", p.key)
        val rec = src.history(res("chicago_history.json"))!!
        assertEquals("Passed inspection", rec.headline)
        assertEquals("2024-12-05", rec.lastDate)
        assertEquals(InspectionStatus.PASS, rec.status)
        val cond = rec.history.first { it.status == InspectionStatus.CONDITIONAL }
        assertEquals("2024-12-04", cond.date)
        assertTrue(cond.violations!! >= 1)
    }

    @Test fun torontoConditionalPassFromDeficiencyRows() {
        val list = TorontoSource(SafetyFetcher(SafetyHttp { _, _, _ -> null })).parse(res("toronto.json"))
        assertEquals(1, list.size)
        val rec = list.first { InspectionMatcher.match("Pizza Pizza", "40 Bay St", LatLng(43.64407, -79.37843), listOf(it.first)) != null }.second
        assertEquals("Passed inspection", rec.headline)
        assertEquals("2025-03-12", rec.lastDate)
        assertEquals(2, rec.history.size)
        assertNull(InspectionMatcher.match("Pizza Nova", null, LatLng(43.64407, -79.37843), list.map { it.first }))
    }

    @Test fun sanFranciscoPass() {
        val list = SanFranciscoSource(SafetyFetcher(SafetyHttp { _, _, _ -> null })).parse(res("sf.json"))
        val p = InspectionMatcher.match("Senor Sisig", null, LatLng(37.794935, -122.394265), list.map { it.first })!!
        val rec = list.first { it.first === p }.second
        assertEquals(InspectionStatus.PASS, rec.status)
        assertEquals("2026-10-21", rec.lastDate)
        assertEquals(2, rec.history.first().violations)
    }

    @Test fun austinScoreBands() {
        val list = AustinSource(SafetyFetcher(SafetyHttp { _, _, _ -> null })).parse(res("austin.json"))
        val p = InspectionMatcher.match("Loro", null, LatLng(30.24776, -97.77128), list.map { it.first })!!
        val rec = list.first { it.first === p }.second
        assertEquals("Score 93", rec.headline)
        assertEquals("93", rec.grade)
        assertEquals(InspectionStatus.PASS, rec.status)
    }

    // ---- cache and repository

    @Test fun cacheTtls() {
        var now = 1_000_000L
        val dir = java.nio.file.Files.createTempDirectory("inspcache").toFile()
        val c = InspectionCache(dir) { now }
        val rec = InspectionRecord("A", InspectionStatus.PASS, "Pass", "Passed inspection", null, "2026-01-01", emptyList(), null)
        c.put("hit", rec)
        c.put("miss", null)
        now += InspectionCache.MISS_TTL_MS + 1
        assertNull(c.get("miss"))
        assertEquals("A", c.get("hit")!!.record!!.authority)
        // a second instance reads the disk copy
        assertEquals("A", InspectionCache(dir) { now }.get("hit")!!.record!!.authority)
        now += InspectionCache.HIT_TTL_MS
        assertNull(c.get("hit"))
        dir.deleteRecursively()
    }

    @Test fun repositoryCachesCleanMissAndNotFailure() = runBlocking {
        var calls = 0
        var fail = true
        val src = object : FoodInspectionSource {
            override val id = "t"
            override fun covers(lat: Double, lng: Double, country: String?) = lat > 0
            override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
                calls++
                if (fail) throw InspectionFetchException("down")
                return null
            }
        }
        val repo = FoodInspections(listOf(src), InspectionCache(null))
        assertNull(repo.lookup("X", null, 10.0, 10.0)); assertEquals(1, calls)
        assertNull(repo.lookup("X", null, 10.0, 10.0)); assertEquals(2, calls) // a failure is retried
        fail = false
        assertNull(repo.lookup("X", null, 10.0, 10.0)); assertEquals(3, calls)
        assertNull(repo.lookup("X", null, 10.0, 10.0)); assertEquals(3, calls) // the clean miss is cached
        assertNull(repo.lookup("X", null, -10.0, 10.0)); assertEquals(3, calls) // uncovered: no request at all
    }

    @Test fun requestShapeAndByteCapGoThroughSharedFetcher() = runBlocking {
        val urls = ArrayList<String>()
        val headers = ArrayList<Map<String, String>>()
        val http = SafetyHttp { u, h, _ -> urls += u; headers += h; SafetyReply(200, "{\"establishments\":[]}") }
        assertNull(UkFsaSource(SafetyFetcher(http)).lookup("X", null, 51.5, -0.12))
        assertTrue(urls.single().contains("latitude=51.5&longitude=-0.12"))
        assertEquals("2", headers.single()["x-api-version"])
    }
}
