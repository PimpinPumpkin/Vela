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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * The wait at a stop (SPEC 4.6, Stops): reaching a stop holds the next leg until Continue, the end
 * of the wait or the car driving off, and the leg then starts with its first line. Davis fixture:
 * east on Covell Boulevard with a stop at 600 m, left onto Oak Avenue at 900 m, north to the end.
 */
class StopWaitTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double = 0.0) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)
    private val dest = at(900.0, 600.0)
    private val coop = NavSession.NavStop(at(600.0), "Davis Food Co-op")

    private fun route(): Route {
        val poly = (0..90).map { at(it * 10.0) } + (1..60).map { at(900.0, it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 900.0, 90.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Avenue", at(900.0), 600.0, 60.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(1500.0, 150.0, null, ms)), 1500.0, 150.0, null)
    }

    /** From [from] north 200 m, then east onto Elm Street to [dest]'s street and north to it. */
    private fun answer(from: LatLng): Route {
        val fy = (from.lat - lat) * 111_320.0
        val fx = (from.lng - lng0) * mPerDegLng
        val poly = listOf(from, at(fx, fy + 200.0), at(900.0, fy + 200.0), dest)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head north on Pine Street", from, 200.0, 20.0, road = "Pine Street"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto Elm Street", poly[1], 900.0 - fx, 30.0, road = "Elm Street"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Avenue", poly[2], 400.0 - fy, 40.0, road = "Oak Avenue"),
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

    private val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    private val notes = java.util.Collections.synchronizedList(ArrayList<String>())
    private val asks = AtomicInteger()
    private var now = 1_000_000L

    /** A session whose clock is [now]. A directions fetch (a stops edit) answers [answer]. */
    private fun session(replay: Boolean = true): NavSession {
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
        return NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply {
            liveRechecks = false
            replayMode = replay
            clockMs = { now }
            onNote = { notes += it }
        }
    }

    private fun fix(s: NavSession, eastM: Double, speed: Double, northM: Double = 0.0, bearing: Double = 90.0) {
        s.onLocation(at(eastM, northM), speedMps = speed, accuracyM = 5.0, bearingDeg = bearing)
        now += 1000L
    }

    /** East at 10 m/s from the start until the stop is reached. */
    private fun driveToStop(s: NavSession) {
        var x = 0.0
        while (s.state.value.atStop == null && x < 700.0) { fix(s, x, 10.0); x += 10.0 }
        assertNotNull("the stop should be reached: $notes", s.state.value.atStop)
    }

    /** Brake into the stop (four fixes) and stand at it for [seconds]. */
    private fun standAtStop(s: NavSession, seconds: Int) {
        for ((x, v) in listOf(588.0 to 8.0, 594.0 to 6.0, 598.0 to 4.0, 601.0 to 3.0)) fix(s, x, v)
        stand(s, seconds)
    }

    private fun stand(s: NavSession, seconds: Int) = repeat(seconds) { fix(s, 602.0, 0.0) }

    @Before fun english() = NavStringsRegistry.setLocale(Locale.ENGLISH)

    @After fun noDials() {
        TuneOverride.reader = null
    }

    @Test fun `reaching a stop holds the next leg, and Continue says its first line`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        val st = s.state.value
        assertTrue(st.paused)
        assertEquals("Davis Food Co-op", st.atStop!!.label)
        assertEquals(30_000L, st.atStop!!.waitMs)
        assertEquals("You've reached Davis Food Co-op", lines.last())
        val before = lines.size
        standAtStop(s, 20)
        assertEquals("the wait says nothing: ${lines.drop(before)}", before, lines.size)
        assertNotNull(s.state.value.atStop)
        s.continueFromStop()
        assertNull(s.state.value.atStop)
        assertFalse(s.state.value.paused)
        val said = lines.drop(before)
        assertEquals("$said", 1, said.size)
        assertEquals("In 300 meters, Turn left onto Oak Avenue", said.single())
        s.stop()
    }

    @Test fun `the wait runs out by itself and the next leg starts`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        standAtStop(s, 25)
        assertNotNull("still waiting after 29 s: $notes", s.state.value.atStop)
        val before = lines.size
        stand(s, 2)
        assertNull("the wait should have run out: $notes", s.state.value.atStop)
        assertTrue(notes.any { it == "next leg started: the wait ran out" })
        assertTrue("${lines.drop(before)}", lines.drop(before).single().endsWith("Turn left onto Oak Avenue"))
        s.stop()
    }

    @Test fun `with no fix coming in, the wait still runs out on its own clock`() {
        TuneOverride.reader = { k -> if (k == "stopContinueS") 1.0 else null }
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        assertEquals(1_000L, s.state.value.atStop!!.waitMs)
        val until = System.currentTimeMillis() + 3_000L
        while (s.state.value.atStop != null && System.currentTimeMillis() < until) Thread.sleep(50)
        assertNull("$notes", s.state.value.atStop)
        assertFalse(s.state.value.paused)
        s.stop()
    }

    @Test fun `a car that keeps going is guided again 50 m past the stop`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        var x = (s.state.value.nav.traveledM / 10.0).toInt() * 10.0 + 10.0
        while (x <= 640.0) { fix(s, x, 10.0); x += 10.0 }
        assertNotNull("50 m from the stop is not yet away: $notes", s.state.value.atStop)
        while (x <= 670.0) { fix(s, x, 10.0); x += 10.0 }
        assertNull("$notes", s.state.value.atStop)
        assertTrue("$notes", notes.any { it.startsWith("next leg started: the car drove off") })
        assertTrue("$lines", lines.last().contains("Oak Avenue"))
        s.stop()
    }

    @Test fun `braking into the stop does not end the wait, pulling away from it does`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        standAtStop(s, 5)
        assertNotNull("$notes", s.state.value.atStop)
        // Pulling away at 3 m/s, still within 50 m of the stop.
        fix(s, 604.0, 3.0); fix(s, 607.0, 3.0)
        assertNotNull("$notes", s.state.value.atStop)
        fix(s, 610.0, 3.0)
        assertNull("$notes", s.state.value.atStop)
        assertTrue("$notes", notes.any { it == "next leg started: the car is moving again" })
        s.stop()
    }

    @Test fun `Resume on the bar or the notification during the wait is Continue`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        standAtStop(s, 2)
        s.setPaused(true)
        assertNotNull(s.state.value.atStop)
        s.setPaused(false)
        assertNull(s.state.value.atStop)
        assertFalse(s.state.value.paused)
        assertTrue("$lines", lines.last().contains("Oak Avenue"))
        s.stop()
    }

    @Test fun `with the dial at 0 the drive goes straight on`() {
        TuneOverride.reader = { k -> if (k == "stopContinueS") 0.0 else null }
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        var x = 0.0
        var paused = false
        while (x <= 900.0) { fix(s, x, 10.0); paused = paused || s.state.value.paused; x += 10.0 }
        assertFalse("$notes", paused)
        assertTrue("$lines", "You've reached Davis Food Co-op" in lines)
        // The next leg's lines come as the car drives on, after the stop's.
        val reachedAt = lines.indexOf("You've reached Davis Food Co-op")
        assertTrue("$lines", lines.drop(reachedAt + 1).any { it.contains("Oak Avenue") })
        s.stop()
    }

    @Test fun `a silent via and a stop reached near its pin never wait`() {
        val s = session()
        // 150 m north of the road: no mark, reached by coming within 250 m of the pin.
        val park = NavSession.NavStop(at(400.0, 150.0), "Central Park")
        val via = NavSession.NavStop(at(200.0), "", silent = true)
        s.start(route(), dest, "Davis Depot", stops = listOf(via, park))
        var x = 0.0
        var paused = false
        while (x <= 900.0) { fix(s, x, 10.0); paused = paused || s.state.value.paused; x += 10.0 }
        assertTrue("$lines", "You've reached Central Park" in lines)
        assertFalse("$notes", paused)
        s.stop()
    }

    @Test fun `a walk goes straight on past its stops`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop), mode = app.vela.core.model.TravelMode.WALK)
        var x = 0.0
        var paused = false
        while (x <= 900.0) { fix(s, x, 1.4); paused = paused || s.state.value.paused; x += 10.0 }
        assertTrue("$lines", "You've reached Davis Food Co-op" in lines)
        assertFalse("$notes", paused)
        s.stop()
    }

    @Test fun `the final destination's arrival is unchanged`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        var x = 0.0
        while (x <= 900.0) { fix(s, x, 10.0); x += 10.0 }
        assertTrue("$notes", "You've reached Davis Food Co-op" in lines)
        var y = 10.0
        while (!s.state.value.arrived && y <= 600.0) { fix(s, 900.0, 10.0, northM = y, bearing = 0.0); y += 10.0 }
        assertTrue(s.state.value.arrived)
        assertFalse(s.state.value.paused)
        assertNull(s.state.value.atStop)
        s.stop()
    }

    @Test fun `a stops edit during the wait lands its route and the wait holds`() {
        val s = session(replay = false)
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        standAtStop(s, 2)
        val before = s.state.value.route
        s.setStops(emptyList(), at(602.0), "test: stops edit during the wait")
        val until = System.currentTimeMillis() + 3_000L
        while (s.state.value.route === before && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("$notes", s.state.value.route !== before)
        assertNotNull("$notes", s.state.value.atStop)
        assertTrue(s.state.value.paused)
        // Standing in the lot off the new route asks nothing more.
        repeat(5) { fix(s, 602.0, 0.0, northM = -60.0) }
        assertEquals("$notes", 1, asks.get())
        assertNotNull(s.state.value.atStop)
        s.stop()
    }

    @Test fun `the lights landing during the wait swap the route and the wait holds`() {
        val s = session()
        s.start(route(), dest, "Davis Depot", stops = listOf(coop))
        driveToStop(s)
        val r = s.state.value.route!!
        // A light 200 m before the turn onto Oak Avenue.
        val lit = r.copy(legs = r.legs.map { leg -> leg.copy(maneuvers = leg.maneuvers.map { if (it.type == ManeuverType.TURN_LEFT) it.copy(lightsBeforeM = listOf(200.0)) else it }) })
        s.applyEnrichedRoute(r, lit)
        assertTrue(s.state.value.route === lit)
        assertNotNull(s.state.value.atStop)
        s.continueFromStop()
        assertTrue("$lines", lines.last().contains("Oak Avenue"))
        s.stop()
    }

    @Test fun `a drive resumed after its process died mid-wait goes on to the next stop`() {
        val s = session()
        val depot = NavSession.NavStop(at(900.0, 300.0), "Davis Depot")
        s.start(route(), at(900.0, 600.0), "Davis Senior High", stops = listOf(coop, depot))
        driveToStop(s)
        // What the resume record holds while the drive waits (NavController writes stopsAhead).
        val saved = ResumeStops.encode(s.stopsAhead())
        s.stop()
        val again = session()
        val resumed = ResumeStops.decode(saved)
        assertEquals(listOf("Davis Depot"), resumed.map { it.label })
        again.start(answer(at(602.0)), dest, "Davis Senior High", stops = resumed)
        assertFalse(again.state.value.paused)
        assertNull(again.state.value.atStop)
        assertEquals(listOf("Davis Depot"), again.remainingStops().map { it.label })
        again.stop()
    }
}
