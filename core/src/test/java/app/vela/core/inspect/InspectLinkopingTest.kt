package app.vela.core.inspect

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Linkoping Municipality food control (se-linkoping): SWEREF 99 15 00 projection, Swedish-to-English verdict mapping,
 * 7-day list caching, optional detail history merge and strict name+location matching. No network.
 */
class InspectLinkopingTest {
    private val listJson = """
        {"items":[
          {"anlaggningsId":"id-1","objektsnamn":"Harbor Bistro","adress":"Nya Tanneforsvagen 66","helhetsbedomning av tillsynen":"Utan Avvikelse","tillsynsDatumTid":"2026-11-27T00:00:00","geoPositionNorr":6476564.132,"geoPositionOst":187626.304},
          {"anlaggningsId":"id-2","objektsnamn":"Cedar Kitchen","adress":"Platensgatan 6A","helhetsbedomning av tillsynen":"Avvikelse","tillsynsDatumTid":"2026-11-12T00:00:00","geoPositionNorr":6477340.923,"geoPositionOst":186265.704},
          {"anlaggningsId":"id-3","objektsnamn":"North Bakery","adress":"Storgatan 14","helhetsbedomning av tillsynen":"Åtgärdad","tillsynsDatumTid":"2026-10-05T00:00:00","geoPositionNorr":6477100.0,"geoPositionOst":186500.0},
          {"anlaggningsId":"id-4","objektsnamn":"Pine Grill","adress":"Kungsgatan 9","helhetsbedomning av tillsynen":"Kvarstår","tillsynsDatumTid":"2026-09-18T00:00:00","geoPositionNorr":6477200.0,"geoPositionOst":186600.0},
          {"anlaggningsId":"id-5","objektsnamn":"Uninspected Cafe","adress":"Storgatan 20","helhetsbedomning av tillsynen":null,"tillsynsDatumTid":null,"geoPositionNorr":6477110.0,"geoPositionOst":186510.0}
        ],"totalCount":5}
    """.trimIndent()

    private val detailJson = """
        {"anlaggningsId":"id-1","objektsnamn":"Harbor Bistro","tillsyner":[
          {"tillsynsDatumTid":"2026-11-27T00:00:00","helhetsbedomning av tillsynen":"Utan Avvikelse"},
          {"tillsynsDatumTid":"2026-03-14T00:00:00","helhetsbedomning av tillsynen":"Avvikelse"}
        ]}
    """.trimIndent()

    @Test fun sweref991500ProjectsToLinkopingWgs84() {
        val (lat, lng) = LinkopingFoodSource.sweref991500ToWgs84(6476564.132, 187626.304)
        assertTrue("lat=$lat", abs(lat - 58.40493) < 0.001)
        assertTrue("lng=$lng", abs(lng - 15.64359) < 0.001)
    }

    @Test fun allPublishedVerdictsMapToEnglishOnly() {
        assertEquals(InspectionStatus.PASS to "No issues found", LinkopingFoodSource.verdictOf("Utan Avvikelse"))
        assertEquals(InspectionStatus.PASS to "Issues resolved", LinkopingFoodSource.verdictOf("Åtgärdad"))
        assertEquals(InspectionStatus.PASS to "Acceptable", LinkopingFoodSource.verdictOf("Godtagbar"))
        assertEquals(InspectionStatus.CONDITIONAL to "Issues found", LinkopingFoodSource.verdictOf("Avvikelse"))
        assertEquals(InspectionStatus.FAIL to "Unresolved issues", LinkopingFoodSource.verdictOf("Kvarstår"))
        assertEquals(InspectionStatus.FAIL to "Not acceptable", LinkopingFoodSource.verdictOf("Ej godtagbar"))
        assertNull(LinkopingFoodSource.verdictOf("Unknown"))
    }

    @Test fun lookupMatchesByAddressOrCoordsMergesDetailAndCachesList() {
        val calls = ArrayList<String>()
        val http = object : InspectionHttp, InspectionLargeGet {
            override suspend fun get(url: String): String? {
                calls.add(url)
                return when {
                    url == LinkopingFoodSource.LIST_URL -> listJson
                    url.endsWith("/id-1") -> detailJson
                    else -> null
                }
            }
            override suspend fun getLarge(url: String, maxBytes: Long): String? = get(url)
        }
        val src = LinkopingFoodSource(http) { 1_000_000L }

        val r1 = runBlocking { src.lookup("Harbor Bistro", "Nya Tanneforsvagen 66, 582 42 Linkoping, Sweden", 58.40493, 15.64359) }!!
        assertEquals(InspectionStatus.PASS, r1.status)
        assertEquals("No issues found", r1.headline)
        assertEquals("2026-11-27", r1.lastDate)
        assertEquals(2, r1.history.size)
        assertEquals("2026-03-14", r1.history[1].date)
        assertEquals(InspectionStatus.CONDITIONAL, r1.history[1].status)
        assertEquals("Linkoping Municipality, Food Control", r1.authority)
        assertFalse((listOf(r1.headline, r1.authority) + r1.history.map { it.result }).any { s -> s.any { it in "\u00e5\u00e4\u00f6\u00c5\u00c4\u00d6" } })

        // Second lookup reuses the cached list (no second LIST_URL GET) and gracefully works when detail returns null
        val r2 = runBlocking { src.lookup("Cedar Kitchen", "Platensgatan 6A, 582 20 Linkoping", 58.41202, 15.62044) }!!
        assertEquals(InspectionStatus.CONDITIONAL, r2.status)
        assertEquals("Issues found", r2.headline)
        assertEquals(1, r2.history.size)
        assertEquals(1, calls.count { it == LinkopingFoodSource.LIST_URL })

        // Resolved (PASS) and unresolved (FAIL)
        val r3 = runBlocking { src.lookup("North Bakery", "Storgatan 14, Linkoping", 58.41, 15.62) }!!
        assertEquals(InspectionStatus.PASS, r3.status)
        assertEquals("Issues resolved", r3.headline)
        val r4 = runBlocking { src.lookup("Pine Grill", "Kungsgatan 9, Linkoping", 58.41, 15.62) }!!
        assertEquals(InspectionStatus.FAIL, r4.status)
        assertEquals("Unresolved issues", r4.headline)

        // Uninspected premises and unrelated neighbor show nothing
        assertNull(runBlocking { src.lookup("Uninspected Cafe", "Storgatan 20, Linkoping", 58.41, 15.62) })
        assertNull(runBlocking { src.lookup("Other Place", "Nya Tanneforsvagen 66, Linkoping", 58.40493, 15.64359) })
    }

    @Test fun coverageBoxAndCatalogRegistration() {
        val src = LinkopingFoodSource(InspectionHttp { null })
        assertTrue(src.covers(58.4108, 15.6214, null)) // Linkoping center
        assertFalse(src.covers(58.5877, 16.1924, null)) // Norrkoping
        assertFalse(src.covers(59.3293, 18.0686, null)) // Stockholm
        val ids = FoodInspections.all(app.vela.core.safety.SafetyFetcher(app.vela.core.safety.SafetyHttp { _, _, _ -> null }), OkInspectionHttp()).map { it.id }
        assertTrue("se-linkoping" in ids)
    }
}
