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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * A re-check never swaps in a route that leaves the line being driven between the car and the
 * swap horizon ([RouteHeal.partsNear]). The car drives north up a made-up street in the Davis
 * fixture on the open router's route, through a small roundabout (its 2nd exit, straight on) and
 * on to a right turn 3 km up. Google's line takes the roundabout's 1st exit instead, or parts 2 km
 * on, or is the same line.
 */
class SwapNearTurnTest {
    private val lat = 38.5449
    private val lng0 = -121.7405
    private val mLng = 111_320.0 * Math.cos(Math.toRadians(lat))
    private fun at(x: Double, y: Double) = LatLng(lat + y / 111_320.0, lng0 + x / mLng)

    private val dest = at(500.0, 3000.0)
    private val speed = 5.5

    /** A step of a template line: placed at the corner [corner] of the line's corner list. */
    private data class Step(val type: ManeuverType, val corner: Int, val text: String, val road: String?, val exit: Int? = null)

    /** The roundabout: a circle of 15 m radius whose south point is (0, 0), driven counterclockwise. */
    private fun ring(fromDeg: Int, toDeg: Int) = (fromDeg..toDeg step 10).map { d ->
        val r = Math.toRadians(d.toDouble())
        15.0 * Math.cos(r) to 15.0 + 15.0 * Math.sin(r)
    }

