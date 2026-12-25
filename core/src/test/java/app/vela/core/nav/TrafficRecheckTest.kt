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
import app.vela.core.model.TrafficSpan
import app.vela.core.model.distanceTo
import app.vela.core.voice.VoiceGuide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * The traffic on the road being driven follows each re-check (issue #973): a jam that formed
 * after the route was fetched colors the line ahead, from the re-check itself when it keeps to
 * the road, from Google's alternate on this road when the re-check goes round, and otherwise on
 * the stretch the two share. Davis fixture.
 */
class TrafficRecheckTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mPerDegLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(eastM: Double, northM: Double) = LatLng(lat + northM / 111_320.0, lng0 + eastM / mPerDegLng)

    private val dest = at(3000.0, 600.0)

    private fun route(poly: List<LatLng>, durS: Double, trafficS: Double?, source: RouteSource, spans: List<TrafficSpan> = emptyList()): Route {
        val d = poly.zipWithNext { a, b -> a.distanceTo(b) }.sum()
        val ms = listOf(
            Maneuver(ManeuverType.DEPART, "Head out", poly.first(), d, durS),
            Maneuver(ManeuverType.ARRIVE, "Arrive", poly.last(), 0.0, 0.0),
        )
        return Route(poly, listOf(RouteLeg(d, durS, trafficS, ms)), d, durS, trafficS, trafficSpans = spans, source = source)
    }

    /** East along y = 0 from [fromX] to x = 3000, then north to [dest]: the road being driven. */
    private fun road(fromX: Double) = (0..((3000.0 - fromX) / 10).toInt()).map { at(fromX + it * 10.0, 0.0) } +
        (1..60).map { at(3000.0, it * 10.0) }

    /** From [fromX] east to x = 800, north to y = 400, east to x = 3000, north to [dest]: a way round. */
    private fun wayRound(fromX: Double) = (0..((800.0 - fromX) / 10).toInt()).map { at(fromX + it * 10.0, 0.0) } +
        (1..40).map { at(800.0, it * 10.0) } + (1..220).map { at(800.0 + it * 10.0, 400.0) } + (1..20).map { at(3000.0, 400.0 + it * 10.0) }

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

    /** The road being driven, but for a jog 400 m north between x = 1500 and 2100. */
    private fun jog(fromX: Double) = (0..((1500.0 - fromX) / 10).toInt()).map { at(fromX + it * 10.0, 0.0) } +
        (1..40).map { at(1500.0, it * 10.0) } + (1..60).map { at(1500.0 + it * 10.0, 400.0) } + (1..40).map { at(2100.0, 400.0 - it * 10.0) } +
        (1..90).map { at(2100.0 + it * 10.0, 0.0) } + (1..60).map { at(3000.0, it * 10.0) }

    /** What Google said for the re-check being answered, look-alikes included. */
    private var said: ((fromX: Double) -> List<Route>)? = null

    /** Drives the road from x = 0 with [answer] as every re-check's reply until a re-check note
     *  lands; returns the session and the notes. */
    private fun drive(current: Route, answer: (fromX: Double) -> List<Route>): Pair<NavSession, List<String>> =
        drive(current, 1) { _, x -> answer(x) }

    /** Drives the road from x = 0 through [rechecks] re-checks, the k-th answered by [answer];
     *  each ends at its closing note. */
    private fun drive(current: Route, rechecks: Int, answer: (k: Int, fromX: Double) -> List<Route>): Pair<NavSession, List<String>> {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            val x = ((args[0] as LatLng).lng - lng0) * mPerDegLng
            @Suppress("UNCHECKED_CAST") said?.let { (args[12] as MutableList<Route>).addAll(it(x)) }
            answer(asked.getAndIncrement(), x)
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(current, dest, "Davis Depot")
        val clock = NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }
        var x = 0.0
        fun closed() = notes.count { "recheck: kept current route" in it || "recheck: offering" in it }
        for (k in 0 until rechecks) {
            // The JVM's SystemClock reads 0: put the last re-check in the past so the next fix asks.
            clock.setLong(s, -10_000_000L)
            val end = System.currentTimeMillis() + 4000
            while (closed() <= k && System.currentTimeMillis() < end) {
                x += 10.0; s.onLocation(at(x, 0.0), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 90.0); Thread.sleep(100)
            }
        }
        Thread.sleep(200)
        return s to notes
    }

    private fun Route.spansBeyond(m: Double) = trafficSpans.filter { it.startMeters + it.lengthMeters > m }

    @Test fun `a jam on the road ahead shows at a same-course re-check`() {
        val current = route(road(0.0), 600.0, 600.0, RouteSource.GOOGLE_HYBRID)
        val (s, notes) = drive(current) { x ->
            listOf(route(road(x), 580.0, 700.0, RouteSource.GOOGLE_HYBRID, listOf(TrafficSpan(3, 500.0, 400.0))))
        }
        val now = s.state.value.route!!
        assertTrue("$notes", notes.any { "traffic ahead updated from the re-check" in it })
        assertTrue("the same route goes on", now.polyline === current.polyline)
        val jam = now.trafficSpans.single()
        assertTrue("jam at ${jam.startMeters}", jam.level == 3 && jam.startMeters in 500.0..1000.0)
        s.stop()
    }

    @Test fun `a same-course re-check's figures color the time left for the trip ahead`() {
        val current = route(road(0.0), 600.0, 600.0, RouteSource.GOOGLE_HYBRID)
        val (s, notes) = drive(current) { x ->
            listOf(route(road(x), 580.0, 700.0, RouteSource.GOOGLE_HYBRID, listOf(TrafficSpan(3, 500.0, 400.0))))
        }
        val st = s.state.value
        val ahead = st.tripAhead
        assertNotNull("$notes", ahead)
        assertEquals(700.0 / 580.0, ahead!!.ratio, 1e-9)
        assertEquals(120.0, ahead.delaySeconds, 1e-9)
        // The route as fetched is light; the trip ahead, as the re-check reads it, is not.
        assertEquals(app.vela.core.model.TrafficGrade.LIGHT, st.route!!.trafficGrade)
        val g = st.tripTraffic(ahead.atMs, stale = false)
        assertEquals(app.vela.core.model.TrafficGrade.MODERATE, g.grade)
        assertEquals(TripTraffic.FROM_RECHECK, g.source)
        s.stop()
    }

    @Test fun `a jam left out of one answer stays on the line and goes after the second`() {
        val current = route(road(0.0), 600.0, 600.0, RouteSource.GOOGLE_HYBRID)
        val (s, notes) = drive(current, 3) { k, x ->
            val spans = if (k == 0) listOf(TrafficSpan(3, 300.0, 400.0)) else emptyList()
            listOf(route(road(x), 580.0, 700.0, RouteSource.GOOGLE_HYBRID, spans))
        }
        val ups = notes.filter { it.startsWith("recheck: traffic ahead") }
        assertEquals("$notes", 3, ups.size)
        assertTrue(ups[0], "updated from the re-check, 1 congestion stretches (was 0)" in ups[0])
        // The second answer has no jam: kept, and the note says so with counts only.
        assertTrue(ups[1], ups[1].startsWith("recheck: traffic ahead kept from the re-check, 1 congestion stretches, near the car 1 held unreported"))
        // The third has none either: gone.
        assertTrue(ups[2], "updated from the re-check, 0 congestion stretches (was 1)" in ups[2])
        assertEquals(emptyList<TrafficSpan>(), s.state.value.route!!.trafficSpans)
        assertTrue("the same route goes on", s.state.value.route!!.polyline === current.polyline)
        s.stop()
    }

    @Test fun `a re-check that goes round a jam reads this road from Google's alternate and offers the way round`() {
        val current = route(road(0.0), 600.0, 600.0, RouteSource.GOOGLE_HYBRID)
        val (s, notes) = drive(current) { x ->
            listOf(
                route(wayRound(x), 520.0, 520.0, RouteSource.GOOGLE_HYBRID),
                route(road(x), 560.0, 900.0, RouteSource.GOOGLE_PROVISIONAL, listOf(TrafficSpan(3, 1000.0, 800.0))),
            )
        }
        val now = s.state.value.route!!
        assertTrue("$notes", notes.any { "traffic ahead updated from Google's alternate on this road" in it })
        val jam = now.trafficSpans.single()
        assertTrue("jam at ${jam.startMeters}", jam.level == 3 && jam.startMeters in 1000.0..1500.0)
        // 900 s on this road against 520 round it: offered. Against the route's own 600 s it
        // would have saved too little to say.
        assertNotNull("$notes", s.state.value.fasterRoute)
        s.stop()
    }

    @Test fun `a faster route is measured against Google's time for this road in the same reply`() {
        // The drive's own time left is old: 600 s where Google now says 500 for this very road.
        val current = route(road(0.0), 600.0, 600.0, RouteSource.GOOGLE_HYBRID)
        said = { x -> listOf(route(jog(x), 470.0, 470.0, RouteSource.UNKNOWN), route(road(x), 500.0, 500.0, RouteSource.UNKNOWN)) }
        val (s, notes) = drive(current) { x -> listOf(route(jog(x), 470.0, 470.0, RouteSource.GOOGLE_HYBRID)) }
        assertNull("$notes", s.state.value.fasterRoute)
        assertTrue("$notes", notes.any { "candidate saves 30 s" in it && "Google's 500 s for this road in the same reply" in it })
        s.onLocation(at(s.state.value.nav.traveledM + 10.0, 0.0), speedMps = 10.0, accuracyM = 5.0, bearingDeg = 90.0)
        assertTrue("the time left is Google's: ${s.state.value.remainingDuration}", s.state.value.remainingDuration in 460.0..505.0)
        s.stop()
        // A jam on this road now, which the drive's own time knows nothing of: offered.
        said = { x -> listOf(route(jog(x), 470.0, 470.0, RouteSource.UNKNOWN), route(road(x), 500.0, 700.0, RouteSource.UNKNOWN)) }
        val (s2, notes2) = drive(current) { x -> listOf(route(jog(x), 470.0, 470.0, RouteSource.GOOGLE_HYBRID)) }
        assertNotNull("$notes2", s2.state.value.fasterRoute)
        s2.stop()
    }

    @Test fun `with no time for this road a lower time on the shared stretch is no saving`() {
        val current = route(road(0.0), 600.0, 600.0, RouteSource.GOOGLE_HYBRID)
        val (s, notes) = drive(current) { x -> listOf(route(jog(x), 470.0, 470.0, RouteSource.GOOGLE_HYBRID)) }
        assertNull("$notes", s.state.value.fasterRoute)
        assertTrue("$notes", notes.any { "the stretches they do not share" in it })
        s.stop()
    }

    @Test fun `a tenth of the time left is enough to offer, and so are five minutes`() {
        assertTrue(NavSession.enoughSaved(100.0, 1000.0))
        assertTrue(!NavSession.enoughSaved(99.0, 1000.0))
        assertTrue("five minutes on a long drive", NavSession.enoughSaved(300.0, 6000.0))
        assertTrue(!NavSession.enoughSaved(299.0, 6000.0))
    }

    @Test fun `what two routes do not share is measured in meters and seconds`() {
        val a = route(road(0.0), 360.0, 720.0, RouteSource.GOOGLE_HYBRID)
        val b = route(jog(0.0), 440.0, 440.0, RouteSource.GOOGLE_HYBRID)
        val own = NavSession.apart(a, b, 0.0)
        assertEquals(550.0, own.meters, 60.0)
        assertEquals(own.meters / 3600.0 * 720.0, own.seconds, 5.0)
        assertEquals(0.0, NavSession.apart(a, b, 2200.0).meters, 1.0)
        assertEquals(0.0, NavSession.apart(a, a, 0.0).seconds, 0.0)
        assertEquals(1350.0, NavSession.apart(b, a, 0.0).meters, 80.0)
    }

    @Test fun `with no alternate on this road the shared stretch takes the way round's traffic`() {
        val current = route(road(0.0), 600.0, 600.0, RouteSource.GOOGLE_HYBRID, listOf(TrafficSpan(1, 2000.0, 300.0)))
        val (s, notes) = drive(current) { x ->
            listOf(route(wayRound(x), 590.0, 590.0, RouteSource.GOOGLE_HYBRID, listOf(TrafficSpan(2, 200.0, 300.0))))
        }
        val now = s.state.value.route!!
        assertTrue("$notes", notes.any { "traffic ahead updated from the shared stretch" in it })
        assertTrue("${now.trafficSpans}", now.trafficSpans.any { it.level == 2 && it.startMeters + it.lengthMeters <= 820.0 })
        assertTrue("past the turn-off kept: ${now.trafficSpans}", now.trafficSpans.any { it == TrafficSpan(1, 2000.0, 300.0) })
        assertNull("$notes", s.state.value.fasterRoute)
        s.stop()
    }
}
