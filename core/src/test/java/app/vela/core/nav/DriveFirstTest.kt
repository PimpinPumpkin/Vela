package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import app.vela.core.model.RouteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A drive begins on Google's first answer; the finished plan is laid over it. 3 km straight north through Davis, points 100 m apart, a right after 1,500 m. */
class DriveFirstTest {
    private fun at(m: Double, eastM: Double = 0.0) = LatLng(38.54 + m / 111_320.0, -121.74 + eastM / (111_320.0 * Math.cos(Math.toRadians(38.54))))
    private val line = List(31) { at(it * 100.0) }

    /** As the planner holds it: Google's steps, no arrival among them. */
    private val shown = Route(
        polyline = line,
        legs = listOf(RouteLeg(3000.0, 300.0, 420.0, listOf(
            Maneuver(ManeuverType.DEPART, "Head north on A St", at(0.0), 1500.0, 150.0, road = "A St"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto B St", at(1500.0), 1500.0, 150.0, road = "B St"),
        ))),
        distanceMeters = 3000.0, durationSeconds = 300.0, durationInTrafficSeconds = 420.0, provisional = true, source = RouteSource.GOOGLE_PROVISIONAL,
    )

    /** The finished plan: the open router's line 4 m beside it, another time, one more step and lanes. */
    private fun full(eastM: Double = 4.0) = Route(
        polyline = List(61) { at(it * 50.0, eastM) },
        legs = listOf(RouteLeg(3010.0, 260.0, 380.0, listOf(
            Maneuver(ManeuverType.DEPART, "Head north on A Street", at(0.0, eastM), 700.0, 60.0, road = "A Street"),
            Maneuver(ManeuverType.CONTINUE, "Continue onto A Street", at(700.0, eastM), 800.0, 70.0, road = "A Street"),
            Maneuver(ManeuverType.TURN_RIGHT, "Turn right onto B Street", at(1500.0, eastM), 1500.0, 130.0, road = "B Street"),
            Maneuver(ManeuverType.ARRIVE, "Arrive", at(3000.0, eastM), 0.0, 0.0),
        ))),
        distanceMeters = 3010.0, durationSeconds = 260.0, durationInTrafficSeconds = 380.0, source = RouteSource.OSRM,
    )

    private fun session(): NavSession {
        val ctx = object : android.content.ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences = NoPrefs
            override fun getSystemService(name: String): Any? = null
            override fun getApplicationContext(): android.content.Context = this
        }
        val data = java.lang.reflect.Proxy.newProxyInstance(
            app.vela.core.data.MapDataSource::class.java.classLoader, arrayOf(app.vela.core.data.MapDataSource::class.java),
        ) { _, _, _ -> throw AssertionError("no fetch") } as app.vela.core.data.MapDataSource
        return NavSession(
            data, app.vela.core.voice.VoiceGuide(ctx).apply { muted = true },
            app.vela.core.feedback.Haptics(ctx), app.vela.core.diag.DiagLog(ctx),
        ).apply { replayMode = true; liveRechecks = false }
    }

