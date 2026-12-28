package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Harris County Public Health food permits, outside the City of Houston (us-tx-harris). The fixtures are trimmed copies of the portal's reply shapes with
 * invented business names and owners (the owner phone and e-mail fields are present on purpose: nothing may read them) and real street names of Katy and Spring.
 * No network: the transport is a fake that counts its requests.
 */
class InspectHarrisTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val search = text("usau_hc_search.json")
    private val inspections = text("usau_hc_inspections.json")
    private val violations = text("usau_hc_violations.json")

    private class Fake(val search: String?, val byId: Map<String, String>, val violations: String) : InspectionHttp, InspectionForm {
        val gets = ArrayList<String>()
        val posts = ArrayList<Pair<String, String>>()
        override suspend fun get(url: String): String? {
            gets.add(url)
            return when {
                "get-violations-for-inspection" in url -> violations
                "get-inspections-for-establishment" in url -> byId[url.substringAfter("id=")]
                else -> null
            }
        }
        override suspend fun post(url: String, body: String, contentType: String): String? { posts.add(url to body); return search }
    }

    private fun id(n: Int) = "aaaaaaaa-0000-4000-8000-00000000000$n"
    private fun one(date: String, score: Int, closure: Boolean = false) = """[{"number":"I1","date":"$date","type":"Routine","status":"Complete","score":$score,"isClosureRequired":"$closure"}]"""
    private val http = Fake(search, mapOf(id(1) to inspections, id(3) to one("2026-11-04", 100), id(5) to one("2026-09-01", 55, true)), violations)
    private val hc = HarrisCountySource(http)
    private fun ask(name: String, addr: String?, lat: Double = 29.8, lng: Double = -95.8) = runBlocking { hc.lookup(name, addr, lat, lng) }

    @Test fun theScoreRowWithItsViolationsAndAtMostThreeRequests() {
        val r = ask("Prairie Smoke BBQ", "6117 N Fry Rd, Katy, TX 77449")!!
        assertEquals("Inspection score 97 of 100", r.headline)
        assertNull(r.status)
        assertEquals("97", r.grade)
        assertEquals("2026-11-23", r.lastDate)
        assertEquals("COUNT", r.kind)
        assertEquals("Harris County Public Health, Environmental Public Health Division", r.authority)
        assertEquals("https://secureweb.hcphtx.org/fspportal/home", r.sourceUrl)
        // the scheduled visit with no score is not a result; the closure order of January is the closed level
        assertEquals(listOf("2026-11-23", "2026-05-20", "2026-01-10"), r.history.map { it.date })
        assertEquals(
            InspectionEntry("2026-11-23", "Inspection score 97 of 100: Handwashing Facilities - Supplied and Accessible; Approved plumbing installed and protected", null, 2),
            r.history[0],
        )
        assertEquals(InspectionEntry("2026-05-20", "Inspection score 100 of 100", null, null), r.history[1])
        assertEquals(InspectionEntry("2026-01-10", "Closure required, inspection score 62 of 100", InspectionStatus.CLOSED, null), r.history[2])
        // one search, the establishment's visits, the newest visit's violations: three requests
        assertEquals(1, http.posts.size)
        assertEquals(2, http.gets.size)
        assertEquals(
            """{"skip":0,"take":6,"requireTotalCount":true,"filter":[["name","contains","prairie"],"and",["zip","contains","77449"]]}""",
            http.posts[0].second,
        )
        assertEquals("https://secureweb.hcphtx.org/fspportal/api/establishment/search", http.posts[0].first)
        assertEquals("https://secureweb.hcphtx.org/fspportal/api/inspection/get-inspections-for-establishment?id=${id(1)}", http.gets[0])
        assertEquals("https://secureweb.hcphtx.org/fspportal/api/inspection/get-violations-for-inspection?id=I9000020", http.gets[1])
    }

    @Test fun aPerfectScoreAsksNoViolationsAndAClosureIsClosed() {
        val a = ask("Copper Kettle Noodles", "1230 N Mason Rd Ste 100, Katy, TX 77449")!!
        assertEquals("Inspection score 100 of 100", a.headline)
        assertEquals(1, http.gets.size)
        assertTrue(http.gets[0], "get-inspections-for-establishment" in http.gets[0])
        val c = ask("Willow Bend Taqueria", "24 Louetta Rd, Spring, TX 77388", 30.03, -95.45)!!
        assertEquals(InspectionStatus.CLOSED, c.status)
        assertEquals("Closure required, inspection score 55 of 100", c.headline)
        assertEquals("RESULT", c.kind)
        assertEquals(1 + 2, http.gets.size)
    }

    @Test fun twoBranchesOfOneNameAreToldApartByTheirStreet() {
        val second = Fake(search, mapOf(id(2) to one("2026-10-02", 88)), violations)
        val r = runBlocking { HarrisCountySource(second).lookup("Prairie Smoke BBQ", "20200 Kuykendahl Rd Ste 5, Spring, TX 77379", 30.02, -95.52) }!!
        assertEquals("Inspection score 88 of 100", r.headline)
        assertTrue(second.posts[0].second, "\"zip\",\"contains\",\"77379\"" in second.posts[0].second)
    }

    @Test fun theNamePlusAddressRuleAndThePositionRule() {
        // the same street and house number, another business
        assertNull(ask("Blue Anchor Pizzeria", "6117 N Fry Rd, Katy, TX 77449"))
        assertEquals(0, http.gets.size)
        // the right name at another street address, no position in the feed row
        assertNull(ask("Prairie Smoke BBQ", "9999 Westheimer Rd, Katy, TX 77449"))
        // a feed row that has a position matches the place standing at it, whatever the address says (33 m)
        assertNotNull(ask("Copper Kettle Noodles", "999 Fry Rd, Katy, TX 77449", 29.8103, -95.7400))
        // the same name 500 m from that row at another address
        assertNull(ask("Copper Kettle Noodles", "999 Fry Rd, Katy, TX 77449", 29.8145, -95.7400))
        // a permit that is not active has no row
        assertNull(ask("Dead Branch Cafe", "8900 Louetta Rd, Spring, TX 77379", 30.0, -95.5))
    }

    /** The two replies of 2026-12-25, cut to the fields that are read: the map's ZIP code holds another branch, the house number finds the place under the next one. */
    @Test fun aPlaceTheCountyFilesUnderTheNextZipCodeIsFoundByItsHouseNumber() {
        fun row(id: String, name: String, street: String, zip: String) = """{"documentId":"$id","name":"$name","address":"$street","city":"Houston","state":"TX","zip":"$zip","latitude":null,"longitude":null,"status":"Active"}"""
        val byZip = row("d1", "McDonald's #25748", "9351 FM 1960 Rd W", "77070")
        val byNumber = row("d2", "McDonalds #6074", "13255 Jones Rd", "77429")
        class Portal(val second: String) : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = if (url.endsWith("id=d2")) one("2026-08-07", 100) else null
            override suspend fun post(url: String, body: String, contentType: String): String = """{"data":[${if ("\"zip\"" in body) byZip else second}]}"""
        }
        fun ask(second: String, address: String) = runBlocking { HarrisCountySource(Portal(second)).lookup("McDonald's", address, 29.9600, -95.5870) }
        assertEquals("Inspection score 100 of 100", ask(byNumber, "13255 Jones Rd, Houston, TX 77070")!!.headline)
        assertNull(ask(byNumber, "13255 Cypress North Houston Rd, Houston, TX 77070")) // another street
        assertNull(ask(byNumber, "13255 Jones Rd, Katy, TX 77070")) // another city
        assertNull(ask(byNumber + "," + byNumber.replace("d2", "d3").replace("77429", "77044"), "13255 Jones Rd, Houston, TX 77070")) // two of them
    }

    @Test fun aPlaceWithoutAStreetAddressAsksNothingAndAZipLessPlaceSearchesByNameAlone() {
        assertNull(ask("Prairie Smoke BBQ", null))
        assertNull(ask("Prairie Smoke BBQ", "Katy, TX"))
        assertTrue(http.posts.isEmpty())
        ask("Prairie Smoke BBQ", "6117 N Fry Rd, Katy, TX")
        assertEquals("""{"skip":0,"take":6,"requireTotalCount":true,"filter":["name","contains","prairie"]}""", http.posts[0].second)
        assertEquals("prairie", hc.searchWord("The Prairie Smoke BBQ"))
        assertEquals("bbq", hc.searchWord("BBQ"))
        assertNull(hc.searchWord("A1"))
    }

    @Test fun ownerNamesPhonesAndEmailsAreNeverReadKeptOrShown() {
        for (c in listOf(HcEstablishment::class.java, HcInspection::class.java, HcViolation::class.java, HcSearch::class.java)) {
            assertFalse(c.simpleName, c.declaredFields.any { f -> listOf("owner", "phone", "email", "mail", "contact", "inspector").any { it in f.name.lowercase() } })
        }
        val r = ask("Prairie Smoke BBQ", "6117 N Fry Rd, Katy, TX 77449")!!
        val shown = r.toString()
        for (secret in listOf("555-01", "example.invalid", "INVENTED OWNER", "INVENTED HOLDINGS", "Inspector")) assertFalse(secret, shown.contains(secret))
        val est = hc.establishments(search)
        assertEquals(4, est.size) // the inactive permit is left out
        assertFalse(est.joinToString("|") { e -> HcEstablishment::class.java.declaredFields.joinToString(",") { f -> f.isAccessible = true; "${f.get(e)}" } }.contains("555-01"))
    }

    @Test fun failureIsAnErrorAndANotFoundIsAMiss() {
        try { ask2(Fake("<html>maintenance</html>", emptyMap(), "")); throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
        assertNull(runBlocking { HarrisCountySource(object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = null
            override suspend fun post(url: String, body: String, contentType: String): String? = null
        }).lookup("Prairie Smoke BBQ", "6117 N Fry Rd, Katy, TX 77449", 29.8, -95.8) })
        assertNull(runBlocking { HarrisCountySource(InspectionHttp { "x" }).lookup("Prairie Smoke BBQ", "6117 N Fry Rd, Katy, TX 77449", 29.8, -95.8) })
        // an establishment with no inspections in the portal shows nothing
        assertNull(ask2(Fake(search, mapOf(id(1) to "[]"), violations)))
        // the visit's score stands when its violations cannot be read
        assertEquals("Inspection score 97 of 100", ask2(Fake(search, mapOf(id(1) to inspections), "<html>no</html>"))!!.headline)
    }

    private fun ask2(f: Fake) = runBlocking { HarrisCountySource(f).lookup("Prairie Smoke BBQ", "6117 N Fry Rd, Katy, TX 77449", 29.8, -95.8) }

    @Test fun coverage() {
        val inside = mapOf("Katy" to (29.7858 to -95.8245), "Spring" to (30.0799 to -95.4172), "Cypress" to (29.9691 to -95.6972), "Houston" to (29.7604 to -95.3698), "Baytown" to (29.7355 to -94.9774))
        for ((n, p) in inside) assertTrue(n, hc.covers(p.first, p.second, null))
        val outside = mapOf("Galveston" to (29.3013 to -94.7977), "Conroe" to (30.3119 to -95.4561), "Beaumont" to (30.0802 to -94.1266), "Austin" to (30.2672 to -97.7431), "Brenham" to (30.1669 to -96.3977))
        for ((n, p) in outside) assertFalse(n, hc.covers(p.first, p.second, null))
    }

    @Test fun theCatalogHoldsIt() {
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), http).map { it.id }
        assertTrue(ids.indexOf("us-tx-harris") > ids.indexOf("us-ca-sandiego"))
    }
}
