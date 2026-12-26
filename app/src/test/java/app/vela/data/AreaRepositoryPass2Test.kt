package app.vela.data

import app.vela.core.data.MapDataSource
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Findings 2 and 3: the sheet searches around the area with its own window,
 *  keeps inside-the-box results, and drops photo-less hotels. */
class AreaRepositoryPass2Test {
    private val sacramento = LatLng(38.5816, -121.4944)
    private val city = Place(
        id = "g:sacramento", name = "Sacramento", location = sacramento,
        areaType = "locality", address = "Sacramento Valley, CA, United States",
        editorialSummary = "Sacramento is a city in California.",
        descriptionSourceLabel = "Wikipedia",
        descriptionSourceUrl = "https://en.wikipedia.org/wiki/Sacramento,_California",
        featureId = "0xsac:0x1",
    )
    private val farAway = Place(
        id = "g:far", name = "Far Resort", location = LatLng(39.18, -121.49),
        category = "Hotel", rating = 4.9, reviewCount = 9000,
        hotelPriceText = "CA$200",
        photoUrls = listOf("https://example.com/far.jpg"),
    )
    private val nearNoPhoto = Place(
        id = "g:nophoto", name = "No Photo Inn", location = LatLng(38.59, -121.49),
        category = "Hotel", rating = 4.9, reviewCount = 9000, hotelPriceText = "CA$80",
    )
    private val nearHotel = Place(
        id = "g:near", name = "Near Hotel", location = LatLng(38.59, -121.49),
        category = "Hotel", rating = 4.2, reviewCount = 300, hotelPriceText = "CA$97",
        photoUrls = listOf("https://example.com/near.jpg"),
    )
    private val nearPark = Place(
        id = "g:park", name = "Riverside Park", location = LatLng(38.60, -121.50),
        rating = 4.6, reviewCount = 500,
    )

    @Test fun citySearchStaysPlainAndFiltersBoxAndPhotos() = runBlocking {
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repo = AreaSheetRepository(FakeDataSource(), OkHttpClient())
        repo.currentMonthOverride = { 11 }
        repo.nowMsOverride = { 1_000_000L }
        repo.googleFreeOverride = { false }
        repo.searchOverride = { query, _ ->
            queries += query
            if (query == "hotels") listOf(farAway, nearNoPhoto, nearHotel) else listOf(farAway, nearPark)
        }
        repo.climateOverride = { _, _ -> null }
        val data = repo.load(city)
        // Plain queries for a city, one hotels + one attractions call (either order: the two fetches run together).
        assertEquals(setOf("hotels", "tourist attractions"), queries.toSet())
        // The 60 km-out resort is dropped from both lists; the photo-less hotel is dropped.
        assertEquals(listOf("Near Hotel"), data.hotels.map { it.name })
        assertEquals(listOf("Riverside Park"), data.attractions.map { it.name })
    }

    @Test fun regionAndCountryNameTheAreaInTheQuery() = runBlocking {
        val queries = java.util.Collections.synchronizedList(mutableListOf<String>())
        val repo = AreaSheetRepository(FakeDataSource(), OkHttpClient())
        repo.currentMonthOverride = { 11 }
        repo.nowMsOverride = { 2_000_000L }
        repo.googleFreeOverride = { false }
        repo.searchOverride = { query, _ ->
            queries += query
            emptyList()
        }
        repo.climateOverride = { _, _ -> null }
        val region = city.copy(name = "Sacramento County", areaType = "administrative_area_level_1")
        repo.load(region)
        assertTrue("no Where to stay request for a region", "hotels in Sacramento County" !in queries)
        assertTrue("tourist attractions in Sacramento County" in queries)
        val country = city.copy(name = "Portugal", areaType = "country", location = LatLng(39.5, -8.0), featureId = "0xport:0x1")
        repo.load(country)
        assertTrue("no Where to stay request for a country", "hotels in Portugal" !in queries)
        assertTrue("tourist attractions in Portugal" in queries)
    }

    @Test fun productionPathSizesTheWindowFromKind() = runBlocking {
        val spans = java.util.Collections.synchronizedList(mutableListOf<Double?>())
        val fake = object : FakeDataSource() {
            override suspend fun search(
                query: String, near: LatLng?, spanMeters: Double?, rankFrom: LatLng?, lang: String?,
            ): SearchResult {
                spans += spanMeters
                return SearchResult(query, emptyList())
            }
        }
        val repo = AreaSheetRepository(fake, OkHttpClient())
        repo.currentMonthOverride = { 11 }
        repo.nowMsOverride = { 3_000_000L }
        repo.googleFreeOverride = { false }
        repo.climateOverride = { _, _ -> null }
        repo.load(city)
        // One windowed hotels + one windowed attractions search, both city-sized.
        assertEquals(2, spans.size)
        assertTrue(spans.all { it == 60_000.0 })
    }

    private open class FakeDataSource : MapDataSource {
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
