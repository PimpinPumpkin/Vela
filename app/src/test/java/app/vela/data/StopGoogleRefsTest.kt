package app.vela.data

import app.vela.core.data.MapDataSource
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SearchResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The icon-tap listing ref: disk round-trip with a 30-day TTL and a cap, and
 * the one-search resolve (hit cached, miss on wrong/far listings, miss on a
 * throwing source). Davis fixtures only.
 */
class StopGoogleRefsTest {

    @get:Rule val tmp = TemporaryFolder()

    private val davis = LatLng(38.5449, -121.7405)
    private val fid = "0x80859a3d:0x9d0a1b2c3d4e5f60"

    private fun refs() = StopGoogleRefs(File(tmp.root, "refs.json"))

    private fun listing(name: String, at: LatLng = davis, category: String? = "Bus stop", fid: String = this.fid) =
        Place(id = "g:$name", name = name, location = at, category = category, featureId = fid)

    private fun fake(vararg places: Place, fail: Boolean = false) = object : MapDataSource {
        var calls = 0
        var lastSpan: Double? = null
        override suspend fun search(
            query: String,
            near: LatLng?,
            spanMeters: Double?,
            rankFrom: LatLng?,
            lang: String?,
        ): SearchResult {
            calls++
            lastSpan = spanMeters
            if (fail) throw java.io.IOException("down")
            return SearchResult(query, places.toList())
        }

        override suspend fun placeDetails(id: String): Place = places.first()
        override suspend fun directions(
            origin: LatLng,
            destination: LatLng,
            mode: app.vela.core.model.TravelMode,
            waypoints: List<LatLng>,
            avoidTolls: Boolean,
            avoidHighways: Boolean,
            avoidFerries: Boolean,
            urgent: Boolean,
            departBearingDeg: Double?,
            budgetMs: Long?,
            behind: List<LatLng>,
            turnRound: app.vela.core.data.TurnRoundVerdict?, googleSaid: MutableList<app.vela.core.model.Route>?,
        ): List<app.vela.core.model.Route> = emptyList()
    }

    @Test fun `put and get round-trip, blank ids refused`() {
        val r = refs()
        r.put("unitrans-1", fid)
        assertEquals(fid, r.get("unitrans-1"))
        assertEquals(fid, r.get("  unitrans-1 "))
        r.put("  ", fid)
        assertNull(r.get("  "))
        r.put("x", "not-a-fid")
        assertNull(r.get("x"))
    }

    @Test fun `entries expire after 30 days`() {
        val r = refs()
        val day = 24L * 3600L * 1000L
        r.put("old", fid, nowMs = 1_000L)
        assertNull(r.get("old", nowMs = 1_000L + 31 * day))
        assertEquals(fid, r.get("old", nowMs = 1_000L + 29 * day))
    }

    @Test fun `garbage file reads as empty and the cap holds`() {
        File(tmp.root, "refs.json").writeText("not json")
        val r = refs()
        assertNull(r.get("anything"))
        for (i in 0 until app.vela.core.data.transit.StopBoardResolve.REF_MAX_ENTRIES + 20) {
            r.put("stop-$i", "0x1:0x$i")
        }
        assertTrue(r.sizeForTests() <= app.vela.core.data.transit.StopBoardResolve.REF_MAX_ENTRIES)
        assertNull(r.get("stop-0"))
        assertTrue(r.get("stop-${app.vela.core.data.transit.StopBoardResolve.REF_MAX_ENTRIES + 19}") != null)
    }

    @Test fun `resolve finds once then serves the cache with no second search`() = runBlocking {
        val r = refs()
        val ds = fake(listing("Memorial Union"))
        val first = r.resolve(ds, "unitrans-1", "Memorial Union", davis.lat, davis.lng)
        assertEquals(StopRefResult.Found(fid), first)
        assertEquals(1, ds.calls)
        assertEquals(150.0, ds.lastSpan!!, 0.0)
        val second = r.resolve(ds, "unitrans-1", "Memorial Union", davis.lat, davis.lng)
        assertEquals(StopRefResult.Cached(fid), second)
        assertEquals(1, ds.calls)
    }

    @Test fun `resolve misses on wrong kind, far listing and closed stop`() = runBlocking {
        val r = refs()
        val far = LatLng(davis.lat + 500.0 / 111_320.0, davis.lng)
        assertEquals(
            StopRefResult.Miss,
            r.resolve(fake(listing("Memorial Union", category = "Coffee shop")), "a", "Memorial Union", davis.lat, davis.lng),
        )
        assertEquals(
            StopRefResult.Miss,
            r.resolve(fake(listing("Memorial Union", at = far)), "b", "Memorial Union", davis.lat, davis.lng),
        )
        assertEquals(
            StopRefResult.Miss,
            r.resolve(fake(Place(id = "g:x", name = "Memorial Union", location = davis, category = "Bus stop", permanentlyClosed = true, featureId = fid)), "c", "Memorial Union", davis.lat, davis.lng),
        )
        assertNull(r.get("a"))
        assertNull(r.get("b"))
        assertNull(r.get("c"))
    }

    @Test fun `resolve misses when the source throws and caches nothing`() = runBlocking {
        val r = refs()
        val ds = fake(fail = true)
        assertEquals(StopRefResult.Miss, r.resolve(ds, "a", "Memorial Union", davis.lat, davis.lng))
        assertNull(r.get("a"))
    }

    @Test fun `resolve skips listings without a feature id`() = runBlocking {
        val r = refs()
        val noFid = Place(id = "g:x", name = "Memorial Union", location = davis, category = "Bus stop", featureId = null)
        assertEquals(StopRefResult.Miss, r.resolve(fake(noFid), "a", "Memorial Union", davis.lat, davis.lng))
        assertNull(r.get("a"))
    }
}
