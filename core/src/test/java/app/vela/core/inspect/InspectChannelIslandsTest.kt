package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Jersey Eat Safe and the Guernsey Food Hygiene Information Scheme (sp-cifood-1203). The fixtures are trimmed copies of the two documents' shapes: invented business
 * names, real street names and postcode shapes. No network: the fetcher is a function that counts its requests.
 */
class InspectChannelIslandsTest {
    private fun res(name: String) = InspectChannelIslandsTest::class.java.getResourceAsStream("/app/vela/core/inspect/$name")!!.bufferedReader(Charsets.UTF_8).readText()
    private val jersey = res("je_eatsafe_fixture.json")
    private val guernsey = res("gg_fhis_fixture.html")

    private val gets = ArrayList<String>()
    private var now = 1_000_000_000_000L
    private val http = InspectionHttp { url -> gets.add(url); if (url == JerseyEatSafeSource.URL) jersey else if (url == GuernseyFhisSource.URL) guernsey else null }
    private val je = JerseyEatSafeSource(http) { now }
    private val gg = GuernseyFhisSource(http) { now }

    private fun askJe(name: String, addr: String?) = runBlocking { je.lookup(name, addr, 49.19, -2.10) }
    private fun askGg(name: String, addr: String?) = runBlocking { gg.lookup(name, addr, 49.455, -2.54) }

    @Test fun jerseyParsesTheDocument() {
        val rows = je.parse(jersey)
        // eight rows, the one with no readable date is left out
        assertEquals(7, rows.size)
        val h = rows.first { it.name == "Harbour Lantern Kitchen" }
        assertEquals("2025-12-09", h.date)
        assertEquals("JE2 3NJ", h.post)
        assertEquals(4, h.rating)
        assertEquals("14 Mulcaster Street, St. Helier", h.address)
        assertNull(rows.first { it.name == "Grey Gull Cafe" }.post)
        assertNull(rows.first { it.name == "Ocean Pearl Takeaway" }.address)
        // names with a postcode or a numbered street: the rows a place can ever be matched to
        assertEquals(5, je.matchable(rows))
    }

    @Test fun guernseyParsesTheDirectory() {
        val rows = gg.parse(guernsey)
        // awaiting rating (10) and a withheld name are left out
        assertEquals(7, rows.size)
        assertFalse(rows.any { it.name.startsWith("Pending") })
        assertEquals("Fountain Street Pantry", rows.first { it.post == "GY1 1DB" }.name)
        val b = rows.first { it.name == "Braye Harbour Tea Room" }
        assertEquals("2026-05-21", b.date)
        assertEquals("Victoria Street, Alderney", b.address)
        assertNull(rows.first { it.name == "Kitchen Table Cakes" }.address)
        assertEquals(6, gg.matchable(rows))
    }

    @Test fun jerseyLevels() {
        val levels = mapOf(5 to InspectionStatus.PASS, 4 to InspectionStatus.PASS, 3 to InspectionStatus.PASS, 2 to InspectionStatus.CONDITIONAL, 0 to InspectionStatus.FAIL)
        for ((n, s) in levels) assertEquals(s, je.status(n))
        assertNull(je.status(1)) // Jersey has no 1-star tier
        assertNull(je.status(10))
    }

