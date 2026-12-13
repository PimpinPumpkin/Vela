package app.vela.ui.map

import app.vela.core.model.Lane
import app.vela.core.model.LatLng
import app.vela.core.model.Maneuver
import app.vela.core.model.ManeuverType
import app.vela.core.model.Route
import app.vela.core.model.RouteLeg
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Zoom to the next turn" ([NavFraming], SPEC 4.7 Framing). Fixture: a 1080 x 2340 px phone at
 *  420 dpi (2.625), the turn card ending 230 dp down, near Davis (latitude 38.54). */
class ZoomToTurnTest {
    private val heightDp = 2340 / 2.625
    private val arrowDp = heightDp * (1 + NavFraming.DEFAULT_PAD) / 2
    private val upDp = arrowDp - 230.0 - NavFraming.TURN_MARGIN_DP
    private val lat = 38.54

    /** Meters from the arrow to the row [upDp] above it at [zoom], with the camera tilted [tilt]. */
    private fun metersToEdge(zoom: Double, tilt: Double) = NavFraming.groundAhead(upDp, tilt, heightDp) * NavFraming.metersPerDp(zoom, lat)

    @Test fun `flat the ground is the screen`() {
        assertEquals(392.0, NavFraming.groundAhead(392.0, 0.0, heightDp), 1e-9)
        assertEquals(392.0, NavFraming.screenUp(392.0, 0.0, heightDp), 1e-9)
    }

    @Test fun `tilted rows round-trip through the projection`() {
        for (tilt in listOf(11.0, 33.0, 55.0)) for (up in listOf(0.0, 100.0, 392.3, 622.3)) {
            val g = NavFraming.groundAhead(up, tilt, heightDp)
            assertEquals("tilt $tilt up $up", up, NavFraming.screenUp(g, tilt, heightDp), 1e-6)
            assertTrue("tilt $tilt up $up", g >= up - 1e-9)
        }
        // At the drive tilt the 344 dp above the arrow reach almost three times as much ground.
        assertEquals(949.0, NavFraming.groundAhead(upDp, 55.0, heightDp), 1.0)
    }

    /** The car's snapshot keeps its view centered and moves the target, so the arrow sits under
     *  the center: a Desktop Head Unit at 800x480, a 370 px surface with the visible area from 11
     *  to 359 px, the arrow at 86% of it (issue #995). */
    @Test fun `an arrow under the center reaches less ground, and the turn lands on its row`() {
        val h = 370.0
        val arrowY = 11.0 + 348.0 * 0.86
        val below = arrowY - h / 2
        val up = 348.0 * 0.86 - 40.0
        for (tilt in listOf(0.0, 20.0, 40.0, 55.0)) {
            val g = NavFraming.groundAhead(up, tilt, h, below)
            // Forward: the ground point g beyond the arrow is (g - arrow to center) beyond the center.
            val toCenter = app.vela.car.CarFraming.targetOffset(below, 0.0, tilt, h).first
            val rowAboveCenter = NavFraming.screenUp(g - toCenter, tilt, h)
            assertEquals("tilt $tilt", up - below, rowAboveCenter, 1e-6)
        }
        // At the drive tilt, taking the arrow for the center overstated the reach about 2.6 times,
        // and the zoom put a turn 1.6 km out well past the top of the map.
        val asCenter = NavFraming.groundAhead(up, 55.0, h)
        val real = NavFraming.groundAhead(up, 55.0, h, below)
        assertTrue("reach $asCenter against $real", asCenter > 2.4 * real && asCenter < 2.8 * real)
        val z = NavFraming.turnZoomFlattening(1650.0, up, h, 55.0, lat, below)
        assertTrue("zoom $z", z < 14.6)
    }

    @Test fun `meters per dp follow the 512 px world`() {
        assertEquals(NavFraming.EARTH_CIRCUMFERENCE_M / 512, NavFraming.metersPerDp(0.0, 0.0), 1e-6)
        assertEquals(0.934, NavFraming.metersPerDp(16.0, lat), 0.001)
    }

