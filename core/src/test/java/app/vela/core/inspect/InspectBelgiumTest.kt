package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Belgium, the FASFC Food Hygiene Rating (sp-foodeurope-1202). The replies are the agency's own search pages, saved 2026-12-02 (reduced to the result cards);
 * the places are real restaurants as the map's search returned them.
 */
class InspectBelgiumTest {
    private val data = Json.parseToJsonElement(
        InspectBelgiumTest::class.java.getResourceAsStream("/app/vela/core/inspect/be_measure.json")!!.bufferedReader(Charsets.UTF_8).readText(),
    ).jsonObject["replies"]!!.jsonObject
    private val gets = ArrayList<String>()
    private val src = FasfcSource { url ->
        gets.add(url)
        val q = java.net.URLDecoder.decode(url.substringAfter("q=").substringBefore("&"), "UTF-8")
        data[q]?.jsonPrimitive?.content ?: ""
    }
    private fun ask(name: String, addr: String?) = runBlocking { src.lookup(name, addr, 50.85, 4.35) }

    @Test fun ratedRestaurantsGetTheirRating() {
        val cases = listOf(
            Triple("Rustic", "Rue Gr\u00e9try 3, 1000 Bruxelles, Belgium", "Very good"),
            Triple("Fish A'Gogo", "Handschoenmarkt 1, 2000 Antwerpen, Belgium", "Very good"),
            Triple("The BBQ", "Frankrijklei 27, 2000 Antwerpen, Belgium", "Very good"),
            Triple("Zilte", "Hanzestedenplaats 5, 2000 Antwerpen, Belgium", "Good"),
            Triple("No worries", "Kribbestraat 20, 2000 Antwerpen, Belgium", "Good"),
            Triple("De Witte Leeuw | Gent", "Graslei 6, 9000 Gent, Belgium", "Very good"),
        )
        for ((n, a, rating) in cases) {
            val r = ask(n, a)
            assertNotNull("no row for $n", r)
            assertEquals("RESULT", r!!.kind)
            assertEquals("Food hygiene rating: $rating", r.headline)
            assertEquals(InspectionStatus.PASS, r.status)
            assertEquals("", r.lastDate)
            assertTrue(r.sourceUrl!!.startsWith("https://fhr.favv-afsca.be/en/operator/"))
        }
    }

    @Test fun anotherBusinessOrAnotherAddressGetsNothing() {
        // the building of Rustic holds another business; the same name at another number, in another postcode, and with no postcode
        assertNotNull(ask("Rustic", "Rue Gr\u00e9try 3, 1000 Bruxelles, Belgium"))
        val sameBuilding = FasfcSource { data["Rustic 1000"]!!.jsonPrimitive.content }
        assertNull(runBlocking { sameBuilding.lookup("Café Central", "Rue Grétry 3, 1000 Bruxelles, Belgium", 50.85, 4.35) })
        assertNull(ask("Rustic", "Rue Gr\u00e9try 5, 1000 Bruxelles, Belgium"))
        assertNull(ask("Rustic", "Rue Gr\u00e9try 3, 1050 Ixelles, Belgium"))
        assertNull(ask("Rustic", "Rue Gr\u00e9try 3, Brussels, Belgium"))
        assertNull(ask("Rustic", null))
    }

    @Test fun aLocationMissIsFollowedByOneNameRequestWithTheLongestWordAndThePostcode() {
        gets.clear()
        ask("Fish A'Gogo", "Handschoenmarkt 1, 2000 Antwerpen, Belgium")
        assertEquals(2, gets.size)
        assertEquals("https://fhr.favv-afsca.be/en?q=&location=on&latitude=50.850000&longitude=4.350000", gets[0])
        assertEquals("https://fhr.favv-afsca.be/en?q=Fish%202000&location=off", gets[1])
        // a Dutch address across the border has a postcode of four digits and two letters: no request
        assertNull(ask("Beachbar Fish", "Markt 1, 6211 AB Maastricht, Netherlands"))
        assertEquals(2, gets.size)
        assertEquals("Fish", src.queryWord("Fish A'Gogo"))
        assertEquals("Br\u00fcssel", src.queryWord("The Br\u00fcssel Restaurant"))
        assertTrue(src.covers(50.85, 4.35, null))
        assertFalse(src.covers(52.37, 4.90, null))
    }

    @Test fun aRangeOfHouseNumbersHoldsTheNumberBetween() {
        // the agency's own card for the operator at "Rue des Bouchers 14-22" (rated Very good), the place sheet's number is 18
        val card = """<a href="/en/operator/25524315-6230-4211-9c7c-7ed2479f96b8#nav" class="d-flex fhr-clickable-card text-reset text-decoration-none gap-2 fhr-establishment-result"><div class="d-flex flex-column me-auto"><strong>GROUPE LEON VANLANCKER 1893</strong><address class="mb-0">Rue des Bouchers 14-22<br>
                1000 Bruxelles</address></div><div class="fhr-rating-overview d-flex flex-column gap-2"><span class="text-center fhr-rating-title">Result of the inspection</span><div class="d-flex"><strong class="text-uppercase me-2 text-center ">Very good</strong></div></div></a>"""
        val s = FasfcSource { card }
        assertNotNull(runBlocking { s.lookup("Groupe Leon Vanlancker 1893", "Rue des Bouchers 18, 1000 Bruxelles, Belgium", 50.85, 4.35) })
        assertNull(runBlocking { s.lookup("Groupe Leon Vanlancker 1893", "Rue des Bouchers 30, 1000 Bruxelles, Belgium", 50.85, 4.35) })
        assertEquals("Rue des Bouchers 18", s.inRange("Rue des Bouchers 14-22", 18))
    }

    @Test fun anOperatorWithoutARatingShowsNothing() {
        val card = """<a href="/en/operator/337e7492-8129-4981-b7e4-293f763ec442#nav" class="fhr-clickable-card fhr-establishment-result"><div class="d-flex flex-column me-auto"><strong>Rituals Ixelles/Elsene</strong><address class="mb-0">Chauss&#xE9;e d&#x27;Ixelles 56<br>
                1050 Ixelles</address></div></a>"""
        assertEquals(1, src.cards(card).size)
        assertNull(src.cards(card).first().rating)
        assertNull(runBlocking { FasfcSource { card }.lookup("Rituals Ixelles", "Chauss\u00e9e d'Ixelles 56, 1050 Ixelles, Belgium", 50.82, 4.37) })
    }
}