    @Test fun guernseyLevelsAreTheUkLevels() {
        val uk = UkFsaSource(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }))
        for (n in 0..5) {
            val root = kotlinx.serialization.json.Json.parseToJsonElement(
                """{"establishments":[{"BusinessName":"X","RatingDate":"2026-01-01T00:00:00","RatingValue":"$n"}]}""",
            )
            assertEquals("level of $n", uk.parse(root).single().second.status, gg.status(n))
        }
        assertNull(gg.status(10))
    }

    @Test fun jerseyRowsReadLikeTheUkRow() {
        val r = askJe("Harbour Lantern Kitchen", "Mulcaster Street, St Helier, Jersey JE2 3NJ")!!
        assertEquals("Food hygiene rating 4", r.headline)
        assertEquals("4", r.grade)
        assertEquals("4", r.statusText)
        assertEquals(InspectionStatus.PASS, r.status)
        assertEquals("2025-12-09", r.lastDate)
        assertEquals(listOf(InspectionEntry("2025-12-09", "Food hygiene rating 4", InspectionStatus.PASS, null)), r.history)
        assertEquals("Government of Jersey, Eat Safe", r.authority)
        assertEquals(JerseyEatSafeSource.URL, r.sourceUrl)
        assertEquals("RESULT", r.kind)
        assertEquals(InspectionStatus.CONDITIONAL, askJe("Crocquet Fryer", "4 La Rue du Crocquet, St Brelade, JE3 8AA")!!.status)
        assertEquals(InspectionStatus.FAIL, askJe("Grey Gull Cafe", "21 Colomberie, St Helier, Jersey")!!.status)
        assertEquals("Food hygiene rating 0", askJe("Grey Gull Cafe", "21 Colomberie, St Helier, Jersey")!!.headline)
    }

    @Test fun jerseyMatchesByPostcodeByStreetAndByRange() {
        // name and postcode, the map gives no house number
        assertNotNull(askJe("Quay Street Noodle Co", "Gloucester Street, St Helier, Jersey JE2 3QR"))
        // name, house number and street, no postcode on either side (the postcode spaced or not)
        assertNotNull(askJe("Harbour Lantern Kitchen", "14 Mulcaster St, St Helier, Jersey"))
        assertNotNull(askJe("Harbour Lantern Kitchen", "14 Mulcaster St, St Helier, Jersey JE23NJ"))
        // the list holds 48-60 Bath Street: number 50 is inside it
        assertNotNull(askJe("Seaview Bakehouse", "50 Bath St, St Helier, Jersey JE2 4SU"))
        assertNotNull(askJe("Seaview Bakehouse", "50 Bath St, St Helier, Jersey"))
        assertNull(askJe("Seaview Bakehouse", "70 Bath St, St Helier, Jersey"))
    }

    @Test fun jerseyNeverMatchesOnAnythingWeaker() {
        // another business at the same address, and at the same postcode
        assertNull(askJe("Blue Anchor Pizzeria", "14 Mulcaster St, St Helier, Jersey JE2 3NJ"))
        assertNull(askJe("Blue Anchor Pizzeria", "Mulcaster Street, St Helier, Jersey JE2 3NJ"))
        // the name alone, with and without a useless address
        assertNull(askJe("Ocean Pearl Takeaway", "St Helier, Jersey"))
        assertNull(askJe("Ocean Pearl Takeaway", "5 Bath Street, St Helier, Jersey JE2 4SU"))
        assertNull(askJe("The Copper Whistle", "Havre des Pas, St Helier, Jersey"))
        assertNull(askJe("Harbour Lantern Kitchen", null))
        // the same name at another postcode, and at another house number of the same postcode
        assertNull(askJe("Harbour Lantern Kitchen", "Mulcaster Street, St Helier, Jersey JE2 4SU"))
        assertNull(askJe("Harbour Lantern Kitchen", "16 Mulcaster St, St Helier, Jersey JE2 3NJ"))
        // a row with no readable date shows nothing
        assertNull(askJe("Old Market Pantry", "3 Beresford Street, St Helier, Jersey JE2 4WN"))
    }

    @Test fun guernseyMatchesAndMapsTheUkLevels() {
        val p = askGg("Pollet Fish Kitchen", "12 The Pollet, St Peter Port, Guernsey GY1 1WF")!!
        assertEquals("Food hygiene rating 5", p.headline)
        assertEquals(InspectionStatus.PASS, p.status)
        assertEquals("Government of Guernsey, Food Hygiene Information Scheme", p.authority)
        assertEquals("https://www.gov.gg/fhis", p.sourceUrl)
        assertEquals("2026-03-02", p.lastDate)
        assertEquals(InspectionStatus.CONDITIONAL, askGg("Fountain Street Pantry", "Fountain Street, St Peter Port, Guernsey GY1 1DB")!!.status)
        // the listed premises has no postcode: the house number and street carry it, whether or not the map adds a postcode
        assertEquals(InspectionStatus.CONDITIONAL, askGg("Mill Street Grill", "9 Mill St, St Peter Port, Guernsey")!!.status)
        assertEquals(InspectionStatus.CONDITIONAL, askGg("Mill Street Grill", "9 Mill St, St Peter Port, Guernsey GY1 1AA")!!.status)
        assertEquals(InspectionStatus.FAIL, askGg("Cornet Chippy", "Cornet Street, St Peter Port, Guernsey GY1 1LF")!!.status)
        assertEquals("Food hygiene rating 1", askGg("Cornet Chippy", "Cornet Street, St Peter Port, Guernsey GY1 1LF")!!.headline)
        assertEquals("Food hygiene rating 0", askGg("Tower Hill Wine Bar", "8 Tower Hill, St Peter Port, Guernsey GY1 1DF")!!.headline)
        // Alderney is in the directory
        assertEquals(InspectionStatus.PASS, askGg("Braye Harbour Tea Room", "Victoria Street, Alderney GY9 3TA")!!.status)
    }

    @Test fun guernseyNeverMatchesOnAnythingWeaker() {
        // awaiting a rating (10), a withheld name, a home business with no address, another business at a listed address, a name alone
        assertNull(askGg("Pending Plate Cafe", "22 Smith Street, St Peter Port, Guernsey GY1 2JQ"))
        assertNull(askGg("Kitchen Table Cakes", "1 High Street, St Peter Port, Guernsey GY1 1AA"))
        assertNull(askGg("Kitchen Table Cakes", "St Peter Port, Guernsey"))
        assertNull(askGg("Hillside Bistro", "12 The Pollet, St Peter Port, Guernsey GY1 1WF"))
        assertNull(askGg("Pollet Fish Kitchen", "Guernsey"))
        assertNull(askGg("Pollet Fish Kitchen", "14 The Pollet, St Peter Port, Guernsey GY1 1WF"))
        assertNull(askGg("Pollet Fish Kitchen", "The Pollet, St Peter Port, Guernsey GY1 2JQ"))
    }

    @Test fun oneRequestPerWeekAndNoneWithoutAnAnchor() {
        gets.clear()
        assertNull(askJe("Harbour Lantern Kitchen", "St Helier, Jersey")) // no postcode, no house number: nothing is fetched
        assertTrue(gets.isEmpty())
        assertNotNull(askJe("Harbour Lantern Kitchen", "Mulcaster Street, St Helier JE2 3NJ"))
        assertNotNull(askJe("Quay Street Noodle Co", "Gloucester Street, St Helier JE2 3QR"))
        assertEquals(listOf(JerseyEatSafeSource.URL), gets)
        now += 6L * 24 * 3600 * 1000
        askJe("Quay Street Noodle Co", "Gloucester Street, St Helier JE2 3QR")
        assertEquals(1, gets.size)
        now += 2L * 24 * 3600 * 1000
        askJe("Quay Street Noodle Co", "Gloucester Street, St Helier JE2 3QR")
        assertEquals(2, gets.size)
        askGg("Pollet Fish Kitchen", "12 The Pollet, St Peter Port, Guernsey GY1 1WF")
        askGg("Pollet Fish Kitchen", "12 The Pollet, St Peter Port, Guernsey GY1 1WF")
        assertEquals(listOf(JerseyEatSafeSource.URL, JerseyEatSafeSource.URL, GuernseyFhisSource.URL), gets)
    }

    @Test fun aFailureIsAnErrorAndANotFoundIsAMiss() {
        val broken = JerseyEatSafeSource({ throw InspectionFetchException("http 503") }) { now }
        try { runBlocking { broken.lookup("Quay Street Noodle Co", "Gloucester Street, St Helier JE2 3QR", 49.19, -2.1) }; throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
        assertNull(runBlocking { JerseyEatSafeSource({ null }) { now }.lookup("Quay Street Noodle Co", "Gloucester Street, St Helier JE2 3QR", 49.19, -2.1) })
        val junk = GuernseyFhisSource({ "<html>maintenance</html>" }) { now }
        try { runBlocking { junk.lookup("Pollet Fish Kitchen", "12 The Pollet, St Peter Port GY1 1WF", 49.45, -2.53) }; throw AssertionError("expected a failure") } catch (e: InspectionFetchException) { /* not cached */ }
    }

    @Test fun theCatalogAsksTheRightIslandOnly() {
        val cache = InspectionCache(null) { now }
        val all = FoodInspections(channelIslandSources(http), cache)
        val r = runBlocking { all.lookup("Harbour Lantern Kitchen", "Mulcaster Street, St Helier, Jersey JE2 3NJ", 49.185, -2.105) }!!
        assertEquals("je-eatsafe", r.sourceId)
        assertEquals(listOf(JerseyEatSafeSource.URL), gets.takeLast(1))
        val g = runBlocking { all.lookup("Braye Harbour Tea Room", "Victoria Street, Alderney GY9 3TA", 49.715, -2.20) }!!
        assertEquals("gg-fhis", g.sourceId)
        assertEquals(listOf(GuernseyFhisSource.URL), gets.takeLast(1))
    }

    @Test fun coverage() {
        val places = mapOf(
            "St Helier" to (49.185 to -2.105), "Gorey" to (49.200 to -2.025), "St Brelade" to (49.180 to -2.185), "Corbiere" to (49.178 to -2.255),
            "St Peter Port" to (49.455 to -2.536), "Herm" to (49.470 to -2.450), "Sark" to (49.433 to -2.357), "Alderney" to (49.715 to -2.200),
            "Saint-Malo" to (48.649 to -2.026), "Granville" to (48.838 to -1.597), "Cherbourg" to (49.634 to -1.622), "Carteret" to (49.375 to -1.795),
            "Portsmouth" to (50.800 to -1.090), "Weymouth" to (50.614 to -2.457), "Paris" to (48.857 to 2.352),
        )
        for ((n, p) in places) {
            val inJersey = je.covers(p.first, p.second, null)
            val inGuernsey = gg.covers(p.first, p.second, null)
            when (n) {
                "St Helier", "Gorey", "St Brelade", "Corbiere" -> { assertTrue(n, inJersey); assertFalse(n, inGuernsey) }
                "St Peter Port", "Herm", "Sark", "Alderney" -> { assertTrue(n, inGuernsey); assertFalse(n, inJersey) }
                else -> { assertFalse(n, inJersey); assertFalse(n, inGuernsey) }
            }
        }
    }

    @Test fun theFetcherThatReadsBeyondTheUsualCapIsTheCappedOkOne() {
        assertTrue(OkInspectionHttp() is InspectionLargeGet)
        assertTrue(IslandListSource.CAP in 900_000L..1_100_000L)
        assertEquals(7L * 24 * 3600 * 1000, IslandListSource.TTL_MS)
    }

    @Test fun postcodesAreNormalizedAndStrippedBeforeTheStreetIsRead() {
        assertEquals("JE2 3NJ", IslandListSource.postcode("14 Mulcaster St, Jersey je23nj"))
        assertEquals("GY1 1WF", IslandListSource.postcode("Guernsey GY1 1WF"))
        assertNull(IslandListSource.postcode("Portsmouth PO1 2AB"))
        assertEquals("14 Mulcaster St, St Helier", IslandListSource.stripPostcode("14 Mulcaster St, St Helier, JE2 3NJ"))
    }
}
