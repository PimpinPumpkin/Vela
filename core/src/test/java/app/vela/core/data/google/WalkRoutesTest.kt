package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteEngine
import app.vela.core.diag.DiagLog
import app.vela.core.diag.TripLines
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.TravelMode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.Locale

/**
 * A walk through the whole route request, with the open foot router answering and Google silent
 * (SPEC 4.3, Walking). Davis fixture: a walk east along a sidewalk that has no name in the map.
 */
class WalkRoutesTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)

    @After fun noSink() {
        TripLines.sink = null
        TuneOverride.reader = null
    }

    /** One step of the open router's reply: [type] with [mod] at [at], [dist] meters to the next. */
    private fun step(type: String, mod: String?, at: LatLng, dist: Double, name: String = "") =
        """{"maneuver":{"type":"$type"${mod?.let { ",\"modifier\":\"$it\"" } ?: ""},"location":[${at.lng},${at.lat}]},""" +
            """"name":"$name","mode":"walking","distance":$dist,"duration":${dist / 1.4},"intersections":[{}]}"""

    private fun openReply(line: List<LatLng>, steps: List<String>): String {
        val geometry = PolylineCodec.encode(line, 6).replace("\\", "\\\\")
        val len = app.vela.core.nav.RouteProjection.cumulative(line).last()
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":$len,"duration":${len / 1.4},"legs":[{"steps":[${steps.joinToString(",")}]}]}]}"""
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

    /** The walk Vela plans when the open foot router answers [open] and Google does not answer. */
    internal fun walk(origin: LatLng, destination: LatLng, open: String, urgent: Boolean = false): List<Route> {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            asked += path
            when {
                "/routed-foot/" in path -> reply(r, 200, open)
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-walk").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        return runBlocking { source.directions(origin, destination, TravelMode.WALK, urgent = urgent) }
    }

    private val east600 = (0..30).map { pt(it * 20.0, 0.0) }

    @Test fun `the walk's two lengths are on the trip record`() {
        val notes = Collections.synchronizedList(ArrayList<Pair<String, String>>())
        TripLines.sink = { tag, payload -> notes += tag to payload }
        val routes = walk(east600.first(), east600.last(), openReply(east600, listOf(step("depart", null, east600.first(), 600.0), step("arrive", null, east600.last(), 0.0))))
        assertEquals(1, routes.size)
        val k = notes.filter { it.first == "K" }.map { it.second }
        assertTrue("$k", k.any { Regex("""^walk: open (599|600) m, google null m""").containsMatchIn(it) })
        // Lengths and counts only: no coordinate reaches the trip file through it.
        assertTrue("$k", k.none { Regex("""-?\d+\.\d{4,}""").containsMatchIn(it) })
    }

    @Test fun `a walk that sets off on a nameless sidewalk says which way`() {
        val routes = walk(east600.first(), east600.last(), openReply(east600, listOf(step("depart", null, east600.first(), 600.0), step("arrive", null, east600.last(), 0.0))))
        assertEquals("Head east", routes.first().maneuvers.first().instruction)
    }

    /** East on the north sidewalk, across the street to the south one (24 m), east again: the
     *  open router's sidewalks have no names and the crossing is two turns. */
    private val jogLine = (0..20).map { pt(it * 10.0, 12.0) } + (1..23).map { pt(200.0, 12.0 - it) } + (0..20).map { pt(200.0 + it * 10.0, -12.0) }
    private val jogged = openReply(jogLine, listOf(
        step("depart", null, jogLine.first(), 200.0),
        step("turn", "right", pt(200.0, 12.0), 24.0),
        step("turn", "left", pt(200.0, -12.0), 200.0),
        step("arrive", null, jogLine.last(), 0.0),
    ))

    @Test fun `a crossing between two sidewalks is no turn on a walk`() {
        val notes = Collections.synchronizedList(ArrayList<String>())
        TripLines.sink = { tag, payload -> if (tag == "K") notes += payload }
        val top = walk(jogLine.first(), jogLine.last(), jogged).first()
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.ARRIVE), top.maneuvers.map { it.type })
        assertEquals("Head east", top.maneuvers.first().instruction)
        assertTrue("$notes", notes.any { it.startsWith("walk: ") && it.endsWith("open steps 4 to 2") })
    }

    @Test fun `with the switch off the crossing is said as two turns`() {
        TuneOverride.reader = { key -> if (key == "walkJogs") 0.0 else null }
        val top = walk(jogLine.first(), jogLine.last(), jogged).first()
        assertEquals(listOf(ManeuverType.DEPART, ManeuverType.TURN_RIGHT, ManeuverType.TURN_LEFT, ManeuverType.ARRIVE), top.maneuvers.map { it.type })
    }
}
