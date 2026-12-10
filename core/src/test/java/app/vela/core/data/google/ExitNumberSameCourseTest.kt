package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.i18n.NavStringsRegistry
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
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * A freeway exit on a route Google's line follows the whole way (no stretch, the open router's
 * route with Google's times) takes the number of Google's exit, as it does on a hybrid (SPEC 4.2,
 * Exit numbers). Davis fixture: east along I 80, off at exit 75 toward Mace Boulevard.
 */
class ExitNumberSameCourseTest {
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
    private val gore = pt(3000.0, 0.0)
    private val destination = pt(6000.0, -100.0)
    private val line = join(run(0.0 to 0.0, 3000.0 to 0.0), run(3000.0 to 0.0, 3300.0 to -100.0), run(3300.0 to -100.0, 6000.0 to -100.0))

    private fun arr(size: Int, vararg at: Pair<Int, String>): String {
        val m = at.toMap()
        return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
    }

    /** Google's exit step, as its reply carries it: `[7][2]` the point, `[14]` the parts. */
    private fun exitStep(at: LatLng): String {
        val parts = "[[2,[\"Take exit \"]],[2,[\"75\",1]],[2,[\" toward \"]],[2,[\"Mace Blvd\",1]]]"
        val step = arr(15, 0 to "0", 1 to "\"\"", 7 to "[[[2612.0,${at.lng},${at.lat}]],[],[null,null,${at.lat},${at.lng}]]", 14 to parts)
        return "[$step,null,[\"//maps.gstatic.com/tactile/directions/text_mode/maneuvers-2x.png\",\"dir-tt-ramp-right\"]]"
    }

    private fun googleReply(): String {
        var la = 0L; var ln = 0L
        val dLat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        val geometry = "[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]"
        val summary = arr(11, 2 to "[6020]", 3 to "[300]", 10 to "[[330,\"now\"]]")
        val route = arr(8, 0 to summary, 3 to "[${exitStep(pt(2950.0, 0.0))}]")
        return "[" + arr(8, 1 to "[$route]", 7 to "[$geometry]") + "]"
    }

    private fun osrmStep(type: String, mod: String?, at: LatLng, name: String, dist: Double, ref: String? = null, destinations: String? = null) =
        """{"maneuver":{"type":"$type"${mod?.let { ",\"modifier\":\"$it\"" } ?: ""},"location":[${at.lng},${at.lat}]},""" +
            """"name":"$name"${ref?.let { ",\"ref\":\"$it\"" } ?: ""}${destinations?.let { ",\"destinations\":\"$it\"" } ?: ""},""" +
            """"mode":"driving","distance":$dist,"duration":${dist / 25},"intersections":[{}]}"""

    private fun openReply(): String {
        val steps = listOf(
            osrmStep("depart", null, origin, "", 3000.0, ref = "I 80"),
            osrmStep("off ramp", "slight right", gore, "", 316.0, destinations = "Mace Boulevard"),
            osrmStep("turn", "left", pt(3300.0, -100.0), "Mace Boulevard", 2700.0),
            osrmStep("arrive", null, destination, "Mace Boulevard", 0.0),
        )
        val geometry = PolylineCodec.encode(line, 6).replace("\\", "\\\\")
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":6016.0,"duration":240.0,"legs":[{"steps":[${steps.joinToString(",")}]}]}]}"""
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

    @Test fun `the exit on a route that follows google's line all the way says google's number`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            when {
                path == "/maps/preview/directions" -> reply(r, 200, googleReply())
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" -> reply(r, 200, openReply())
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-exit-number").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        val r = runBlocking {
            source.directions(
                origin, destination, TravelMode.DRIVE, emptyList(),
                avoidTolls = false, avoidHighways = false, avoidFerries = false, urgent = false,
                departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null,
            )
        }.first()
        assertEquals(RouteSource.OSRM, r.source)
        val exit = r.maneuvers.first { it.type == ManeuverType.RAMP_RIGHT }
        assertEquals("Take exit 75 toward Mace Boulevard", exit.instruction)
    }
}