    /** A dense line through [corners] (a point every 2 m), with [steps] at their corners. */
    private fun template(corners: List<Pair<Double, Double>>, steps: List<Step>): Pair<List<LatLng>, List<Pair<Double, Step>>> {
        val pts = corners.map { (x, y) -> at(x, y) }
        val poly = ArrayList<LatLng>()
        val cornerAt = DoubleArray(pts.size)
        poly += pts.first()
        var len = 0.0
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val d = a.distanceTo(b)
            val n = maxOf(1, (d / 2.0).toInt())
            for (k in 1..n) poly += LatLng(a.lat + (b.lat - a.lat) * k / n, a.lng + (b.lng - a.lng) * k / n)
            len += d
            cornerAt[i] = len
        }
        return poly to steps.map { cornerAt[it.corner] to it }
    }

    /** [t] from the point nearest [car] on, as a route of [source] with traffic. */
    private fun cut(t: Pair<List<LatLng>, List<Pair<Double, Step>>>, car: LatLng, source: RouteSource, standIn: Boolean = false): Route {
        val (poly, steps) = t
        val cum = RouteProjection.cumulative(poly)
        val carAt = NavEngine.projectNearAnchor(poly, cum, car, 0.0).first
        val line = listOf(car) + poly.filterIndexed { i, _ -> cum[i] > carAt + 0.5 }
        val placed = listOf(carAt to Step(ManeuverType.DEPART, 0, "Head north", "Elm Street")) + steps.filter { it.first > carAt + 1.0 } +
            listOf(cum.last() to Step(ManeuverType.ARRIVE, 0, "Arrive", null))
        val ms = placed.mapIndexed { i, (m, s) ->
            val next = placed.getOrNull(i + 1)?.first ?: m
            val loc = if (i == 0) car else RouteProjection.pointAt(poly, cum, m)
            Maneuver(s.type, s.text, loc, next - m, (next - m) / 10.0, road = s.road, roundaboutExit = s.exit)
        }
        val total = cum.last() - carAt
        return Route(line, listOf(RouteLeg(total, total / 10.0, total / 10.0, ms)), total, total / 10.0, total / 10.0, source = source, standIn = standIn)
    }

    private val ringStep = Step(ManeuverType.ROUNDABOUT, 1, "At the roundabout, take the 2nd exit onto Oak Avenue", "Oak Avenue", 2)

    /** The open router's route: north to the roundabout, its 2nd exit, north 3 km, right to the end. */
    private val openT = template(
        listOf(0.0 to -400.0) + ring(-90, 90) + listOf(0.0 to 3000.0, 500.0 to 3000.0),
        listOf(ringStep, Step(ManeuverType.TURN_RIGHT, 20, "Turn right onto Pine Street", "Pine Street")),
    )

    /** Google's: the roundabout's 1st exit east, north on a street 115 m east, back west at 2 km. */
    private val firstExitT = template(
        listOf(0.0 to -400.0) + ring(-90, 0) + listOf(115.0 to 15.0, 115.0 to 2000.0, 0.0 to 2000.0, 0.0 to 3000.0, 500.0 to 3000.0),
        listOf(
            Step(ManeuverType.ROUNDABOUT, 1, "At the roundabout, take the 1st exit onto Ash Lane", "Ash Lane", 1),
            Step(ManeuverType.TURN_LEFT, 11, "Turn left onto Birch Road", "Birch Road"),
            Step(ManeuverType.TURN_LEFT, 12, "Turn left onto Cedar Street", "Cedar Street"),
            Step(ManeuverType.TURN_RIGHT, 13, "Turn right onto Oak Avenue", "Oak Avenue"),
            Step(ManeuverType.TURN_RIGHT, 14, "Turn right onto Pine Street", "Pine Street"),
        ),
    )

    /** Google's: the same roundabout and street, then right 2 km up, north on a street 115 m east. */
    private val partsLaterT = template(
        listOf(0.0 to -400.0) + ring(-90, 90) + listOf(0.0 to 2000.0, 115.0 to 2000.0, 115.0 to 3000.0, 500.0 to 3000.0),
        listOf(
            ringStep, Step(ManeuverType.TURN_RIGHT, 20, "Turn right onto Cedar Street", "Cedar Street"),
            Step(ManeuverType.TURN_LEFT, 21, "Turn left onto Birch Road", "Birch Road"),
            Step(ManeuverType.TURN_RIGHT, 22, "Turn right onto Pine Street", "Pine Street"),
        ),
    )

    /** Google's on other roads: the roundabout's 1st exit, east 615 m, north to the end street. */
    private val otherFirstExitT = template(
        listOf(0.0 to -400.0) + ring(-90, 0) + listOf(615.0 to 15.0, 615.0 to 3000.0, 500.0 to 3000.0),
        listOf(
            Step(ManeuverType.ROUNDABOUT, 1, "At the roundabout, take the 1st exit onto Ash Lane", "Ash Lane", 1),
            Step(ManeuverType.TURN_LEFT, 11, "Turn left onto Birch Road", "Birch Road"),
            Step(ManeuverType.TURN_LEFT, 12, "Turn left onto Pine Street", "Pine Street"),
        ),
    )

    /** Google's on other roads, parting 2 km up: right there, east 615 m, north, back west. */
    private val otherLaterT = template(
        listOf(0.0 to -400.0) + ring(-90, 90) + listOf(0.0 to 2000.0, 615.0 to 2000.0, 615.0 to 3000.0, 500.0 to 3000.0),
        listOf(
            ringStep, Step(ManeuverType.TURN_RIGHT, 20, "Turn right onto Cedar Street", "Cedar Street"),
            Step(ManeuverType.TURN_LEFT, 21, "Turn left onto Birch Road", "Birch Road"),
            Step(ManeuverType.TURN_LEFT, 22, "Turn left onto Pine Street", "Pine Street"),
        ),
    )

    private val start = at(0.0, -400.0)

    // --- the rule itself -----------------------------------------------------------------------

    private fun partsFor(candT: Pair<List<LatLng>, List<Pair<Double, Step>>>, carY: Double): Double? {
        val open = cut(openT, start, RouteSource.OSRM)
        val car = at(0.0, carY)
        val nav = NavState(stepIndex = 1, traveledM = carY + 400.0)
        return RouteHeal.partsNear(open, nav, cut(candT, car, RouteSource.GOOGLE_HYBRID), car, speed)
    }

    @Test fun `a candidate that takes another exit at a roundabout 25 m ahead parts inside the horizon`() {
        val parts = partsFor(firstExitT, -25.0)
        assertNotNull(parts)
        // In the ring past its 1st exit: the quarter circle to it is 24 m, the lines 15 m apart 10 m on.
        assertTrue("$parts", parts!! in 45.0..75.0)
    }

    @Test fun `a candidate that parts 2 km ahead, or keeps to the line, is outside it`() {
        assertNull(partsFor(partsLaterT, -25.0))
        assertNull(partsFor(openT, -25.0))
    }

    @Test fun `the horizon is 300 m or 20 s, and the far side of an announced step`() {
        val open = cut(openT, start, RouteSource.OSRM)
        val cum = RouteProjection.cumulative(open.polyline)
        val along = NavEngine.placeSteps(open, cum)
        val nav = NavState(stepIndex = 1)
        // The roundabout 25 m ahead: the floor.
        assertEquals(300.0, RouteHeal.swapHorizonM(open, along, nav, along[1] - 25.0, speed), 0.1)
        // At 30 m/s, 20 s.
        assertEquals(600.0, RouteHeal.swapHorizonM(open, along, nav, along[1] - 25.0, 30.0), 0.1)
        // 350 m out it is inside its 400 m far band: to its far side and 100 m on.
        assertEquals(450.0, RouteHeal.swapHorizonM(open, along, nav, along[1] - 350.0, speed), 0.1)
        // Past the roundabout, the right turn 2.9 km on has not been said: the floor again.
        assertEquals(300.0, RouteHeal.swapHorizonM(open, along, NavState(stepIndex = 2), along[1] + 100.0, speed), 0.1)
        // A turn named as the "then" of the next one counts to its own far side.
        assertEquals(along[2] - along[1] + 125.0, RouteHeal.swapHorizonM(open, along, nav.copy(chainedStep = 2), along[1] - 25.0, speed), 0.1)
    }

    // --- the re-check --------------------------------------------------------------------------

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

    private class Drive(val session: NavSession, val notes: MutableList<String>, val asks: AtomicInteger)

    /** A drive on the open router's route ([standIn] marks it a stand-in) whose re-checks answer
     *  with [answer] from where the car is. */
    private fun drive(standIn: Boolean, answer: (Int, LatLng) -> Route): Drive {
        NavStringsRegistry.setLocale(Locale.ENGLISH)
        val asks = AtomicInteger()
        val ctx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(MapDataSource::class.java.classLoader, arrayOf(MapDataSource::class.java)) { _, m, args ->
            if (m.name != "directions") throw AssertionError("unexpected fetch: ${m.name}")
            listOf(answer(asks.incrementAndGet(), args[0] as LatLng))
        } as MapDataSource
        val s = NavSession(data, VoiceGuide(ctx).apply { muted = true }, Haptics(ctx), DiagLog(ctx)).apply { replayMode = false }
        val notes = java.util.Collections.synchronizedList(ArrayList<String>())
        s.onNote = { notes += it }
        s.start(cut(openT, start, RouteSource.OSRM, standIn), dest, "Davis Depot")
        return Drive(s, notes, asks)
    }

    /** The open route's line, for the car to follow. */
    private val openLine = openT.first
    private val openCum = RouteProjection.cumulative(openLine)

    /** Drives the car along the open route from [fromM] to [toM] (meters from its start), a fix
     *  every 5 m, waiting [waitMs] after each. */
    private fun Drive.along(fromM: Double, toM: Double, waitMs: Long = 0) {
        var m = fromM
        while (m <= toM) {
            val p = RouteProjection.pointAt(openLine, openCum, m)
            val q = RouteProjection.pointAt(openLine, openCum, m + 5.0)
            session.onLocation(p, speedMps = speed, accuracyM = 5.0, bearingDeg = RouteCorners.bearing(p, q))
            if (waitMs > 0) Thread.sleep(waitMs)
            m += 5.0
        }
    }

    /** Asks now, from [m] meters along, and waits for the re-check's verdict. */
    private fun Drive.recheckAt(m: Double) {
        val before = notes.count { it.startsWith("recheck") && "traffic ahead" !in it }
        NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }.setLong(session, -10_000_000L)
        along(m, m)
        waitVerdict(before)
    }

    private fun Drive.waitVerdict(before: Int) {
        val end = System.currentTimeMillis() + 4000
        while (notes.count { it.startsWith("recheck") && "traffic ahead" !in it } <= before && System.currentTimeMillis() < end) Thread.sleep(20)
    }

    @Test fun `a heal whose line takes another exit at the roundabout 25 m ahead is refused, then asked again past it`() {
        val d = drive(standIn = false) { n, car -> cut(if (n == 1) firstExitT else openT, car, RouteSource.GOOGLE_HYBRID) }
        val open = d.session.state.value.route
        d.along(0.0, 370.0)
        d.recheckAt(375.0)
        assertEquals(1, d.asks.get())
        assertSame("${d.notes}", open, d.session.state.value.route)
        val kept = d.notes.single { "kept current route, the candidate parts from it" in it }
        val m = Regex("""parts from it (\d+) m ahead, asking again past it""").find(kept)!!.groupValues[1].toInt()
        assertTrue(kept, m in 45..75)
        // No ask before the car is past the parting, whatever the cadence would say.
        d.along(380.0, 375.0 + m)
        Thread.sleep(200)
        assertEquals("${d.notes}", 1, d.asks.get())
        // Past it, asked again: the same line now, taken.
        val before = d.notes.count { it.startsWith("recheck") && "traffic ahead" !in it }
        d.along(375.0 + m + 5.0, 375.0 + m + 40.0, waitMs = 30)
        d.waitVerdict(before)
        assertEquals("${d.notes}", 2, d.asks.get())
        assertTrue("${d.notes}", d.notes.any { it.startsWith("recheck upgraded route for line") })
        assertEquals(RouteSource.GOOGLE_HYBRID, d.session.state.value.route!!.source)
        d.session.stop()
    }

    @Test fun `a heal whose line parts 2 km ahead is taken`() {
        val d = drive(standIn = false) { _, car -> cut(partsLaterT, car, RouteSource.GOOGLE_HYBRID) }
        d.along(0.0, 370.0)
        d.recheckAt(375.0)
        assertTrue("${d.notes}", d.notes.any { it.startsWith("recheck upgraded route for line") })
        assertTrue("${d.notes}", d.notes.none { "parts from it" in it })
        assertEquals(RouteSource.GOOGLE_HYBRID, d.session.state.value.route!!.source)
        d.session.stop()
    }

    @Test fun `a heal on the same line is taken`() {
        val d = drive(standIn = false) { _, car -> cut(openT, car, RouteSource.GOOGLE_HYBRID) }
        d.along(0.0, 370.0)
        d.recheckAt(375.0)
        assertTrue("${d.notes}", d.notes.any { it.startsWith("recheck upgraded route for line") })
        assertEquals(RouteSource.GOOGLE_HYBRID, d.session.state.value.route!!.source)
        d.session.stop()
    }

    @Test fun `a stand-in is not replaced by Google's route on other roads that parts at the roundabout just ahead`() {
        val d = drive(standIn = true) { _, car -> cut(otherFirstExitT, car, RouteSource.GOOGLE_HYBRID) }
        val stand = d.session.state.value.route
        d.along(0.0, 365.0)
        d.recheckAt(370.0)
        assertTrue("${d.notes}", d.notes.any { "kept current route, the candidate parts from it" in it && "asking again past it" in it })
        assertTrue("${d.notes}", d.notes.none { "replaced the stand-in" in it })
        assertSame(stand, d.session.state.value.route)
        d.session.stop()
    }

    @Test fun `a stand-in is replaced by Google's route on other roads that parts 2 km ahead`() {
        val d = drive(standIn = true) { _, car -> cut(otherLaterT, car, RouteSource.GOOGLE_HYBRID) }
        d.along(0.0, 365.0)
        d.recheckAt(370.0)
        assertTrue("${d.notes}", d.notes.any { "replaced the stand-in" in it })
        assertEquals(RouteSource.GOOGLE_HYBRID, d.session.state.value.route!!.source)
        d.session.stop()
    }
}
