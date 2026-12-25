package app.vela.core.nav

import android.content.ContextWrapper
import android.content.SharedPreferences
import app.vela.core.data.MapDataSource
import app.vela.core.data.MockMapDataSource
import app.vela.core.diag.DiagLog
import app.vela.core.feedback.Haptics
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.TravelMode
import app.vela.core.voice.VoiceGuide
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * Taking another route from the map during a drive and going back (SPEC 4.6, Other routes): the
 * route left becomes one to tap again, whichever is driven, and a re-check keeps the other shown.
 * A runs 3 km straight north; B shares its first 1 km, then bows up to ~870 m east and rejoins.
 */
class LiveAlternatesDriveTest {
    private val stepLat = 100.0 / 111_320.0
    private val lineA: List<LatLng> = List(31) { LatLng(38.54 + it * stepLat, -121.74) }
    private val lineB: List<LatLng> = List(31) { i ->
        LatLng(38.54 + i * stepLat, -121.74 + if (i < 10) 0.0 else 0.01 * sin(PI * (i - 10) / 20.0))
    }
    private val dest = lineA.last()

    private fun route(points: List<LatLng>, eta: Double): Route {
        val total = 3000.0
        val maneuvers = listOf(
            Maneuver(ManeuverType.DEPART, "Head north", points.first(), total, eta, road = "A Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive at the destination", points.last(), 0.0, 0.0),
        )
        return Route(
            polyline = points,
            legs = listOf(RouteLeg(total, eta, eta, maneuvers)),
            distanceMeters = total,
            durationSeconds = eta,
            durationInTrafficSeconds = eta,
        )
    }

    private val a = route(lineA, 300.0)
    private val b = route(lineB, 360.0)

