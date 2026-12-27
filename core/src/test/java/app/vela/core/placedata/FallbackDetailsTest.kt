package app.vela.core.placedata

import app.vela.core.model.Place
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackDetailsTest {
    /** Answers each source from a fixture (null = no answer, "slow" = never in time, "boom" = throws). */
    private class Fake(val apple: String?, val bing: String?, val appleMode: String = "ok", val bingMode: String = "ok") : PlaceHttp {
        override suspend fun fetch(req: PlaceRequest): String? {
            val (fixture, mode) = if (req.url.contains("apple.com")) apple to appleMode else bing to bingMode
            if (mode == "slow") delay(10_000)
            if (mode == "boom") error("network down")
            return fixture?.let { Fixtures.text(it) }
        }
    }

    private fun run(place: Place, http: PlaceHttp, timeoutMs: Long = 1500) = runBlocking { fetchFallbackDetails(place, http, timeoutMs) }

    @Test fun `a store merges Apple hours and photos with the Bing status line and description`() {
        val d = run(Fixtures.coop, Fake("apple_coop.json", "bing_coop.html"))
        assertEquals(setOf(PlaceDataSource.APPLE, PlaceDataSource.BING), d.confidence.keys)
        assertEquals(PlaceDataSource.APPLE, d.hours!!.source)
        assertEquals("Monday: 7 AM–10 PM", d.hours!!.value[0])
        assertEquals(PlaceDataSource.APPLE, d.phone!!.source)
        assertEquals(PlaceDataSource.APPLE, d.photoUrls!!.source)
        assertEquals(PlaceDataSource.BING, d.statusText!!.source)
        assertEquals(PlaceDataSource.BING, d.description!!.source)
        assertEquals(PlaceDataSource.APPLE, d.rating!!.source)
        assertNull(d.permanentlyClosedBy)
        val pd = d.toPlaceDetails()
        assertEquals(4.1, pd.rating!!, 0.0)
        assertEquals(305, pd.reviewCount)
        assertEquals(7, pd.hours.size)
    }

    @Test fun `photos come from Bing only when Apple has none and hours fall back to Bing`() {
        val apple = AppleMapsPlaces.parse(Fixtures.text("apple_coop.json")).first().copy(photoUrls = emptyList(), hours = emptyList(), reviews = emptyList())
        val bing = BingPlaceCard.parse(Fixtures.text("bing_coop.html")).single()
        val d = FallbackMerge.merge(Accepted(apple, 0.9), Accepted(bing, 0.95))
        assertEquals(PlaceDataSource.BING, d.photoUrls!!.source)
        assertEquals(6, d.photoUrls!!.value.size)
        assertEquals(PlaceDataSource.BING, d.hours!!.source)
        assertEquals(PlaceDataSource.BING, d.reviews!!.source)
        assertEquals(PlaceDataSource.APPLE, d.address!!.source)
    }

    @Test fun `a star rating beats Apple's own score and either source can flag a closure`() {
        val apple = AppleMapsPlaces.parse(Fixtures.text("apple_ucdmc.json")).first()
        val bing = BingPlaceCard.parse(Fixtures.text("bing_ucdmc.html")).first().copy(rating = RatingInfo(3.1, 834, "Google", true), permanentlyClosed = true)
        val d = FallbackMerge.merge(Accepted(apple, 0.9), Accepted(bing, 0.9))
        assertEquals(PlaceDataSource.BING, d.rating!!.source)
        assertEquals(PlaceDataSource.BING, d.permanentlyClosedBy)
        assertNull(d.temporarilyClosedBy)
    }

    @Test fun `a hospital gets the emergency room row from Apple and 24 hour hours`() {
        val d = run(Fixtures.ucdmc, Fake("apple_ucdmc.json", "bing_ucdmc.html"))
        assertEquals("Emergency Room", d.relatedHours!!.value.single().label)
        assertEquals(PlaceDataSource.APPLE, d.relatedHours!!.source)
        assertEquals(PlaceDataSource.APPLE, d.hours!!.source)
        // Apple's 0..100 score is not stars: kept as the rating, not mapped into PlaceDetails.
        assertFalse(d.rating!!.value.isStars)
        assertNull(d.toPlaceDetails().rating)
    }

    @Test fun `the closed coffee shop gets nothing because both sources return another branch`() {
        val d = run(Fixtures.peets, Fake("apple_peets.json", "bing_peets_list.html"))
        assertTrue(d.isEmpty)
        assertNull(d.hours)
        assertNull(d.rating)
    }

    @Test fun `the station is matched by Apple's shortened record and Bing's bike lot is refused`() {
        val d = run(Fixtures.amtrak, Fake("apple_amtrak.json", "bing_amtrak.html"))
        assertEquals(setOf(PlaceDataSource.APPLE), d.confidence.keys)
        assertEquals(PlaceDataSource.APPLE, d.rating!!.source)
        assertNull(d.hours)
        assertNull(d.statusText)
    }

    @Test fun `a closed restaurant is flagged by both sources and credited to Apple`() {
        val d = run(Fixtures.redrum, Fake("apple_redrum.json", "bing_redrum.html"))
        assertEquals(PlaceDataSource.APPLE, d.permanentlyClosedBy)
        assertEquals(2, d.confidence.size)
        assertNull(d.hours)
    }

    @Test fun `a source that misses the timeout is skipped and the other still answers`() {
        val t0 = System.nanoTime()
        val d = run(Fixtures.coop, Fake("apple_coop.json", "bing_coop.html", bingMode = "slow"), timeoutMs = 200)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(setOf(PlaceDataSource.APPLE), d.confidence.keys)
        assertTrue("took ${ms} ms", ms < 3000)
        assertNull(d.description)
    }

    @Test fun `the two sources run in parallel`() {
        val slowBoth = object : PlaceHttp {
            override suspend fun fetch(req: PlaceRequest): String? { delay(400); return null }
        }
        val t0 = System.nanoTime()
        assertTrue(run(Fixtures.coop, slowBoth).isEmpty)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 750)
    }

    @Test fun `a thrown error or a missing answer in one source does not lose the other`() {
        val d = run(Fixtures.coop, Fake("apple_coop.json", null, bingMode = "boom"))
        assertEquals(setOf(PlaceDataSource.APPLE), d.confidence.keys)
        val e = run(Fixtures.coop, Fake(null, "bing_coop.html"))
        assertEquals(setOf(PlaceDataSource.BING), e.confidence.keys)
        assertEquals(PlaceDataSource.BING, e.hours!!.source)
    }

    @Test fun `the Bing query is the name plus the street without zip and country`() {
        assertEquals("Davis Food Co-op 620 G St, Davis, CA", bingQuery(Fixtures.coop))
        assertEquals("Davis Amtrak Station", bingQuery(Fixtures.amtrak))
        assertEquals("Shell 1 Main St", bingQuery(Place("x", "Shell", Fixtures.coop.location, address = "1 Main St, USA")))
    }

    @Test fun `a five digit house number stays in the Bing query and only the zip goes`() {
        val at = Fixtures.coop.location
        assertEquals("Shell 12345 Sunset Blvd, Los Angeles, CA", bingQuery(Place("x", "Shell", at, address = "12345 Sunset Blvd, Los Angeles, CA 90049, USA")))
        assertEquals("Shell 102450 Main St, Bengaluru 560001", bingQuery(Place("x", "Shell", at, address = "102450 Main St, Bengaluru 560001")))
    }
}
