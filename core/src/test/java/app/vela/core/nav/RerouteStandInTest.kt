package app.vela.core.nav

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.data.MapDataSource
import app.vela.core.diag.DiagLog
import app.vela.core.feedback.Haptics
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.model.distanceTo
import app.vela.core.voice.VoiceGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * A reroute took the open router's route in place of Google's line: on along a divided highway,
 * off at the next exit, round a small block in six short turns and back down the far side. The
 * first re-check brings Google's line, which turns round at the end of the ramp and goes another
 * way further on, a few percent faster: too little to offer, but it replaces the stand-in at once.
 * Made-up roads in the Davis fixture box; the highway runs north at x = 0, its far side 18 m west.
 */
class RerouteStandInTest {
    private val lat = 38.56
    private val lng = -121.72
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(east: Double, north: Double) = LatLng(lat + north / 111_320.0, lng + east / mLng)

    private val dest = at(-18.0, -6000.0)

    /** A route through the corners [xy] with a point every 10 m, a step of each type at the corner
     *  of its index, [seconds] long with traffic. */
    private fun route(xy: List<Pair<Double, Double>>, steps: List<Pair<ManeuverType, Int>>, seconds: Double, source: RouteSource): Route {
        val corners = xy.map { (x, y) -> at(x, y) }
        val poly = ArrayList<LatLng>()
        poly += corners.first()
        for ((a, b) in corners.zipWithNext()) {
            val n = maxOf(1, (a.distanceTo(b) / 10.0).toInt())
            for (k in 1..n) poly += LatLng(a.lat + (b.lat - a.lat) * k / n, a.lng + (b.lng - a.lng) * k / n)
        }
        val along = DoubleArray(corners.size)
        for (i in 1 until corners.size) along[i] = along[i - 1] + corners[i - 1].distanceTo(corners[i])
        val total = along.last()
        val placed = listOf(ManeuverType.DEPART to 0) + steps + (ManeuverType.ARRIVE to corners.lastIndex)
        val ms = placed.mapIndexed { i, (type, c) ->
            val next = placed.getOrNull(i + 1)?.second?.let { along[it] } ?: along[c]
            val len = next - along[c]
            Maneuver(type, type.name, corners[c], len, seconds * len / total, road = if (type == ManeuverType.ARRIVE) null else "Road $i")
        }
        return Route(poly, listOf(RouteLeg(total, seconds, seconds, ms)), total, seconds, seconds, source = source)
    }

    /** The open router's: round the block off the next exit, back down the far side to the end. */
    private fun loopRoute(standIn: Boolean) = route(
        listOf(
            0.0 to 0.0, 0.0 to 2400.0, 40.0 to 2500.0, 60.0 to 2600.0, 110.0 to 2600.0, 110.0 to 2660.0,
            50.0 to 2660.0, 50.0 to 2630.0, -30.0 to 2630.0, -18.0 to 2500.0, -18.0 to 2400.0, -18.0 to -6000.0,
        ),
        listOf(
            ManeuverType.RAMP_RIGHT to 1, ManeuverType.TURN_RIGHT to 3, ManeuverType.TURN_LEFT to 4, ManeuverType.TURN_LEFT to 5,
            ManeuverType.TURN_LEFT to 6, ManeuverType.TURN_RIGHT to 7, ManeuverType.TURN_LEFT to 8, ManeuverType.MERGE to 10,
        ),
        2600.0, RouteSource.OSRM,
    ).let { if (standIn) it.copy(standIn = true) else it }

    /** Google's line from [fromY] up the highway: one turn round at the end of the ramp, down the
     *  far side, then east of it for the last 4 km; or, [loops], round the same block first. */
    private fun google(fromY: Double, loops: Boolean = false): Route {
        val turnRound = if (loops) listOf(110.0 to 2600.0, 110.0 to 2660.0, 50.0 to 2660.0, 50.0 to 2630.0, -30.0 to 2630.0) else listOf(-30.0 to 2600.0)
        val xy = listOf(0.0 to fromY, 0.0 to 2400.0, 40.0 to 2500.0, 60.0 to 2600.0) + turnRound +
            listOf(-18.0 to 2500.0, -18.0 to 2400.0, -18.0 to -2000.0, 1000.0 to -2000.0, 1000.0 to -6000.0, -18.0 to -6000.0)
        val n = xy.size
        val steps = listOf(ManeuverType.RAMP_RIGHT to 1) + (3 until 4 + turnRound.size).map { (if (it == 3 && loops) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT) to it } +
            listOf(ManeuverType.MERGE to n - 5, ManeuverType.TURN_LEFT to n - 4, ManeuverType.TURN_RIGHT to n - 3, ManeuverType.TURN_RIGHT to n - 2)
        return route(xy, steps, 2440.0, RouteSource.GOOGLE_HYBRID)
    }

    private object NoPrefs : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = false
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    /** Drives [current] north along the highway until the first re-check has answered with
     *  [answer]; returns the session's route then and the trip notes. */
    private fun recheckOn(current: Route, answer: (LatLng) -> Route): Pair<Route?, List<String>> {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val asks = AtomicInteger()
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            asks.incrementAndGet()
            listOf(answer(args[0] as LatLng))
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(current, dest, "Davis Depot")
        // The JVM's SystemClock reads 0: put the last re-check in the past so the next fix asks.
        NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }.setLong(s, -10_000_000L)
        var y = 0.0
        val end = System.currentTimeMillis() + 4000
        while (notes.none { it.startsWith("recheck:") && "traffic ahead" !in it } && System.currentTimeMillis() < end) {
            // Once the re-check has asked, the car holds still until it answers: the answer is judged
            // against where the car is, so on a slow machine a car still driving would be somewhere else.
            if (asks.get() == 0) y += 10.0
            s.onLocation(at(0.0, y), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 0.0); Thread.sleep(50)
        }
        assertEquals("$notes", 1, asks.get())
        val route = s.state.value.route
        assertNull("never offered as a faster route", s.state.value.fasterRoute)
        s.stop()
        return route to notes.toList()
    }

    @Test fun `Google's line replaces the reroute's loop at the first re-check`() {
        val stand = loopRoute(standIn = true)
        val (route, notes) = recheckOn(stand) { google((it.lat - lat) * 111_320.0) }
        assertTrue("$notes", notes.any { "replaced the stand-in" in it })
        assertEquals(RouteSource.GOOGLE_HYBRID, route!!.source)
        assertTrue(route !== stand)
    }

    @Test fun `unmarked, the same route waits for a saving worth offering`() {
        val open = loopRoute(standIn = false)
        val (route, notes) = recheckOn(open) { google((it.lat - lat) * 111_320.0) }
        assertTrue("$notes", notes.any { "kept current route (candidate saves" in it && "plausible=false" in it && "sameCourse=false" in it })
        assertSame(open, route)
    }

    @Test fun `a Google line that loops round the block too does not replace it`() {
        val stand = loopRoute(standIn = true)
        val (route, notes) = recheckOn(stand) { google((it.lat - lat) * 111_320.0, loops = true) }
        assertTrue("$notes", notes.none { "replaced the stand-in" in it })
        assertTrue("$notes", notes.any { "kept current route" in it })
        assertSame(stand, route)
    }
}
