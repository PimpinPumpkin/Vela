package app.vela.data

import app.vela.core.area.ClimateSource
import app.vela.core.area.ClimateTable
import app.vela.core.area.MonthlyClimate
import app.vela.core.area.WeatherIconKind
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * Review fixes 8 (LRU cap 200, expiry pruning, month + GoogleFree in the cache key) and
 * 9 (CancellationException propagates; the Open-Meteo call is cancellable).
 */
class AreaSheetReviewFixTest {

    private fun davis(i: Int) = Place(
        id = "g:davis:$i", name = "Davis $i", location = LatLng(38.5449, -121.7405),
        areaType = "locality", address = "Sacramento Valley, CA, United States",
        editorialSummary = "Davis is a city in California.",
        descriptionSourceLabel = "Wikipedia",
        descriptionSourceUrl = "https://en.wikipedia.org/wiki/Davis,_California",
        featureId = "0xdavis:$i",
    )

    private fun repo(searches: AtomicInteger, month: Int = 11, free: Boolean = false): AreaSheetRepository {
        val repo = AreaSheetRepository(FakeDataSource(), OkHttpClient())
        repo.currentMonthOverride = { month }
        repo.nowMsOverride = { 1_000_000L }
        repo.googleFreeOverride = { free }
        repo.searchOverride = { query, _ ->
            searches.incrementAndGet()
            if (query == "hotels") {
                listOf(
                    Place(
                        id = "g:hotel", name = "Davis Hotel", location = LatLng(38.54, -121.74),
                        category = "Hotel", rating = 4.2, reviewCount = 300,
                        hotelPriceText = "CA$97", hotelStarClass = "3 stars",
                        hotelCheckIn = "2026-12-06", hotelCheckOut = "2026-12-07",
                    ),
                )
            } else {
                listOf(Place(id = "g:park", name = "Central Park", location = LatLng(38.54, -121.74), rating = 4.6, reviewCount = 500))
            }
        }
        repo.climateOverride = { _, m ->
            ClimateTable(
                rows = (0 until 12).map { offset ->
                    val mm = ((m - 1 + offset) % 12) + 1
                    MonthlyClimate(mm, "M$mm", 20.0, 10.0, popularity = null, icon = WeatherIconKind.SUNNY)
                },
                source = ClimateSource.OPEN_METEO,
            )
        }
        return repo
    }

    @Test fun cacheKeyChangesWithMonth() = runBlocking {
        val searches = AtomicInteger(0)
        val repo = repo(searches, month = 11)
        repo.load(davis(1))
        assertEquals(2, searches.get())
        repo.currentMonthOverride = { 12 }
        repo.load(davis(1))
        assertEquals(4, searches.get()) // a new month refetches
        repo.load(davis(1))
        assertEquals(4, searches.get()) // then it caches again
    }

    @Test fun cacheKeyChangesWithGoogleFree() = runBlocking {
        val searches = AtomicInteger(0)
        val repo = repo(searches, free = false)
        repo.load(davis(2))
        assertEquals(2, searches.get())
        repo.googleFreeOverride = { true }
        val freeData = repo.load(davis(2))
        assertTrue(freeData.hotels.isEmpty()) // free build, not the cached full one
        assertEquals(2, searches.get()) // free path asks no search
        repo.googleFreeOverride = { false }
        repo.load(davis(2))
        assertEquals(2, searches.get()) // the full entry was never evicted by the free load
    }

    @Test fun cacheNeverHoldsMoreThan200Entries() = runBlocking {
        val searches = AtomicInteger(0)
        val repo = repo(searches)
        for (i in 0 until 201) repo.load(davis(i))
        assertTrue("size ${repo.cacheSizeForTests()}", repo.cacheSizeForTests() <= 200)
    }

    @Test fun cancellationIsNeverSwallowed() = runBlocking {
        val repo = AreaSheetRepository(FakeDataSource(), OkHttpClient())
        repo.currentMonthOverride = { 11 }
        repo.nowMsOverride = { 2_000_000L }
        repo.googleFreeOverride = { false }
        repo.searchOverride = { _, _ -> throw CancellationException("down") }
        repo.climateOverride = { _, _ -> null }
        try {
            repo.load(davis(9).copy(editorialSummary = null, descriptionSourceLabel = null, descriptionSourceUrl = null, address = null))
            fail("CancellationException should propagate")
        } catch (e: CancellationException) {
            assertEquals("down", e.message)
        }
    }

    private class FakeDataSource : app.vela.core.data.MapDataSource {
        override suspend fun search(query: String, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, lang: String?): SearchResult =
            SearchResult(query, emptyList())
        override suspend fun placeDetails(id: String): Place = throw UnsupportedOperationException()
        override suspend fun directions(
            origin: LatLng, destination: LatLng, mode: TravelMode, waypoints: List<LatLng>,
            avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, urgent: Boolean,
            departBearingDeg: Double?, budgetMs: Long?, behind: List<LatLng>, turnRound: app.vela.core.data.TurnRoundVerdict?, googleSaid: MutableList<app.vela.core.model.Route>?,
        ): List<Route> = emptyList()
    }
}
