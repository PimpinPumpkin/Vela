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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Locale

/**
 * A route swapped in mid-drive does not say again what was just said for the same turn
 * ([NavEngine.carrySaid]), and no fix says two lines for one turn. Made-up streets in the Davis
 * fixture: north up Elm Street, right onto Oak Avenue, left 90 m on onto Pine Street.
 */
class SwapSaidOnceTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(x: Double, y: Double) = LatLng(lat + y / 111_320.0, lng0 + x / mLng)

    @Before fun setUp() {
        NavStringsRegistry.setLocale(Locale.US)
        SpokenDetail.mode = SpokenDetail.Mode.FULL
    }

    /** A line through [corners] with a point every 5 m, from [fromY] up the first street, and a
     *  step at each corner but the first and last. */
    private fun route(corners: List<Pair<Double, Double>>, steps: List<Pair<ManeuverType, String>>, source: RouteSource = RouteSource.UNKNOWN): Route {
        val pts = corners.map { (x, y) -> at(x, y) }
        val poly = ArrayList<LatLng>()
        poly += pts.first()
        val cornerAt = DoubleArray(pts.size)
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val n = maxOf(1, (a.distanceTo(b) / 5.0).toInt())
            for (k in 1..n) poly += LatLng(a.lat + (b.lat - a.lat) * k / n, a.lng + (b.lng - a.lng) * k / n)
            cornerAt[i] = cornerAt[i - 1] + a.distanceTo(b)
        }
        val total = cornerAt.last()
        val placed = listOf(ManeuverType.DEPART to "Head north on Elm Street") + steps + (ManeuverType.ARRIVE to "Arrive")
        val ms = placed.mapIndexed { i, (type, text) ->
            val len = if (i + 1 < pts.size) cornerAt[i + 1] - cornerAt[i] else 0.0
            val road = Regex("onto (.+)$").find(text)?.groupValues?.get(1)
            Maneuver(type, text, pts[i], len, len / 10.0, road = road)
        }
        return Route(poly, listOf(RouteLeg(total, total / 10.0, total / 10.0, ms)), total, total / 10.0, total / 10.0, source = source)
    }

    private val turns = listOf(ManeuverType.TURN_RIGHT to "Turn right onto Oak Avenue", ManeuverType.TURN_LEFT to "Turn left onto Pine Street")

    /** The route being driven, from 600 m south of the right turn. */
    private val old = route(listOf(0.0 to -600.0, 0.0 to 0.0, 90.0 to 0.0, 90.0 to 2000.0), turns)

    /** Another router's line for the same turns from the car at [carY], drawn 4 m east. */
    private fun same(carY: Double) = route(listOf(0.0 to carY, 4.0 to 0.0, 94.0 to 0.0, 94.0 to 2000.0), turns)

    private val speed = 6.5

    /** Drives [r] from [state] at 6.5 m/s from [fromM] meters along its line to its end; each line said. */
    private fun drive(r: Route, state: NavState, fromM: Double, toM: Double = Double.MAX_VALUE): Pair<NavState, List<String>> {
        var st = state
        val said = ArrayList<String>()
        val cum = RouteProjection.cumulative(r.polyline)
        var m = fromM
        while (m <= minOf(toM, cum.last() - 30.0)) {
            val here = RouteProjection.pointAt(r.polyline, cum, m)
            val brg = RouteCorners.bearing(here, RouteProjection.pointAt(r.polyline, cum, m + 5.0))
            val (s, ev) = NavEngine.update(r, st, here, speedMps = speed, bearingDeg = brg, cornerQuiet = true)
            st = s
            said += ev.filterIsInstance<NavEvent.Speak>().map { it.text }
            m += 5.0
        }
        return st to said
    }

    @Test fun `a swap onto the same turn after its near line does not say it again`() {
        // The near line, with the left after it as its "then", is said 60 m out.
        val (st, before) = drive(old, NavState(), 0.0, 550.0)
        assertTrue("$before", before.any { it.startsWith("Turn right onto Oak Avenue") })
        val car = at(0.0, -50.0)
        val next = same(-50.0)
        val carried = NavEngine.carrySaid(old, st, next, car, NavState())
        assertEquals(1, carried.stepIndex)
        assertEquals(st.spoken, carried.spoken)
        assertEquals(2, carried.chainedStep)
        val (_, after) = drive(next, carried, 0.0)
        assertTrue("$after", after.none { "Oak Avenue" in it })
        // Started fresh, the new route says the right turn again.
        val (_, fresh) = drive(next, NavState(), 0.0)
        assertTrue("$fresh", fresh.any { it.startsWith("Turn right onto Oak Avenue") })
    }

    @Test fun `another turn at the same corner starts fresh`() {
        val (st, _) = drive(old, NavState(), 0.0, 550.0)
        val left = route(listOf(0.0 to -50.0, 0.0 to 0.0, -90.0 to 0.0, -90.0 to 2000.0), listOf(ManeuverType.TURN_LEFT to "Turn left onto Oak Avenue", ManeuverType.TURN_RIGHT to "Turn right onto Pine Street"))
        val fresh = NavState()
        assertSame(fresh, NavEngine.carrySaid(old, st, left, at(0.0, -50.0), fresh))
        // A right 20 m further up, onto the street beside it, is another turn too.
        val bends = route(listOf(0.0 to -50.0, 0.0 to 20.0, 90.0 to 20.0, 90.0 to 2000.0), turns)
        assertSame(fresh, NavEngine.carrySaid(old, st, bends, at(0.0, -50.0), fresh))
    }

    @Test fun `a roundabout with another exit starts fresh`() {
        fun ring(exit: Int, text: String): Route {
            val r = route(listOf(0.0 to -600.0, 0.0 to 0.0, 0.0 to 2000.0), listOf(ManeuverType.ROUNDABOUT to text))
            val ms = r.maneuvers.map { if (it.type == ManeuverType.ROUNDABOUT) it.copy(roundaboutExit = exit) else it }
            return r.copy(legs = listOf(r.legs.first().copy(maneuvers = ms)))
        }
        val a = ring(2, "At the roundabout, take the 2nd exit onto Oak Avenue")
        val (st, before) = drive(a, NavState(), 0.0, 560.0)
        assertTrue("$before", before.any { "2nd exit" in it })
        val fresh = NavState()
        assertSame(fresh, NavEngine.carrySaid(a, st, ring(1, "At the roundabout, take the 1st exit onto Ash Lane"), at(0.0, -40.0), fresh))
        assertTrue(NavEngine.carrySaid(a, st, ring(2, "At the roundabout, take the 2nd exit onto Oak Avenue"), at(0.0, -40.0), fresh) !== fresh)
    }

    @Test fun `a route that lands a few meters short of a roundabout says one line for it, not two`() {
        // Entry 17 m on, its exit step 24 m later, a right 85 m after that: chained.
        val pts = listOf(0.0 to 0.0, 0.0 to 17.0, 0.0 to 41.0, 0.0 to 126.0, 300.0 to 126.0)
        val ring = "At the roundabout, take the 2nd exit onto Oak Avenue"
        val r = route(pts, listOf(ManeuverType.ROUNDABOUT to ring, ManeuverType.EXIT_ROUNDABOUT to ring, ManeuverType.TURN_RIGHT to "Turn right onto Pine Street"))
        var st = NavState()
        val lines = ArrayList<List<NavEvent.Speak>>()
        for (y in listOf(10.0, 14.5, 21.0, 26.0)) {
            val (s, ev) = NavEngine.update(r, st, at(0.0, y), speedMps = 4.4, bearingDeg = 0.0, cornerQuiet = true)
            st = s
            lines += ev.filterIsInstance<NavEvent.Speak>()
        }
        val ringLines = lines.flatten().filter { "roundabout" in it.text }
        assertEquals("$lines", 1, ringLines.size)
        assertTrue("$ringLines", ringLines.single().interrupt)
        assertTrue("$ringLines", ringLines.single().text.startsWith(ring))
        assertTrue("$ringLines", lines.all { it.size <= 1 })
    }

    // --- through the session's re-check ---------------------------------------------------------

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

    /** A drive on [open] (the open router's route) whose re-checks answer [answer] from where the
     *  car asked; every line the voice would say goes to [said]. */
    private class Drive(val s: NavSession, val notes: MutableList<String>, val said: MutableList<String>, val route: Route) {
        private val cum = RouteProjection.cumulative(route.polyline)
        fun fix(m: Double, line: Route = route, lineCum: DoubleArray = cum) {
            val p = RouteProjection.pointAt(line.polyline, lineCum, m)
            s.onLocation(p, speedMps = 6.5, accuracyM = 5.0, bearingDeg = RouteCorners.bearing(p, RouteProjection.pointAt(line.polyline, lineCum, m + 5.0)))
        }
        fun recheck() = NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }.setLong(s, -10_000_000L)
        fun waitHeal() {
            val end = System.currentTimeMillis() + 4000
            while (notes.none { it.startsWith("recheck upgraded") } && System.currentTimeMillis() < end) Thread.sleep(20)
            assertTrue("$notes", notes.any { it.startsWith("recheck upgraded route for line") })
        }
    }

    private fun drive(open: Route, dest: LatLng, stops: List<NavSession.NavStop> = emptyList(), answer: (LatLng) -> Route): Drive {
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            listOf(answer(args[0] as LatLng))
        } as MapDataSource
        val voice = VoiceGuide(ctx).apply { muted = true }
        val said = java.util.Collections.synchronizedList(ArrayList<String>())
        voice.onMuted = { said += it }
        val s = NavSession(data, voice, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(open, dest, "Davis Depot", stops = stops)
        return Drive(s, notes, said, open)
    }

    /** Google's line from where the car asked, 4 m east of the open router's, through [rest]. */
    private fun googleFrom(car: LatLng, rest: List<Pair<Double, Double>>, steps: List<Pair<ManeuverType, String>>) =
        route(listOf((car.lng - lng0) * mLng to (car.lat - lat) * 111_320.0) + rest, steps, RouteSource.GOOGLE_HYBRID)

    @Test fun `a heal onto Google's line just after the near line does not repeat it`() {
        val d = drive(old.copy(source = RouteSource.OSRM), at(90.0, 2000.0)) { car -> googleFrom(car, listOf(4.0 to 0.0, 94.0 to 0.0, 94.0 to 2000.0), turns) }
        var m = 0.0
        while (m < 550.0) { d.fix(m); m += 5.0 }
        assertTrue("${d.said}", d.said.any { it.startsWith("Turn right onto Oak Avenue") })
        d.recheck()
        d.fix(550.0)
        d.waitHeal()
        val healed = d.s.state.value.route!!
        assertEquals(RouteSource.GOOGLE_HYBRID, healed.source)
        val at = d.said.size
        val hc = RouteProjection.cumulative(healed.polyline)
        var h = 5.0
        while (h < 400.0) { d.fix(h, healed, hc); h += 5.0 }
        val after = d.said.drop(at)
        assertTrue("$after", after.none { "Oak Avenue" in it })
        d.s.stop()
    }

    @Test fun `a heal asked before a corner that lands 20 m past it says nothing for that corner`() {
        // The left is 500 m on, too far for the right's lines to name it.
        val corners = listOf(0.0 to -600.0, 0.0 to 0.0, 500.0 to 0.0, 500.0 to 2000.0)
        val open = route(corners, turns, RouteSource.OSRM)
        val release = java.util.concurrent.CountDownLatch(1)
        val d = drive(open, at(500.0, 2000.0)) { car ->
            // The answer lands once the car has made the right turn.
            release.await(4, java.util.concurrent.TimeUnit.SECONDS)
            googleFrom(car, listOf(0.0 to 0.0, 500.0 to 0.0, 500.0 to 2000.0), turns)
        }
        var m = 0.0
        while (m < 590.0) { d.fix(m); m += 5.0 }
        d.recheck()
        d.fix(590.0)
        while (m < 620.0) { m += 5.0; d.fix(m) }
        val at = d.said.size
        release.countDown()
        d.waitHeal()
        val healed = d.s.state.value.route!!
        assertEquals("${d.s.state.value.nav}", 2, d.s.state.value.nav.stepIndex)
        val hc = RouteProjection.cumulative(healed.polyline)
        var h = 30.0
        while (h < 120.0) { d.fix(h, healed, hc); h += 5.0 }
        val after = d.said.drop(at)
        assertTrue("$after", after.none { "Oak Avenue" in it })
        d.s.stop()
    }

    @Test fun `a heal after a stop's approach line does not say it again`() {
        val corners = listOf(0.0 to -600.0, 0.0 to 0.0, 90.0 to 0.0, 90.0 to 2000.0)
        val open = route(corners, turns, RouteSource.OSRM)
        val stop = NavSession.NavStop(at(100.0, 700.0), "Elm Market")
        val d = drive(open, at(90.0, 2000.0), listOf(stop)) { car -> googleFrom(car, listOf(94.0 to 2000.0), emptyList()) }
        var m = 0.0
        while (m < 1250.0) { d.fix(m); m += 5.0 }
        val cue = d.said.filter { "Elm Market" in it }
        assertEquals("${d.said}", 1, cue.size)
        d.recheck()
        d.fix(1250.0)
        d.waitHeal()
        val at = d.said.size
        val healed = d.s.state.value.route!!
        val hc = RouteProjection.cumulative(healed.polyline)
        val from = RouteProjection.alongMeters(healed.polyline, hc, RouteProjection.pointAt(open.polyline, RouteProjection.cumulative(open.polyline), 1255.0))!!
        var h = from
        while (h < from + 60.0) { d.fix(h, healed, hc); h += 5.0 }
        val after = d.said.drop(at)
        assertTrue("$after", after.none { it == cue.single() })
        d.s.stop()
    }
}
