package app.vela.core.data.google

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.CalibrationStore
import app.vela.core.config.JsTransforms
import app.vela.core.config.TuneOverride
import app.vela.core.data.RouteEngine
import app.vela.core.data.RouteGeometry
import app.vela.core.diag.DiagLog
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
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
 * A drive with one stop through the whole directions path, Google and the open router answered by
 * a fake (SPEC 4.1, Trips with stops). Davis fixture: Russell Boulevard east from the origin, a stop
 * 3 km on, then on to Covell Boulevard. The open router's route runs up Anderson Road and back
 * before the stop, an out-and-back Google's line does not make.
 */
class StopsGoogleLineTest {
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
    private val stop = pt(3000.0, -15.0)
    private val destination = pt(6000.0, 1000.0)

    /** Google's line through the stop: east 6 km, then north 1 km. */
    private val googleThrough = join(run(0.0 to 0.0, 6000.0 to 0.0), run(6000.0 to 0.0, 6000.0 to 1000.0))
    /** Google's direct trip, which never comes near the stop. */
    private val googleDirect = join(run(0.0 to 0.0, 0.0 to 1000.0), run(0.0 to 1000.0, 6000.0 to 1000.0))
    /** The open router's line: up Anderson Road and back 1.5 km in, then on as Google goes. */
    private val openLine = join(
        run(0.0 to 0.0, 1500.0 to 0.0), run(1500.0 to 0.0, 1500.0 to 800.0), run(1500.0 to 800.0, 1500.0 to 0.0),
        run(1500.0 to 0.0, 6000.0 to 0.0), run(6000.0 to 0.0, 6000.0 to 1000.0),
    )

    private fun googleReply(line: List<LatLng>, throughStop: Boolean, legM: Pair<Int, Int> = 3000 to 4000): String {
        fun arr(size: Int, vararg at: Pair<Int, String>): String {
            val m = at.toMap()
            return (0 until size).joinToString(",", "[", "]") { m[it] ?: "null" }
        }
        var la = 0L; var ln = 0L
        val dLat = line.map { p -> val v = Math.round(p.lat * 1e7); (v - la).also { la = v } }
        val dLng = line.map { p -> val v = Math.round(p.lng * 1e7); (v - ln).also { ln = v } }
        val geometry = "[[${dLat.joinToString(",")}],[${dLng.joinToString(",")}]]"
        fun summary(m: Int, typ: Int, traffic: Int) = arr(11, 2 to "[$m]", 3 to "[$typ]", 10 to "[[$traffic,\"now\"]]")
        val legs = if (throughStop) "[[${summary(legM.first, 250, 270)}],[${summary(legM.second, 350, 380)}]]" else "null"
        val route = arr(8, 0 to summary(legM.first + legM.second, 600, 650), 1 to legs)
        return "[" + arr(8, 1 to "[$route]", 7 to "[$geometry]") + "]"
    }

    private fun step(type: String, mod: String?, at: LatLng, name: String, dist: Double) =
        """{"maneuver":{"type":"$type"${mod?.let { ",\"modifier\":\"$it\"" } ?: ""},"location":[${at.lng},${at.lat}]},""" +
            """"name":"$name","mode":"driving","distance":$dist,"duration":${dist / 12},"intersections":[{}]}"""

    private fun openReply(): String {
        val leg1 = listOf(
            step("depart", null, pt(0.0, 0.0), "Russell Boulevard", 1500.0),
            step("turn", "left", pt(1500.0, 0.0), "Anderson Road", 800.0),
            step("continue", "uturn", pt(1500.0, 800.0), "Anderson Road", 800.0),
            step("turn", "left", pt(1500.0, 0.0), "Russell Boulevard", 1500.0),
            step("arrive", null, pt(3000.0, 0.0), "Russell Boulevard", 0.0),
        )
        val leg2 = listOf(
            step("depart", null, pt(3000.0, 0.0), "Russell Boulevard", 3000.0),
            step("turn", "left", pt(6000.0, 0.0), "Covell Boulevard", 1000.0),
            step("arrive", null, pt(6000.0, 1000.0), "Covell Boulevard", 0.0),
        )
        val geometry = PolylineCodec.encode(openLine, 6).replace("\\", "\\\\")
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":8600.0,"duration":716.0,""" +
            """"legs":[{"steps":[${leg1.joinToString(",")}]},{"steps":[${leg2.joinToString(",")}]}]}]}"""
    }

