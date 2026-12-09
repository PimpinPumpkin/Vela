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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A walk planned from where the phone was before Start begins a corner or two behind the walker
 * (SPEC 4.3, Walking). The first fix passes those corners without a word; before, the engine said
 * the line at the turn for a corner the walker had already left behind. Davis fixture: the walk
 * sets off 5 m south, turns right to go west 300 m, then left.
 */
class WalkStartTest {
    private val lat0 = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat0))
    private fun pt(e: Double, n: Double) = LatLng(lat0 + n / 111_320.0, lng0 + e / mPerDegLng)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.ENGLISH)
    @After fun noOverride() { TuneOverride.reader = null }

    private fun walk(): Route {
        val line = listOf(pt(30.0, 0.0)) + (0..60).map { pt(30.0 - it * 5.0, -5.0) } + (1..20).map { pt(-270.0, -5.0 - it * 5.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head south", pt(30.0, 0.0), 5.0, 4.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right", pt(30.0, -5.0), 300.0, 214.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", pt(-270.0, -5.0), 100.0, 71.0),
            Maneuver(ManeuverType.ARRIVE, "Arrive at your destination", pt(-270.0, -105.0), 0.0, 0.0),
        )
        return Route(line, listOf(RouteLeg(405.0, 289.0, null, ms)), 405.0, 289.0, null, source = RouteSource.OSRM)
    }

    /** The walker's first fix, on the line 30 m past the right turn, walking west; the second one
     *  a second later. */
    private val first = pt(0.0, -5.0)
    private val second = pt(-1.4, -5.0)

    /** What the engine says on the first two fixes of a walk from [state]. */
    private fun firstUpdates(state: NavState): List<String> {
        val corridor = NavEngine.offRouteCorridor(TravelMode.WALK, 5.0)
        var st = state
        val said = ArrayList<String>()
        for (p in listOf(first, second)) {
            val (next, ev) = NavEngine.update(
                walk(), st, p, imperial = false, speedMps = 1.4, movingFloorMps = 0.6, offRouteM = corridor,
                farOffM = NavEngine.farOffDistance(TravelMode.WALK, corridor), bearingDeg = 270.0, headingMinMps = 0.6,
            )
            st = next
            said += ev.filterIsInstance<NavEvent.Speak>().map { it.text }
        }
        return said
    }

    @Test fun `the first fix said the turn the walker had already made`() {
        val said = firstUpdates(NavState())
        assertTrue("$said", said.any { it.startsWith("Turn right") })
    }

    @Test fun `the turns behind the first fix are passed without a word`() {
        val r = walk()
        val passed = NavEngine.passedAtStart(r, NavState(), first, NavEngine.offRouteCorridor(TravelMode.WALK, 5.0), WalkDials.START_PASS_M, WalkDials.START_PASS_MIN_M)
        assertEquals(2, passed.stepIndex)
        assertEquals(35.0, passed.traveledM, 1.0)
        val said = firstUpdates(passed)
        assertFalse("$said", said.any { it.startsWith("Turn right") })
    }

    @Test fun `a walker at the corner, or off the line, is told as before`() {
        val r = walk()
        val corridor = NavEngine.offRouteCorridor(TravelMode.WALK, 5.0)
        val atCorner = pt(27.0, -5.0) // 3 m past it: still the corner
        val s0 = NavState()
        assertSame(s0, NavEngine.passedAtStart(r, s0, atCorner, corridor, WalkDials.START_PASS_M, WalkDials.START_PASS_MIN_M))
        assertSame(s0, NavEngine.passedAtStart(r, s0, pt(0.0, 60.0), corridor, WalkDials.START_PASS_M, WalkDials.START_PASS_MIN_M))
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

    /** What the voice says when a walk of [walk] starts and its first fix comes in. */
    private fun startWalk(): Pair<List<String>, List<String>> {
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
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        val r = walk()
        s.start(r, r.polyline.last(), "Davis Depot", mode = TravelMode.WALK)
        s.onLocation(first, speedMps = 1.4, accuracyM = 5.0, bearingDeg = 270.0)
        s.onLocation(second, speedMps = 1.4, accuracyM = 5.0, bearingDeg = 270.0)
        s.stop()
        return said.toList() to notes.toList()
    }

    @Test fun `a walk's first fix past a corner says nothing of it`() {
        val (said, notes) = startWalk()
        assertFalse("$said", said.any { it.startsWith("Turn right") })
        assertTrue("$notes", notes.any { it.startsWith("start: the walker is past 1 turn(s)") })
    }

    @Test fun `with the switch off the walk says the corner behind`() {
        TuneOverride.reader = { key -> if (key == "walkStartPass") 0.0 else null }
        val (said, _) = startWalk()
        assertTrue("$said", said.any { it.startsWith("Turn right") })
    }
}
