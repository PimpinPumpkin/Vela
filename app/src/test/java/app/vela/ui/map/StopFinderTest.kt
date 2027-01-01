package app.vela.ui.map

import app.vela.core.data.MockMapDataSource
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.Route
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopFinderTest {
    private fun at(i: Int) = LatLng(38.5449, -121.8000 + i * 0.005)
    private fun place(id: String, i: Int = 0, detour: Int? = null, open: Boolean? = null, away: Double? = null) =
        Place(id = id, name = id, location = at(i), detourSeconds = detour, openNow = open, distanceMeters = away)

    @Test fun `a late search from a previous drive cannot take over a reopened finder`() = runBlocking {
        val road = Route(listOf(at(0), at(1)), emptyList(), 500.0, 60.0, null)
        val state = MutableStateFlow(MapUiState(navigating = true, activeRoute = road))
        lateinit var pending: Continuation<List<Place>>
        val finder = StopFinderControl(this, state, MockMapDataSource(), object : StopFinderControl.Host {
            override fun remember(query: String) = Unit
            override suspend fun along(query: String, route: List<LatLng>): List<Place> = suspendCoroutine { pending = it }
            override suspend fun fuel(places: List<Place>) = places
            override suspend fun routeThrough(state: MapUiState, p: Place): Route? = null
            override fun isStop(p: Place) = false
            override fun add(p: Place) = Unit
            override fun remove(p: Place) = Unit
        })
        finder.search("coffee")
        yield()
        state.value = state.value.copy(navigating = false).acrossDriveEdge(started = false, ended = true)
        state.value = state.value.copy(navigating = true).acrossDriveEdge(started = true, ended = false)
        finder.open()
        pending.resume(listOf(place("old")))
        yield()
        assertEquals(StopFinder(), state.value.stopFinder)
        assertTrue(!state.value.navCameraDetached)
    }

    @Test fun `the time a place adds is whole minutes, and under half a minute is on the way`() {
        val f = StopFinder(places = listOf(place("a")))
        assertNull(f.minutes(place("a")))
        assertEquals(0, f.minutes(place("a", detour = 29)))
        assertEquals(1, f.minutes(place("a", detour = 31)))
        assertEquals(3, f.minutes(place("a", detour = 190)))
    }

    @Test fun `a route asked through the place wins over the estimate, unless it could not be compared`() {
        val a = place("a", detour = 190)
        assertEquals(5, StopFinder(checks = mapOf("a" to StopCheck(5, emptyList()))).minutes(a))
        assertEquals(0, StopFinder(checks = mapOf("a" to StopCheck(0, emptyList()))).minutes(a))
        assertEquals(3, StopFinder(checks = mapOf("a" to StopCheck(null, emptyList()))).minutes(a))
    }

    @Test fun `prices put the list in their order with the closed places last`() {
        val f = StopFinder(query = "Gas", pricing = true, places = listOf(place("a", open = true), place("b", open = false), place("c")))
        val ranked = listOf(place("b", detour = 10, open = false), place("c", detour = 60), place("a", detour = 200, open = true))
        val done = StopFinderControl.priced(f, ranked)
        assertEquals(listOf("c", "a", "b"), done.places.map { it.id })
        assertEquals(listOf(60, 200, 10), done.places.map { it.detourSeconds })
        assertTrue(!done.pricing)
    }

    @Test fun `prices that land while a place is looked at leave the order alone`() {
        val f = StopFinder(query = "Gas", pricing = true, pickedId = "a", places = listOf(place("a"), place("b"), place("c")))
        val done = StopFinderControl.priced(f, listOf(place("c", detour = 5), place("b", detour = 60), place("a", detour = 200)))
        assertEquals(listOf("a", "b", "c"), done.places.map { it.id })
        assertEquals(listOf(200, 60, 5), done.places.map { it.detourSeconds })
    }

    @Test fun `a fuel price that landed first is kept, and no prices leaves the list as it is`() {
        val f = StopFinder(pricing = true, places = listOf(place("a").copy(fuelPrice = "£1.40")))
        assertEquals("£1.40", StopFinderControl.priced(f, listOf(place("a", detour = 60))).places[0].fuelPrice)
        val none = StopFinderControl.priced(f, null)
        assertEquals(f.places, none.places)
        assertTrue(!none.pricing)
    }

    @Test fun `the first view frames the car, the nearest places and the road to them`() {
        val road = (0..100).map { at(it) }
        // One place about every 2.2 km; only the ten nearest count, whatever the list's order.
        val places = (1..20).map { place("p$it", i = it * 5, away = it * 2_200.0) }.shuffled(java.util.Random(1))
        val pts = StopFinder.frame(at(0), road, places)
        val east = pts.maxOf { it.lng }
        assertEquals(at(50).lng, east, 0.006)
        val overview = StopFinder.frame(at(0), road, places, all = true)
        assertTrue(places.all { it.location in overview })
        assertTrue(at(76) in overview)
        assertEquals(at(0).lng, pts.minOf { it.lng }, 1e-9)
    }

    @Test fun `a place looked at shows with its stretch of the route`() {
        val road = (0..100).map { at(it) }
        val shop = LatLng(38.5449 + 0.004, at(40).lng)
        val pts = StopFinder.closeUp(road, shop)
        assertTrue(shop in pts)
        // 1.5 km either way is some 0.0172 degrees of longitude here.
        assertEquals(at(40).lng - 0.0172, pts.minOf { it.lng }, 0.0005)
        assertEquals(at(40).lng + 0.0172, pts.maxOf { it.lng }, 0.0005)
        assertEquals(listOf(shop), StopFinder.closeUp(emptyList(), shop))
    }

    @Test fun `the view keeps clear of the turn card and the sheet, and of the column in landscape`() {
        val p = StopFinderEdge.padding(1080, 2400, 0, 500, 1500, 2.5f)
        assertEquals(500 + 110, p[1])
        assertEquals(900 + 45, p[3])
        val land = StopFinderEdge.padding(2400, 1080, 900, 300, 400, 2.5f)
        assertEquals(900 + 90, land[0])
        assertEquals(90, land[3])
        // A short screen: the two never close the map.
        val short = StopFinderEdge.padding(480, 640, 0, 400, 200, 1.5f)
        assertTrue(short[1] + short[3] < 640)
    }
}