    private object NoPrefs : android.content.SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
        override fun getString(key: String?, defValue: String?) = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String?, defValue: Int) = defValue
        override fun getLong(key: String?, defValue: Long) = defValue
        override fun getFloat(key: String?, defValue: Float) = defValue
        override fun getBoolean(key: String?, defValue: Boolean) = defValue
        override fun contains(key: String?) = false
        override fun edit(): android.content.SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test fun `only Google's own placed steps can be driven before the plan is finished`() {
        assertTrue(DriveFirst.ready(shown))
        val first = DriveFirst.begin(shown)!!
        assertTrue(first.drivable && first.hasRealSteps)
        assertEquals(ManeuverType.ARRIVE, first.maneuvers.last().type) // the engine ends the drive at the last step
        assertSame(line, first.polyline)
        assertEquals(420.0, first.durationInTrafficSeconds!!, 0.0)
        // The first look (no steps) and steps without seconds of their own wait.
        assertNull(DriveFirst.begin(shown.copy(legs = listOf(RouteLeg(3000.0, 300.0, 420.0, emptyList())))))
        assertNull(DriveFirst.begin(shown.copy(legs = shown.legs.map { l -> l.copy(maneuvers = l.maneuvers.map { it.copy(durationSeconds = 0.0) }) })))
        assertNull(DriveFirst.begin(shown.copy(provisional = false)))
    }

    @Test fun `the plan brings its steps, not its line or its time, and never another way`() {
        val first = DriveFirst.begin(shown)!!
        val laid = DriveFirst.laidOver(first, full())!!
        assertSame(line, laid.polyline)
        assertEquals(4, laid.maneuvers.size)
        assertEquals(420.0, laid.durationInTrafficSeconds!!, 0.0)
        assertEquals(300.0, laid.durationSeconds, 0.0)
        assertEquals("the steps add up to the driven time", 300.0, laid.maneuvers.sumOf { it.durationSeconds }, 0.01)
        assertEquals(61, laid.drawPolyline!!.size)
        assertNull(DriveFirst.laidOver(first, full(eastM = 400.0)))
        assertNull(DriveFirst.laidOver(first, full().copy(abbreviatedSteps = true)))
        assertNull(DriveFirst.laidOver(first, shown))
    }

    @Test fun `the drive stands before the details and they do not begin it again`() {
        val s = session()
        val first = DriveFirst.begin(shown)!!
        s.start(first, line.last(), "Destination")
        assertTrue(s.state.value.navigating)
        assertEquals(420.0, s.state.value.remainingDuration, 0.0)
        assertTrue(s.applyDetails(DriveFirst.laidOver(first, full())!!))
        assertEquals("no minute changes at the start", 420.0, s.state.value.remainingDuration, 0.0)
        assertEquals(0, s.state.value.nav.stepIndex)
        s.stop()

        // The same, 1,200 m on: Google's right turn is the third step of the finished list.
        s.start(first, line.last(), "Destination")
        var m = 0.0
        while (m <= 1200.0) { s.onLocation(at(m), speedMps = 13.0, accuracyM = 5.0, bearingDeg = 0.0); m += 20.0 }
        val before = s.state.value
        assertEquals(1, before.nav.stepIndex)
        assertTrue(before.nav.spoken.isNotEmpty())
        assertTrue(s.applyDetails(DriveFirst.laidOver(first, full())!!))
        val after = s.state.value
        assertEquals(2, after.nav.stepIndex)
        assertEquals("Turn right onto B Street", after.maneuverText)
        assertEquals(before.nav.traveledM, after.nav.traveledM, 0.0)
        assertEquals(before.nav.distanceToNextManeuver, after.nav.distanceToNextManeuver, 6.0)
        assertEquals("not said twice", before.nav.spoken, after.nav.spoken)
        assertEquals(before.remainingDuration, after.remainingDuration, 20.0)
        s.stop()
    }

    @Test fun `a turn already announced and passed does not come back`() {
        val from = DriveFirst.begin(shown)!!
        val to = DriveFirst.laidOver(from, full())!!
        // 25 m before the right turn the engine has moved on to the arrival.
        val st = NavEngine.carry(NavState(stepIndex = 2, traveledM = 1475.0), from, to)
        assertEquals(ManeuverType.ARRIVE, to.maneuvers[st.stepIndex].type)
    }

    @Test fun `an end before the details leaves nothing behind`() {
        val s = session()
        val first = DriveFirst.begin(shown)!!
        s.start(first, line.last(), "Destination")
        s.stop()
        assertFalse(s.applyDetails(DriveFirst.laidOver(first, full())!!))
        assertFalse(s.state.value.navigating)
        assertNull(s.state.value.route)
        // Nor do they reach the next drive, on another line.
        val next = DriveFirst.begin(shown.copy(polyline = ArrayList(line)))!!
        s.start(next, line.last(), "Destination")
        assertFalse(s.applyDetails(DriveFirst.laidOver(first, full())!!))
        assertSame(next, s.state.value.route)
        s.stop()
    }
}
