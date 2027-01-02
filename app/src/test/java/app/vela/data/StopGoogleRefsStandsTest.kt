package app.vela.data

import app.vela.core.data.MapDataSource
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SearchResult
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A bus stop Google splits into lettered stands: the resolve asks "<name> bus stop",
 * keeps the stands (nearest first) and caches all of them; a cache entry written before
 * the stand fix (no version) is ignored so a cached group listing does not linger.
 */
class StopGoogleRefsStandsTest {

    @get:Rule val tmp = TemporaryFolder()

    private val davis = LatLng(38.5449, -121.7405)
    private fun off(northM: Double) = LatLng(davis.lat + northM / 111_320.0, davis.lng)

    private fun refs() = StopGoogleRefs(File(tmp.root, "refs.json"))

    private val group = Place(id = "g", name = "Memorial Union Terminal", location = off(28.0), category = "Bus stop", featureId = "0x1:0x10")
    private val standA = Place(id = "a", name = "Memorial Union Terminal (Stop A)", location = off(12.0), category = "Bus station", featureId = "0x1:0xa")
    private val standB = Place(id = "b", name = "Memorial Union Terminal (Stop B)", location = off(2.0), category = "Bus station", featureId = "0x1:0xb")

    private class Fake(val answer: (String) -> List<Place>) : MapDataSource {
        val queries = ArrayList<String>()
        override suspend fun search(query: String, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, lang: String?): SearchResult {
            queries.add(query)
            return SearchResult(query, answer(query))
        }
        override suspend fun placeDetails(id: String): Place = throw UnsupportedOperationException()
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

    @Test fun `bus stop resolves to its stands and caches them all`() = runBlocking {
        val ds = Fake { q -> if (q.endsWith("bus stop")) listOf(group, standA, standB) else listOf(group) }
        val r = refs()
        val found = r.resolve(ds, "s1#bus", "Memorial Union Terminal", davis.lat, davis.lng, busStop = true)
        assertEquals(StopRefResult.Found("0x1:0xb", listOf("0x1:0xa")), found)
        assertEquals(listOf("Memorial Union Terminal bus stop"), ds.queries)
        // A fresh instance reads the stands back from disk, no new search.
        val again = refs().resolve(ds, "s1#bus", "Memorial Union Terminal", davis.lat, davis.lng, busStop = true)
        assertEquals(StopRefResult.Cached("0x1:0xb", listOf("0x1:0xa")), again)
        assertEquals(1, ds.queries.size)
    }

    @Test fun `a miss on the bus stop search falls back to the bare name`() = runBlocking {
        val ds = Fake { q -> if (q.endsWith("bus stop")) emptyList() else listOf(group) }
        val found = refs().resolve(ds, "s2#bus", "Memorial Union Terminal", davis.lat, davis.lng, busStop = true)
        assertEquals(StopRefResult.Found("0x1:0x10"), found)
        assertEquals(listOf("Memorial Union Terminal bus stop", "Memorial Union Terminal"), ds.queries)
    }

    @Test fun `entries from before the stand fix are ignored`() {
        val now = System.currentTimeMillis()
        File(tmp.root, "refs.json").writeText("""[{"id":"s3#bus","fid":"0x1:0x10","at":$now}]""")
        assertNull(refs().get("s3#bus"))
        refs().put("s3#bus", "0x1:0xb", more = listOf("0x1:0xa"))
        assertEquals(listOf("0x1:0xb", "0x1:0xa"), refs().getAll("s3#bus"))
    }
}
