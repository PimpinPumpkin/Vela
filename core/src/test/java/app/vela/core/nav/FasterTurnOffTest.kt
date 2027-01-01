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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * A faster route is offered only while its turn off the road being driven is far enough ahead to
 * take, and an offer goes when the car reaches that turn, so taking it never puts the car off its
 * route at once (SPEC 4.6, Live re-check). Davis fixture, in meters east and north.
 */
class FasterTurnOffTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(e: Double, n: Double) = LatLng(lat + n / 111_320.0, lng0 + e / mPerDegLng)

    /** East 2 km along one street. */
    private fun current(): Route {
        val poly = (0..200).map { at(it * 10.0, 0.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 2000.0, 200.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(2000.0, 200.0, null, ms)), 2000.0, 200.0, null)
    }

    /** From the start east [turnAtM] meters, then north 1 km. */
    private fun candidate(turnAtM: Double): Route {
        val east = (0..(turnAtM / 10).toInt()).map { at(it * 10.0, 0.0) }
        val north = (1..100).map { at(turnAtM, it * 10.0) }
        val poly = east + north
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), turnAtM, turnAtM / 10, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto F Street", at(turnAtM, 0.0), 1000.0, 100.0, road = "F Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(turnAtM + 1000.0, 100.0 + turnAtM / 10, null, ms)), turnAtM + 1000.0, 100.0 + turnAtM / 10, null)
    }

    @Test fun `where a candidate leaves the road is found along the road being driven`() {
        val part = NavSession.partsAtM(current(), candidate(600.0), 0.0)!!
        assertTrue("$part", part in 560.0..610.0)
    }

    @Test fun `a turn a few seconds ahead is too close to offer, one well ahead is not`() {
        // The drive that showed it: the turn 59 m past where the route was asked from, at 16.8 m/s.
        assertTrue(NavSession.turnOffTooClose(59.0, 25.0, 16.8, 12.0, 150.0))
        assertFalse(NavSession.turnOffTooClose(600.0, 25.0, 16.8, 12.0, 150.0))
        // Slow, the meters floor decides.
        assertTrue(NavSession.turnOffTooClose(120.0, 0.0, 2.0, 12.0, 150.0))
        assertFalse(NavSession.turnOffTooClose(200.0, 0.0, 2.0, 12.0, 150.0))
        // No shared stretch at all: the candidate leaves where the car is.
        assertTrue(NavSession.turnOffTooClose(null, 0.0, 10.0, 12.0, 150.0))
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

    private fun session(): NavSession {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, _ ->
            throw AssertionError("unexpected fetch: ${m.name}")
        } as MapDataSource
        val voice = VoiceGuide(ctx).apply { muted = true }
        return NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
    }

    /** A session on [current] with [offer] up, leaving the road at [partAtM], the car at [carAtM]. */
    private fun withOffer(offer: Route, partAtM: Double, carAtM: Double): NavSession {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val s = session()
        s.start(current(), at(2000.0, 0.0), "Davis Depot")
        @Suppress("UNCHECKED_CAST")
        val st = NavSession::class.java.getDeclaredField("_state").apply { isAccessible = true }.get(s) as kotlinx.coroutines.flow.MutableStateFlow<NavSession.State>
        st.value = st.value.copy(fasterRoute = offer, fasterSavingSeconds = 120.0, nav = st.value.nav.copy(traveledM = carAtM))
        NavSession::class.java.getDeclaredField("fasterPartAtM").apply { isAccessible = true }.setDouble(s, partAtM)
        return s
    }

    @Test fun `an offer taken after the car passed its turn is dropped, not taken`() {
        val offer = candidate(600.0)
        val s = withOffer(offer, partAtM = 600.0, carAtM = 750.0)
        val before = s.state.value.route
        s.acceptFasterRoute()
        assertSame(before, s.state.value.route)
        assertEquals(null, s.state.value.fasterRoute)
        s.stop()
    }

    @Test fun `the trip note says who answered the offer, where the car was and both routes`() {
        val taken = withOffer(candidate(600.0), partAtM = 600.0, carAtM = 200.0)
        val notes = ArrayList<String>()
        taken.onNote = { notes += it }
        taken.acceptFasterRoute(NavSession.FasterBy.COUNTDOWN)
        val a = notes.single { it.startsWith("accepted faster route") }
        assertTrue(a, a.contains("by the countdown") && a.contains("saves 120 s") && a.contains("at 200 m along the route") &&
            a.contains("its turn off this road 400 m ahead") && a.contains("this route ") && a.contains("faster "))
        taken.stop()

        val dropped = withOffer(candidate(600.0), partAtM = 600.0, carAtM = 200.0)
        notes.clear()
        dropped.onNote = { notes += it }
        dropped.dismissFasterRoute(NavSession.FasterBy.TAP)
        assertTrue(notes.toString(), notes.single().startsWith("dismissed faster route by a tap on the phone, saves 120 s"))
        dropped.stop()

        val car = withOffer(candidate(600.0), partAtM = 600.0, carAtM = 750.0)
        notes.clear()
        car.onNote = { notes += it }
        car.acceptFasterRoute(NavSession.FasterBy.CAR)
        assertTrue(notes.toString(), notes.single().contains("withdrawn") && notes.single().contains("asked by a tap on the car screen"))
        car.stop()
    }

    @Test fun `an offer taken short of its turn is taken`() {
        val offer = candidate(600.0)
        val s = withOffer(offer, partAtM = 600.0, carAtM = 200.0)
        s.acceptFasterRoute()
        assertSame(offer, s.state.value.route)
        s.stop()
    }

    /** Parallel bypass leaving Covell Blvd at [turnAtM], going 300 m north to a via, then back to (2000, 0). */
    private fun bypassCandidate(turnAtM: Double, detourPlan: List<LatLng> = emptyList()): Route {
        val east1 = (0..(turnAtM / 10).toInt()).map { at(it * 10.0, 0.0) }
        val north = (1..30).map { at(turnAtM, it * 10.0) }
        val parallel = (1..((2000.0 - turnAtM) / 10).toInt()).map { at(turnAtM + it * 10.0, 300.0) }
        val south = (29 downTo 0).map { at(2000.0, it * 10.0) }
        val poly = east1 + north + parallel + south
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), turnAtM, turnAtM / 10, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto F Street", at(turnAtM, 0.0), 300.0, 30.0, road = "F Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(2600.0, 260.0, null, ms)), 2600.0, 260.0, null, detourPlan = detourPlan)
    }

    @Test fun `offerPoliceBypass preserves silent detour vias and drops stale ones when direct`() {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val s = session()
        val dest = at(2000.0, 0.0)
        val visibleStop = NavSession.NavStop(at(100.0, 0.0), "Coffee", silent = false)
        val oldSilent = NavSession.NavStop(at(1200.0, 150.0), "", silent = true)
        s.start(current(), dest, "Davis Depot", stops = listOf(visibleStop, oldSilent))

        val tooClose = bypassCandidate(50.0)
        assertFalse(s.offerPoliceBypass(current(), tooClose, 1, -60.0, at(0.0, 0.0), "Police", "Bypass"))

        val newVia = at(600.0, 300.0)
        val withVia = bypassCandidate(600.0, detourPlan = listOf(visibleStop.location, newVia))
        val cur = s.state.value.route!!
        assertTrue(s.offerPoliceBypass(cur, withVia, 2, -60.0, at(0.0, 0.0), "Police ahead", "Taking bypass"))
        assertEquals(2, s.state.value.fasterPoliceAvoided)
        assertEquals(-60.0, s.state.value.fasterSavingSeconds, 0.1)

        s.acceptFasterRoute(NavSession.FasterBy.TAP)
        assertSame(withVia, s.state.value.route)
        assertEquals(0, s.state.value.fasterPoliceAvoided)
        val stopsAfter = s.stopsAhead()
        assertEquals(2, stopsAfter.size)
        assertFalse(stopsAfter[0].silent)
        assertEquals("Coffee", stopsAfter[0].label)
        assertTrue(stopsAfter[1].silent)
        assertEquals(newVia, stopsAfter[1].location)

        val direct = bypassCandidate(800.0, detourPlan = emptyList())
        assertTrue(s.offerPoliceBypass(withVia, direct, 1, 30.0, at(0.0, 0.0), "Police ahead", "Taking bypass"))
        s.acceptFasterRoute(NavSession.FasterBy.COUNTDOWN)
        assertEquals(1, s.stopsAhead().size)
        assertFalse(s.stopsAhead()[0].silent)
        s.stop()
    }
}