    @Test fun `the turn zoom puts the turn at the edge`() {
        for (m in listOf(200.0, 1000.0, 2000.0)) {
            val z = NavFraming.turnZoom(m, upDp, heightDp, 55.0, lat)
            assertEquals("$m m", m, metersToEdge(z, 55.0), 0.01)
        }
        // On the fixture a turn 1 km ahead frames at about z15.8, and the speed zoom at 30 m/s
        // (z15.8) frames one about 1.02 km ahead.
        assertEquals(15.83, NavFraming.turnZoom(1000.0, upDp, heightDp, 55.0, lat), 0.01)
        assertEquals(1019.0, metersToEdge(15.8, 55.0), 1.0)
        // Farther is farther out.
        assertTrue(NavFraming.turnZoom(3000.0, upDp, heightDp, 55.0, lat) < NavFraming.turnZoom(2000.0, upDp, heightDp, 55.0, lat))
    }

    @Test fun `nothing to frame is NaN`() {
        assertTrue(NavFraming.turnZoom(0.0, upDp, heightDp, 55.0, lat).isNaN())
        assertTrue(NavFraming.turnZoom(500.0, 0.0, heightDp, 55.0, lat).isNaN())
        assertTrue(NavFraming.turnZoom(500.0, -10.0, heightDp, 55.0, lat).isNaN())
        assertTrue(NavFraming.turnZoom(500.0, upDp, 0.0, 55.0, lat).isNaN())
    }

    @Test fun `below z15 the camera flattens and the zoom allows for it`() {
        // Within the full tilt the two agree.
        val near = NavFraming.turnZoomFlattening(1000.0, upDp, heightDp, 55.0, lat)
        assertEquals(NavFraming.turnZoom(1000.0, upDp, heightDp, 55.0, lat), near, 1e-9)
        assertTrue(near > NAV_TILT_FULL_ZOOM)
        // 2 km already lies flatter: about z13.7 at 27 degrees.
        assertEquals(13.74, NavFraming.turnZoomFlattening(2000.0, upDp, heightDp, 55.0, lat), 0.01)
        // 3 km: about z12.8 with the camera at 7.5 degrees, and the turn still at the edge there.
        val far = NavFraming.turnZoomFlattening(3000.0, upDp, heightDp, 55.0, lat)
        assertEquals(12.84, far, 0.01)
        assertEquals(7.5, NavFraming.tiltAt(far, 55.0), 0.1)
        assertEquals(3000.0, metersToEdge(far, NavFraming.tiltAt(far, 55.0)), 1.0)
        assertTrue(far < NavFraming.turnZoom(3000.0, upDp, heightDp, 55.0, lat))
        // 5 km: flat, about z12.0.
        val flat = NavFraming.turnZoomFlattening(5000.0, upDp, heightDp, 55.0, lat)
        assertEquals(12.04, flat, 0.01)
        assertEquals(0.0, NavFraming.tiltAt(flat, 55.0), 1e-9)
        assertEquals(5000.0, metersToEdge(flat, 0.0), 1.0)
        // A shove-set tilt is honored as the wanted one.
        assertEquals(20.0, NavFraming.tiltAt(16.0, 20.0), 1e-9)
    }

    @Test fun `the speed zoom wins near the turn and the floor far from it`() {
        val speed = 17.0
        assertEquals(speed, NavFraming.withTurn(speed, 18.4), 1e-9)
        assertEquals(speed, NavFraming.withTurn(speed, Double.NaN), 1e-9)
        assertEquals(15.1, NavFraming.withTurn(speed, 15.1), 1e-9)
        assertEquals(NavFraming.ZOOM_TURN_MIN, NavFraming.withTurn(speed, 10.2), 1e-9)
        assertEquals(11.0, NavFraming.withTurn(speed, 10.2, floor = 11.0), 1e-9) // the dial lowers the floor
        // On the fixture the floor frames a turn about 5.1 km ahead; a farther one sits off the top.
        assertEquals(5146.0, metersToEdge(NavFraming.ZOOM_TURN_MIN, NavFraming.tiltAt(NavFraming.ZOOM_TURN_MIN, 55.0)), 1.0)
    }

