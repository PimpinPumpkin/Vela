package app.vela.core.nav

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.config.TuneOverride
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
import app.vela.core.voice.VoiceGuide
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * A reroute through the session with the bridge's dial on ([RouteBridge], `NavSession.bridgeFrom`):
 * a slow car is bridged back onto its route with no full fetch, a fast one gets the full reroute,
 * and with the dial off the open router is never asked on its own. Davis fixture.
 */
class BridgeSessionTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)
    private fun xy(p: LatLng) = (p.lng - lng0) * mPerDegLng to (p.lat - lat) * 111_320.0

    private val dest = at(2000.0, 600.0)

    @After fun noOverride() { TuneOverride.reader = null }

    private fun line(vararg c: Pair<Double, Double>): List<LatLng> {
        val out = ArrayList<LatLng>()
        for (i in 0 until c.size - 1) {
            val len = Math.hypot(c[i + 1].first - c[i].first, c[i + 1].second - c[i].second)
            val n = maxOf(1, (len / 10.0).toInt())
            for (s in 0 until n) out += at(c[i].first + (c[i + 1].first - c[i].first) * s / n, c[i].second + (c[i + 1].second - c[i].second) * s / n)
        }
        out += at(c.last().first, c.last().second)
        return out
    }

    /** East along the street 2 km, then north to [dest]. */
    private fun planned(): Route {
        val poly = line(0.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 2000.0, 200.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Avenue", at(2000.0, 0.0), 600.0, 60.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(2600.0, 260.0, 300.0, ms)), 2600.0, 260.0, 300.0, source = RouteSource.GOOGLE_HYBRID)
    }

    /** From [from] on the side street: north to y = 100, east to x = 300, south back to the
     *  street, then as the planned route goes. */
    private fun openFrom(from: LatLng): Route {
        val (fx, fy) = xy(from)
        val poly = line(fx to fy, fx to 100.0, 300.0 to 100.0, 300.0 to 0.0, 2000.0 to 0.0, 2000.0 to 600.0)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head north", poly.first(), 100.0 - fy, 10.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Elm Street", at(fx, 100.0), 300.0 - fx, 10.0, road = "Elm Street"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Pine Street", at(300.0, 100.0), 100.0, 10.0, road = "Pine Street"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Covell Boulevard", at(300.0, 0.0), 1700.0, 120.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Avenue", at(2000.0, 0.0), 600.0, 50.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        val d = ms.sumOf { it.distanceMeters }
        return Route(poly, listOf(RouteLeg(d, 200.0, null, ms)), d, 200.0, null, source = RouteSource.OSRM)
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

    private class Run(val session: NavSession, val notes: List<String>, val opens: Int, val fulls: Int)

    /** Along the street at [speed], off it north at x = 200 until a reroute lands or 8 s pass. */
    private fun drive(speed: Double, dial: Double?): Run {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        TuneOverride.reader = { key -> if (key == "bridgeReroute") dial else null }
        val opens = AtomicInteger()
        val fulls = AtomicInteger()
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            when (m.name) {
                "openRoutes" -> { opens.incrementAndGet(); listOf(openFrom(args[0] as LatLng)) }
                "directions" -> { fulls.incrementAndGet(); listOf(openFrom(args[0] as LatLng).copy(source = RouteSource.GOOGLE_HYBRID)) }
                else -> throw AssertionError("unexpected fetch: ${m.name}")
            }
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        val first = planned()
        s.start(first, dest, "Davis Depot")
        // The JVM's SystemClock reads 0: put the last adoption in the past, or the cooldown holds the ask.
        NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
        for (x in 0..20) s.onLocation(at(x * 10.0, 0.0), speedMps = speed, accuracyM = 5.0, bearingDeg = 90.0)
        var y = 0.0
        val end = System.currentTimeMillis() + 8000
        while (s.state.value.route === first && y < 90.0 && System.currentTimeMillis() < end) {
            y += 5.0; s.onLocation(at(200.0, y), speedMps = speed, accuracyM = 5.0, bearingDeg = 0.0); Thread.sleep(100)
        }
        val until = System.currentTimeMillis() + 3000
        while (s.state.value.route === first && System.currentTimeMillis() < until) Thread.sleep(20)
        return Run(s, notes.toList(), opens.get(), fulls.get())
    }

    @Test fun `a slow wrong turn is bridged back onto the route with no full fetch`() {
        val run = drive(speed = 5.0, dial = 1.0)
        val r = run.session.state.value.route!!
        assertTrue("${run.notes}", RouteBridge.bridged(r))
        assertEquals(1, run.opens)
        assertEquals("no full reroute was asked: ${run.notes}", 0, run.fulls)
        assertEquals(listOf("Elm Street", "Pine Street", "Covell Boulevard", "Oak Avenue"), r.maneuvers.mapNotNull { it.road })
        // The old route's traffic stays: its ratio, on the bridged route's own time.
        assertEquals(300.0 / 260.0, r.durationInTrafficSeconds!! / r.durationSeconds, 1e-9)
        assertTrue(run.notes.toString(), run.notes.any { it.startsWith("reroute: bridged back onto the route it left at 5.0 m/s") })
        assertTrue(run.notes.toString(), run.notes.any { it.startsWith("reroute adopted: bridge onto the route it left (google_hybrid)") })
        run.session.stop()
    }

    @Test fun `a fast wrong turn gets the full reroute and the open router is not asked alone`() {
        val run = drive(speed = 12.0, dial = 1.0)
        assertEquals(0, run.opens)
        assertEquals(1, run.fulls)
        assertTrue(run.notes.toString(), run.notes.any { it.startsWith("reroute: no bridge (12.0 m/s, not under 8.0)") })
        assertTrue(!RouteBridge.bridged(run.session.state.value.route!!))
        run.session.stop()
    }

    @Test fun `with the dial off nothing changes`() {
        val run = drive(speed = 5.0, dial = null)
        assertEquals(0, run.opens)
        assertEquals(1, run.fulls)
        assertTrue(run.notes.toString(), run.notes.none { "bridge" in it })
        run.session.stop()
    }
}
