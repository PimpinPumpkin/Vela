package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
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
 * The Drive chip's time beside another travel mode (SPEC 4.1, Mode chips): Google's fastest route,
 * from one request, not the whole route build. Davis fixture, 6 km east.
 */
class DriveEtaTest {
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

    private val asked = Collections.synchronizedList(ArrayList<String>())

    private fun eta(googleUp: Boolean): Double? {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            asked += path
            when {
                path == "/maps/preview/directions" -> if (googleUp) reply(r, 200, googleReply()) else reply(r, 503)
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" -> reply(r, 200, openReply())
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-drive-eta").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        return runBlocking { source.driveEta(origin, destination) }
    }

    @Test fun `the drive chip asks google once and builds no route`() {
        assertEquals(560.0, eta(googleUp = true)!!, 1e-6)
        assertEquals(asked.toString(), 1, asked.count { it == "/maps/preview/directions" })
        // Google's own session page aside, nothing else: no open router, matcher or probe.
        assertTrue("$asked", asked.all { it == "/maps/preview/directions" || it == "/maps" })
    }

    @Test fun `with google silent the chip takes the open router's time, as the tab would`() {
        assertEquals(500.0, eta(googleUp = false)!!, 1e-6)
        assertTrue(asked.any { "/route/v1/driving/" in it })
    }
}