    @Test fun `the target is the next step that asks something of the driver`() {
        val a = LatLng(38.54, -121.74)
        val b = LatLng(38.55, -121.74)
        val c = LatLng(38.56, -121.74)
        val end = LatLng(38.57, -121.74)
        fun m(type: ManeuverType, at: LatLng) = Maneuver(type, "", at, 1000.0, 60.0)
        val steps = listOf(m(ManeuverType.DEPART, a), m(ManeuverType.CONTINUE, b), m(ManeuverType.STRAIGHT, c), m(ManeuverType.TURN_LEFT, end))
        val route = Route(
            polyline = listOf(a, b, c, end),
            legs = listOf(RouteLeg(3000.0, 180.0, null, steps)),
            distanceMeters = 3000.0, durationSeconds = 180.0, durationInTrafficSeconds = null,
        )
        NavTurnTarget.update(route, 0)
        assertEquals(a, NavTurnTarget.point)
        NavTurnTarget.update(route, 1)
        assertEquals(end, NavTurnTarget.point)
        NavTurnTarget.update(route, 3)
        assertEquals(end, NavTurnTarget.point)
        NavTurnTarget.update(route, 4)
        assertNull(NavTurnTarget.point)
        NavTurnTarget.update(null, 0)
        assertNull(NavTurnTarget.point)
    }

    @Test fun `a straight step with a lane fork the voice announces is a target`() {
        val a = LatLng(38.54, -121.74)
        val b = LatLng(38.55, -121.74)
        val c = LatLng(38.56, -121.74)
        val end = LatLng(38.57, -121.74)
        // An off lane pointing straight beside the lanes to use: the engine speaks this one.
        val fork = listOf(Lane(listOf("straight"), valid = false), Lane(listOf("slight right"), valid = true))
        val steps = listOf(
            Maneuver(ManeuverType.DEPART, "", a, 1000.0, 60.0),
            Maneuver(ManeuverType.CONTINUE, "", b, 1000.0, 60.0),
            Maneuver(ManeuverType.STRAIGHT, "", c, 1000.0, 60.0, lanes = fork),
            Maneuver(ManeuverType.TURN_LEFT, "", end, 1000.0, 60.0),
        )
        val route = Route(
            polyline = listOf(a, b, c, end),
            legs = listOf(RouteLeg(3000.0, 180.0, null, steps)),
            distanceMeters = 3000.0, durationSeconds = 180.0, durationInTrafficSeconds = null,
        )
        NavTurnTarget.update(route, 1)
        assertEquals(c, NavTurnTarget.point)
        NavTurnTarget.update(route, 2)
        assertEquals(c, NavTurnTarget.point)
        NavTurnTarget.update(route, 3)
        assertEquals(end, NavTurnTarget.point)
        NavTurnTarget.update(null, 0)
    }

    /** Heading-up with "Turn toward the next turn" off (#1122): the zoom also keeps a turn off to
     *  the side inside the map's half width less [NavFraming.TURN_SIDE_MARGIN_DP]. */
    @Test fun `a turn off to the side is kept inside the sides`() {
        val halfDp = 1080 / 2.625 / 2 - NavFraming.TURN_SIDE_MARGIN_DP
        val d = NavFraming.cameraDistanceDp(heightDp)
        /** Where the point lands across the screen from the arrow's column at [zoom], in dp. */
        fun across(groundM: Double, offDeg: Double, zoom: Double): Double {
            val m = NavFraming.metersPerDp(zoom, lat)
            val l = groundM * Math.abs(Math.sin(Math.toRadians(offDeg))) / m
            val f = groundM * Math.cos(Math.toRadians(offDeg)) / m
            val p = Math.toRadians(NavFraming.tiltAt(zoom, 55.0))
            return l * d / (d + f * Math.sin(p))
        }
        // Flat, the center's scale: 3 km out 40 degrees off sits on the half width at z12.29.
        val flat = NavFraming.sideZoom(3000.0, 40.0, halfDp, 0.0, heightDp, lat)
        assertEquals(3000.0 * Math.sin(Math.toRadians(40.0)), NavFraming.metersPerDp(flat, lat) * halfDp, 1e-6)
        // Either side, and past behind, the same.
        assertEquals(flat, NavFraming.sideZoom(3000.0, -40.0, halfDp, 0.0, heightDp, lat), 1e-9)
        assertEquals(flat, NavFraming.sideZoom(3000.0, 140.0, halfDp, 0.0, heightDp, lat), 1e-9)
        // Straight ahead there is nothing to fit.
        assertTrue(NavFraming.sideZoom(3000.0, 0.0, halfDp, 55.0, heightDp, lat).isNaN())
        // The fit lands the point on the half width, the tilt that zoom has included.
        for ((g, off, want) in listOf(Triple(1000.0, 20.0, 15.23), Triple(1000.0, 40.0, 13.99), Triple(3000.0, 40.0, 12.29), Triple(5000.0, 60.0, 11.12))) {
            val ahead = NavFraming.turnZoomFlattening(g, upDp, heightDp, 55.0, lat)
            val z = NavFraming.withSide(ahead, g, off, halfDp, 55.0, heightDp, lat)
            assertEquals("$g m $off deg", want, z, 0.01)
            assertEquals("$g m $off deg", halfDp, across(g, off, z), 0.05)
        }
        // A turn 20 degrees off 2 or 3 km out fits ahead before it reaches a side.
        for (g in listOf(2000.0, 3000.0)) {
            val ahead = NavFraming.turnZoomFlattening(g, upDp, heightDp, 55.0, lat)
            assertEquals(ahead, NavFraming.withSide(ahead, g, 20.0, halfDp, 55.0, heightDp, lat), 1e-12)
            assertTrue(across(g, 20.0, ahead) < halfDp)
        }
        // Nothing ahead to frame stays nothing.
        assertTrue(NavFraming.withSide(Double.NaN, 3000.0, 40.0, halfDp, 55.0, heightDp, lat).isNaN())
    }

