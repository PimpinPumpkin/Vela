package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteEngine
import app.vela.core.data.ValhallaRouter
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

/**
 * The other open service's car route on a reroute (SPEC 4.1, Avoid; Farm tracks): asked from the
 * car's course, and a stand-in it replaces is still a stand-in. Davis fixture: the car heads east
 * along Russell Boulevard, 3 km to go, Google silent.
 */
class ValhallaCarRouteTest {
    @After fun reset() {
        TuneOverride.reader = null
    }

    private val lat0 = 38.55
    private val lng0 = -121.70
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)
    private fun run(from: Pair<Double, Double>, to: Pair<Double, Double>): List<LatLng> {
        val len = Math.hypot(to.first - from.first, to.second - from.second)
        val n = (len / 20.0).toInt().coerceAtLeast(1)
        return (0..n).map { i -> pt(from.first + (to.first - from.first) * i / n, from.second + (to.second - from.second) * i / n) }
    }
    private fun join(vararg parts: List<LatLng>) = parts.flatMapIndexed { i, p -> if (i == 0) p else p.drop(1) }

    private val origin = pt(0.0, 0.0)
    private val destination = pt(3000.0, 0.0)
    private val openLine = run(0.0 to 0.0, 3000.0 to 0.0)
    /** The other service's way, a block north of the track. */
    private val otherLine = join(run(0.0 to 0.0, 1000.0 to 0.0), run(1000.0 to 0.0, 1000.0 to 300.0), run(1000.0 to 300.0, 2000.0 to 300.0), run(2000.0 to 300.0, 2000.0 to 0.0), run(2000.0 to 0.0, 3000.0 to 0.0))

    private fun step(type: String, at: LatLng, name: String, dist: Double) =
        """{"maneuver":{"type":"$type","location":[${at.lng},${at.lat}]},"name":"$name","mode":"driving","distance":$dist,"duration":${dist / 12},"intersections":[{}]}"""

    private fun openReply(): String {
        val geometry = PolylineCodec.encode(openLine, 6).replace("\\", "\\\\")
        val steps = listOf(step("depart", origin, "Russell Boulevard", 3000.0), step("arrive", destination, "Russell Boulevard", 0.0))
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":3000.0,"duration":250.0,"legs":[{"steps":[${steps.joinToString(",")}]}]}]}"""
    }

    /** The open route's road pieces: 1 km of road, 1 km of farm track, 1 km of road. */
    private fun edgesReply(): String {
        val shape = PolylineCodec.encode(openLine, 6).replace("\\", "\\\\")
        val k = openLine.size / 3
        return """{"shape":"$shape","edges":[
            {"names":["Russell Boulevard"],"length":1.0,"begin_shape_index":0,"use":"road"},
            {"names":[],"length":1.0,"begin_shape_index":$k,"use":"track"},
            {"names":["Russell Boulevard"],"length":1.0,"begin_shape_index":${2 * k},"use":"road"}]}"""
    }

    private fun otherReply(): String {
        val shape = PolylineCodec.encode(otherLine, 6).replace("\\", "\\\\")
        val n = otherLine.size - 1
        return """{"trip":{"legs":[{"shape":"$shape","maneuvers":[
            {"type":1,"street_names":["Russell Boulevard"],"begin_shape_index":0,"end_shape_index":$n,"length":3.6,"time":300},
            {"type":4,"begin_shape_index":$n,"end_shape_index":$n,"length":0,"time":0}]}],
            "summary":{"length":3.6,"time":300,"has_toll":false,"has_highway":false,"has_ferry":false}}}"""
    }

    private fun context(dir: File): Context {
        @Suppress("UNCHECKED_CAST")
        val prefs = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { proxy, m, args ->
            when (m.name) {
                "edit", "putBoolean", "putString", "putInt", "putLong", "putFloat", "putStringSet", "remove", "clear" -> proxy
                "commit", "equals", "contains" -> false
                "getBoolean", "getString", "getInt", "getLong", "getFloat", "getStringSet" -> args?.getOrNull(1)
                "getAll" -> emptyMap<String, Any>()
                "hashCode" -> 0
                else -> null
            }
        } as SharedPreferences
        return object : ContextWrapper(null) {
            override fun getFilesDir() = dir
            override fun getCacheDir() = dir
            override fun getSharedPreferences(name: String?, mode: Int) = prefs
        }
    }

    private val noEngine = object : RouteEngine {
        override fun isReady(mode: TravelMode) = false
        override fun route(origin: LatLng, destination: LatLng, mode: TravelMode, avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, departBearingDeg: Double?, maxMs: Long?) = emptyList<Route>()
    }

    private fun reply(r: Request, code: Int, body: String = ""): Response =
        Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(code).message("").body(body.toResponseBody()).build()

    private val otherAsks = Collections.synchronizedList(ArrayList<String>())

    /** A reroute from the origin heading east, Google silent; [track]: the open route crosses a farm track. */
    private fun reroute(avoidTolls: Boolean, track: Boolean): Route {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            when {
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" -> reply(r, 200, openReply())
                path == "/trace_attributes" && track -> reply(r, 200, edgesReply())
                path == "/route" -> {
                    otherAsks += Buffer().also { r.body!!.writeTo(it) }.readUtf8()
                    reply(r, 200, otherReply())
                }
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-valhalla-car").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        return runBlocking {
            source.directions(
                origin, destination, TravelMode.DRIVE, emptyList(),
                avoidTolls = avoidTolls, avoidHighways = false, avoidFerries = false, urgent = true,
                departBearingDeg = 90.0, budgetMs = 16_000L, behind = emptyList(), turnRound = null,
            )
        }.first()
    }

    private fun firstLocation(body: String) = kotlinx.serialization.json.Json.parseToJsonElement(body)
        .let { it as kotlinx.serialization.json.JsonObject }["locations"]!!.let { it as kotlinx.serialization.json.JsonArray }[0].toString()

    @Test fun `with an avoid and google silent the other service's route starts the car's way`() {
        val r = reroute(avoidTolls = true, track = false)
        assertEquals(RouteSource.VALHALLA, r.source)
        val first = firstLocation(otherAsks.single())
        assertTrue(first, "\"heading\":90" in first && "\"heading_tolerance\"" in first)
    }

    @Test fun `the way round a farm track asked on a reroute starts the car's way and stands in`() {
        val r = reroute(avoidTolls = false, track = true)
        assertEquals(RouteSource.VALHALLA, r.source)
        assertTrue("google was silent: the reroute's route stands in for google's line", r.standIn)
        assertTrue("\"heading\":90" in firstLocation(otherAsks.single()))
    }

    @Test fun `a planning request carries no heading, and only the start does`() {
        val plain = ValhallaRouter.driveRouteBody(listOf(origin, pt(1000.0, 0.0), destination), false, false, false, null)
        assertFalse("heading" in plain)
        val pinned = ValhallaRouter.driveRouteBody(listOf(origin, pt(1000.0, 0.0), destination), false, false, false, -90.0)
        assertTrue(pinned, "\"heading\":270" in pinned)
        assertEquals(1, Regex("heading\"").findAll(pinned).count())
    }
}
