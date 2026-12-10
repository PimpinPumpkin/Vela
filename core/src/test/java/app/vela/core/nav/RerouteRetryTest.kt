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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * A reroute the session could not start (inside its cooldown, or a fetch that failed) is asked
 * again a few deviated fixes later, and the car stays off the route meanwhile
 * ([NavState.retryReroute]): the card keeps "Rerouting" and the old route's lines stay muted.
 * Set back to "on the route" for the retry, the car card and the wake screen flipped to the old
 * route's turn every other second of a reroute's cooldown. Davis fixture.
 */
class RerouteRetryTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)

    /** East 2 km on Covell Boulevard. */
    private fun planned(): Route {
        val poly = (0..200).map { at(it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 2000.0, 200.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(2000.0, 200.0, null, ms)), 2000.0, 200.0, null)
    }

    @Test fun `the engine keeps the car off the route while a retry's hits rebuild, then asks again`() {
        val r = planned()
        var st = NavState()
        for (x in 0..20) st = NavEngine.update(r, st, at(x * 10.0, 0.0), speedMps = 10.0, bearingDeg = 90.0).first
        // North off the street, 100 m and more: off on the second fix, a reroute asked.
        var y = 0.0
        var asked = 0
        while (asked == 0 && y < 300.0) {
            y += 10.0
            val (s, ev) = NavEngine.update(r, st, at(200.0, y + 90.0), speedMps = 10.0, bearingDeg = 0.0)
            st = s
            asked += ev.count { it == NavEvent.RerouteNeeded }
        }
        assertTrue(st.offRoute)
        // The session could not start it: the hits go back to 0 for a retry, as NavSession does.
        st = st.copy(offRouteHits = 0, retryReroute = st.offRoute)
        val off = ArrayList<Boolean>()
        var again = 0
        repeat(4) {
            y += 10.0
            val (s, ev) = NavEngine.update(r, st, at(200.0, y + 90.0), speedMps = 10.0, bearingDeg = 0.0)
            st = s
            off += s.offRoute
            again += ev.count { it == NavEvent.RerouteNeeded }
        }
        assertEquals("off the route on every fix", listOf(true, true, true, true), off)
        assertEquals("asked again once", 1, again)
        assertFalse(st.retryReroute)
    }

    @Test fun `a car back on the line while a retry waits is on the route`() {
        val r = planned()
        var st = NavState()
        for (x in 0..20) st = NavEngine.update(r, st, at(x * 10.0, 0.0), speedMps = 10.0, bearingDeg = 90.0).first
        repeat(3) { st = NavEngine.update(r, st, at(200.0, 100.0 + it * 10.0), speedMps = 10.0, bearingDeg = 0.0).first }
        assertTrue(st.offRoute)
        st = st.copy(offRouteHits = 0, retryReroute = true)
        st = NavEngine.update(r, st, at(240.0, 0.0), speedMps = 10.0, bearingDeg = 90.0).first
        assertFalse(st.offRoute)
        assertFalse(st.retryReroute)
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

    @Test fun `during a reroute's cooldown the drive shows off the route on every fix`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        // The JVM's SystemClock reads 0, the last adoption's time: every request is inside the
        // cooldown and skipped, so nothing is fetched.
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, _ ->
            throw AssertionError("unexpected fetch: ${m.name}")
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
        val r = planned()
        s.start(r, r.polyline.last(), "Davis Depot")
        for (x in 0..20) s.onLocation(at(x * 10.0, 0.0), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 90.0)
        val off = ArrayList<Boolean>()
        for (k in 1..15) {
            s.onLocation(at(200.0, 90.0 + k * 10.0), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 0.0)
            off += s.state.value.nav.offRoute
        }
        val first = off.indexOf(true)
        assertTrue("$off", first in 0..3)
        assertTrue("off the route from the first off fix on: $off", off.drop(first).all { it })
        s.stop()
    }

    @Test fun `a failed offline reroute's no signal does not carry into the next drive`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, _ ->
            throw AssertionError("unexpected fetch: ${m.name}")
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false; offline = true }
        val r = planned()
        s.start(r, r.polyline.last(), "Davis Depot")
        // The drive ends while a reroute had failed with no signal.
        NavSession::class.java.getDeclaredField("noSignalReroute").apply { isAccessible = true }.setBoolean(s, true)
        s.stop()
        // The next drive starts, still offline, parked at its start.
        s.start(r, r.polyline.last(), "Davis Depot")
        s.onLocation(at(0.0, 0.0), speedMps = 0.0, accuracyM = 5.0, bearingDeg = 90.0)
        assertEquals(null, s.state.value.nav.backToRoute)
        s.stop()
    }
}