    // A stop on a divided road (carriageways 20 m apart), its pin on the north side. Google arrives
    // on the near side, goes on 300 m and turns round; the open router turns round first and
    // reaches the stop on the far side.
    private val dividedStop = pt(3000.0, 30.0)
    private val dividedEnd = pt(2000.0, 1000.0)
    private val dividedGoogle = join(
        run(0.0 to 0.0, 3300.0 to 0.0), run(3300.0 to 0.0, 3300.0 to 20.0), run(3300.0 to 20.0, 2000.0 to 20.0), run(2000.0 to 20.0, 2000.0 to 1000.0),
    )
    private val dividedOpen = join(
        run(0.0 to 0.0, 3200.0 to 0.0), run(3200.0 to 0.0, 3200.0 to 20.0), run(3200.0 to 20.0, 2000.0 to 20.0), run(2000.0 to 20.0, 2000.0 to 1000.0),
    )

    private fun dividedOpenReply(): String {
        val leg1 = listOf(
            step("depart", null, pt(0.0, 0.0), "Russell Boulevard", 3200.0),
            step("continue", "uturn", pt(3200.0, 0.0), "Russell Boulevard", 220.0),
            step("arrive", null, pt(3000.0, 20.0), "Russell Boulevard", 0.0),
        )
        val leg2 = listOf(
            step("depart", null, pt(3000.0, 20.0), "Russell Boulevard", 1000.0),
            step("turn", "right", pt(2000.0, 20.0), "Anderson Road", 980.0),
            step("arrive", null, pt(2000.0, 1000.0), "Anderson Road", 0.0),
        )
        val geometry = PolylineCodec.encode(dividedOpen, 6).replace("\\", "\\\\")
        return """{"code":"Ok","routes":[{"geometry":"$geometry","distance":5400.0,"duration":450.0,""" +
            """"legs":[{"steps":[${leg1.joinToString(",")}]},{"steps":[${leg2.joinToString(",")}]}]}]}"""
    }

    @Test fun `a stop the open router reaches on the far side is reached on google's side, then the u-turn`() {
        val r = plan(Google.DIVIDED, stopAt = dividedStop, to = dividedEnd)
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
        assertEquals(2, r.legs.size)
        // Nothing turns round before the stop; the first leg is the drive to it on the near side.
        assertTrue(r.legs[0].maneuvers.toString(), r.legs[0].maneuvers.none { it.type == ManeuverType.UTURN })
        // The stop is where Google arrives, on the near side, and the U-turn is the next leg's,
        // 300 m on.
        val mark = app.vela.core.nav.NavEngine.stopMarks(r, listOf(dividedStop))[0]!!
        assertEquals(3000.0, mark, 30.0)
        val uturn = r.legs[1].maneuvers.first()
        assertEquals(ManeuverType.UTURN, uturn.type)
        val at = r.legs[0].maneuvers.sumOf { it.distanceMeters }
        assertEquals(3300.0, at, 30.0)
        // With the marks read off the whole line, the stop was the far side, after the U-turn.
        assertTrue(app.vela.core.nav.NavEngine.stopMarks(r, listOf(dividedStop), byLeg = false)[0]!! > at)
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

    enum class Google { THROUGH, DIRECT, DOWN, DIVIDED }

    /** The planning fetch for the trip through the stop, with Google answering as [google]. The
     *  open router answers the trip through the stop and nothing else; every other request fails. */
    private fun plan(google: Google, vararg dials: Pair<String, Double>, stopAt: LatLng = stop, to: LatLng = destination): Route {
        TuneOverride.reader = { key -> dials.toMap()[key] }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val r = chain.request()
            val path = r.url.encodedPath
            when {
                path == "/maps/preview/directions" -> when (google) {
                    Google.THROUGH -> reply(r, 200, googleReply(googleThrough, throughStop = true))
                    Google.DIRECT -> reply(r, 200, googleReply(googleDirect, throughStop = false))
                    Google.DOWN -> reply(r, 503)
                    Google.DIVIDED -> reply(r, 200, googleReply(dividedGoogle, throughStop = true, legM = 3000 to 2620))
                }
                "/route/v1/driving/" in path && r.url.queryParameter("steps") == "true" &&
                    path.substringAfter("/route/v1/driving/").split(';').size == 3 -> reply(r, 200, if (google == Google.DIVIDED) dividedOpenReply() else openReply())
                else -> reply(r, 503)
            }
        }.build()
        val dir = kotlin.io.path.createTempDirectory("vela-stops").toFile().apply { deleteOnExit() }
        val ctx = context(dir)
        val store = CalibrationStore(ctx, http)
        val source = GoogleMapsDataSource(http, GoogleSession(http, store), store, JsTransforms(store), DiagLog(ctx), noEngine)
        val routes = runBlocking {
            source.directions(
                origin, to, TravelMode.DRIVE, listOf(stopAt),
                avoidTolls = false, avoidHighways = false, avoidFerries = false, urgent = false,
                departBearingDeg = null, budgetMs = null, behind = emptyList(), turnRound = null,
            )
        }
        assertEquals(1, routes.size)
        return routes.first()
    }