    private class Prefs : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any?>()
        override fun getString(key: String?, defValue: String?): String? = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = false
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private val context = object : ContextWrapper(null) {
        val prefs = Prefs()
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private fun session(source: MapDataSource = MockMapDataSource()): NavSession =
        NavSession(source, VoiceGuide(context), Haptics(context), DiagLog(context))

    /** The tap's swap runs on the session's own scope: wait until it lands. */
    private fun waitFor(what: String, s: NavSession, cond: (NavSession.State) -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!cond(s.state.value)) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    private fun offers(st: NavSession.State, line: List<LatLng>) = st.alternates.any { it.route.polyline === line }

    private fun tap(s: NavSession, line: List<LatLng>) {
        val i = s.state.value.alternates.indexOfFirst { it.route.polyline === line }
        assertTrue("the route is offered before the tap: ${s.state.value.alternates.size}", i >= 0)
        s.acceptAlternate(i)
        waitFor("the swap", s) { it.route?.polyline === line }
    }

    @Test fun theRouteLeftStaysOfferedBothWays() {
        val s = session()
        s.liveRechecks = false
        s.start(a, dest, "Destination", mode = TravelMode.DRIVE, offered = listOf(a, b))
        assertTrue("B offered while on A", offers(s.state.value, lineB))

        tap(s, lineB)
        assertTrue("A offered while on B", offers(s.state.value, lineA))
        assertTrue("B is not offered under itself", !offers(s.state.value, lineB))

        tap(s, lineA)
        assertSame("tapping the route left drives that route itself, not its gray copy", a, s.state.value.route)
        assertTrue("B still offered after switching back to A", offers(s.state.value, lineB))

        tap(s, lineB)
        assertTrue("and A again", offers(s.state.value, lineA))
        s.stop()
    }

    /** Read as often as it can be while routes are swapped: the driven route is never among the others. */
    @Test fun theRouteDrivenIsNeverOneOfTheOthers() {
        val s = session()
        s.liveRechecks = false
        s.start(a, dest, "Destination", mode = TravelMode.DRIVE, offered = listOf(a, b))
        val wrong = java.util.concurrent.atomic.AtomicInteger()
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val watcher = kotlin.concurrent.thread {
            while (!done.get()) s.state.value.let { st -> if (st.alternates.any { it.route.polyline === st.route?.polyline }) wrong.incrementAndGet() }
        }
        repeat(25) { tap(s, lineB); tap(s, lineA) }
        done.set(true)
        watcher.join()
        assertEquals(0, wrong.get())
        s.stop()
    }

    @Test fun theOthersAreToldAgainstTheRouteDriven() {
        val s = session()
        s.liveRechecks = false
        s.start(a, dest, "Destination", mode = TravelMode.DRIVE, offered = listOf(a, b))
        assertEquals(60.0, s.state.value.alternates.single().moreS, 0.001)
        // 600 m along the shared road the difference is the same, however long the drive has run.
        var m = 0.0
        while (m <= 600.0) {
            s.onLocation(LatLng(38.54 + m / 111_320.0, -121.74), speedMps = 13.0, accuracyM = 5.0, bearingDeg = 0.0)
            m += 20.0
        }
        assertEquals(60.0, s.state.value.alternates.single().moreS, 0.001)
        tap(s, lineB)
        assertEquals(-60.0, s.state.value.alternates.first { it.route.polyline === lineA }.moreS, 0.001)
        // The drive goes on from where the car is, not from the start of the route taken.
        assertEquals(600.0, s.state.value.nav.traveledM, 40.0)
        s.stop()
    }

    @Test fun pastTheSplitItGoes() {
        val s = session()
        s.liveRechecks = false
        s.start(a, dest, "Destination", mode = TravelMode.DRIVE, offered = listOf(a, b))
        var m = 0.0
        while (m <= 1_500.0) {
            s.onLocation(LatLng(38.54 + m / 111_320.0, -121.74), speedMps = 13.0, accuracyM = 5.0, bearingDeg = 0.0)
            if (m < 900.0) assertTrue("still ahead at $m m", offers(s.state.value, lineB))
            m += 20.0
        }
        assertTrue(s.state.value.alternates.isEmpty())
        s.stop()
    }

    private fun recheckSource(reply: () -> List<Route>): MapDataSource = object : MapDataSource by MockMapDataSource() {
        override suspend fun directions(
            origin: LatLng, destination: LatLng, mode: TravelMode, waypoints: List<LatLng>,
            avoidTolls: Boolean, avoidHighways: Boolean, avoidFerries: Boolean, urgent: Boolean,
            departBearingDeg: Double?, budgetMs: Long?, behind: List<LatLng>, turnRound: app.vela.core.data.TurnRoundVerdict?, googleSaid: MutableList<Route>?,
        ): List<Route> = reply()
    }

    private fun recheckJob(s: NavSession): Job? =
        NavSession::class.java.getDeclaredField("recheckJob").apply { isAccessible = true }.get(s) as Job?

    /** The unit-test clock reads 0 forever: put the last recheck far enough back that one is due. */
    private fun makeRecheckDue(s: NavSession) =
        NavSession::class.java.getDeclaredField("lastRecheckMs").apply { isAccessible = true }.setLong(s, -10_000_000L)

    @Test fun theRecheckOnTheRouteSwitchedToKeepsOfferingTheOther() {
        // From 100 m along, the reply's best route is A again, 30 s faster than what is left of B:
        // under the 90 s offer bar, so it is kept as a gray alternate .
        val freshA = route(lineA.drop(1), 300.0)
        val s = session(recheckSource { listOf(freshA) })
        s.start(a, dest, "Destination", mode = TravelMode.DRIVE, offered = listOf(a, b))
        tap(s, lineB)
        makeRecheckDue(s)
        s.onLocation(lineB[1], speedMps = 13.0, accuracyM = 5.0, bearingDeg = 0.0)
        val job = recheckJob(s)
        assertTrue("a recheck was launched", job != null)
        runBlocking { withTimeout(10_000) { job!!.join() } }
        val st = s.state.value
        assertSame("still on B", lineB, st.route?.polyline)
        assertTrue("no faster-route card for a 30 s saving", st.fasterRoute == null)
        assertTrue("the fresh A is a gray alternate: ${st.alternates.map { it.route.polyline.size }}", offers(st, freshA.polyline))
        s.stop()
    }
}
