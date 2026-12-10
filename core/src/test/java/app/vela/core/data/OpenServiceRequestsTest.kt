package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.data.transit.Transitous
import app.vela.core.model.LatLng
import app.vela.core.model.TravelMode
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pushed addresses, tries and off switches as the requests see them (SPEC 11, Community
 *  services). The answers are refusals, so no parser is involved. */
class OpenServiceRequestsTest {
    private val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val davis = LatLng(38.5449, -121.7405)
    private val sacramento = LatLng(38.5816, -121.4944)

    private fun net(code: Int = 503) = OkHttpClient.Builder().addInterceptor { chain ->
        asked += chain.request().url.toString()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body("{}".toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun use(c: Calibration) { OpenServiceDials.source = { c } }
    private fun tuned(vararg kv: Pair<String, Double>) = Calibration.DEFAULT.copy(tuning = mapOf(*kv))

    @After fun tearDown() { OpenServiceDials.source = { CalibrationStore.latest } }

    @Test fun osrmAsksThePushedServerAndItsTriesCap() {
        use(Calibration.DEFAULT)
        assertEquals(emptyList<Any>(), RouteGeometry.route(net(), davis, sacramento, TravelMode.DRIVE))
        assertEquals(3, asked.size)
        assertTrue(asked.all { it.startsWith("https://routing.openstreetmap.de/routed-car/route/v1/driving/") })
        asked.clear()
        use(tuned("osrmTries" to 1.0).copy(osrmBaseUrl = "https://osrm.example.org"))
        RouteGeometry.route(net(), davis, sacramento, TravelMode.WALK)
        assertEquals(1, asked.size)
        assertTrue(asked.single(), asked.single().startsWith("https://osrm.example.org/routed-foot/route/v1/driving/"))
        // A reroute's single try stays single.
        asked.clear()
        use(tuned("osrmTries" to 3.0))
        RouteGeometry.route(net(), davis, sacramento, TravelMode.DRIVE, tries = 1)
        assertEquals(1, asked.size)
    }

    @Test fun theAlongRoutePricesAskThePushedOsrmServer() {
        val place = app.vela.core.model.Place(id = "a", name = "a", location = LatLng(38.553, -121.708))
        use(Calibration.DEFAULT.copy(osrmBaseUrl = "https://osrm.example.org"))
        assertNull(AlongRouteDetour.fetch(net(), listOf(davis, sacramento), listOf(place)))
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.all { it.startsWith("https://osrm.example.org/routed-car/table/v1/driving/") })
    }

    @Test fun valhallaAsksThePushedServerWithItsTries() {
        use(Calibration.DEFAULT)
        ValhallaRouter.route(net(), listOf(davis, sacramento), alternates = false)
        assertEquals(listOf("https://valhalla1.openstreetmap.de/route", "https://valhalla1.openstreetmap.de/route"), asked)
        asked.clear()
        use(tuned("valhallaTries" to 3.0).copy(valhallaBaseUrl = "https://valhalla.example.org"))
        ValhallaRouter.route(net(), listOf(davis, sacramento), alternates = false)
        assertEquals(List(3) { "https://valhalla.example.org/route" }, asked)
        asked.clear()
        ValhallaRouter.match(net(), listOf(davis, sacramento))
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.all { it.startsWith("https://valhalla.example.org/trace_") })
    }

    @Test fun everyValhallaRequestNamesVelaNotChrome() {
        use(Calibration.DEFAULT)
        val agents = java.util.Collections.synchronizedList(mutableListOf<String>())
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            agents += chain.request().header("User-Agent").orEmpty()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503).message("x")
                .body("{}".toResponseBody("application/json".toMediaType())).build()
        }.build()
        ValhallaRouter.route(http, listOf(davis, sacramento), alternates = false, tries = 1)
        ValhallaRouter.driveRoute(http, listOf(davis, sacramento))
        ValhallaRouter.driveRouteAvoiding(http, listOf(davis, sacramento), avoidTolls = true, avoidHighways = false, avoidFerries = false, timeoutMs = 1_000)
        ValhallaRouter.match(http, listOf(davis, sacramento))
        assertTrue(agents.toString(), agents.size >= 4)
        assertTrue(agents.toString(), agents.all { it == app.vela.core.VelaConfig.VELA_UA })
    }

    @Test fun transitousAsksThePushedServer() {
        use(Calibration.DEFAULT.copy(transitousBaseUrl = "https://motis.example.org"))
        assertNull(Transitous.stopsInBox(net(), 38.5, -121.8, 38.6, -121.7))
        assertTrue(asked.single(), asked.single().startsWith("https://motis.example.org/api/v1/map/stops?"))
        assertTrue(Transitous.bikeSharePlanUrl(davis, sacramento, listOf("Bay Wheels")).startsWith("https://motis.example.org/api/v1/plan?"))
    }

    @Test fun transitousOffMakesNoRequestAndAnswersAsAFailure() {
        use(tuned("transitousOff" to 1.0))
        val http = net(200)
        assertNull(Transitous.stopsInBox(http, 38.5, -121.8, 38.6, -121.7))
        assertEquals(emptyList<Any>(), Transitous.stopsNear(http, 38.54, -121.74))
        assertNull(Transitous.linesInBox(http, 38.5, -121.8, 38.6, -121.7, 12))
        assertNull(Transitous.bikeStationsInBox(http, 38.5, -121.8, 38.6, -121.7))
        assertNull(Transitous.bikeShareGroupsInBox(http, 38.5, -121.8, 38.6, -121.7))
        assertNull(Transitous.bikeShareGroups(http, davis, sacramento))
        assertNull(Transitous.stopAt(http, 38.54, -121.74, station = true))
        assertNull(Transitous.boardFor(http, Transitous.MapStop(stopId = "stop")))
        assertEquals(emptyList<Any>(), Transitous.stopTimes(http, "stop"))
        assertNull(Transitous.tripStops(http, "trip", 38.54, -121.74))
        assertEquals(emptyList<Any>(), Transitous.plan(http, davis, sacramento))
        assertNull(Transitous.legShape(http, davis, sacramento, null))
        assertEquals(emptyList<Any>(), Transitous.planBikeShare(http, davis, sacramento, listOf("Bay Wheels")))
        assertEquals(emptyList<String>(), asked)
    }
}
