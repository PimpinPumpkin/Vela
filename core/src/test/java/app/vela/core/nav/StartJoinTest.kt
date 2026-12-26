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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * A drive that starts in a parking lot beside its route (SPEC 4.6, Rerouting, [StartJoin]): no
 * "Rerouting" while the car finds its way out to the road, and the usual off-route rules once it
 * has reached the route or gone another way. Davis fixture: the route runs east along Covell
 * Boulevard from the lot's exit, the lot lies north of it.
 */
class StartJoinTest {
    private val lat = 38.5610
    private val lng0 = -121.7525
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)
    private val dest = at(2000.0, 0.0)

    @Before fun english() = NavStringsRegistry.setLocale(Locale.US)
    @After fun reset() { TuneOverride.reader = null }

    /** East 2 km along the street, a right turn halfway. */
    private fun route(): Route {
        val poly = (0..200).map { at(it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 1000.0, 100.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.STRAIGHT, "Continue on Covell Boulevard", at(1000.0, 0.0), 1000.0, 100.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(2000.0, 200.0, null, ms)), 2000.0, 200.0, null)
    }

    /** A fix: east and north in meters, speed m/s, course degrees. */
    private class Fix(val e: Double, val n: Double, val v: Double, val course: Double, val acc: Double = 5.0)

    /** Out of the lot: east along its aisle 70 m north of the street, south down the exit lane,
     *  then east along the street to 600 m, at lot pace and then 12 m/s. */
    private val outOfTheLot: List<Fix> =
        (0..22).map { Fix(30.0 + it * 4.0, 70.0, 4.0, 90.0) } +
            (1..17).map { Fix(120.0, 70.0 - it * 4.0, 4.0, 180.0) } +
            (1..40).map { Fix(120.0 + it * 12.0, 0.0, 12.0, 90.0) }

    /** Each fix through the engine as a drive runs it, from [start]: the index of every fix that
     *  asked for a reroute, and the state at the end. */
    private fun drive(fixes: List<Fix>, start: NavState = NavState(joinPending = true)): Pair<List<Int>, NavState> {
        var st = start
        val asked = ArrayList<Int>()
        fixes.forEachIndexed { i, f ->
            val (s, ev) = NavEngine.update(
                route(), st, at(f.e, f.n), speedMps = f.v, offRouteM = NavEngine.offRouteCorridor(app.vela.core.model.TravelMode.DRIVE, f.acc),
                farOffM = NavEngine.farOffDistance(app.vela.core.model.TravelMode.DRIVE, NavEngine.offRouteCorridor(app.vela.core.model.TravelMode.DRIVE, f.acc)),
                bearingDeg = f.course.takeIf { f.acc <= NavEngine.HEADING_MAX_ACC_M }, cornerQuiet = true, accuracyM = f.acc,
            )
            if (ev.any { it == NavEvent.RerouteNeeded }) asked += i
            st = s
        }
        return asked to st
    }

    @Test fun `leaving the lot it started in does not reroute`() {
        val (asked, st) = drive(outOfTheLot)
        assertEquals(emptyList<Int>(), asked)
        assertFalse("joined once on the street", st.joinPending)
        assertFalse(st.offRoute)
        // The same drive without the rule was rerouted on its third fix in the lot.
        val (before, _) = drive(outOfTheLot, NavState())
        assertEquals("$before", 1, before.first())
        TuneOverride.reader = { key -> if (key == "startJoin") 0.0 else null }
        assertEquals(before, drive(outOfTheLot).first)
    }

    @Test fun `a wrong turn after the car has reached the route reroutes as before`() {
        val wrong = outOfTheLot + (1..10).map { Fix(600.0, it * 12.0, 12.0, 0.0) }
        val (asked, _) = drive(wrong)
        assertTrue("$asked", asked.isNotEmpty() && asked.first() > outOfTheLot.lastIndex)
        // The second fix past the corner, as without the rule.
        assertEquals("$asked", outOfTheLot.lastIndex + 2, asked.first())
    }

    @Test fun `leaving the lot another way at road speed reroutes once it is driving away`() {
        // North out of the lot's back exit and away up the next street at 12 m/s.
        val away = (0..5).map { Fix(30.0, 70.0 + it * 4.0, 4.0, 0.0) } + (1..20).map { Fix(30.0, 90.0 + it * 12.0, 12.0, 0.0) }
        val (asked, _) = drive(away)
        assertTrue("$asked", asked.isNotEmpty())
        // About two fixes after it reaches road speed, well short of 300 m from the route's start.
        assertTrue("$asked", asked.first() in 6..9)
    }

    @Test fun `a car that has not reached the route when the grace runs out is rerouted`() {
        // Round and round the lot at lot pace, never nearer the street than 50 m.
        val circling = (0 until 100).map { i ->
            val a = Math.toRadians(i * 12.0)
            Fix(60.0 + 20.0 * Math.cos(a), 75.0 + 20.0 * Math.sin(a), 3.0, (360.0 - i * 12.0 + 360.0) % 360.0)
        }
        val (asked, _) = drive(circling)
        assertTrue("$asked", asked.isNotEmpty())
        assertTrue("$asked", asked.first() in StartJoin.GRACE_S - 1..StartJoin.GRACE_S + 3)
        TuneOverride.reader = { key -> if (key == "startJoinS") 30.0 else null }
        assertTrue(drive(circling).first.first() in 29..33)
    }

    @Test fun `a car that starts on the line the wrong way is rerouted as before`() {
        val west = (0..8).map { Fix(300.0 - it * 8.0, 3.0, 8.0, 270.0) }
        val (asked, st) = drive(west)
        assertEquals(drive(west, NavState()).first, asked)
        assertTrue("$asked", asked.isNotEmpty())
        assertFalse(st.joinPending)
    }

    /** Whether a drive still has not reached its line after one more fix ([StartJoin.next]). */
    private fun pending(
        fixes: Int, nearest: Double, off: Double, withLine: Boolean, v: Double, toStart: Double,
        acc: Double? = 5.0, startM: Double = if (fixes > 0) 60.0 else -1.0, onStreet: Int = 0,
    ) = StartJoin.next(
        NavState(joinPending = true, joinFixes = fixes, joinOffM = nearest, joinJudged = fixes > 0, joinStartM = startM, joinOnStreet = onStreet),
        off, acc, withLine, v, toStart,
    ).joinPending

    @Test fun `the rule's own tests`() {
        // First fix on the line: on the route, whatever the course.
        assertFalse(pending(0, -1.0, 8.0, withLine = false, v = 6.0, toStart = 50.0))
        // First fix at road speed: on a road, not in a lot.
        assertFalse(pending(0, -1.0, 50.0, withLine = false, v = 15.0, toStart = 50.0))
        // First fix in the lot, parked or crawling: waits.
        assertTrue(pending(0, -1.0, 60.0, withLine = false, v = 0.0, toStart = 60.0))
        assertTrue(pending(0, -1.0, 60.0, withLine = false, v = 4.0, toStart = 60.0))
        // A first fix too wide to tell says nothing either way; the first good one decides.
        assertTrue(pending(0, -1.0, 25.0, withLine = false, v = 0.0, toStart = 25.0, acc = 35.0))
        assertFalse(StartJoin.next(NavState(joinPending = true, joinFixes = 1, joinOffM = 25.0), 3.0, 5.0, false, 0.0, 25.0).joinPending)
        // Reached the line moving its way.
        assertFalse(pending(12, 30.0, 15.0, withLine = true, v = 6.0, toStart = 80.0))
        // Waiting at the lot's exit 17 m from the line, or crossing the line out of the exit lane: still waits.
        assertTrue(pending(40, 17.0, 17.0, withLine = false, v = 0.0, toStart = 50.0))
        assertTrue(pending(41, 17.0, 11.0, withLine = false, v = 6.0, toStart = 55.0))
        // On the street at speed against the line for a second fix: a wrong way, not a lot.
        assertFalse(pending(42, 11.0, 4.0, withLine = false, v = 7.0, toStart = 60.0, onStreet = 1))
        // Gone another way: far from where it started, 40 m farther than its nearest at road
        // speed, or 90 m farther at any speed.
        assertFalse(pending(12, 200.0, 210.0, withLine = false, v = 3.0, toStart = 370.0, startM = 60.0))
        assertFalse(pending(12, 35.0, 80.0, withLine = false, v = 9.0, toStart = 120.0))
        assertFalse(pending(12, 35.0, 130.0, withLine = false, v = 5.0, toStart = 140.0))
        // Not yet: 40 m farther at lot pace, or a meter farther at road speed (the projection moving).
        assertTrue(pending(12, 35.0, 80.0, withLine = false, v = 5.0, toStart = 120.0))
        assertTrue(pending(12, 49.0, 50.3, withLine = false, v = 10.5, toStart = 48.0))
        // A lot 400 m from the route's first point keeps its grace: the distance counts from where the car started.
        assertTrue(pending(12, 60.0, 62.0, withLine = false, v = 4.0, toStart = 420.0, startM = 400.0))
        // The grace.
        assertFalse(pending(StartJoin.GRACE_S - 1, 60.0, 60.0, withLine = false, v = 3.0, toStart = 60.0))
        TuneOverride.reader = { key -> if (key == "startJoin") 0.0 else null }
        assertFalse(pending(0, -1.0, 60.0, withLine = false, v = 0.0, toStart = 60.0))
    }

    @Test fun `a car started off the street that drives it the wrong way is rerouted within a few fixes`() {
        // Parked 25 m north of the street, then out onto it, west against the route at 7 m/s.
        val wrong = (0..2).map { Fix(300.0, 25.0, 0.0, 180.0) } + listOf(Fix(300.0, 12.0, 4.0, 200.0)) +
            (1..15).map { Fix(300.0 - it * 7.0, 3.0, 7.0, 270.0) }
        val (asked, _) = drive(wrong)
        assertTrue("$asked", asked.isNotEmpty() && asked.first() <= 9)
        // Out the lot's back exit, north at 6 m/s: once 90 m farther from the street than it was.
        val back = (0..40).map { Fix(30.0, 70.0 + it * 6.0, 6.0, 0.0) }
        val (backAsked, _) = drive(back)
        assertTrue("$backAsked", backAsked.isNotEmpty() && backAsked.first() <= 18)
        // Down the exit lane, then west on the route's own street at 12 m/s.
        val lane = (0..10).map { Fix(120.0, 70.0 - it * 6.0, 4.0, 180.0) } + (1..12).map { Fix(120.0 - it * 12.0, 2.0, 12.0, 270.0) }
        val (laneAsked, _) = drive(lane)
        assertTrue("$laneAsked", laneAsked.isNotEmpty() && laneAsked.first() <= 11 + 5)
    }

    @Test fun `a car beside the street going the wrong way is rerouted within a few fixes, one in an aisle going its way is not`() {
        // Parked 25 m north of the street's line, then west along a road beside it, against the
        // route, at 7 m/s: inside the off-route corridor, outside the 20 m of the street itself.
        val beside = (0..2).map { Fix(300.0, 25.0, 0.0, 0.0) } + (1..20).map { Fix(300.0 - it * 7.0, 25.0, 7.0, 270.0) }
        val (asked, _) = drive(beside)
        assertTrue("$asked", asked.isNotEmpty() && asked.first() <= 3 + 4)
        // The same with the rule's count set high waits much longer: the count is what ends it.
        TuneOverride.reader = { key -> if (key == "startJoinWrongFixes") 10.0 else null }
        val (slow, _) = drive(beside)
        assertTrue("$slow $asked", slow.isEmpty() || slow.first() > asked.first())
        TuneOverride.reader = null
        // East along an aisle 25 m from the street, the route's way, at 7 m/s: still on its way.
        val aisle = (0..2).map { Fix(100.0, 25.0, 0.0, 0.0) } + (1..20).map { Fix(100.0 + it * 7.0, 25.0, 7.0, 90.0) }
        assertEquals(emptyList<Int>(), drive(aisle).first)
    }

    @Test fun `a wide corridor from a poor fix does not reach a lot's frontage aisle`() {
        // 55 m off the line against its way at 6 m/s, with a corridor of 78 m from a 30 m fix:
        // past WRONG_WAY_MAX_M, so the wrong-way count does not run.
        val s0 = NavState(joinPending = true, joinFixes = 10, joinOffM = 55.0, joinJudged = true)
        val s1 = StartJoin.next(s0, 55.0, 30.0, true, 6.0, 40.0, offLineDeg = 180.0, corridorM = 78.0)
        assertEquals(0, s1.joinWrong)
        // 30 m off, the same: inside the cap, it counts.
        val s2 = StartJoin.next(s0, 30.0, 30.0, true, 6.0, 40.0, offLineDeg = 180.0, corridorM = 78.0)
        assertEquals(1, s2.joinWrong)
    }

    @Test fun `a good fix that comes late does not decide as if it were the start`() {
        // Six wide fixes, then a good one on the line, parked: not where the car started, so not
        // taken as a start on the street; the car joins when it moves along the line.
        val late = StartJoin.next(NavState(joinPending = true, joinFixes = 6, joinOffM = 30.0, joinJudged = false), 3.0, 5.0, false, 0.0, 40.0)
        assertTrue(late.joinPending)
        // Within the first five, it still does.
        assertFalse(StartJoin.next(NavState(joinPending = true, joinFixes = 3, joinOffM = 30.0, joinJudged = false), 3.0, 5.0, false, 0.0, 40.0).joinPending)
    }

    @Test fun `a first fix too wide to place does not start the drive off its street`() {
        // At the curb, a first fix 35 m wide reads 25 m off; the next ones are good and on the
        // street, west against the route at 6 m/s: rerouted as a car started on the street is.
        val curb = listOf(Fix(300.0, 25.0, 0.0, 0.0, acc = 35.0)) + (1..10).map { Fix(300.0 - it * 6.0, 2.0, 6.0, 270.0) }
        val (asked, st) = drive(curb)
        assertFalse(st.joinPending)
        assertTrue("$asked", asked.isNotEmpty() && asked.first() <= 4)
    }

    @Test fun `a car waiting at the lot's exit has not reached the route until it pulls out along it`() {
        // Out of the aisle to the exit, 17 m short of the street's line, a wait, then a right turn
        // onto the street: the course swings from across the street to along it.
        val exit = (0..22).map { Fix(30.0 + it * 4.0, 70.0, 4.0, 90.0) } +
            (1..13).map { Fix(120.0, 70.0 - it * 4.0, 4.0, 180.0) } +
            (1..20).map { Fix(120.0, 17.0, 0.0, 180.0) } +
            listOf(Fix(123.0, 12.0, 5.0, 150.0), Fix(128.0, 6.0, 6.0, 120.0), Fix(135.0, 2.0, 7.0, 100.0)) +
            (1..20).map { Fix(135.0 + it * 10.0, 0.0, 10.0, 90.0) }
        val (asked, st) = drive(exit)
        assertEquals(emptyList<Int>(), asked)
        assertFalse(st.joinPending)
        // Without the rule the aisle rerouted, and taken as joined while it waited, the turn out did.
        assertTrue(drive(exit, NavState()).first.isNotEmpty())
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

    /** On from [from] the way the car goes, 200 m north of the street or 1.5 km south of it,
     *  then east and back to [dest]'s street: a reroute's answer. */
    private fun answer(from: LatLng): Route {
        val fy = (from.lat - lat) * 111_320.0
        val fx = (from.lng - lng0) * mPerDegLng
        // South of the street the first turn is 1.5 km on: far enough that a start would say an opener.
        val dy = if (fy >= 0.0) 200.0 else -1500.0
        val poly = listOf(from, at(fx, fy + dy), at(2000.0, fy + dy), dest)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, if (dy > 0) "Head north" else "Head south", from, kotlin.math.abs(dy), kotlin.math.abs(dy) / 10.0),
            Maneuver(if (dy > 0) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT, "Turn onto Russell Boulevard", poly[1], 2000.0 - fx, 100.0, road = "Russell Boulevard"),
            Maneuver(if (dy > 0) ManeuverType.TURN_RIGHT else ManeuverType.TURN_LEFT, "Turn onto Anderson Road", poly[2], kotlin.math.abs(fy + dy), 20.0, road = "Anderson Road"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        val d = ms.sumOf { it.distanceMeters }
        return Route(poly, listOf(RouteLeg(d, d / 10.0, null, ms)), d, d / 10.0, null)
    }

    private fun session(asks: AtomicInteger, lines: MutableList<String>): NavSession {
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
        return NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
    }

    @Test fun `a drive started in a lot says no Rerouting on its way out, and does after a wrong turn`() {
        val asks = AtomicInteger()
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = session(asks, lines)
        s.onNote = { notes += it }
        // Start pressed 70 m from the street: within START_REPLAN_M, so the route stands.
        s.start(route(), dest, "Davis Depot", from = at(30.0, 70.0))
        assertTrue(s.state.value.nav.joinPending)
        for (f in outOfTheLot) s.onLocation(at(f.e, f.n), speedMps = f.v, accuracyM = 5.0, bearingDeg = f.course)
        assertEquals("$notes", 0, asks.get())
        assertTrue("$lines", lines.none { it == "Rerouting" })
        assertTrue("$notes", notes.any { it == "start: off the route's line, no reroute until the car reaches it" })
        assertTrue("$notes", notes.any { it == "start: on the route's line, off-route rules on" })
        // NavSession's cooldown reads the JVM clock, 0 here: put the start's timers in the past.
        NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
        NavSession::class.java.getDeclaredField("lastRerouteSpokeMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_SPEAK_MIN_MS * 10)
        // A wrong turn north off the street.
        var y = 0.0
        while (asks.get() == 0 && y < 200.0) { y += 12.0; s.onLocation(at(600.0, y), speedMps = 12.0, accuracyM = 5.0, bearingDeg = 0.0); Thread.sleep(20) }
        assertEquals("$notes", 1, asks.get())
        assertTrue("$lines", lines.any { it == "Rerouting" })
        s.stop()
    }

    @Test fun `a drive started rolling away from its route plans again without Rerouting`() {
        val asks = AtomicInteger()
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = session(asks, lines)
        s.onNote = { notes += it }
        // Start pressed at 20 m/s on a road 130 m south of the route's start, going away from it.
        s.start(route(), dest, "Davis Depot", from = at(-50.0, -120.0), fromCourseDeg = 180.0)
        NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
        NavSession::class.java.getDeclaredField("lastRerouteSpokeMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_SPEAK_MIN_MS * 10)
        var y = -120.0
        while (asks.get() == 0 && y > -400.0) { y -= 20.0; s.onLocation(at(-50.0, y), speedMps = 20.0, accuracyM = 5.0, bearingDeg = 180.0); Thread.sleep(20) }
        assertEquals("$notes", 1, asks.get())
        var waited = 0
        while (s.state.value.route?.maneuvers?.firstOrNull()?.instruction != "Head south" && waited < 150) { Thread.sleep(20); waited++ }
        assertEquals("Head south", s.state.value.route?.maneuvers?.firstOrNull()?.instruction)
        assertTrue("$lines", lines.none { it == "Rerouting" })
        assertTrue("$notes", notes.any { it == "start: the car has not been on the route, planning again from here quietly" })
        // Rolling along the new route, the car hears no opener for it ("Head south"), only the
        // drive's own from the start, and then the turn ahead, as a rolling start does.
        repeat(3) { k -> s.onLocation(at(-50.0, y - 20.0 * (k + 1)), speedMps = 20.0, accuracyM = 5.0, bearingDeg = 180.0); Thread.sleep(20) }
        assertEquals("$lines", 1, lines.count { it.startsWith("Head ") })
        assertTrue("$lines", lines.none { it == "Head south" || it.startsWith("Starting") })
        assertTrue("$lines", lines.any { "Russell Boulevard" in it })
        // Off with the dial: the same start says it.
        s.stop()
        TuneOverride.reader = { key -> if (key == "startQuiet") 0.0 else null }
        val asks2 = AtomicInteger()
        val lines2 = java.util.Collections.synchronizedList(ArrayList<String>())
        val s2 = session(asks2, lines2)
        s2.start(route(), dest, "Davis Depot", from = at(-50.0, -120.0), fromCourseDeg = 180.0)
        NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s2, -NavSession.REROUTE_COOLDOWN_MS * 10)
        NavSession::class.java.getDeclaredField("lastRerouteSpokeMs").apply { isAccessible = true }.setLong(s2, -NavSession.REROUTE_SPEAK_MIN_MS * 10)
        y = -120.0
        while (asks2.get() == 0 && y > -400.0) { y -= 20.0; s2.onLocation(at(-50.0, y), speedMps = 20.0, accuracyM = 5.0, bearingDeg = 180.0); Thread.sleep(20) }
        assertTrue("$lines2", lines2.any { it == "Rerouting" })
        s2.stop()
    }

    @Test fun `a lot start whose grace runs out plans again quietly`() {
        val asks = AtomicInteger()
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = session(asks, lines)
        s.onNote = { notes += it }
        s.start(route(), dest, "Davis Depot", from = at(60.0, 75.0))
        NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
        NavSession::class.java.getDeclaredField("lastRerouteSpokeMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_SPEAK_MIN_MS * 10)
        // Round and round the lot at lot pace past the 90 s grace: the reroute that follows is
        // still the start's own, counted in fixes as the grace is.
        var i = 0
        while (asks.get() == 0 && i < 110) {
            val a = Math.toRadians(i * 12.0)
            s.onLocation(at(60.0 + 20.0 * Math.cos(a), 75.0 + 20.0 * Math.sin(a)), speedMps = 3.0, accuracyM = 5.0, bearingDeg = (360.0 - i * 12.0 + 360.0) % 360.0)
            i++
            if (i > 88) Thread.sleep(20)
        }
        assertEquals("$notes", 1, asks.get())
        assertTrue("$lines", lines.none { it == "Rerouting" })
        assertTrue("$notes", notes.any { it == "start: the car has not been on the route, planning again from here quietly" })
        s.stop()
    }

    @Test fun `an aisle inside the off-route corridor is not the route, so the replan stays quiet`() {
        val asks = AtomicInteger()
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = session(asks, lines)
        s.onNote = { notes += it }
        s.start(route(), dest, "Davis Depot", from = at(60.0, 28.0))
        NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
        NavSession::class.java.getDeclaredField("lastRerouteSpokeMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_SPEAK_MIN_MS * 10)
        // Moving along the aisle 28 m from the street, inside the 34 m corridor of an 8 m fix, then
        // round the lot past the grace.
        for (i in 0 until 10) s.onLocation(at(60.0 + i * 3.0, 28.0), speedMps = 3.0, accuracyM = 8.0, bearingDeg = 90.0)
        assertTrue("still on its way out", s.state.value.nav.joinPending && s.state.value.nav.onRouteStreak >= 1)
        var i = 0
        while (asks.get() == 0 && i < 100) {
            val a = Math.toRadians(i * 12.0)
            s.onLocation(at(60.0 + 20.0 * Math.cos(a), 75.0 + 20.0 * Math.sin(a)), speedMps = 3.0, accuracyM = 5.0, bearingDeg = (360.0 - i * 12.0 + 720.0) % 360.0)
            i++
            if (i > 78) Thread.sleep(20)
        }
        assertEquals("$notes", 1, asks.get())
        assertTrue("$lines", lines.none { it == "Rerouting" })
        s.stop()
    }

    /** From [from] on along the aisle to the lot's far exit, down it, and along the route's street. */
    private fun farExit(from: LatLng): Route {
        val fy = (from.lat - lat) * 111_320.0
        val x = (from.lng - lng0) * mPerDegLng
        val out = x + 60.0
        val poly = listOf(from, at(out, fy)) + (0..((2000.0 - out) / 10).toInt()).map { at(out + it * 10.0, 0.0) } + dest
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east", from, 60.0, 10.0),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right at the far exit", at(out, fy), fy, 10.0),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Covell Boulevard", at(out, 0.0), 2000.0 - out, 180.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        val d = ms.sumOf { it.distanceMeters }
        return Route(poly, listOf(RouteLeg(d, 200.0, null, ms)), d, 200.0, null)
    }

    /** East along the aisle [aisleM] north of the street from x = 60, with one re-check once the car
     *  is [recheckAt] m along, answered by [farExit]. */
    private fun aisle(aisleM: Double, recheckAt: Double): Pair<NavSession, List<String>> {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            listOf(farExit(args[0] as LatLng))
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(route(), dest, "Davis Depot", from = at(60.0, aisleM))
        val clock = NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }
        clock.setLong(s, Long.MAX_VALUE / 2)
        var m = 0.0
        while (m < recheckAt) { m += 4.0; s.onLocation(at(60.0 + m, aisleM), speedMps = 4.0, accuracyM = 5.0, bearingDeg = 90.0) }
        clock.setLong(s, -10_000_000L)
        val end = System.currentTimeMillis() + 4000
        while (notes.none { "took the re-check's" in it || "recheck: kept" in it } && System.currentTimeMillis() < end) {
            m += 1.0; s.onLocation(at(60.0 + m, aisleM), speedMps = 4.0, accuracyM = 5.0, bearingDeg = 90.0); Thread.sleep(50)
        }
        return s to notes
    }

    @Test fun `a re-check on the way out of a lot by another exit brings that exit's route`() {
        val (s, notes) = aisle(40.0, 60.0)
        val now = s.state.value.route!!
        s.stop()
        assertTrue("$notes", notes.any { "start: the car has not reached the route, took the re-check's" in it })
        assertEquals("Turn right at the far exit", now.maneuvers[1].instruction)
        assertTrue("$notes", notes.none { "off-route" in it })
    }

    @Test fun `a car that has barely moved, or the dial at 0, keeps the route it started on`() {
        val (parked, notes) = aisle(40.0, 8.0)
        assertTrue("$notes", notes.none { "took the re-check's" in it } && parked.state.value.route!!.maneuvers.size == 3)
        parked.stop()
        TuneOverride.reader = { key -> if (key == "startRecheck") 0.0 else null }
        val (off, offNotes) = aisle(40.0, 60.0)
        assertTrue("$offNotes", offNotes.none { "took the re-check's" in it } && off.state.value.route!!.maneuvers.size == 3)
        off.stop()
    }

    @Test fun `a deep lot gets one quiet replan, and no new grace with it`() {
        val asks = AtomicInteger()
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = session(asks, lines)
        s.onNote = { notes += it }
        fun clear() {
            NavSession::class.java.getDeclaredField("lastRerouteAdoptMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
            NavSession::class.java.getDeclaredField("lastRerouteSpokeMs").apply { isAccessible = true }.setLong(s, -NavSession.REROUTE_SPEAK_MIN_MS * 10)
        }
        // Parked 30 m north of the street, then north to the back of a lot 160 m deep at 4 m/s.
        s.start(route(), dest, "Davis Depot", from = at(30.0, 30.0))
        clear()
        var y = 30.0
        while (asks.get() == 0 && y < 200.0) { y += 4.0; s.onLocation(at(30.0, y), speedMps = 4.0, accuracyM = 5.0, bearingDeg = 0.0); Thread.sleep(10) }
        assertEquals("$notes", 1, asks.get())
        var waited = 0
        while (s.state.value.route?.maneuvers?.firstOrNull()?.instruction != "Head north" && waited < 150) { Thread.sleep(20); waited++ }
        assertEquals("Head north", s.state.value.route?.maneuvers?.firstOrNull()?.instruction)
        assertTrue("$lines", lines.none { it == "Rerouting" })
        // The replan's route goes on counting the start's fixes: no new 90 s grace.
        assertTrue("${s.state.value.nav.joinFixes}", s.state.value.nav.joinFixes >= 20)
        // East along the back of the lot, off the new route: the next reroute says so.
        clear()
        var x = 30.0
        while (asks.get() == 1 && x < 600.0) { x += 4.0; s.onLocation(at(x, y), speedMps = 4.0, accuracyM = 5.0, bearingDeg = 90.0); Thread.sleep(10) }
        assertEquals("$notes", 2, asks.get())
        Thread.sleep(100)
        assertTrue("$lines", lines.any { it == "Rerouting" })
        assertEquals("$notes", 1, notes.count { it == "start: the car has not been on the route, planning again from here quietly" })
        s.stop()
    }

    @Test fun `a drive started on the street starts on its route`() {
        val asks = AtomicInteger()
        val lines = java.util.Collections.synchronizedList(ArrayList<String>())
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        val s = session(asks, lines)
        s.onNote = { notes += it }
        s.start(route(), dest, "Davis Depot", from = at(0.0, 3.0))
        s.onLocation(at(0.0, 3.0), speedMps = 0.0, accuracyM = 5.0, bearingDeg = null)
        assertFalse(s.state.value.nav.joinPending)
        assertNull("$notes", notes.firstOrNull { it.startsWith("start: off the route") })
        s.stop()
    }
}