    /** North-up (#1138): flat, north at the top, the arrow in the middle between the card (230 dp)
     *  and the bar (140 dp above the bottom), the turn kept inside the box around it. */
    @Test fun `north-up the turn is kept inside the map around the arrow`() {
        val barDp = heightDp - 140.0
        val f = NavFraming.frame(2340.0, 2.625, 2.625, 230 * 2.625, barDp * 2.625, NavFraming.belowPuck(true, 40 * 2.625), northUp = true)
        val arrow = heightDp * (1 + f.pad) / 2
        assertEquals(490.71, arrow, 0.01)
        val up = arrow - 230.0 - NavFraming.TURN_MARGIN_DP
        val down = barDp - arrow - NavFraming.TURN_SIDE_MARGIN_DP
        val half = 1080 / 2.625 / 2 - NavFraming.TURN_SIDE_MARGIN_DP
        fun z(g: Double, brg: Double) = NavFraming.northUpZoom(g, brg, up, down, half, lat)
        /** Where the point lands from the arrow at [zoom], in dp: right and up. */
        fun at(g: Double, brg: Double, zoom: Double): Pair<Double, Double> {
            val m = NavFraming.metersPerDp(zoom, lat)
            val b = Math.toRadians(brg)
            return Pair(g * Math.sin(b) / m, g * Math.cos(b) / m)
        }
        // North lands on the top of the box, east on its side, south on its bottom.
        assertEquals(13.50, z(1000.0, 0.0), 0.01)
        assertEquals(up, at(1000.0, 0.0, z(1000.0, 0.0)).second, 1e-6)
        assertEquals(13.24, z(1000.0, 90.0), 0.01)
        assertEquals(half, at(1000.0, 90.0, z(1000.0, 90.0)).first, 1e-6)
        assertEquals(z(1000.0, 90.0), z(1000.0, 270.0), 1e-9)
        assertEquals(13.67, z(1000.0, 180.0), 0.01)
        assertEquals(-down, at(1000.0, 180.0, z(1000.0, 180.0)).second, 1e-6)
        // A diagonal is held by whichever edge it reaches first, and stays inside the other.
        for (brg in listOf(30.0, 45.0, 135.0, 200.0, 300.0)) {
            val zz = z(1500.0, brg)
            val (x, y) = at(1500.0, brg, zz)
            assertTrue("brg $brg", Math.abs(x) <= half + 1e-6 && y <= up + 1e-6 && -y <= down + 1e-6)
            assertTrue("brg $brg", Math.abs(Math.abs(x) - half) < 1e-6 || Math.abs(y - up) < 1e-6 || Math.abs(-y - down) < 1e-6)
        }
        // Farther is farther out; the floor holds 2.8 km north, 2.4 km to the side, 3.2 km south.
        assertTrue(z(2000.0, 0.0) < z(1000.0, 0.0))
        assertEquals(2821.0, up * NavFraming.metersPerDp(NavFraming.ZOOM_TURN_MIN, lat), 1.0)
        assertEquals(2357.0, half * NavFraming.metersPerDp(NavFraming.ZOOM_TURN_MIN, lat), 1.0)
        assertEquals(3179.0, down * NavFraming.metersPerDp(NavFraming.ZOOM_TURN_MIN, lat), 1.0)
        // The speed zoom wins near the turn: at 30 m/s (z15.8) a turn 150 m north is in already.
        assertEquals(15.8, NavFraming.withTurn(15.8, z(150.0, 0.0)), 1e-9)
        // Nothing to frame, or no room toward the turn, is NaN; no room the other way does not matter.
        assertTrue(z(0.0, 0.0).isNaN())
        assertTrue(NavFraming.northUpZoom(1000.0, 0.0, 0.0, down, half, lat).isNaN())
        assertTrue(NavFraming.northUpZoom(1000.0, 90.0, up, down, 0.0, lat).isNaN())
        assertEquals(z(1000.0, 0.0), NavFraming.northUpZoom(1000.0, 0.0, up, -5.0, half, lat), 1e-9)
        // With the room split unevenly the side the turn lies on is the one that counts.
        assertEquals(z(1000.0, 90.0), NavFraming.northUpZoom(1000.0, 90.0, up, down, 20.0, half, lat), 1e-9)
        assertEquals(z(1000.0, 270.0), NavFraming.northUpZoom(1000.0, 270.0, up, down, half, 20.0, lat), 1e-9)
    }

