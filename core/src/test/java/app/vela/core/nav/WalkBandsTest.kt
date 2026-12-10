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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A walk's approach lines take a GPX ride's distances (SPEC 4.6, Guidance). With a car's, the far
 * band's 400 m floor made a turn 330 m past the one in hand, four minutes away on foot, due at once,
 * and it was said as that turn's "then": "Turn right, then turn left". Davis fixture: a walk west
 * that turns right after 100 m and left 330 m later.
 */
class WalkBandsTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.ENGLISH)
    @After fun noOverride() { TuneOverride.reader = null }

    private fun walk(): Route {
        val line = (0..10).map { pt(-it * 10.0, 0.0) } + (1..33).map { pt(-100.0, it * 10.0) } + (1..17).map { pt(-100.0 - it * 10.0, 330.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head west", line.first(), 100.0, 71.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right", pt(-100.0, 0.0), 330.0, 236.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", pt(-100.0, 330.0), 170.0, 121.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", line.last(), 0.0, 0.0),
        )
        return Route(line, listOf(RouteLeg(600.0, 428.0, null, ms)), 600.0, 428.0, null, source = RouteSource.OSRM)
    }

    /** Every line the engine says walking the first 110 m at 1.4 m/s. */
    private fun said(shortBands: Boolean): List<String> {
        val r = walk()
        val corridor = NavEngine.offRouteCorridor(TravelMode.WALK, 5.0)
        var st = NavState()
        val out = ArrayList<String>()
        var m = 0.0
        while (m <= 110.0) {
            val p = if (m <= 100.0) pt(-m, 0.0) else pt(-100.0, m - 100.0)
            val (next, ev) = NavEngine.update(
                r, st, p, speedMps = 1.4, movingFloorMps = 0.6, offRouteM = corridor,
                farOffM = NavEngine.farOffDistance(TravelMode.WALK, corridor), bearingDeg = if (m <= 100.0) 270.0 else 0.0,
                headingMinMps = 0.6, trackRide = shortBands,
            )
            st = next
            out += ev.filterIsInstance<NavEvent.Speak>().map { it.text }
            m += 1.4
        }
        return out
    }

    @Test fun `with a car's bands a turn four minutes off is said as the then`() {
        val lines = said(shortBands = false)
        assertTrue("$lines", lines.any { it.contains("then turn left", ignoreCase = true) })
    }

    @Test fun `with a ride's bands the turn in hand is said alone`() {
        val lines = said(shortBands = true)
        assertTrue("$lines", lines.any { it.startsWith("Turn right") })
        assertFalse("$lines", lines.any { it.contains("then turn left", ignoreCase = true) })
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

    /** What the voice says on a walk of [walk] through its first 110 m. */
    private fun walkIt(): List<String> {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, _ ->
            throw AssertionError("unexpected fetch: ${m.name}")
        } as MapDataSource
        val voice = VoiceGuide(ctx).apply { muted = true }
        val said = java.util.Collections.synchronizedList(ArrayList<String>())
        voice.onMuted = { said += it }
        val s = NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
        val r = walk()
        s.start(r, r.polyline.last(), "Davis Depot", mode = TravelMode.WALK)
        var m = 0.0
        while (m <= 110.0) {
            val p = if (m <= 100.0) pt(-m, 0.0) else pt(-100.0, m - 100.0)
            s.onLocation(p, speedMps = 1.4, accuracyM = 5.0, bearingDeg = if (m <= 100.0) 270.0 else 0.0)
            m += 1.4
        }
        s.stop()
        return said.toList()
    }

    @Test fun `a walk says its turn without the one four minutes on`() {
        val lines = walkIt()
        assertTrue("$lines", lines.any { it.startsWith("Turn right") })
        assertFalse("$lines", lines.any { it.contains("then turn left", ignoreCase = true) })
    }

    @Test fun `with the switch off a walk keeps a car's bands`() {
        TuneOverride.reader = { key -> if (key == "walkShortBands") 0.0 else null }
        val lines = walkIt()
        assertTrue("$lines", lines.any { it.contains("then turn left", ignoreCase = true) })
    }
}
