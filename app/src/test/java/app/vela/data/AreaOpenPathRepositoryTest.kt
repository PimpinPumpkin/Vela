package app.vela.data

import app.vela.core.area.AreaKind
import app.vela.core.area.AreaOpenPolicy
import app.vela.core.area.AreaSection
import app.vela.core.area.AreaSheetPolicy
import app.vela.core.area.ClimateSource
import app.vela.core.area.ClimateTable
import app.vela.core.area.MonthlyClimate
import app.vela.core.area.TravelSeasons
import app.vela.core.data.MapDataSource
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode
import app.vela.core.model.Place
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The repository half of the open paths: the untyped big city (Turin) and the region-typed city (Tokyo) get the card, a country and a neighborhood never do. */
class AreaOpenPathRepositoryTest {
    private val seasons = TravelSeasons((1..12).associateWith { 2 }, listOf(5, 6), listOf(1, 2))
    private val travelCalls = AtomicInteger(0)
    private val climateCalls = AtomicInteger(0)

    private fun repo(travel: TravelSeasons?): AreaSheetRepository {
        val r = AreaSheetRepository(OpenPathFakeSource(), OkHttpClient())
        r.currentMonthOverride = { 11 }
        r.nowMsOverride = { 1_000_000L }
        r.googleFreeOverride = { false }
        r.searchOverride = { _, _ -> emptyList() }
        r.travelOverride = { _, _ -> travelCalls.incrementAndGet(); travel }
        r.waterOverride = { null }
        r.climateOverride = { _, month ->
            climateCalls.incrementAndGet()
            ClimateTable((0 until 12).map { MonthlyClimate(((month - 1 + it) % 12) + 1, "M", 20.0, 10.0) }, ClimateSource.OPEN_METEO)
        }
        return r
    }

    private val turin = Place(id = "g:turin", name = "Turin", location = LatLng(45.07, 7.69), address = "Metropolitan City of Turin, Italy", featureId = "0x1:0x2")

    @Test fun anUntypedCityIsPromotedByItsTravelDestinationAndThenGetsTheCard() = runBlocking {
        val r = repo(seasons)
        val type = r.untypedCityType(turin)
        assertEquals(AreaOpenPolicy.CITY_TYPE, type)
        assertEquals(1, travelCalls.get())
        val sheet = r.load(turin.copy(areaType = type))
        assertEquals(AreaKind.CITY, sheet.kind)
        assertTrue(AreaSection.CLIMATE in AreaSheetPolicy.sections(sheet))
    }

    @Test fun anUntypedPlaceWhoseTravelDestinationIsNotACityStaysAPlainPlace() = runBlocking {
        assertNull(repo(null).untypedCityType(turin))
    }

    @Test fun aPlaceThatIsNotAnUntypedPlaceNameAsksNothing() = runBlocking {
        val r = repo(seasons)
        assertNull(r.untypedCityType(turin.copy(rating = 4.3)))
        assertNull(r.untypedCityType(turin.copy(address = "12 Via Roma, Turin, Italy")))
        assertNull(r.untypedCityType(turin.copy(areaType = "locality")))
        assertEquals(0, travelCalls.get())
    }

    @Test fun aRegionTypedCityWithATravelPageGetsTheCardAndWithoutOneDoesNot() = runBlocking {
        val tokyo = Place(id = "g:tokyo", name = "Tokyo", location = LatLng(35.68, 139.76), areaType = "administrative_area1", address = "Japan", featureId = "0x3:0x4")
        assertTrue(AreaSection.CLIMATE in AreaSheetPolicy.sections(repo(seasons).load(tokyo)))
        assertTrue(AreaSection.CLIMATE !in AreaSheetPolicy.sections(repo(null).load(tokyo.copy(id = "g:tokyo2", featureId = "0x5:0x6"))))
    }

    @Test fun aCountryAndANeighborhoodNeverGetTheCardNorAClimateRequest() = runBlocking {
        val r = repo(seasons)
        val country = r.load(Place(id = "g:jp", name = "Japan", location = LatLng(36.0, 138.0), areaType = "country", featureId = "0x7:0x8"))
        val hood = r.load(Place(id = "g:mt", name = "Midtown", location = LatLng(38.57, -121.48), areaType = "neighborhood", featureId = "0x9:0xa"))
        assertTrue(AreaSection.CLIMATE !in AreaSheetPolicy.sections(country))
        assertTrue(AreaSection.CLIMATE !in AreaSheetPolicy.sections(hood))
        assertEquals(0, climateCalls.get())
    }

    private class OpenPathFakeSource : MapDataSource {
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
