package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.EarlyRoutes
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

/**
 * Google's routes handed over while a planned drive is still being finished (SPEC 4.13), through
 * the whole of `directions`: the open router answers late, Google at once. Davis, 6 km east.
 */
class EarlyRoutesFetchTest {
    private val lat0 = 38.55
    private val lng0 = -121.70
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)
    private val origin = pt(0.0, 0.0)
    private val destination = pt(6000.0, 0.0)
    private val line = (0..300).map { pt(it * 20.0, 0.0) }
    private val other = (0..300).map { pt(it * 20.0, if (it in 50..250) 600.0 else it.coerceAtMost(300 - it) * 12.0) }

    private fun arr(size: Int, vararg at: Pair<Int, String>): String {
        val m = at.toMap()
        return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
    }

    private fun geometry(l: List<LatLng>): String {
        var la = 0L; var ln = 0L
        val dLat = l.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = l.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        return "[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]"
    }

    /** Google's two routes: 9 min 50 in traffic on the top one, 9 min 20 on the other. */
    private fun googleReply(): String {
        fun summary(m: Int, typ: Int, traffic: Int) = arr(11, 2 to "[$m]", 3 to "[$typ]", 10 to "[[$traffic,\"now\"]]")
        val routes = listOf(arr(8, 0 to summary(6000, 500, 590)), arr(8, 0 to summary(7200, 540, 560)))
        return "[" + arr(8, 1 to routes.joinToString(",", "[", "]"), 7 to "[${geometry(line)},${geometry(other)}]") + "]"
    }

    private fun openReply(): String {
        val geometry = PolylineCodec.encode(line, 6).replace("\\", "\\\\")
        fun step(type: String, at: LatLng, dist: Double) =
            """{"maneuver":{"type":"$type","location":[${at.lng},${at.lat}]},"name":"Russell Boulevard","mode":"driving","distance":$dist,"duration":${dist / 12},"intersections":[{}]}"""
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":6000.0,"duration":500.0,"legs":[{"steps":[${step("depart", origin, 6000.0)},${step("arrive", destination, 0.0)}]}]}]}"""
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

    private class Got(val early: List<List<Route>>, val earlyAtMs: Long, val final: List<Route>, val finalAtMs: Long)

    private fun plan(openAfterMs: Long, urgent: Boolean = false, avoidTolls: Boolean = false): Got {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            when {
                path == "/maps/preview/directions" -> reply(r, 200, googleReply())
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" -> {
                    Thread.sleep(openAfterMs)
                    reply(r, 200, openReply())
                }
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-early").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        val early = Collections.synchronizedList(ArrayList<List<Route>>())
        var earlyAt = -1L
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        return runBlocking {
            val routes = withContext(EarlyRoutes.Sink { early += it; earlyAt = ms() }) {
                source.directions(
                    origin, destination, TravelMode.DRIVE, emptyList(),
                    avoidTolls = avoidTolls, avoidHighways = false, avoidFerries = false, urgent = urgent,
                    departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null,
                )
            }
            val done = ms()
            val before = early.size
            delay(EarlyRoutes.GRACE_MS + 300) // nothing comes after the answer
            assertEquals(before, early.size)
            Got(early.toList(), earlyAt, routes, done)
        }
    }

    @Test fun `google's routes come once, before the finished ones`() {
        val got = plan(openAfterMs = 2_000)
        assertEquals(1, got.early.size)
        assertEquals(listOf(560.0, 590.0), got.early.single().map { it.durationInTrafficSeconds })
        assertTrue(got.early.single().all { it.provisional && it.source == RouteSource.GOOGLE_PROVISIONAL && !it.drivable })
        assertTrue("early ${got.earlyAtMs} ms, finished ${got.finalAtMs} ms", got.earlyAtMs in EarlyRoutes.GRACE_MS until got.finalAtMs)
        assertTrue(got.final.isNotEmpty())
    }

    @Test fun `a reroute and a trip with an avoid get nothing early`() {
        assertTrue(plan(openAfterMs = 900, urgent = true).early.isEmpty())
        assertTrue(plan(openAfterMs = 900, avoidTolls = true).early.isEmpty())
    }
}