    private fun Route.offTheSpur() = polyline.none { it.distanceTo(pt(1500.0, 800.0)) < 300.0 }

    @Test fun `google's line through the stop is followed leg by leg`() {
        val r = plan(Google.THROUGH)
        assertEquals(RouteSource.GOOGLE_HYBRID, r.source)
        // One leg per stop, each with Google's own figures.
        assertEquals(2, r.legs.size)
        assertEquals(listOf(250.0, 350.0), r.legTimes.map { it.typicalSeconds })
        assertEquals(listOf(270.0, 380.0), r.legTimes.map { it.trafficSeconds })
        assertEquals(650.0, r.durationInTrafficSeconds!!, 1e-6)
        assertEquals(7000.0, r.distanceMeters, 1.0)
        // The open router's out-and-back is gone, line and steps.
        assertTrue(r.offTheSpur())
        assertTrue((r.drawPolyline ?: r.polyline).none { it.distanceTo(pt(1500.0, 800.0)) < 300.0 })
        val types = r.maneuvers.map { it.type }
        assertFalse("$types", ManeuverType.UTURN in types)
        assertEquals(ManeuverType.DEPART, types.first())
        assertEquals(ManeuverType.ARRIVE, types.last())
        assertEquals(1, types.count { it == ManeuverType.DEPART })
        assertEquals(1, types.count { it == ManeuverType.ARRIVE })
        assertTrue(r.maneuvers.toString(), r.maneuvers.any { it.type == ManeuverType.TURN_LEFT && it.road == "Covell Boulevard" })
        // The second leg holds the turn after the stop.
        assertTrue(r.legs[1].maneuvers.any { it.road == "Covell Boulevard" })
        assertTrue("stopLegs=2" in r.made)
    }

    @Test fun `with the dial off the open router's route through the stop stands`() {
        val r = plan(Google.THROUGH, "stopsGoogleLine" to 0.0)
        assertEquals(RouteSource.OSRM, r.source)
        assertEquals(1, r.legs.size)
        assertFalse(r.offTheSpur())
    }

    @Test fun `a google reply that misses the stop keeps the open router's route`() {
        val r = plan(Google.DIRECT)
        assertEquals(RouteSource.OSRM, r.source)
        assertFalse(r.offTheSpur())
    }

    @Test fun `with no google reply the open router's route through the stop stands`() {
        val r = plan(Google.DOWN)
        assertEquals(RouteSource.OSRM, r.source)
        assertTrue(r.polyline.any { it.distanceTo(stop) < 30.0 })
    }

    // ---- The two-way divergence check ----

    @Test fun `an out-and-back only the open router makes is a different way`() {
        val open = Route(openLine, emptyList(), 8600.0, 716.0, null)
        val google = Route(googleThrough, emptyList(), 7000.0, 600.0, null)
        // Google's line is never far from the open route's, so the one-way test saw nothing.
        assertFalse(RouteGeometry.divergent(open, google))
        assertTrue(RouteGeometry.strays(openLine, googleThrough, DirectionsDials.DIVERGE_BACK_M, DirectionsDials.DIVERGE_BACK_STEP_M))
        // The same line read the other way round is the same course.
        assertFalse(RouteGeometry.strays(googleThrough, openLine, DirectionsDials.DIVERGE_BACK_M, DirectionsDials.DIVERGE_BACK_STEP_M))
        // A spur shorter than the threshold is left to the hybrid.
        assertFalse(RouteGeometry.strays(openLine, googleThrough, 900.0, DirectionsDials.DIVERGE_BACK_STEP_M))
    }

    @Test fun `the divergence dials default on and clamp`() {
        val c = app.vela.core.config.Calibration.DEFAULT
        assertTrue(DirectionsDials.stopsGoogleLine(c))
        assertTrue(DirectionsDials.divergeBack(c))
        assertEquals(500.0, DirectionsDials.divergeBackM(c), 0.0)
        assertEquals(100.0, DirectionsDials.divergeBackStepM(c), 0.0)
        val pushed = c.copy(tuning = mapOf("stopsGoogleLine" to 0.0, "divergeBack" to 0.0, "divergeBackM" to 1e9, "divergeBackStepM" to 1.0))
        assertFalse(DirectionsDials.stopsGoogleLine(pushed))
        assertFalse(DirectionsDials.divergeBack(pushed))
        assertEquals(5000.0, DirectionsDials.divergeBackM(pushed), 0.0)
        assertEquals(25.0, DirectionsDials.divergeBackStepM(pushed), 0.0)
    }
}
