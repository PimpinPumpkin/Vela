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
import app.vela.core.model.TrafficSpan
import app.vela.core.voice.VoiceGuide
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The lights and stop signs looked up for a drive's route reach the engine when the lookup lands
 * after the route was copied with fresher traffic, or while a reroute was out that kept the line
 * (SPEC 4.6, Guidance). Thrown away, the route ran without "At the light" to the end, since
 * nothing looks the same line up again. Davis fixture.
 */
class LateLightCuesTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)

    /** East 1 km on Covell Boulevard, then left onto Oak Avenue. */
    private fun planned(): Route {
        val poly = (0..100).map { at(it * 10.0, 0.0) } + (1..50).map { at(1000.0, it * 10.0) }
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on Covell Boulevard", poly.first(), 1000.0, 100.0, road = "Covell Boulevard"),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left onto Oak Avenue", at(1000.0, 0.0), 500.0, 50.0, road = "Oak Avenue"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(1500.0, 150.0, null, ms)), 1500.0, 150.0, null)
    }

    /** [r] with a light at its left turn, as `RouteGeometry.enrichWithLights` marks one. */
    private fun lit(r: Route) = r.copy(legs = r.legs.map { leg ->
        leg.copy(maneuvers = leg.maneuvers.map { if (it.type == ManeuverType.TURN_LEFT) it.copy(lightAtTurn = true) else it })
    })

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
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, _ ->
            throw AssertionError("unexpected fetch: ${m.name}")
        } as MapDataSource
        return NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
    }

    /** The traffic re-check's copy of the route being driven (`swapSameLine`, as the re-check does). */
    private fun trafficCopy(s: NavSession, cur: Route): Route {
        val next = cur.copy(trafficSpans = listOf(TrafficSpan(3, 200.0, 300.0)))
        val swap = NavSession::class.java.getDeclaredMethod("swapSameLine", Route::class.java, Route::class.java).apply { isAccessible = true }
        assertTrue(swap.invoke(s, cur, next) as Boolean)
        return next
    }

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 2000
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(20)
    }

    private fun Route.lightAtTurn() = maneuvers.single { it.type == ManeuverType.TURN_LEFT }.lightAtTurn

    @Test fun `lights that land after a traffic copy go onto the copy`() {
        val s = session()
        val base = planned()
        s.start(base, base.polyline.last(), "Davis Depot")
        val copy = trafficCopy(s, base)
        s.applyEnrichedRoute(base, lit(base))
        waitFor { s.state.value.route!!.lightAtTurn() }
        val now = s.state.value.route!!
        assertTrue("the turn is at a light", now.lightAtTurn())
        assertEquals("the copy's traffic stays", copy.trafficSpans, now.trafficSpans)
        assertTrue("the same line", now.polyline === base.polyline)
        s.stop()
    }

    @Test fun `lights that land while a reroute is out go on once it keeps the line`() {
        val s = session()
        val base = planned()
        s.start(base, base.polyline.last(), "Davis Depot")
        val job = Job()
        NavSession::class.java.getDeclaredField("rerouteJob").apply { isAccessible = true }.set(s, job)
        s.applyEnrichedRoute(base, lit(base))
        Thread.sleep(200)
        assertFalse("nothing changes under a reroute in flight", s.state.value.route!!.lightAtTurn())
        job.complete() // back on course: the reroute adopts nothing
        waitFor { s.state.value.route!!.lightAtTurn() }
        assertTrue("the turn is at a light", s.state.value.route!!.lightAtTurn())
        s.stop()
    }

    @Test fun `a copy of the route keeps the re-check budgets it had`() {
        val s = session()
        val base = planned()
        s.start(base, base.polyline.last(), "Davis Depot")
        fun field(name: String) = NavSession::class.java.getDeclaredField(name).apply { isAccessible = true }
        field("degradedRouteRef").set(s, base)
        field("degradedFastRechecks").setInt(s, 3)
        field("standInTurnWaitsFor").set(s, base)
        field("standInTurnWaits").setInt(s, 2)
        val copy = trafficCopy(s, base)
        assertTrue("the fast heal counts on for the copy", field("degradedRouteRef").get(s) === copy)
        assertTrue("the stand-in's waits count on for the copy", field("standInTurnWaitsFor").get(s) === copy)
        assertEquals(3, field("degradedFastRechecks").getInt(s))
        s.stop()
    }

    @Test fun `lights for a line the drive has left are dropped`() {
        val base = planned()
        val other = planned()
        assertEquals(null, NavSession.withLightsOf(other, base, lit(base)))
        val copy = base.copy(trafficSpans = listOf(TrafficSpan(3, 200.0, 300.0)))
        assertTrue(NavSession.withLightsOf(copy, base, lit(base))!!.lightAtTurn())
    }

    @Test fun `a faster route's saving is said in rounded minutes, as the card and the car show it`() {
        // 4 min 30 s: "saves 5 minutes" on the card and the car; the voice said 4.
        assertEquals(5, NavSession.savedMinutes(270.0))
        assertEquals(4, NavSession.savedMinutes(260.0))
        assertEquals(1, NavSession.savedMinutes(20.0))
    }
}
