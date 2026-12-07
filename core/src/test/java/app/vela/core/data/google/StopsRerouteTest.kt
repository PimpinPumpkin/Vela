package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A reroute through a stop (SPEC 4.4, Trips with stops): it goes the way the car is going, and an
 * open route taken in place of Google's line stands in for it, as on a trip without stops. Davis
 * fixture: the car heads east on Russell Boulevard; the stop is 3 km on, the destination 6 km.
 * Google, asked with no heading, starts west, turns round and comes back.
 */
class StopsRerouteTest {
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
    private val stop = pt(3000.0, 0.0)
    private val destination = pt(6000.0, 0.0)

    /** Google's line through the stop: 300 m west first, round, then east. */
    private val googleBack = join(run(0.0 to 0.0, -300.0 to 0.0), run(-300.0 to 0.0, -300.0 to 20.0), run(-300.0 to 20.0, 6000.0 to 20.0))
    private val openLine = run(0.0 to 0.0, 6000.0 to 0.0)

    private fun googleReply(line: List<LatLng>): String {
        fun arr(size: Int, vararg at: Pair<Int, String>): String {
            val m = at.toMap()
            return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
        }
        var la = 0L; var ln = 0L
        val dLat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        val geometry = "[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]"
        fun summary(m: Int, typ: Int, traffic: Int) = arr(11, 2 to "[$m]", 3 to "[$typ]", 10 to "[[$traffic,\"now\"]]")
        val legs = "[[${summary(3600, 300, 320)}],[${summary(3000, 250, 270)}]]"
        val route = arr(8, 0 to summary(6600, 550, 590), 1 to legs)
        return "[" + arr(8, 1 to "[$route]", 7 to "[$geometry]") + "]"
    }

    private fun step(type: String, mod: String?, at: LatLng, name: String, dist: Double) =
        """{"maneuver":{"type":"$type"${mod?.let { ",\"modifier\":\"$it\"" } ?: ""},"location":[${at.lng},${at.lat}]},""" +
            """"name":"$name","mode":"driving","distance":$dist,"duration":${dist / 12},"intersections":[{}]}"""

    private fun openReply(): String {
        val leg1 = listOf(step("depart", null, origin, "Russell Boulevard", 3000.0), step("arrive", null, stop, "Russell Boulevard", 0.0))
        val leg2 = listOf(step("depart", null, stop, "Russell Boulevard", 3000.0), step("arrive", null, destination, "Russell Boulevard", 0.0))
        val geometry = PolylineCodec.encode(openLine, 6).replace("\\", "\\\\")
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":6000.0,"duration":500.0,""" +
            """"legs":[{"steps":[${leg1.joinToString(",")}]},{"steps":[${leg2.joinToString(",")}]}]}]}"""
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

    /** A reroute from the origin heading east, through the stop, with Google up or down. */
    private fun reroute(googleUp: Boolean, vararg dials: Pair<String, Double>): Route {
        TuneOverride.reader = { key -> dials.toMap()[key] }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            when {
                path == "/maps/preview/directions" -> if (googleUp) reply(r, 200, googleReply(googleBack)) else reply(r, 503)
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" &&
                    path.substringAfter("/route/v1/driving/").split(';').size == 3 -> reply(r, 200, openReply())
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-stops-reroute").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        val routes = runBlocking {
            source.directions(
                origin, destination, TravelMode.DRIVE, listOf(stop),
                avoidTolls = false, avoidHighways = false, avoidFerries = false, urgent = true,
                departBearingDeg = 90.0, budgetMs = 16_000L, behind = emptyList(), turnRound = null,
            )
        }
        assertEquals(1, routes.size)
        return routes.first()
    }

    @Test fun `google's route through the stop that turns the car round is set aside`() {
        val r = reroute(googleUp = true)
        assertEquals(RouteSource.OSRM, r.source)
        assertTrue(r.polyline.none { it.lng < origin.lng - 100.0 / mPerDegLng })
        assertTrue(r.maneuvers.none { it.type == ManeuverType.UTURN })
        // Google's clock still times it: its speed and its traffic.
        assertEquals(500.0 * 590.0 / 550.0, r.durationInTrafficSeconds!!, 1.0)
        assertFalse("the reroute chose it", r.standIn)
    }

    @Test fun `with the dial off google's route through the stop is taken`() {
        val r = reroute(googleUp = true, "stopsTurnRound" to 0.0)
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
    }

    @Test fun `the open route through the stop stands in when google is not back`() {
        val r = reroute(googleUp = false)
        assertEquals(RouteSource.OSRM, r.source)
        assertTrue(r.standIn)
    }
}