    /** The north-up slide's room on the same fixture: the card at 230 dp, the bar 140 dp above the
     *  bottom, the road-name pill (40 dp) under the arrow, no speed box and no button column. */
    private fun slideRoom() = NavFraming.SlideRoom().apply {
        width = 1080 / 2.625
        height = heightDp
        top = 230.0
        bottom = heightDp - 140.0
        side = NavFraming.ARROW_HALF_PX / 2.625 + NavFraming.MARGIN_DP
        below = NavFraming.belowPuck(true, 40 * 2.625) / 2.625 + NavFraming.MARGIN_DP
    }

    private class Slid(val slide: Double, val x: Double, val y: Double, val zoom: Double)

    /** The slide and the zoom for a turn [g] meters off at [brg], at the speed zoom [sz], the way
     *  `NavFramer.slideTarget` and `NavFramer.turnZoom` take them. */
    private fun slid(room: NavFraming.SlideRoom, g: Double, brg: Double, sz: Double = 15.8): Slid {
        val f = NavFraming.frame(2340.0, 2.625, 2.625, room.top * 2.625, room.bottom * 2.625, NavFraming.belowPuck(true, 40 * 2.625), northUp = true)
        val home = heightDp * (1 + f.pad) / 2
        val need = NavFraming.slideNeed(g, brg, sz, lat, room, home)
        val s = if (need > 0.0) minOf(need, NavFraming.slideLimit(brg, room, home, NavFraming.SLIDE_BEHIND_DP, NavFraming.SLIDE_MAX_DP)) else 0.0
        val b = Math.toRadians(brg)
        val x = room.width / 2 - Math.sin(b) * s
        val y = home + Math.cos(b) * s
        val z = NavFraming.northUpZoom(
            g, brg, y - room.top - NavFraming.TURN_MARGIN_DP, room.bottom - NavFraming.TURN_SIDE_MARGIN_DP - y,
            x - NavFraming.TURN_SIDE_MARGIN_DP, room.width - NavFraming.TURN_SIDE_MARGIN_DP - x, lat,
        )
        return Slid(s, x, y, NavFraming.withTurn(sz, z))
    }

