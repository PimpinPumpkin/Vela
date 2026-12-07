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
import app.vela.core.voice.VoiceGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * A stops edit during a drive plans again the way a reroute does (SPEC 4.6, Stops during a
 * drive): pinned to the car's course, with its track, under the reroute's budget. Davis fixture:
 * east along Covell Boulevard with one stop ahead, which the driver removes.
 */
class StopsEditRerouteTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)
    private val dest = at(2000.0, 0.0)
    private val stop = at(1200.0, 0.0)

    private fun east(from: LatLng): Route {
        val fx = (from.lng - lng0) * mPerDegLng
        val poly = (0..((2000.0 - fx) / 10.0).toInt()).map { at(fx + it * 10.0, 0.0) } + dest
        val d = 2000.0 - fx
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), d, d / 10.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(d, d / 10.0, null, ms)), d, d / 10.0, null)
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

    /** What one directions call was asked with. */
    private class Ask(val waypoints: List<*>, val urgent: Boolean, val heading: Double?, val budgetMs: Long?, val behind: List<*>)

    private fun session(asks: MutableList<Ask>): NavSession {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            asks += Ask(args[3] as List<*>, args[7] as Boolean, args[8] as Double?, args[9] as Long?, args[10] as List<*>)
            listOf(east(args[0] as LatLng))
        } as MapDataSource
        val voice = VoiceGuide(ctx).apply { muted = true }
        return NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
    }

    @Test fun `removing the last stop plans again along the car's course`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val asks = java.util.Collections.synchronizedList(ArrayList<Ask>())
        val s = session(asks)
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(east(at(0.0, 0.0)), dest, "Davis Depot", stops = listOf(NavSession.NavStop(stop, "Stop")))
        for (x in 0..30) s.onLocation(at(x * 10.0, 0.0), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 90.0)
        s.setStops(emptyList(), at(300.0, 0.0), "remove stop")
        val deadline = System.currentTimeMillis() + 5_000
        while (s.state.value.route?.polyline?.first() != at(300.0, 0.0) && System.currentTimeMillis() < deadline) Thread.sleep(20)
        assertEquals("$notes", 1, asks.size)
        val a = asks.single()
        assertTrue(a.waypoints.isEmpty())
        assertEquals(90.0, a.heading!!, 0.0)
        assertTrue("the reroute's budget", a.urgent && a.budgetMs != null)
        assertTrue("the car's track behind it", a.behind.size >= 2)
        assertEquals(at(300.0, 0.0), s.state.value.route?.polyline?.first())
        s.stop()
    }
}
