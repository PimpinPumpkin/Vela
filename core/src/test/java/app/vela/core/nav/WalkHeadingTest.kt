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
import app.vela.core.model.TravelMode
import app.vela.core.voice.VoiceGuide
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A walk leaves its route by distance only (SPEC 4.6, Off route). A walker on the line walking
 * against it was off route by the course rule within three fixes; the foot router, asked again
 * from the walker, answered with the same line pointing the same way, and the rule fired again:
 * "Rerouting" every few seconds for as long as the walker kept going. Davis fixture: a walk west
 * 600 m on a sidewalk, walked east at 1.5 m/s.
 */
class WalkHeadingTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.ENGLISH)
    @After fun noOverride() { TuneOverride.reader = null }

    private fun west(): Route {
        val line = (0..60).map { pt(-it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head west", line.first(), 600.0, 430.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", line.last(), 0.0, 0.0),
        )
        return Route(line, listOf(RouteLeg(600.0, 430.0, null, ms)), 600.0, 430.0, null, source = RouteSource.OSRM)
    }

    /** Reroutes the engine asks for over [n] fixes of a walker [northM] off the line, [eastPerFix]
     *  meters a fix, course [course], with the course rule on or off. */
    private fun reroutes(headingRule: Boolean, n: Int = 25, northM: Double = 2.0, eastPerFix: Double = 1.5, course: Double = 90.0): Int {
        val r = west()
        val corridor = NavEngine.offRouteCorridor(TravelMode.WALK, 5.0)
        var st = NavState()
        var asked = 0
        for (k in 0 until n) {
            val (next, ev) = NavEngine.update(
                r, st, pt(-100.0 + k * eastPerFix, northM), speedMps = 1.5, movingFloorMps = 0.6, offRouteM = corridor,
                farOffM = NavEngine.farOffDistance(TravelMode.WALK, corridor), bearingDeg = course, headingMinMps = 0.6,
                headingRule = headingRule,
            )
            // A reroute the session could not start (its cooldown): the latch is cleared for a
            // retry, as NavSession does (NavState.retryReroute).
            val now = ev.count { it == NavEvent.RerouteNeeded }
            st = if (now > 0) next.copy(offRouteHits = 0, retryReroute = next.offRoute) else next
            asked += now
        }
        return asked
    }

    @Test fun `with the course rule, walking against the line reroutes again and again`() {
        assertTrue(reroutes(headingRule = true) >= 5)
    }

    @Test fun `a walk on its line asks for no reroute, whichever way the walker faces`() {
        assertEquals(0, reroutes(headingRule = false))
    }

    @Test fun `a walk that leaves its line by distance still reroutes`() {
        // 40 m north of the line and walking away from it: outside the walking corridor.
        assertTrue(reroutes(headingRule = false, northM = 40.0, eastPerFix = 0.0, course = 0.0) >= 1)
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

    /** The session's notes for a walk of [west] walked east on its line for 20 s. */
    private fun walkAgainst(): List<String> {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        // The JVM's clock reads 0: every reroute is inside the cooldown and nothing is fetched.
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, _ ->
            throw AssertionError("unexpected fetch: ${m.name}")
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        val r = west()
        s.start(r, r.polyline.last(), "Davis Depot", mode = TravelMode.WALK)
        for (k in 0 until 20) s.onLocation(pt(-100.0 + k * 1.5, 2.0), speedMps = 1.5, accuracyM = 5.0, bearingDeg = 90.0)
        s.stop()
        return notes.toList()
    }

    @Test fun `a walk walked against its line says no rerouting`() {
        val notes = walkAgainst()
        assertTrue("$notes", notes.none { it.startsWith("off-route -> rerouting") })
    }

    @Test fun `with the switch off the course counts again`() {
        TuneOverride.reader = { key -> if (key == "walkDistanceOnly") 0.0 else null }
        val notes = walkAgainst()
        assertTrue("$notes", notes.count { it.startsWith("off-route -> rerouting") } >= 2)
    }
}