    /** North-up with the slide (#1138): the arrow goes away from the turn as far as the room
     *  behind it allows, and the zoom comes in by as much as the reach toward the turn grew. */
    @Test fun `north-up the arrow slides away from the turn and the zoom comes in`() {
        val room = slideRoom()
        // 1 km north: down 160 dp (the most), z13.50 was, z14.38 now.
        val n = slid(room, 1000.0, 0.0)
        assertEquals(160.0, n.slide, 1e-9)
        assertEquals(14.38, n.zoom, 0.01)
        // The map kept behind it, to the bar, is the 100 dp asked for, give or take the cap.
        assertTrue(room.bottom - n.y >= NavFraming.SLIDE_BEHIND_DP)
        // Its glyph and the pill under it stay clear of the bar.
        assertTrue(n.y + room.below <= room.bottom)
        // 1 km east: left until 100 dp of map stay behind it (105.7 dp), z13.24 was, z13.98 now.
        val e = slid(room, 1000.0, 90.0)
        assertEquals(1080 / 2.625 / 2 - NavFraming.SLIDE_BEHIND_DP, e.slide, 1e-6)
        assertEquals(13.98, e.zoom, 0.01)
        assertEquals(NavFraming.SLIDE_BEHIND_DP, e.x, 1e-6)
        // West mirrors it on this fixture.
        assertEquals(e.zoom, slid(room, 1000.0, 270.0).zoom, 1e-9)
        // 1 km south: up 160 dp, z13.67 was, z14.48 now.
        val s = slid(room, 1000.0, 180.0)
        assertEquals(160.0, s.slide, 1e-9)
        assertEquals(14.48, s.zoom, 0.01)
        assertTrue(s.y - room.top >= NavFraming.SLIDE_BEHIND_DP)
        // The turn lands on the edge of its box from where the arrow is now.
        val m = NavFraming.metersPerDp(n.zoom, lat)
        assertEquals(n.y - room.top - NavFraming.TURN_MARGIN_DP, 1000.0 / m, 1e-6)
        // A near turn that fits with the arrow in the middle: no slide, the speed's zoom.
        val near = slid(room, 150.0, 0.0)
        assertEquals(0.0, near.slide, 1e-9)
        assertEquals(15.8, near.zoom, 1e-9)
        assertTrue(NavFraming.slideNeed(150.0, 0.0, 15.8, lat, room, near.y) < 0.0)
        // Only as much as it needs: 300 m north takes 91 dp, and the zoom stays the speed's.
        val mid = slid(room, 300.0, 0.0)
        assertEquals(90.9, mid.slide, 0.1)
        assertEquals(15.8, mid.zoom, 1e-9)
        // The floor (z12) now frames 5.2 km north, 3.9 km to the side and 5.6 km south.
        val z12 = NavFraming.metersPerDp(NavFraming.ZOOM_TURN_MIN, lat)
        val far = slid(room, 5000.0, 0.0)
        assertEquals(5212.0, (far.y - room.top - NavFraming.TURN_MARGIN_DP) * z12, 1.0)
        val farE = slid(room, 5000.0, 90.0)
        assertEquals(3937.0, (room.width - NavFraming.TURN_SIDE_MARGIN_DP - farE.x) * z12, 1.0)
        val farS = slid(room, 5000.0, 180.0)
        assertEquals(5571.0, (room.bottom - NavFraming.TURN_SIDE_MARGIN_DP - farS.y) * z12, 1.0)
        // A diagonal goes the same 160 dp, and stays inside every edge.
        val ne = slid(room, 1000.0, 45.0)
        assertEquals(160.0, ne.slide, 1e-9)
        assertEquals(14.52, ne.zoom, 0.01)
        // Nothing to frame, or no room: no slide.
        assertTrue(NavFraming.slideNeed(0.0, 0.0, 15.8, lat, room, 490.0).isNaN())
        assertEquals(0.0, NavFraming.slideLimit(0.0, room, 490.0, NavFraming.SLIDE_BEHIND_DP, 0.0), 1e-9)
        assertEquals(0.0, NavFraming.slideLimit(0.0, room, 490.0, 400.0, 160.0), 1e-9)
    }

    /** The speed box (bottom left) and the button column with the compass (right) are corners the
     *  arrow and the pill under it keep clear of, and map behind it ends at them. */
    @Test fun `the slide keeps clear of the speed box and the button column`() {
        val room = slideRoom().apply {
            speedRight = 100.0
            speedTop = 727.0
            fabLeft = width - 72.0
            fabTop = 529.0
            pillHalf = 40.0
        }
        // East: left along the arrow's row, which the speed box does not reach: as before.
        assertEquals(105.7, slid(room, 1000.0, 90.0).slide, 0.1)
        // West: right until the pill under the arrow meets the column, 86 dp.
        val w = slid(room, 1000.0, 270.0)
        assertEquals(room.fabLeft - room.pillHalf - NavFraming.MARGIN_DP, w.x, 1e-6)
        assertTrue(w.slide < 105.0)
        // A longer name gives it less room still.
        room.pillHalf = 90.0
        assertTrue(slid(room, 1000.0, 270.0).slide < w.slide)
        // North-east slides down and left past the speed box's top without reaching it.
        room.pillHalf = 40.0
        val ne = slid(room, 1000.0, 45.0)
        assertTrue(ne.y + room.below <= room.speedTop || ne.x - maxOf(room.side, room.pillHalf + NavFraming.MARGIN_DP) >= room.speedRight)
        // With the box wide under the arrow (large text) there is no room down at all.
        room.speedRight = 300.0
        room.speedTop = 560.0
        assertEquals(0.0, slid(room, 1000.0, 0.0).slide, 0.5)
    }
}
