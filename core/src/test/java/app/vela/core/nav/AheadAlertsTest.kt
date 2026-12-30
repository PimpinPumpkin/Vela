package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AheadAlertsTest {
    private val start = LatLng(38.55, -121.74)
    private fun north(m: Double) = LatLng(start.lat + m / 111_195.0, start.lng)

    private val cameras = AheadAlerts.Wants(speeding = false, speedCameras = true, plateCameras = true)
    private val speedingOnly = AheadAlerts.Wants(speeding = true, speedCameras = false, plateCameras = false)
    private val nothing = AheadAlerts.Wants(speeding = false, speedCameras = false, plateCameras = false)

    /** A car driving north from [start] at [speed] m/s, one fix a second. */
    private fun fix(i: Int, speed: Double = 15.0, limit: Double? = null, bearing: Double? = 0.0) =
        AheadAlerts.Fix(north(i * speed), 100.0 + i, speed, bearing, limit, 100_000L + i * 1000L)

    /** Runs the alerts with the scans searched at once against fixed cameras, as the app's
     *  search would find them. */
    private class Rig(val plates: List<LatLng> = emptyList(), val cams: List<LatLng> = emptyList()) {
        val a = AheadAlerts()
        val fired = mutableListOf<Pair<Int, AheadAlerts.Alert>>()
        var scans = 0

        fun feed(i: Int, fix: AheadAlerts.Fix, mode: AheadAlerts.Mode, wants: AheadAlerts.Wants, route: AheadAlerts.OnRoute? = null): AheadAlerts.Step {
            val step = a.onFix(fix, mode, wants, route)
            step.alerts.forEach { fired += i to it }
            step.scan?.let { s ->
                scans++
                a.scanned(s, along(s, cams), along(s, plates), fix.nowMs)
            }
            return step
        }

        private fun along(s: AheadAlerts.Scan, pts: List<LatLng>): List<Pair<String, Double>> {
            val cum = RouteProjection.cumulative(s.line)
            return pts.mapNotNull { p ->
                RouteProjection.alongMeters(s.line, cum, p, s.corridorM)?.let { String.format(java.util.Locale.US, "%.5f,%.5f", p.lat, p.lng) to it }
            }.sortedBy { it.second }
        }
    }

    // A simulated fix timed by the wall clock, then real fixes on the boot clock: the real ones
    // still run (they read as older, and were dropped until the process restarted).
    @Test fun `fixes on another clock after a wall clock fix still run`() {
        val r = Rig(plates = listOf(north(900.0)))
        val wall = fix(0).let { AheadAlerts.Fix(it.at, 1.78e9, it.speedMps, it.bearingDeg, it.limitKmh, it.nowMs) }
        r.feed(0, wall, AheadAlerts.Mode.FREE, cameras)
        for (i in 1..40) r.feed(i, fix(i), AheadAlerts.Mode.FREE, cameras)
        assertTrue("real fixes scan again", r.scans > 0)
        // A repeat of the same fix from the other feed is still dropped.
        val before = r.scans
        r.feed(40, fix(40), AheadAlerts.Mode.FREE, cameras)
        assertEquals(before, r.scans)
    }

    @Test fun `a plate camera ahead with no route is announced once, inside the lead`() {
        val cam = north(600.0)
        val rig = Rig(plates = listOf(cam))
        for (i in 0..60) rig.feed(i, fix(i), AheadAlerts.Mode.FREE, cameras)
        assertEquals(rig.fired.toString(), 1, rig.fired.size)
        val (i, alert) = rig.fired.single()
        assertEquals(AheadAlerts.Alert.PlateCameras(1), alert)
        val ahead = fix(i).at.distanceTo(cam)
        assertTrue("announced $ahead m ahead", ahead in 150.0..200.0) // 12 s at 15 m/s is 180 m
        assertTrue("scans every 4 s, not every fix", rig.scans in 10..20)
    }

    @Test fun `heads close together are one announcement with their count`() {
        val rig = Rig(plates = listOf(north(600.0), north(620.0), north(635.0)))
        for (i in 0..60) rig.feed(i, fix(i), AheadAlerts.Mode.FREE, cameras)
        assertEquals(listOf(AheadAlerts.Alert.PlateCameras(3)), rig.fired.map { it.second })
    }

    @Test fun `a speed camera ahead is announced once`() {
        val rig = Rig(cams = listOf(north(500.0)))
        for (i in 0..60) rig.feed(i, fix(i), AheadAlerts.Mode.FREE, cameras)
        assertEquals(listOf(AheadAlerts.Alert.SpeedCamera), rig.fired.map { it.second })
    }

    @Test fun `nothing is looked for when the camera alerts are off`() {
        val rig = Rig(plates = listOf(north(600.0)), cams = listOf(north(500.0)))
        for (i in 0..60) rig.feed(i, fix(i), AheadAlerts.Mode.FREE, nothing)
        assertTrue(rig.fired.isEmpty())
        assertEquals(0, rig.scans)
    }

    @Test fun `a camera off to the side or behind is never announced`() {
        val side = LatLng(north(600.0).lat, start.lng + 0.01) // about 870 m east
        val behind = north(-300.0)
        val rig = Rig(plates = listOf(side, behind))
        for (i in 0..60) rig.feed(i, fix(i), AheadAlerts.Mode.FREE, cameras)
        assertTrue(rig.fired.toString(), rig.fired.isEmpty())
    }

    @Test fun `standing still or with no course nothing is scanned`() {
        val rig = Rig(plates = listOf(north(100.0)))
        for (i in 0..10) rig.feed(i, fix(i, speed = 0.0), AheadAlerts.Mode.FREE, cameras)
        for (i in 11..20) rig.feed(i, fix(i, bearing = null), AheadAlerts.Mode.FREE, cameras)
        assertEquals(0, rig.scans)
        assertTrue(rig.fired.isEmpty())
    }

    @Test fun `the speeding alert waits for its switch`() {
        val off = Rig()
        for (i in 0..20) off.feed(i, fix(i, speed = 30.0, limit = 72.0), AheadAlerts.Mode.FREE, nothing)
        assertTrue(off.fired.isEmpty())
        val on = Rig()
        for (i in 0..20) on.feed(i, fix(i, speed = 30.0, limit = 72.0), AheadAlerts.Mode.FREE, speedingOnly)
        assertEquals(1, on.fired.size)
        val (i, alert) = on.fired.single()
        assertEquals(4, i) // the 4 s hold
        assertEquals(108, (alert as AheadAlerts.Alert.Speeding).speedKmh!!.toInt())
        assertEquals(72.0, alert.limitKmh!!, 0.0)
    }

    @Test fun `no limit, no speeding alert`() {
        val rig = Rig()
        for (i in 0..20) rig.feed(i, fix(i, speed = 30.0, limit = null), AheadAlerts.Mode.FREE, speedingOnly)
        assertTrue(rig.fired.isEmpty())
    }

    @Test fun `a fix both feeds hand in runs once`() {
        val wants = cameras.copy(speeding = true)
        val once = Rig(plates = listOf(north(600.0)), cams = listOf(north(450.0)))
        for (i in 0..60) once.feed(i, fix(i, limit = 40.0), AheadAlerts.Mode.FREE, wants)
        val twice = Rig(plates = listOf(north(600.0)), cams = listOf(north(450.0)))
        for (i in 0..60) {
            twice.feed(i, fix(i, limit = 40.0), AheadAlerts.Mode.FREE, wants) // the phone's feed
            val again = twice.feed(i, fix(i, limit = 40.0), AheadAlerts.Mode.FREE, wants) // the car's, the same fix
            assertTrue(again.alerts.isEmpty())
            assertNull(again.scan)
        }
        assertEquals(once.fired, twice.fired)
        assertEquals(3, twice.fired.size) // speeding, the speed camera, the plate camera
        assertEquals(once.scans, twice.scans)
    }

    @Test fun `an older fix after a newer one is dropped`() {
        val a = AheadAlerts()
        a.onFix(AheadAlerts.Fix(start, 105.0, 0.0, 0.0, null, 105_000L), AheadAlerts.Mode.FREE, cameras) // standing: nothing asked
        assertNull(a.onFix(fix(4), AheadAlerts.Mode.FREE, cameras).scan) // moving, but older
        assertNotNull(a.onFix(fix(6), AheadAlerts.Mode.FREE, cameras).scan)
    }

    @Test fun `off runs nothing, and a mode change starts over`() {
        val cam = north(600.0)
        val rig = Rig(plates = listOf(cam))
        for (i in 0..60) rig.feed(i, fix(i), AheadAlerts.Mode.OFF, cameras.copy(speeding = true))
        assertTrue(rig.fired.isEmpty())
        assertEquals(0, rig.scans)
        // Announced in one stretch of the mode, again after the mode was left and taken up again.
        val back = Rig(plates = listOf(cam))
        for (i in 0..30) back.feed(i, fix(i), AheadAlerts.Mode.FREE, cameras)
        assertEquals(1, back.fired.size)
        back.feed(31, fix(31), AheadAlerts.Mode.OFF, cameras)
        // Back where it started, driving the same road again.
        for (i in 0..30) back.feed(100 + i, AheadAlerts.Fix(north(i * 15.0), 200.0 + i, 15.0, 0.0, null, 300_000L + i * 1000L), AheadAlerts.Mode.FREE, cameras)
        assertEquals(2, back.fired.size)
    }

    @Test fun `a reset drops a scan that is still out`() {
        val rig = Rig(plates = listOf(north(200.0)))
        val step = rig.a.onFix(fix(0), AheadAlerts.Mode.FREE, cameras)
        val scan = assertNotNullAndGet(step.scan)
        rig.a.reset()
        rig.a.scanned(scan, emptyList(), listOf("k" to 200.0), fix(0).nowMs)
        // Not taken: the next fix asks again.
        assertNotNull(rig.a.onFix(fix(1), AheadAlerts.Mode.FREE, cameras).scan)
    }

    @Test fun `a failed scan lets the next fix ask again`() {
        val a = AheadAlerts()
        val scan = assertNotNullAndGet(a.onFix(fix(0), AheadAlerts.Mode.FREE, cameras).scan)
        assertNull(a.onFix(fix(1), AheadAlerts.Mode.FREE, cameras).scan) // one at a time
        a.scanFailed(scan)
        assertNotNull(a.onFix(fix(2), AheadAlerts.Mode.FREE, cameras).scan)
    }

    // ---- Along a route (a drive on the car screen with no phone controller) ----

    /** North 500 m, then east: a camera on the eastward leg is past a bend for a straight line. */
    private val bendRoute: List<LatLng> = run {
        val corner = north(500.0)
        listOf(start, north(250.0), corner) + (1..10).map { LatLng(corner.lat, corner.lng + it * 200.0 / (111_195.0 * Math.cos(Math.toRadians(corner.lat)))) }
    }

    private fun routedFix(i: Int, poly: List<LatLng>, cum: DoubleArray, speed: Double = 15.0): Pair<AheadAlerts.Fix, AheadAlerts.OnRoute> {
        val m = i * speed
        val at = RouteProjection.pointAt(poly, cum, m)
        return AheadAlerts.Fix(at, 100.0 + i, speed, null, null, 100_000L + i * 1000L) to AheadAlerts.OnRoute(poly, cum, m)
    }

    @Test fun `on a route the look ahead follows the route round a bend`() {
        val cum = RouteProjection.cumulative(bendRoute)
        val pastBend = RouteProjection.pointAt(bendRoute, cum, 900.0)
        val rig = Rig(plates = listOf(pastBend))
        for (i in 0..80) {
            val (f, r) = routedFix(i, bendRoute, cum)
            rig.feed(i, f, AheadAlerts.Mode.ROUTED, cameras, r)
        }
        assertEquals(1, rig.fired.size)
        val at = rig.fired.single().first * 15.0
        assertTrue("announced ${900 - at} m ahead along the route", (900 - at) in 150.0..200.0)
    }

    @Test fun `a reroute scans the new route and does not repeat a camera`() {
        val cum = RouteProjection.cumulative(bendRoute)
        val cam = north(400.0)
        val rig = Rig(plates = listOf(cam))
        for (i in 0..15) {
            val (f, r) = routedFix(i, bendRoute, cum)
            rig.feed(i, f, AheadAlerts.Mode.ROUTED, cameras, r)
        }
        assertEquals(listOf(15), rig.fired.map { it.first }) // 175 m ahead
        // A new route from where the car is (240 m), counted from 0, still past the same camera.
        val fresh = listOf(north(240.0)) + bendRoute.drop(1)
        val freshCum = RouteProjection.cumulative(fresh)
        val scansBefore = rig.scans
        for (i in 16..25) {
            val m = (i - 16) * 15.0
            val f = AheadAlerts.Fix(RouteProjection.pointAt(fresh, freshCum, m), 100.0 + i, 15.0, null, null, 100_000L + i * 1000L)
            rig.feed(i, f, AheadAlerts.Mode.ROUTED, cameras, AheadAlerts.OnRoute(fresh, freshCum, m))
        }
        assertTrue("the new route is scanned at once", rig.scans > scansBefore)
        assertEquals(1, rig.fired.size)
    }

    @Test fun `routed with no route in hand runs the speeding alert only`() {
        val rig = Rig(plates = listOf(north(300.0)))
        for (i in 0..20) rig.feed(i, fix(i, speed = 30.0, limit = 72.0), AheadAlerts.Mode.ROUTED, cameras.copy(speeding = true), null)
        assertEquals(listOf(4), rig.fired.map { it.first })
        assertEquals(0, rig.scans)
    }

    @Test fun `the stretch ahead on a route`() {
        val poly = listOf(start, north(500.0), north(1000.0), north(1500.0), north(2000.0))
        val cum = RouteProjection.cumulative(poly)
        val ahead = AheadAlerts.routeAhead(poly, cum, 250.0, 1200.0)
        assertEquals(4, ahead.size)
        assertEquals(250.0, start.distanceTo(ahead.first()), 1.0)
        assertEquals(1450.0, start.distanceTo(ahead.last()), 1.0)
        val end = AheadAlerts.routeAhead(poly, cum, 1900.0, 1200.0)
        assertEquals(2000.0, start.distanceTo(end.last()), 1.0)
    }

    // ---- Which alerts run ----

    @Test fun `the mode`() {
        fun mode(nav: Boolean = false, phone: Boolean = false, car: Boolean = false, driving: Boolean = false, noRoute: Boolean = true, drive: Boolean = true) =
            AheadAlerts.mode(nav, phone, car, driving, noRoute, drive)
        assertEquals(AheadAlerts.Mode.OFF, mode())
        assertEquals(AheadAlerts.Mode.FREE, mode(driving = true))
        assertEquals(AheadAlerts.Mode.FREE, mode(car = true))
        assertEquals(AheadAlerts.Mode.FREE, mode(car = true, phone = true))
        assertEquals(AheadAlerts.Mode.OFF, mode(car = true, noRoute = false))
        assertEquals(AheadAlerts.Mode.FREE, mode(car = true, noRoute = false, driving = true))
        // A drive is the phone controller's while it lives.
        assertEquals(AheadAlerts.Mode.OFF, mode(nav = true, phone = true, car = true, driving = true))
        assertEquals(AheadAlerts.Mode.ROUTED, mode(nav = true, car = true))
        assertEquals(AheadAlerts.Mode.OFF, mode(nav = true, car = true, drive = false))
        assertEquals(AheadAlerts.Mode.OFF, mode(nav = true))
    }

    @Test fun `custom camera lead extends look ahead beyond default and fires early`() {
        val cam = north(2_000.0)
        val rig = Rig(plates = listOf(cam))
        val customWants = cameras.copy(plateCameraLeadM = 1_500.0)
        for (i in 0..45) rig.feed(i, fix(i, speed = 15.0), AheadAlerts.Mode.FREE, customWants)
        assertEquals(1, rig.fired.size)
        val (i, alert) = rig.fired.single()
        assertEquals(AheadAlerts.Alert.PlateCameras(1), alert)
        val ahead = fix(i).at.distanceTo(cam)
        assertTrue("announced $ahead m ahead with 1500 m lead", ahead in 1_450.0..1_505.0)
    }

    private fun <T> assertNotNullAndGet(v: T?): T {
        assertNotNull(v)
        return v!!
    }
}
