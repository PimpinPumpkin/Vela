package app.vela.data

import app.vela.core.area.AreaKind
import app.vela.core.area.AreaSection
import app.vela.core.area.AreaSheetPolicy
import app.vela.core.area.ClimateSource
import app.vela.core.area.ClimateTable
import app.vela.core.area.MonthlyClimate
import app.vela.core.area.WeatherIconKind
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
import java.util.concurrent.atomic.AtomicInteger

class AreaSheetRepositoryTest {
    private val davis = Place(
        id = "g:davis", name = "Davis", location = LatLng(38.5449, -121.7405),
        areaType = "locality", address = "Sacramento Valley, CA, United States",
        editorialSummary = "Davis is a city in California.",
        descriptionSourceLabel = "Wikipedia",
        descriptionSourceUrl = "https://en.wikipedia.org/wiki/Davis,_California",
        featureId = "0xdavis:0x1",
    )

    private fun repo(searchCalls: AtomicInteger, hotelCalls: AtomicInteger): AreaSheetRepository {
        val repo = AreaSheetRepository(FakeDataSource(), OkHttpClient())
        repo.currentMonthOverride = { 11 }
        repo.nowMsOverride = { 1_000_000L }
        repo.googleFreeOverride = { false }
        repo.searchOverride = { query, _ ->
            searchCalls.incrementAndGet()
            if (query == "hotels") {
                hotelCalls.incrementAndGet()
                listOf(
                    Place(
                        id = "g:hotel", name = "Davis Hotel", location = LatLng(38.54, -121.74),
                        category = "Hotel", rating = 4.2, reviewCount = 300,
                        hotelPriceText = "CA$97", hotelStarClass = "3 stars",
                        hotelCheckIn = "2026-12-06", hotelCheckOut = "2026-12-07",
                        photoUrls = listOf("https://example.com/davis-hotel.jpg"),
                    ),
                )
            } else {
                listOf(Place(id = "g:park", name = "Central Park", location = LatLng(38.54, -121.74), rating = 4.6, reviewCount = 500))
            }
        }
        repo.climateOverride = { _, month ->
            ClimateTable(
                rows = (0 until 12).map { offset ->
                    val m = ((month - 1 + offset) % 12) + 1
                    MonthlyClimate(m, "M$m", 20.0, 10.0, popularity = null, icon = WeatherIconKind.SUNNY)
                },
                source = ClimateSource.OPEN_METEO,
            )
        }
        return repo
    }

    @Test fun loadBuildsSheetAndCachesByPlaceId() = runBlocking {
        val searches = AtomicInteger(0)
        val hotels = AtomicInteger(0)
        val repo = repo(searches, hotels)
        val first = repo.load(davis)
        assertEquals(AreaKind.CITY, first.kind)
        assertEquals(1, first.hotels.size)
        assertEquals(97.0, first.hotels[0].priceAmount!!, 0.001)
        assertEquals(1, first.attractions.size)
        assertEquals(11, first.climate!!.rows.first().month)
        assertTrue(AreaSection.CLIMATE in AreaSheetPolicy.sections(first))
        val second = repo.load(davis)
        assertEquals(first, second)
        // One hotels plus one attractions request for the first load, none for the cached second.
        assertEquals(2, searches.get())
        assertEquals(1, hotels.get())
    }

    @Test fun emptyResultIsNeverCached() = runBlocking {
        val searches = AtomicInteger(0)
        val repo = AreaSheetRepository(FakeDataSource(), OkHttpClient())
        repo.currentMonthOverride = { 1 }
        repo.nowMsOverride = { 5_000L }
        repo.googleFreeOverride = { false }
        // A place with no description: every section comes back empty.
        val bare = davis.copy(editorialSummary = null, descriptionSourceLabel = null, descriptionSourceUrl = null, address = null)
        repo.searchOverride = { _, _ -> searches.incrementAndGet(); emptyList() }
        repo.climateOverride = { _, _ -> null }
        repo.load(bare)
        repo.load(bare)
        assertEquals(4, searches.get())
    }

    @Test fun googleFreeSkipsSearchButKeepsClimate() = runBlocking {
        val searches = AtomicInteger(0)
        val repo = repo(searches, AtomicInteger(0))
        repo.googleFreeOverride = { true }
        val data = repo.load(davis)
        assertEquals(0, searches.get())
        assertTrue(data.hotels.isEmpty())
        assertTrue(data.attractions.isEmpty())
        assertEquals(ClimateSource.OPEN_METEO, data.climate!!.source)
    }

    @Test fun coastAreaGainsWaterColumnAndInlandStaysAsToday() = runBlocking {
        val repo = repo(AtomicInteger(0), AtomicInteger(0))
        repo.waterOverride = { place -> if (place.name == "Davis") null else (1..12).associateWith { 10.0 + it } }
        val inland = repo.load(davis)
        assertTrue(inland.climate!!.rows.all { it.waterC == null })
        assertEquals(null, inland.climate!!.waterCaption)
        repo.clearCacheForTests()
        val coast = repo.load(davis.copy(name = "Malaga", featureId = "0xm:0x1"))
        val nov = coast.climate!!.rows.first()
        assertEquals(11, nov.month)
        assertEquals(21.0, nov.waterC!!, 0.0)
        assertTrue(Regex("""\d{4}-\d{4}""").matches(coast.climate!!.waterCaption!!))
    }

    @Test fun businessPlaceFetchesNothing() = runBlocking {
        val searches = AtomicInteger(0)
        val repo = repo(searches, AtomicInteger(0))
        val shop = davis.copy(name = "Coffee Shop", areaType = "establishment", category = "Coffee shop")
        val data = repo.load(shop)
        assertEquals(AreaKind.OTHER, data.kind)
        assertEquals(0, searches.get())
        assertTrue(data.hotels.isEmpty())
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
