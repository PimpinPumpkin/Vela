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
import app.vela.core.voice.VoiceGuide
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * A drive whose route was planned from a poor fix (SPEC 4.6, Rerouting, [PoorStart]): nothing of
 * that route is said until a good fix places the car, and a good fix off its line plans again from
 * there at once. Davis fixture: the planned route runs east along Covell Boulevard; the car is
 * really 140 m south of it, where a reroute's answer goes north up Anderson Road and east along
 * Russell Boulevard.
 */
class PoorStartTest {
    private val lat = 38.5610
    private val lng0 = -121.7525
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)
    private val dest = at(2000.0, 0.0)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.US)
    @After fun reset() { TuneOverride.reader = null }

    /** East 2 km along Covell Boulevard, a step halfway. */
    private fun route(): Route {
        val poly = (0..200).map { at(it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 1000.0, 100.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.STRAIGHT, "Continue on Covell Boulevard", at(1000.0, 0.0), 1000.0, 100.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(2000.0, 200.0, null, ms)), 2000.0, 200.0, null)
    }

    /** A reroute's answer from [from]: north up Anderson Road 140 m, then east along Russell
     *  Boulevard to the destination. */
    private fun answer(from: LatLng): Route {
        val fy = (from.lat - lat) * 111_320.0
        val fx = (from.lng - lng0) * mPerDegLng
        val corner = at(fx, 0.0)
        val poly = listOf(from, corner, dest)
        val up = kotlin.math.abs(fy)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head north on Anderson Road", from, up, up / 10.0, road = "Anderson Road"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Russell Boulevard", corner, 2000.0 - fx, 100.0, road = "Russell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        val d = ms.sumOf { it.distanceMeters }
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

    /** A session whose reroutes are answered by [answer], with what it says, asks and notes. */
    private class Rig(val s: NavSession, val asks: AtomicInteger, val lines: MutableList<String>, val notes: MutableList<String>)

    private fun rig(): Rig {
        val asks = AtomicInteger()
        val lines = Collections.synchronizedList(ArrayList<String>())
        val notes = Collections.synchronizedList(ArrayList<String>())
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
        val voice = VoiceGuide(ctx).apply { muted = true; onMuted = { lines += it } }
        val s = NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
        s.onNote = { notes += it }
        return Rig(s, asks, lines, notes)
    }

    /** NavSession's cooldown reads the JVM clock, 0 here: put the start's timers in the past. */
    private fun Rig.pastCooldown() {
        NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
        NavSession::class.java.getDeclaredField("lastRerouteSpokeMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_SPEAK_MIN_MS * 10)
    }

    private fun Rig.fix(e: Double, n: Double, v: Double = 0.0, course: Double? = null, acc: Double = 5.0) =
        s.onLocation(at(e, n), speedMps = v, accuracyM = acc, bearingDeg = course)

    private fun waitFor(what: () -> Boolean) {
        var waited = 0
        while (!what() && waited < 150) { Thread.sleep(20); waited++ }
    }

    @Test fun `a route planned from a wide network fix plans again at the first good fix off its line, and says nothing of it`() {
        val r = rig()
        // Planned from a 1,400 m network fix: no fix good enough for Start's own replan.
        r.s.start(route(), dest, "Davis Depot", originAccuracyM = 1400.0)
        r.pastCooldown()
        assertTrue("${r.lines}", r.lines.isEmpty())
        // A wider fix on the way says nothing either, and decides nothing.
        r.fix(300.0, -120.0, acc = 60.0)
        assertTrue("${r.lines}", r.lines.isEmpty())
        assertEquals("${r.notes}", 0, r.asks.get())
        assertTrue("${r.notes}", r.notes.any { it == "start: planned from a 1400 m fix, nothing said until a good fix" })
        // The first GPS fix, 5 m, 140 m south of the line: planned again from there at once.
        r.fix(300.0, -140.0)
        assertTrue("${r.notes}", r.notes.any { it == "start: planned from a 1400 m fix; good fix 140 m off the line, planning again from here" })
        waitFor { r.s.state.value.route?.maneuvers?.firstOrNull()?.road == "Anderson Road" }
        assertEquals("${r.notes}", 1, r.asks.get())
        assertEquals("start-replan", r.s.lastSwapReason)
        // Rolling north up the new route: its lines, and never one of the first route's.
        var y = -140.0
        repeat(6) { y += 6.0; r.fix(300.0, y, v = 6.0, course = 0.0); Thread.sleep(10) }
        assertTrue("${r.lines}", r.lines.none { "Covell" in it })
        assertTrue("${r.lines}", r.lines.none { it == "Rerouting" })
        assertTrue("${r.lines}", r.lines.any { "Anderson Road" in it || "Russell Boulevard" in it })
        r.s.stop()
    }

    @Test fun `a route planned from a wide fix keeps its route when the good fix is on its line, and guidance starts`() {
        val r = rig()
        r.s.start(route(), dest, "Davis Depot", originAccuracyM = 1400.0)
        r.pastCooldown()
        r.fix(20.0, 30.0, acc = 60.0)
        assertTrue("${r.lines}", r.lines.isEmpty())
        // A 5 m fix at the curb, 4 m from the line: the route stands.
        r.fix(20.0, 4.0)
        assertTrue("${r.notes}", r.notes.any { it == "start: planned from a 1400 m fix; good fix 4 m from the line, guidance on" })
        r.fix(24.0, 2.0, v = 4.0, course = 90.0)
        Thread.sleep(50)
        assertEquals("${r.notes}", 0, r.asks.get())
        assertTrue("${r.lines}", r.lines.any { "Covell Boulevard" in it })
        r.s.stop()
    }

    /** What a session says and notes on [fixes] from a start with [originAccuracyM], the route
     *  never asked again in between. */
    private fun run(originAccuracyM: Double?, from: LatLng?, fixes: List<Triple<Double, Double, Double>>): Triple<List<String>, List<String>, Int> {
        val r = rig()
        r.s.start(route(), dest, "Davis Depot", from = from, originAccuracyM = originAccuracyM)
        r.pastCooldown()
        // East along a lot's aisle at lot pace, then the fixes given (east, north, speed).
        for ((e, n, v) in fixes) { r.fix(e, n, v = v, course = if (v > 0) 90.0 else null); Thread.sleep(5) }
        Thread.sleep(100)
        r.s.stop()
        return Triple(r.lines.toList(), r.notes.toList(), r.asks.get())
    }

    @Test fun `a route planned from a good fix in a lot off its line keeps today's start`() {
        // Parked 60 m north of the street in a lot, then east along the aisle at 4 m/s.
        val lot = (0..15).map { Triple(30.0 + it * 4.0, 60.0, if (it == 0) 0.0 else 4.0) }
        val today = run(null, at(30.0, 60.0), lot)
        val good = run(8.0, at(30.0, 60.0), lot)
        assertEquals(today, good)
        assertEquals(0, good.third)
        assertTrue("${good.second}", good.second.any { it == "start: off the route's line, no reroute until the car reaches it" })
        assertTrue("${good.second}", good.second.none { it.startsWith("start: planned from") })
    }

    @Test fun `with the dial off a route planned from a wide fix starts as today`() {
        TuneOverride.reader = { key -> if (key == "poorStart") 0.0 else null }
        val off = (0..5).map { Triple(300.0, -140.0, 0.0) }
        val today = run(null, null, off)
        val dialOff = run(1400.0, null, off)
        assertEquals(today, dialOff)
        assertEquals(0, dialOff.third)
        assertTrue("${dialOff.second}", dialOff.second.none { it.startsWith("start: planned from") })
        // Today the first fix says the planned route's first step, from the wrong street.
        assertTrue("${dialOff.first}", dialOff.first.any { "Covell Boulevard" in it })
    }

    @Test fun `a GPS that stays wide opens the route after the wait`() {
        val r = rig()
        r.s.start(route(), dest, "Davis Depot", originAccuracyM = Double.POSITIVE_INFINITY)
        r.pastCooldown()
        repeat(PoorStart.WAIT_FIXES - 1) { r.fix(20.0, 3.0, acc = 35.0) }
        assertTrue("${r.lines}", r.lines.isEmpty())
        assertTrue("${r.notes}", r.notes.any { it == "start: planned from no fix, nothing said until a good fix" })
        r.fix(20.0, 3.0, acc = 35.0)
        assertTrue("${r.notes}", r.notes.any { it == "start: planned from no fix; no good fix in ${PoorStart.WAIT_FIXES} fixes, guidance on" })
        r.fix(24.0, 2.0, v = 4.0, course = 90.0, acc = 35.0)
        assertTrue("${r.lines}", r.lines.any { "Covell Boulevard" in it })
        assertEquals(0, r.asks.get())
        r.s.stop()
    }

    @Test fun `the rule's own tests`() {
        // Poor: no fix, or wider than 100 m. A chosen start, a simulated position or 100 m is not.
        assertTrue(PoorStart.poor(Double.POSITIVE_INFINITY))
        assertTrue(PoorStart.poor(1414.0))
        assertTrue(PoorStart.poor(Double.NaN))
        assertFalse(PoorStart.poor(100.0))
        assertFalse(PoorStart.poor(null))
        // The threshold never drops below the 50 m a start's own fix is held to.
        TuneOverride.reader = { key -> if (key == "poorStartAccM") 10.0 else null }
        assertFalse(PoorStart.poor(40.0))
        assertTrue(PoorStart.poor(60.0))
        TuneOverride.reader = null
        // A fix wider than 25 m places nothing until the wait runs out.
        assertEquals(PoorStart.Verdict.WAIT, PoorStart.judge(140.0, 30.0, 3))
        assertEquals(PoorStart.Verdict.NO_GOOD_FIX, PoorStart.judge(140.0, 30.0, PoorStart.WAIT_FIXES))
        // Off the line by more than 40 m past the fix's own accuracy.
        assertEquals(PoorStart.Verdict.OFF_LINE, PoorStart.judge(141.0, 5.6, 1))
        assertEquals(PoorStart.Verdict.ON_LINE, PoorStart.judge(60.0, 25.0, 1))
        assertEquals(PoorStart.Verdict.OFF_LINE, PoorStart.judge(66.0, 25.0, 1))
        assertEquals(PoorStart.Verdict.ON_LINE, PoorStart.judge(40.0, null, 1))
        TuneOverride.reader = { key -> if (key == "poorStartOffM") 100.0 else null }
        assertEquals(PoorStart.Verdict.ON_LINE, PoorStart.judge(100.0, 5.0, 1))
        TuneOverride.reader = { key -> if (key == "poorStart") 0.0 else null }
        assertFalse(PoorStart.poor(1414.0))
        assertEquals("a 1414 m fix", PoorStart.originWords(1414.2))
        assertEquals("no fix", PoorStart.originWords(Double.POSITIVE_INFINITY))
    }
}
