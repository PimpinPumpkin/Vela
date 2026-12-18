package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sp-foodworld3-1201: the Hedgehog portal reader (Saskatchewan Inspection InSite). The fixtures are the site's own search, facility and inspection
 * pages for three restaurants in three cities (fetched live 2026-12-01, trimmed to their content).
 */
class InspectHedgehogTest {
    private fun text(name: String) = javaClass.getResource("/inspect/$name")!!.readText()
    private val site = HedgehogSites.all.first { it.id == "ca-sk-insite" }
    private val cases = (Json.parseToJsonElement(text("hh_cases.json")) as JsonArray).map { it as JsonObject }
    private fun JsonObject.s(k: String) = (this[k] as JsonPrimitive).contentOrNull!!

    private val places = mapOf(
        1 to Triple("Subway", "2525 Broad St, Regina, SK S4P 4H6", 50.45 to -104.62),
        2 to Triple("Boston Pizza", "826 51st St E, Saskatoon, SK S7K 5C7", 52.17 to -106.64),
        3 to Triple("Saskatchewan Polytechnic Cafeteria", "600 Saskatchewan St W, Moose Jaw, SK S6H 4R4", 50.40 to -105.55),
    )

    private class Fake(val n: Int, val read: (String) -> String, val log: MutableList<String> = ArrayList()) : InspectionHttp {
        override suspend fun get(url: String): String? {
            log.add(url)
            return when {
                "/Search?" in url -> read("hh_ca-sk-insite_${n}_search.html")
                "/Facility/Details/" in url -> read("hh_ca-sk-insite_${n}_facility.html")
                "/Inspection/Details/" in url -> read("hh_ca-sk-insite_${n}_inspection.html")
                else -> null
            }
        }
    }

    @Test fun threeRestaurantsShowTheirInfractionCountNeutral() = runBlocking {
        assertEquals(3, cases.size)
        for (c in cases) {
            val n = (c["n"] as JsonPrimitive).contentOrNull!!.toInt()
            val (name, addr, at) = places.getValue(n)
            val fake = Fake(n, ::text)
            val s = HedgehogSource(site, fake)
            assertTrue(s.covers(at.first, at.second, null))
            val r = s.lookup(name, addr, at.first, at.second)
            assertNotNull("case $n", r)
            r!!
            val k = (c["infractions"] as JsonPrimitive).contentOrNull!!.toInt()
            assertEquals(c.s("date"), r.lastDate)
            assertEquals(if (k == 1) "1 violation" else "$k violations", r.headline)
            assertNull(r.status)
            assertEquals("COUNT", r.kind)
            assertEquals(3, fake.log.size)
            assertTrue(fake.log[0], fake.log[0].startsWith("https://healthinspections.saskatchewan.ca/Restaurants/Search?SearchText="))
        }
    }

    @Test fun aDifferentBusinessIsNotMatchedAndNothingElseIsFetched() = runBlocking {
        val fake = Fake(1, ::text)
        assertNull(HedgehogSource(site, fake).lookup("Zzyzx Qwerty Lounge", "2525 Broad St, Regina, SK", 50.45, -104.62))
        assertEquals(1, fake.log.size)
    }

    @Test fun theDisclaimerIsAcceptedOnceThenTheSearchIsAskedAgain() = runBlocking {
        val posts = ArrayList<String>()
        var accepted = false
        val http = object : InspectionHttp, InspectionForm {
            override suspend fun get(url: String): String? = when {
                "/Search?" in url && !accepted -> "<form action=\"/?returnUrl=%2FRestaurants\" method=\"post\"><button name=\"AcceptDisclaimerButton\">Accept</button></form>"
                "/Search?" in url -> text("hh_ca-sk-insite_1_search.html")
                "/Facility/Details/" in url -> text("hh_ca-sk-insite_1_facility.html")
                "/Inspection/Details/" in url -> text("hh_ca-sk-insite_1_inspection.html")
                else -> null
            }

            override suspend fun post(url: String, body: String, contentType: String): String? { posts.add(url + " " + body); accepted = true; return "" }
        }
        val r = HedgehogSource(site, http).lookup("Subway", "2525 Broad St, Regina, SK S4P 4H6", 50.45, -104.62)
        assertNotNull(r)
        assertEquals(listOf("https://healthinspections.saskatchewan.ca/?returnUrl=%2FRestaurants AcceptDisclaimerButton="), posts)
    }

    @Test fun withoutAFormSeamTheDisclaimerEndsTheLookup() = runBlocking {
        val http = InspectionHttp { "<form action=\"/\" method=\"post\"><input name=\"AcceptDisclaimerButton\"></form>" }
        assertNull(HedgehogSource(site, http).lookup("Subway", "2525 Broad St, Regina, SK", 50.45, -104.62))
    }

    @Test fun datesAreReadInBothShapesTheSitesUse() {
        val s = HedgehogSource(site, InspectionHttp { null })
        val html = "<tr class=\"hovereffect\" onclick=\"location.href = '/Inspection/Details/a' \"> <td class=\"inspectionDate\"> 03-Mar-2026 </td></tr>" +
            "<tr class=\"hovereffect\" onclick=\"location.href = '/Inspection/Details/b' \"> <td class=\"inspectionDate\"> 2026-07-22 </td></tr>"
        assertEquals(listOf("2026-03-03" to "/Inspection/Details/a", "2026-07-22" to "/Inspection/Details/b"), s.inspections(html))
        assertFalse(s.searchTerm("Subway", "2525 Broad St, Regina, SK S4P 4H6") != "subway Regina")
    }

    @Test fun theSearchTermIsTheLongestWordBesideTheCity() {
        val s = HedgehogSource(site, InspectionHttp { null })
        assertEquals("saskatchewan Moose Jaw", s.searchTerm("Saskatchewan Polytechnic Cafeteria", "600 Saskatchewan St W, Moose Jaw, SK S6H 4R4"))
        assertEquals("cafeteria", s.searchTerm("Cafeteria", "600 Saskatchewan St W"))
    }
}
