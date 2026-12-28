package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A place is never answered at country level while a built finer source covers it. The profile boxes are coarse, so
 * routing names the country, hands over to the next matching profile when a source has no answer, and ends at the bundled region tables.
 */
class SafetyRoutingTest {
    private val barcelona = LatLng(41.3874, 2.1686)
    private val milan = LatLng(45.4642, 9.19)
    private val brussels = LatLng(50.8503, 4.3517)
    private val glasgow = LatLng(55.8642, -4.2518)
    private val edinburgh = LatLng(55.9533, -3.1883)
    private val paris = LatLng(48.8566, 2.3522)
    private val amsterdam = LatLng(52.3676, 4.9041)
    private val madrid = LatLng(40.4168, -3.7038)
    private val rome = LatLng(41.9, 12.5)
    private val berlin = LatLng(52.52, 13.405)
    private val munich = LatLng(48.137, 11.575)
    private val vienna = LatLng(48.2082, 16.3738)
    private val lisbon = LatLng(38.7223, -9.1393)
    private val davis = LatLng(38.5449, -121.7405)
    private val ruralYolo = LatLng(38.70, -121.95)
    private val esmeraldaCounty = LatLng(37.779, -117.632)

    private class Http : SafetyHttp {
        override suspend fun get(url: String, headers: Map<String, String>, body: String?): SafetyReply? = null
    }

    /** A network source stand-in: answers one municipality-level row wherever it is asked (the real one needs the network). */
    private class Stub(override val id: String, val area: String) : SafetySource {
        override val attribution = "stub"
        override suspend fun load(req: SafetyRequest): SafetyData = AreaData(
            id, area, AreaUnit.MUNICIPALITY, mapOf(SafetyCategory.ROBBERY to 10), 100_000,
            mapOf(SafetyCategory.ROBBERY to 0.1), "the national rate", "2024",
        )
    }

    private fun repo(): SafetyRepository {
        val sources = SafetySources.default(SafetyFetcher(Http())) + listOf(Stub("fr-ssmsi", "Paris"), Stub("nl-cbs", "Amsterdam")).associateBy { it.id }
        return SafetyRepository(sources, world = SafetyWorldSource())
    }

    private fun answer(p: LatLng): SafetyAssessment = runBlocking { repo().assess(p) } ?: error("no answer at $p")

    private fun ids(p: LatLng) = SafetyProfiles.matching(p).map { it.sourceId }

    @Test fun `the first profile of a city that shares a coarse box is the one of its own country`() {
        assertEquals("fr-ssmsi", ids(paris).first())
        assertEquals("nl-cbs", ids(amsterdam).first())
        for (p in listOf(barcelona, madrid, milan, rome, vienna)) { // Brussels left this list: Belgium answers from its commune table; Vienna pins the region path
            assertEquals(ids(p).toString(), "eurostat-region", ids(p).first())
        }
        assertFalse("fr-ssmsi" in ids(barcelona))
        assertFalse("fr-ssmsi" in ids(milan))
        assertFalse("nl-cbs" in ids(brussels))
        assertEquals("eu-es", SafetyProfiles.at(barcelona)?.id)
        assertEquals("eu-it", SafetyProfiles.at(milan)?.id)
        // the eu-be profile assertion for Brussels left with its move to the Belgian commune table; eu-es and eu-it above still pin the region profiles
    }

    @Test fun `the address country outranks a coarse box`() {
        // An address that names Spain takes a French-box point to Spain's profiles; the position alone is not consulted for the gate then.
        assertFalse("fr-ssmsi" in SafetyProfiles.matching(barcelona, "ES").map { it.sourceId })
        assertTrue("fr-ssmsi" in SafetyProfiles.matching(paris, "FR").map { it.sourceId })
    }

    @Test fun `barcelona and madrid answer from the Spanish municipal table`() {
        for (p in listOf(barcelona, madrid)) {
            val a = answer(p)
            assertEquals("es-municipality", a.sourceId)
            assertTrue(a.tier != SafetyTier.COUNTRY)
        }
    }

    @Test fun `a place with no city row answers from the region table, never the country row`() {
        // Munich left this list: Germany now has its own district table, so the path is pinned by Milan, whose row under this source is its own municipality of the Italian table (the test below).
        for (p in listOf(milan)) {
            val a = answer(p)
            assertEquals("eurostat-region", a.sourceId)
            assertTrue(a.tier != SafetyTier.COUNTRY)
        }
    }

    @Test fun `a city row is finer than a region row and answers first`() {
        // Berlin and Lisbon left this list: Germany and Portugal now answer from their own district and municipality tables, which are finer than a city row.
        for (p in listOf(vienna)) { // Brussels and Rome left this list: Belgium answers from its commune table, Rome from the Italian one (the test below)
            val a = answer(p)
            assertEquals(p.toString(), "world-city", a.sourceId)
            assertEquals("city level", a.tierLabel)
        }
    }

    @Test fun `rome and milan answer from the Italian table, ahead of a city row or the region`() {
        for ((p, name) in listOf(rome to "Rome", milan to "Milan")) {
            val a = answer(p)
            assertEquals(name, "eurostat-region", a.sourceId)
            assertEquals(name, "municipality level", a.tierLabel)
            assertEquals(name, a.areaName)
            assertEquals(name, "2025", a.periodLabel)
            assertTrue(name, (a.counts[SafetyCategory.THEFT_PERSON] ?: 0) > 10_000)
        }
    }

    @Test fun `germany and portugal answer from their own district and municipality tables, ahead of a city row or the region`() {
        // Added with the Europe municipal round: the finest bundled level wins over both the Eurostat region and the bundled city row.
        for (p in listOf(berlin, munich)) {
            val a = answer(p)
            assertEquals(p.toString(), "de-kreis", a.sourceId)
            assertEquals("district level", a.tierLabel)
        }
        val l = answer(lisbon)
        assertEquals("pt-concelho", l.sourceId)
        assertEquals("municipality level", l.tierLabel)
    }

    @Test fun `paris and amsterdam keep their own country source`() {
        assertEquals("fr-ssmsi", answer(paris).sourceId)
        assertEquals("nl-cbs", answer(amsterdam).sourceId)
    }

    @Test fun `a source with no answer hands over to the next matching profile`() {
        // The French source has nothing here: the next profile holding the cell answers, not the country row.
        val quiet = object : SafetySource {
            override val id = "fr-ssmsi"
            override val attribution = "stub"
            override suspend fun load(req: SafetyRequest): SafetyData? = null
        }
        val sources = SafetySources.default(SafetyFetcher(Http())) + (quiet.id to quiet)
        // A cell inside France's boxes with no placeIso and an unknown country outline would keep the profile; the stub proves the hand-over on a known point.
        val a = runBlocking { SafetyRepository(sources, world = SafetyWorldSource()).assess(paris) }
        assertNotNull(a)
        assertTrue(a!!.sourceId, a.sourceId != "fr-ssmsi")
    }

    @Test fun `the United States fallback labels each level as what it is`() {
        val city = answer(davis)
        assertEquals("world-city", city.sourceId)
        assertEquals("city level", city.tierLabel)
        val county = answer(ruralYolo)
        assertEquals("world-city", county.sourceId)
        assertEquals("county level", county.tierLabel)
        val state = answer(esmeraldaCounty)
        assertEquals("world-city", state.sourceId)
        assertEquals("state level", state.tierLabel)
    }
}
