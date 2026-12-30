package app.vela.core.nav

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.data.MapDataSource
import app.vela.core.data.SideRoads
import app.vela.core.diag.DiagLog
import app.vela.core.feedback.Haptics
import app.vela.core.i18n.NavStringsRegistry
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import app.vela.core.voice.VoiceGuide
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * A drive whose route is in the express lanes and whose car stays in the main lanes beside them
 * ([SideRoads.Watch], `NavSession.followSide`): the route moves over, without a word, before the
 * two part. Davis fixture.
 */
class SideRoadsSessionTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)

    @After fun over() = SideRoads.driveOver()

    private val dest = at(9000.0, 0.0)
    private fun dense(vararg c: Pair<Double, Double>): List<LatLng> = c.toList().zipWithNext().flatMap { (a, b) ->
        val n = maxOf(1, (Math.hypot(b.first - a.first, b.second - a.second) / 20.0).toInt())
        (0 until n).map { at(a.first + (b.first - a.first) * it / n, a.second + (b.second - a.second) * it / n) }
    } + at(c.last().first, c.last().second)

    /** East 9 km; 25 m north of the main lanes from 1.2 km to 7 km. */
    private fun express(): Route {
        val poly = dense(0.0 to 0.0, 1000.0 to 0.0, 1200.0 to 25.0, 7000.0 to 25.0, 7200.0 to 0.0, 9000.0 to 0.0)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on I-80 East", poly.first(), 1000.0, 40.0, road = "I-80 East"),
            Maneuver(ManeuverType.KEEP_LEFT, "Keep left onto I-80 Express", at(1000.0, 0.0), 6200.0, 200.0, road = "I-80 Express"),
            Maneuver(ManeuverType.MERGE, "Merge onto I-80 East", at(7200.0, 0.0), 1800.0, 60.0, road = "I-80 East"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(9000.0, 300.0, 300.0, ms)), 9000.0, 300.0, 300.0, source = RouteSource.GOOGLE_HYBRID, stepPoints = listOf(at(1000.0, 0.0), at(7200.0, 0.0)))
    }

    private fun main(from: LatLng, s: Double = 600.0): Route {
        val x = (from.lng - lng0) * mPerDegLng
        val poly = dense(x to 0.0, 9000.0 to 0.0)
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head east on I-80 East", poly.first(), 9000.0 - x, s, road = "I-80 East"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", dest, 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(9000.0 - x, s, s, ms)), 9000.0 - x, s, s, source = RouteSource.GOOGLE_HYBRID, stepPoints = listOf(dest))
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

    private class Run(val session: NavSession, val notes: List<String>, val asks: Int, val first: Route, val spokeRerouting: Boolean)

    private fun drive(northM: Double): Run {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val asks = AtomicInteger()
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            asks.incrementAndGet(); listOf(main(args[0] as LatLng))
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { liveRechecks = false; replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        val first = express()
        s.start(first, dest, "Davis Depot")
        SideRoads.remember(listOf(first), listOf(first, main(at(0.0, 0.0))), null)
        fun field(name: String) = NavSession::class.java.getDeclaredField(name).apply { isAccessible = true }
        // The JVM's SystemClock reads 0: put the last adoption and the last word in the past.
        field("lastRerouteAdoptMs").setLong(s, -NavSession.REROUTE_COOLDOWN_MS * 10)
        field("lastRerouteSpokeMs").setLong(s, -1_000_000L)
        val started = s.state.value.route!!
        var x = 0.0
        while (x < 3000.0 && s.state.value.route === started) {
            s.onLocation(at(x, if (x < 1000.0) 0.0 else if (x < 1200.0) northM * (x - 1000.0) / 200.0 else northM), speedMps = 27.0, accuracyM = 5.0, bearingDeg = 90.0)
            x += 27.0
            if (notes.isNotEmpty()) Thread.sleep(50)
        }
        val until = System.currentTimeMillis() + 2000
        while (notes.isNotEmpty() && s.state.value.route === started && System.currentTimeMillis() < until) Thread.sleep(20)
        return Run(s, notes.toList(), asks.get(), started, field("lastRerouteSpokeMs").getLong(s) != -1_000_000L)
    }

    @Test fun `a car in the main lanes gets the main lanes without a word`() {
        val run = drive(northM = 0.0)
        val r = run.session.state.value.route!!
        assertTrue("${run.notes}", run.notes.any { it.startsWith("side roads: the car is in the main lanes") })
        assertEquals("${run.notes}", 1, run.asks)
        assertTrue("no step for the express lanes' end", r.maneuvers.none { it.type == ManeuverType.MERGE })
        assertTrue("nothing was said", !run.spokeRerouting)
        assertTrue(!run.session.state.value.nav.startContinue)
        assertEquals(SideRoads.Driver.MAIN, SideRoads.driver)
        run.session.stop()
        assertEquals(SideRoads.Driver.UNKNOWN, SideRoads.driver)
    }

    @Test fun `a car in the express lanes keeps its route`() {
        val run = drive(northM = 25.0)
        assertSame("${run.notes}", run.first, run.session.state.value.route)
        assertEquals(0, run.asks)
        run.session.stop()
    }
}
