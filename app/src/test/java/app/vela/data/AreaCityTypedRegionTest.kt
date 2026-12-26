package app.vela.data

import app.vela.core.area.AreaKind
import app.vela.core.data.MapDataSource
import app.vela.core.model.Route
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.area.TravelSeasons
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A big city Google types as a region (Tokyo, Seoul) keeps "Where to stay" when its own travel page resolved; a plain region never has it. */
class AreaCityTypedRegionTest {
    private val tokyo = Place(
        id = "g:tokyo", name = "Tokyo", location = LatLng(35.6762, 139.6503),
        areaType = "administrative_area_level_1", address = "Japan", featureId = "0xtokyo:0x1",
    )
    private val hotel = Place(
        id = "g:h1", name = "Garden Hotel", location = LatLng(35.68, 139.70),
        category = "Hotel", rating = 4.4, reviewCount = 800, hotelPriceText = "$120",
        photoUrls = listOf("https://example.com/h1.jpg"),
    )
    private val seasons = TravelSeasons(emptyMap(), listOf(4), listOf(8))

    private fun repo(travel: TravelSeasons?, queries: MutableList<String>) = AreaSheetRepository(FakeDataSource(), OkHttpClient()).also {
        it.currentMonthOverride = { 11 }
        it.nowMsOverride = { 5_000_000L }
        it.googleFreeOverride = { false }
        it.climateOverride = { _, _ -> null }
        it.travelOverride = { _, _ -> travel }
        it.searchOverride = { q, _ -> queries += q; if (q.startsWith("hotels")) listOf(hotel) else emptyList() }
    }

    @Test fun regionWithResolvedTravelPageListsHotelsLikeACity() = runBlocking {
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val data = repo(seasons, queries).load(tokyo)
        assertEquals(AreaKind.REGION, data.kind)
        assertTrue(data.travelCity)
        assertEquals(listOf("Garden Hotel"), data.hotels.map { it.name })
        assertTrue("plain city query", "hotels" in queries)
    }

    @Test fun regionWithoutTravelPageStillHasNoHotels() = runBlocking {
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val data = repo(null, queries).load(tokyo)
        assertTrue(data.hotels.isEmpty())
        assertTrue(queries.none { it.startsWith("hotels") })
    }

    private class FakeDataSource : MapDataSource {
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
