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
import app.vela.core.model.Route
import app.vela.core.model.RouteSource
import app.vela.core.model.TravelMode
import app.vela.core.model.distanceTo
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * One of Google's other routes, picked from the list (SPEC 4.2, Naming a picked route): it is
 * built on its own line as the top route is, never the open router snapped through points of it.
 * Davis fixture: Google's top route runs east 6 km along Russell Boulevard, the open router's
 * with it; Google's other route goes up a block 600 m north for 4 km. Snapped through 12 of its
 * points, the open router cuts along a side street between two of them, round nothing.
 */
class PickedRouteTest {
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
    private val destination = pt(6000.0, 0.0)
    private val googleTop = run(0.0 to 0.0, 6000.0 to 0.0)
    private val googleOther = join(
        run(0.0 to 0.0, 1000.0 to 0.0), run(1000.0 to 0.0, 1000.0 to 600.0), run(1000.0 to 600.0, 5000.0 to 600.0),
        run(5000.0 to 600.0, 5000.0 to 0.0), run(5000.0 to 0.0, 6000.0 to 0.0),
    )
    /** The side street the snap cuts down, which Google's route does not take. */
    private val sideStreet = pt(3000.0, 350.0)
    private val snapLine = join(
        run(0.0 to 0.0, 1000.0 to 0.0), run(1000.0 to 0.0, 1000.0 to 600.0), run(1000.0 to 600.0, 2600.0 to 600.0),
        run(2600.0 to 600.0, 3000.0 to 350.0), run(3000.0 to 350.0, 3400.0 to 600.0),
        run(3400.0 to 600.0, 5000.0 to 600.0), run(5000.0 to 600.0, 5000.0 to 0.0), run(5000.0 to 0.0, 6000.0 to 0.0),
    )

    private fun arr(size: Int, vararg at: Pair<Int, String>): String {
        val m = at.toMap()
        return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
    }

    private fun geometry(line: List<LatLng>): String {
        var la = 0L; var ln = 0L
        val dLat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        return "[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]"
    }

    private fun summary(m: Int, typ: Int, traffic: Int) = arr(11, 2 to "[$m]", 3 to "[$typ]", 10 to "[[$traffic,\"now\"]]")

    /** Google's two routes: the top one along Russell Boulevard, the other a block north. */
    private fun googleReply(): String {
        val routes = listOf(arr(8, 0 to summary(6000, 500, 560)), arr(8, 0 to summary(7200, 560, 590)))
        return "[" + arr(8, 1 to routes.joinToString(",", "[", "]"), 7 to "[${geometry(googleTop)},${geometry(googleOther)}]") + "]"
    }

    private fun step(type: String, mod: String?, at: LatLng, name: String, dist: Double) =
        """{"maneuver":{"type":"$type"${mod?.let { ",\"modifier\":\"$it\"" } ?: ""},"location":[${at.lng},${at.lat}]},""" +
            """"name":"$name","mode":"driving","distance":$dist,"duration":${dist / 12},"intersections":[{}]}"""

    private fun osrm(line: List<LatLng>, steps: List<String>, m: Double): String {
        val geometry = PolylineCodec.encode(line, 6).replace("\\", "\\\\")
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":$m,"duration":${m / 12},""" +
            """"legs":[{"steps":[${steps.joinToString(",")}]}]}]}"""
    }

    /** The open router's own route: Russell Boulevard all the way, as Google's top route. */
    private fun openReply() = osrm(
        googleTop,
        listOf(step("depart", null, origin, "Russell Boulevard", 6000.0), step("arrive", null, destination, "Russell Boulevard", 0.0)),
        6000.0,
    )

    /** The open router through points of Google's other route: down the side street between two. */
    private fun snapReply() = osrm(
        snapLine,
        listOf(
            step("depart", null, origin, "Russell Boulevard", 1000.0),
            step("turn", "left", pt(1000.0, 0.0), "Anderson Road", 600.0),
            step("turn", "right", pt(1000.0, 600.0), "Covell Boulevard", 1600.0),
            step("turn", "slight right", pt(2600.0, 600.0), "Oak Avenue", 472.0),
            step("turn", "left", pt(3000.0, 350.0), "Elm Street", 472.0),
            step("turn", "slight right", pt(3400.0, 600.0), "Covell Boulevard", 1600.0),
            step("turn", "right", pt(5000.0, 600.0), "Sycamore Lane", 600.0),
            step("turn", "left", pt(5000.0, 0.0), "Russell Boulevard", 1000.0),
            step("arrive", null, destination, "Russell Boulevard", 0.0),
        ),
        7344.0,
    )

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

    private val openAsks = AtomicInteger()

