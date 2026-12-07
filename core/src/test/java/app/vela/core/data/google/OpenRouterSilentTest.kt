package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteEngine
import app.vela.core.data.naming.RoadNameTiles
import app.vela.core.data.naming.TurnBans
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

/**
 * A drive planned while the open router answers nothing (SPEC 4.1, The open router silent): Google's
 * line has its turns named from the map tiles, and the turn bans found earlier in the session
 * apply to it. Davis fixture, with the z14 tile of central Davis.
 */
class OpenRouterSilentTest {
    @After fun reset() {
        TuneOverride.reader = null
        RoadNameTiles.fetch = null
        RoadNameTiles.clearCache()
        TurnBans.forget()
    }

    private val tile = javaClass.getResourceAsStream("/tiles/davis-14-2651-6288.pbf")!!.use { it.readBytes() }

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

    private fun googleReply(line: List<LatLng>, meters: Int): String {
        fun arr(size: Int, vararg at: Pair<Int, String>): String {
            val m = at.toMap()
            return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
        }
        var la = 0L; var ln = 0L
        val dLat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        val geometry = "[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]"
        val summary = arr(11, 2 to "[$meters]", 3 to "[${meters / 10}]", 10 to "[[${meters / 9},\"now\"]]")
        return "[" + arr(8, 1 to "[${arr(8, 0 to summary)}]", 7 to "[$geometry]") + "]"
    }

    /** A plan from the first point of [line] to its last, Google answering [line], the open router nothing. */
    private fun plan(line: List<LatLng>, vararg dials: Pair<String, Double>): Route {
        TuneOverride.reader = { key -> dials.toMap()[key] }
        val meters = line.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) }.toInt()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            if (r.url.encodedPath == "/maps/preview/directions") reply(r, 200, googleReply(line, meters)) else reply(r, 503)
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-silent").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        return runBlocking {
            source.directions(
                line.first(), line.last(), TravelMode.DRIVE, emptyList(),
                avoidTolls = false, avoidHighways = false, avoidFerries = false, urgent = false,
                departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null,
            )
        }.first()
    }

    /** The longest named street in the tile that stays well inside it, every 10 m. */
    private fun street(): Pair<String, List<LatLng>> {
        val n = 1 shl 14
        fun lng(x: Int) = x.toDouble() / n * 360.0 - 180.0
        fun lat(y: Int) = Math.toDegrees(Math.atan(Math.sinh(Math.PI * (1 - 2.0 * y / n))))
        val inset = 0.0025
        fun inside(p: LatLng) = p.lng > lng(2651) + inset && p.lng < lng(2652) - inset && p.lat < lat(6288) - inset && p.lat > lat(6289) + inset
        val lines = RoadNameTiles.decode(tile, 14, 2651, 6288).filter { it.name.isNotBlank() && !it.link && it.cls in setOf("primary", "secondary", "tertiary", "minor") }
        val best = lines.filter { l -> l.points.all(::inside) }.maxByOrNull { l -> l.points.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) } }!!
        val dense = best.points.zipWithNext().flatMapIndexed { i, (a, b) ->
            val k = (a.distanceTo(b) / 10.0).toInt().coerceAtLeast(1)
            (0 until k).map { j -> LatLng(a.lat + (b.lat - a.lat) * j / k, a.lng + (b.lng - a.lng) * j / k) }.let { if (i == 0) it else it }
        } + best.points.last()
        return best.name to dense
    }

    @Test fun `with the open router silent google's line is named from the tiles`() {
        RoadNameTiles.fetch = { z, x, y -> if (z == 14 && x == 2651 && y == 6288) tile else null }
        val (name, line) = street()
        assertTrue("a street long enough to drive", line.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) } > 400.0)
        val r = plan(line)
        assertEquals(RouteSource.GOOGLE_LINE_NAMED, r.source)
        assertTrue("the drive's re-check heals it once the open router answers", r.namesShort)
        assertTrue(r.maneuvers.toString(), r.maneuvers.any { it.road == name })
    }

    @Test fun `with the dial off it goes out with google's own steps`() {
        RoadNameTiles.fetch = { z, x, y -> if (z == 14 && x == 2651 && y == 6288) tile else null }
        val r = plan(street().second, "lineNamedFallback" to 0.0)
        assertEquals(RouteSource.GOOGLE_ABBREVIATED, r.source)
    }

    // A grid east and north of a Davis point.
    private val o = LatLng(38.5449, -121.7405)
    private fun at(e: Double, n: Double) = LatLng(o.lat + n / 110_540.0, o.lng + e / (111_320.0 * Math.cos(Math.toRadians(o.lat))))
    private fun leg(from: Pair<Double, Double>, to: Pair<Double, Double>): List<LatLng> {
        val len = Math.hypot(to.first - from.first, to.second - from.second)
        val n = (len / 10.0).toInt().coerceAtLeast(1)
        return (0..n).map { i -> at(from.first + (to.first - from.first) * i / n, from.second + (to.second - from.second) * i / n) }
    }
    private fun line(vararg pts: Pair<Double, Double>) = pts.toList().zipWithNext().flatMapIndexed { i, (a, b) -> leg(a, b).let { if (i == 0) it else it.drop(1) } }

    @Test fun `a turn ban found earlier applies with the open router silent`() {
        // Found earlier in the session: no left from eastbound at the corner 300 m east, and the
        // way round the block, 280 m.
        val round = line(260.0 to 0.0, 260.0 to -100.0, 340.0 to -100.0, 340.0 to 0.0, 300.0 to 0.0, 300.0 to 40.0)
        TurnBans.remember(at(300.0, 0.0), 90.0, 0.0, TurnBans.Probe(round, 360.0, 40.0, 2.0))
        val r = plan(line(0.0 to 0.0, 300.0 to 0.0, 300.0 to 300.0))
        assertEquals(RouteSource.GOOGLE_ABBREVIATED, r.source)
        assertTrue("the way round the block", r.polyline.any { it.distanceTo(at(300.0, -100.0)) < 15.0 })
    }

    @Test fun `with no ban found the line is google's`() {
        val r = plan(line(0.0 to 0.0, 300.0 to 0.0, 300.0 to 300.0))
        assertFalse(r.polyline.any { it.distanceTo(at(300.0, -100.0)) < 50.0 })
    }
}
