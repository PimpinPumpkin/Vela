package app.vela.core.nav

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.data.MapDataSource
import app.vela.core.diag.DiagLog
import app.vela.core.feedback.Haptics
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.location.DemoTrace
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.voice.VoiceGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * A simulated drive steers the session with its trace's course, as a live fix does, so a stops
 * edit during a demo is asked along the way the car is going. Davis fixture: north up F Street,
 * then east along 8th Street, with one stop ahead that the driver removes.
 */
class DemoCourseTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun at(eastM: Double, northM: Double) = LatLng(lat0 + northM / 111_320.0, lng0 + eastM / mPerDegLng)
    private val corner = at(0.0, 600.0)
    private val dest = at(900.0, 600.0)
    private val stop = at(600.0, 600.0)

    /** North 600 m, then a right turn and east 900 m. */
    private fun route(): Route {
        val poly = (0..60).map { at(0.0, it * 10.0) } + (1..90).map { at(it * 10.0, 600.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head north on F Street", poly.first(), 600.0, 60.0, road = "F Street"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto 8th Street", corner, 900.0, 90.0, road = "8th Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(1500.0, 150.0, null, ms)), 1500.0, 150.0, null)
    }

    /** East from wherever the car is, for the replan. */
    private fun east(from: LatLng): Route {
        val poly = listOf(from, dest)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on 8th Street", from, 300.0, 30.0, road = "8th Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(300.0, 30.0, null, ms)), 300.0, 30.0, null)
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

    private fun session(headings: MutableList<Double?>): NavSession {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            headings += args[8] as Double?
            listOf(east(args[0] as LatLng))
        } as MapDataSource
        val voice = VoiceGuide(ctx).apply { muted = true }
        // A demo runs with replayMode on: no live rechecks, no deviation reroutes.
        return NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = true }
    }

    @Test fun `a stop removed mid-demo is planned along the trace's course`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val headings = java.util.Collections.synchronizedList(ArrayList<Double?>())
        val s = session(headings)
        val r = route()
        s.start(r, dest, "Davis Depot", stops = listOf(NavSession.NavStop(stop, "Stop")))
        val fixes = DemoTrace.fromRoute(r)
        // Past the corner and 300 m east along 8th Street, as the demo collector feeds it.
        var here = r.polyline.first()
        var maxHits = 0
        for (f in fixes) {
            here = LatLng(f.lat, f.lng)
            s.onSimulatedFix(here, imperial = false, speedMps = f.speed, bearingDeg = f.bearing, accuracyM = 5f)
            maxHits = maxOf(maxHits, s.state.value.nav.offRouteHits)
            if (here.lng > at(300.0, 600.0).lng) break
        }
        assertEquals("the trace stays on its own route through the corner", 0, maxHits)
        s.setStops(emptyList(), here, "remove stop")
        val deadline = System.currentTimeMillis() + 5_000
        while (headings.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(1, headings.size)
        val h = headings.single()
        assertNotNull("the replan is asked with the car's course", h)
        assertTrue("east, the way the car drives, not $h", kotlin.math.abs(h!! - 90.0) < 10.0)
        s.stop()
    }

    @Test fun `a stopped simulated fix carries no course`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val headings = java.util.Collections.synchronizedList(ArrayList<Double?>())
        val s = session(headings)
        val r = route()
        s.start(r, dest, "Davis Depot", stops = listOf(NavSession.NavStop(stop, "Stop")))
        s.onSimulatedFix(r.polyline.first(), imperial = false, speedMps = 0f, bearingDeg = 200f, accuracyM = 5f)
        s.setStops(emptyList(), r.polyline.first(), "remove stop")
        val deadline = System.currentTimeMillis() + 5_000
        while (headings.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals(listOf<Double?>(null), headings.toList())
        s.stop()
    }
}
