package app.vela.data

import app.vela.core.area.AreaKind
import app.vela.core.model.LatLng
import app.vela.core.data.MapDataSource
import app.vela.core.model.Place
import app.vela.core.model.Route
import app.vela.core.model.SearchResult
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A country opened from a suggestion row has no local name; the sheet asks one search for it. */
class AreaNativeNameTest {
    private val iceland = Place(id = "g:is", name = "Iceland", location = LatLng(64.96, -19.02), areaType = "country", featureId = "0x1:0x2")

    private fun repo(hit: Place?): AreaSheetRepository {
        val r = AreaSheetRepository(FakeDataSource(), OkHttpClient())
        r.currentMonthOverride = { 11 }
        r.nowMsOverride = { 1_000_000L }
        r.googleFreeOverride = { false }
        r.climateOverride = { _, _ -> null }
        r.waterOverride = { null }
        r.searchOverride = { q, _ -> if (q == "Iceland" && hit != null) listOf(hit) else emptyList() }
        return r
    }

    @Test fun theCountrySheetShowsTheLocalNameUnderTheTitle() = runBlocking {
        val data = repo(iceland.copy(nativeName = "Ísland", areaType = "country")).load(iceland)
        assertEquals(AreaKind.COUNTRY, data.kind)
        assertEquals("Ísland", data.headerSubtitle)
    }

    @Test fun noLocalNameInTheReplyMeansNoSubtitle() = runBlocking {
        assertNull(repo(iceland).load(iceland).headerSubtitle)
        assertNull(repo(null).load(iceland).headerSubtitle)
    }

    @Test fun theLocalNameIsAskedOncePerCountryNotPerSheetOpen() = runBlocking {
        var asked = 0
        val r = repo(iceland.copy(nativeName = "Ísland"))
        var now = 1_000_000L
        r.nowMsOverride = { now }
        val inner = r.searchOverride!!
        r.searchOverride = { q, p -> if (q == "Iceland") asked++; inner(q, p) }
        r.load(iceland)
        now += 2L * 60 * 60 * 1000   // past the sheet's own 30-minute cache
        assertEquals("Ísland", r.load(iceland).headerSubtitle)
        assertEquals(1, asked)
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