    /** Google, and the open router: its own route for two points, the snap for more. Every other
     *  request fails (the matcher, the turn-ban probes, the tiles). */
    private fun source(vararg dials: Pair<String, Double>): GoogleMapsDataSource {
        TuneOverride.reader = { key -> dials.toMap()[key] }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            val points = path.substringAfter("/route/v1/driving/", "").split(';').size
            when {
                path == "/maps/preview/directions" -> reply(r, 200, googleReply())
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" && points == 2 -> { openAsks.incrementAndGet(); reply(r, 200, openReply()) }
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" && points > 2 -> reply(r, 200, snapReply())
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-picked").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        return GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
    }

    private fun picked(source: GoogleMapsDataSource): Route {
        val routes = runBlocking {
            source.directions(
                origin, destination, TravelMode.DRIVE, emptyList(),
                avoidTolls = false, avoidHighways = false, avoidFerries = false, urgent = false,
                departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null,
            )
        }
        val other = routes.single { it.provisional }
        assertEquals(RouteSource.GOOGLE_PROVISIONAL, other.source)
        return runBlocking { source.nameRoute(other, origin, destination, TravelMode.DRIVE) }
    }

    private fun Route.onSideStreet() = polyline.any { it.distanceTo(sideStreet) < 100.0 }

    @Test fun `a picked google route is built on its own line`() {
        val source = source()
        val r = picked(source)
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
        assertFalse(r.provisional)
        assertFalse(r.onSideStreet())
        // Google's line, every point of it, and its own times as the list showed them.
        assertTrue(googleOther.all { p -> r.polyline.any { it.distanceTo(p) < 5.0 } })
        assertEquals(560.0, r.durationSeconds, 1e-6)
        assertEquals(590.0, r.durationInTrafficSeconds!!, 1e-6)
        // Against the answer's own open route: the open router was asked once, by the plan.
        assertEquals(1, openAsks.get())
        // A route of its own steps, start to end.
        assertEquals(app.vela.core.model.ManeuverType.DEPART, r.maneuvers.first().type)
        assertEquals(app.vela.core.model.ManeuverType.ARRIVE, r.maneuvers.last().type)
        assertTrue(r.made, r.made.endsWith("picked"))
    }

    @Test fun `a kept answer is found by its alternate's line, not by holding that line`() {
        val copy = ArrayList(googleOther)
        assertEquals(lineKey(googleOther), lineKey(copy))
        val moved = googleOther.toMutableList().also { it[1] = LatLng(it[1].lat + 1e-6, it[1].lng) }
        assertTrue(lineKey(googleOther) != lineKey(moved))
        assertTrue(lineKey(googleOther) != lineKey(googleOther.reversed()))
    }

    @Test fun `a picked route whose answer is gone asks the open router again`() {
        val source = source()
        val other = Route(googleOther, emptyList(), 7200.0, 560.0, 590.0, provisional = true, source = RouteSource.GOOGLE_PROVISIONAL)
        val r = runBlocking { source.nameRoute(other, origin, destination, TravelMode.DRIVE) }
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
        assertFalse(r.onSideStreet())
        assertEquals(1, openAsks.get())
    }

    @Test fun `with the dial off the snap names it as before`() {
        val r = picked(source("pickedOnLine" to 0.0))
        assertEquals(RouteSource.OSRM_VIA_SNAP, r.source)
        assertTrue(r.onSideStreet())
    }

    private fun fetch(source: GoogleMapsDataSource, urgent: Boolean = false, early: ((List<Route>) -> Unit)?) = runBlocking {
        source.directions(
            origin, destination, TravelMode.DRIVE, emptyList(),
            avoidTolls = false, avoidHighways = false, avoidFerries = false, urgent = urgent,
            departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null, early = early,
        )
    }

    @Test fun `google's routes are handed over once, as the finished list will have them`() {
        val shown = java.util.Collections.synchronizedList(mutableListOf<List<Route>>())
        val finished = fetch(source()) { shown.add(it) }
        val early = shown.single()
        assertTrue(early.all { it.early && it.provisional && it.source == RouteSource.GOOGLE_PROVISIONAL })
        assertEquals(finished.size, early.size)
        // The same times in the same order, so nothing on the list moves when the turns come.
        assertEquals(finished.map { it.durationInTrafficSeconds }, early.map { it.durationInTrafficSeconds })
        assertEquals(googleOther.size, early[1].polyline.size)
        assertTrue(finished.none { it.early })
    }

    @Test fun `nothing is handed over early on a reroute or with the dial off`() {
        var shown = 0
        fetch(source(), urgent = true) { shown++ }
        assertEquals(0, shown)
        fetch(source("earlyRoute" to 0.0)) { shown++ }
        assertEquals(0, shown)
    }

    @Test fun `the toll check is one request to google and builds nothing`() {
        val source = source()
        val line = runBlocking { source.tollFreeLine(origin, destination, emptyList(), avoidHighways = false, avoidFerries = false) }!!
        assertTrue(line.provisional)
        assertFalse(line.early)
        assertEquals(googleTop.size, line.polyline.size)
        assertEquals(0, openAsks.get())
        app.vela.core.data.NoGoogle.enabled = true
        try {
            assertEquals(null, runBlocking { source.tollFreeLine(origin, destination, emptyList(), avoidHighways = false, avoidFerries = false) })
        } finally { app.vela.core.data.NoGoogle.enabled = false }
    }

    @Test fun `the fetch's log line names each step's wait and when the route was shown`() {
        var t = 100L
        val laps = GoogleMapsDataSource.Laps { t }
        t = 350; laps.lap("open router")
        t = 400; laps.note("shown")
        t = 900; laps.lap("google", " (asked 300)")
        assertEquals("open router 250, google 550 (asked 300), 800 ms in all, shown at 300", laps.toString())
    }

    @Test fun `the dial defaults on`() {
        assertTrue(DirectionsDials.earlyRoute(app.vela.core.config.Calibration.DEFAULT))
        assertTrue(DirectionsDials.pickedOnLine(app.vela.core.config.Calibration.DEFAULT))
        assertFalse(DirectionsDials.pickedOnLine(app.vela.core.config.Calibration.DEFAULT.copy(tuning = mapOf("pickedOnLine" to 0.0))))
    }
}
