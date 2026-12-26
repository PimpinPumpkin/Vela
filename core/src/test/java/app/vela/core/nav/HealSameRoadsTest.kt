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
import app.vela.core.model.RouteSource
import app.vela.core.model.distanceTo
import app.vela.core.voice.VoiceGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * A re-check that brings only better names or lanes keeps the drive on its roads: a candidate that
 * goes another way into the destination does not take its place for that. Google's own route on
 * the same roads, from the same reply, is named and does. Davis fixture.
 */
class HealSameRoadsTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)

    private val dest = at(6000.0, 200.0)

    private fun line(vararg p: Pair<Double, Double>): List<LatLng> = p.toList().zipWithNext().flatMap { (a, b) ->
        val n = maxOf(1, (Math.hypot(b.first - a.first, b.second - a.second) / 10.0).toInt())
        (0 until n).map { at(a.first + (b.first - a.first) * it / n, a.second + (b.second - a.second) * it / n) }
    } + at(p.last().first, p.last().second)

    /** The road being driven: east, then left at the destination's street. */
    private fun road(fromX: Double) = line(fromX to 0.0, 6000.0 to 0.0, 6000.0 to 200.0)
    /** The same road, but round the last block: left 300 m early, past the destination's street, and back. */
    private fun roundTheBlock(fromX: Double) = line(fromX to 0.0, 5700.0 to 0.0, 5700.0 to 400.0, 6000.0 to 400.0, 6000.0 to 200.0)

    private fun route(poly: List<LatLng>, trafficS: Double, source: RouteSource, named: Boolean, namesShort: Boolean = !named): Route {
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head out", poly.first(), d - 200.0, trafficS),
            Maneuver(ManeuverType.TURN_LEFT, "Turn left", at(6000.0, 0.0), 200.0, 10.0, road = if (named) "Anderson Road" else null),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(
            poly, listOf(RouteLeg(d, trafficS, trafficS, ms)), d, trafficS, trafficS,
            source = source, namesShort = namesShort, provisional = source == RouteSource.GOOGLE_PROVISIONAL,
        )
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

    /** Drives east from x = 0 until the first re-check, answered by [answer], has its say. */
    private fun drive(current: Route, answer: (fromX: Double) -> List<Route>): Pair<NavSession, List<String>> {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            when (m.name) {
                "directions" -> answer(((args[0] as LatLng).lng - lng0) * mPerDegLng)
                "nameRoute" -> route((args[0] as Route).polyline, 420.0, RouteSource.GOOGLE_HYBRID, named = true)
                else -> throw AssertionError("unexpected fetch: ${m.name}")
            }
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(current, dest, "Davis Depot")
        NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }.setLong(s, -10_000_000L)
        var x = 0.0
        val end = System.currentTimeMillis() + 4000
        while (notes.none { "recheck: kept" in it || "recheck upgraded" in it || "recheck: offering" in it } && System.currentTimeMillis() < end) {
            x += 10.0; s.onLocation(at(x, 0.0), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 90.0); Thread.sleep(50)
        }
        return s to notes
    }

    private val current = route(road(0.0), 420.0, RouteSource.GOOGLE_HYBRID, named = false)

    @Test fun `better names on another way in do not change the route`() {
        val (s, notes) = drive(current) { x -> listOf(route(roundTheBlock(x), 410.0, RouteSource.GOOGLE_HYBRID, named = true)) }
        val now = s.state.value.route!!
        s.stop()
        assertTrue("$notes", notes.any { "goes another way, not taken" in it })
        assertTrue("$notes", now.polyline === current.polyline)
    }

    @Test fun `Google's route on the same roads in that reply brings the names`() {
        val (s, notes) = drive(current) { x ->
            listOf(
                route(roundTheBlock(x), 410.0, RouteSource.GOOGLE_HYBRID, named = true),
                route(road(x), 420.0, RouteSource.GOOGLE_PROVISIONAL, named = false),
            )
        }
        val now = s.state.value.route!!
        s.stop()
        assertTrue("$notes", notes.any { "recheck upgraded route for names" in it && "on the same roads" in it })
        assertEquals("$notes", 1, now.namedTurns)
        assertTrue("$notes", app.vela.core.data.RouteGeometry.sameRoad(current.polyline, now.polyline))
    }

    @Test fun `names on the same roads are taken at once`() {
        val (s, notes) = drive(current) { x -> listOf(route(road(x), 420.0, RouteSource.GOOGLE_HYBRID, named = true)) }
        val now = s.state.value.route!!
        s.stop()
        assertTrue("$notes", notes.any { "recheck upgraded route for names" in it })
        assertEquals(1, now.namedTurns)
    }

    @Test fun `only names and lanes ask for the same roads`() {
        val round = route(roundTheBlock(0.0), 410.0, RouteSource.GOOGLE_HYBRID, named = true)
        assertFalse(RouteHeal.keepsRoads("names", current, round))
        assertFalse(RouteHeal.keepsRoads("names+lanes", current, round))
        assertTrue(RouteHeal.keepsRoads("names+traffic", current, round))
        assertTrue(RouteHeal.keepsRoads("line", current, round))
        assertTrue(RouteHeal.keepsRoads("names", current, route(road(50.0), 420.0, RouteSource.GOOGLE_HYBRID, named = true)))
    }
}
