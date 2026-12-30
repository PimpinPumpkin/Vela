package app.vela.car

import app.vela.core.model.LatLng
import app.vela.core.model.TrafficSpan
import app.vela.core.model.destinationPoint
import app.vela.core.model.distanceTo
import app.vela.core.nav.RouteProjection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class CarLiveMathTest {
    private val start = LatLng(38.55, -121.75)

    @Test fun `a display frame eases the snapshot tick's curve in time`() {
        // One tick of the snapshot loop closes the tick's share.
        assertEquals(0.22, CarLiveMath.ease(0.22, CarLiveMath.TICK_S), 1e-12)
        // Four 60 Hz frames across 70 ms close the same gap as one tick.
        val frame = CarLiveMath.TICK_S / 4
        val left = (1 - CarLiveMath.ease(0.22, frame)).pow(4)
        assertEquals(0.78, left, 1e-12)
        assertEquals(0.0, CarLiveMath.ease(0.22, 0.0), 0.0)
        assertTrue(CarLiveMath.ease(0.06, 1.0) < 1.0)
    }

    @Test fun `the arrow lies on the tilted road and still points where it turns`() {
        assertEquals(1.0, CarLiveMath.puckSquash(0.0), 1e-12)
        assertEquals(kotlin.math.cos(Math.toRadians(55.0)), CarLiveMath.puckSquash(55.0), 1e-12)
        assertEquals(0.2, CarLiveMath.puckSquash(85.0), 1e-12)
        val squash = CarLiveMath.puckSquash(55.0)
        for (turn in listOf(0.0, 30.0, 90.0, 135.0, -60.0, 179.0)) {
            // The bitmap's up, turned by the answer, then squashed, points along the turn.
            val b = Math.toRadians(CarLiveMath.turnBeforeSquash(turn, squash))
            val x = kotlin.math.sin(b)
            val y = squash * kotlin.math.cos(b)
            val drawn = Math.toDegrees(kotlin.math.atan2(x, y))
            assertEquals(turn, drawn, 1e-9)
        }
        // Straight ahead needs no turn at any tilt.
        assertEquals(0.0, CarLiveMath.turnBeforeSquash(0.0, 0.3), 1e-12)
    }

    @Test fun `the glide starts and ends still`() {
        assertEquals(0.0, CarLiveMath.glide(0.0), 0.0)
        assertEquals(1.0, CarLiveMath.glide(1.0), 0.0)
        assertEquals(0.5, CarLiveMath.glide(0.5), 1e-12)
        assertEquals(1.0, CarLiveMath.glide(3.0), 0.0)
        assertTrue(CarLiveMath.glide(0.1) < 0.1)
    }

    @Test fun `a blend turns the short way round and keeps its ends`() {
        val a = CarCam(38.5, -121.7, 15.0, 350.0, 0.0, 0.0, 100.0)
        val b = CarCam(38.6, -121.8, 17.0, 10.0, 55.0, 40.0, 0.0)
        assertEquals(a, CarCam.blend(a, b, 0.0))
        assertTrue(CarCam.blend(a, b, 1.0).near(b))
        val mid = CarCam.blend(a, b, 0.5)
        assertEquals(0.0, mid.bearing, 1e-9)
        assertEquals(16.0, mid.zoom, 1e-9)
        assertEquals(27.5, mid.tilt, 1e-9)
        assertEquals(50.0, mid.padRight, 1e-9)
    }

    @Test fun `a camera that has not moved needs no frame`() {
        val a = CarCam(38.5, -121.7, 15.0, 0.0, 55.0, 0.0, 0.0)
        assertTrue(a.near(a.copy(bearing = 359.999)))
        assertFalse(a.near(null))
        assertFalse(a.near(a.copy(zoom = 15.01)))
        assertFalse(a.near(a.copy(lat = 38.5001)))
    }

    @Test fun `the frame loop steps at the cap on a faster display`() {
        val at120 = (1e9 / 120).toLong()
        var last = 0L
        var steps = 0
        for (i in 1..120) {
            val t = i * at120
            if (CarLiveMath.frameDue(t, last, 60)) { steps++; last = t }
        }
        assertEquals(60, steps)
        // At the cap's own rate every frame steps.
        val at60 = (1e9 / 60).toLong()
        assertTrue(CarLiveMath.frameDue(2 * at60, at60, 60))
    }

    @Test fun `the cap is the display's rate between 30 and 60`() {
        assertEquals(60, CarLiveMath.capFor(60f))
        assertEquals(60, CarLiveMath.capFor(120f))
        assertEquals(30, CarLiveMath.capFor(30f))
        assertEquals(30, CarLiveMath.capFor(24f))
        assertEquals(60, CarLiveMath.capFor(0f))
        assertEquals(60, CarLiveMath.capFor(Float.NaN))
    }

    @Test fun `the dial holds the cap lower, never higher than the display`() {
        assertEquals(30, CarLiveMath.capFor(60f, 30.0))
        assertEquals(60, CarLiveMath.capFor(60f, 0.0))
        assertEquals(30, CarLiveMath.capFor(30f, 45.0))
        assertEquals(60, CarLiveMath.capFor(60f, 90.0))
        assertEquals(CarLiveMath.FRAME_CAP_MIN, CarLiveMath.capFor(60f, 5.0))
        assertEquals(60, CarLiveMath.capFor(60f, -1.0))
        assertEquals(60, CarLiveMath.capFor(60f, Double.NaN))
    }

    @Test fun `the piece holds while the cut is on it and moves on near its end`() {
        val total = 5_000.0
        val first = CarLiveMath.pieceStart(100.0, Double.NaN, total)
        assertEquals(100.0 - CarLiveMath.PIECE_BEHIND_M, first, 0.0)
        assertEquals(first, CarLiveMath.pieceStart(300.0, first, total), 0.0)
        val near = first + CarLiveMath.PIECE_M - CarLiveMath.PIECE_AHEAD_MIN_M + 1.0
        assertEquals(near - CarLiveMath.PIECE_BEHIND_M, CarLiveMath.pieceStart(near, first, total), 0.0)
        // A cut behind the piece (a jump back) starts a new one; never before the route.
        assertEquals(0.0, CarLiveMath.pieceStart(10.0, 500.0, total), 0.0)
        // The last piece runs to the end and holds there.
        val last = total - 100.0
        assertEquals(last, CarLiveMath.pieceStart(total, last, total), 0.0)
    }

    @Test fun `with Road behind you off nothing is drawn behind the arrow`() {
        // Snapshots: the gray stroke from the start to the cut only with the trail on.
        assertFalse(CarLiveMath.drivenDrawn(trail = false, cutM = 500.0))
        assertTrue(CarLiveMath.drivenDrawn(trail = true, cutM = 500.0))
        assertFalse(CarLiveMath.drivenDrawn(trail = true, cutM = 0.0))
        // The live map's piece: clear up to the cut with the trail off, gray with it on, and the
        // line's blue from the cut either way.
        val runs = listOf(CarLiveMath.Run(1000.0, 1400.0, 0))
        val off = CarLiveMath.pieceSteps(0.25, trail = false, paused = false, runs = runs, start = 1000.0, len = 400.0)
        assertEquals(listOf(CarLiveMath.PieceStep(0.0, CarLiveMath.DRIVEN_CLEAR), CarLiveMath.PieceStep(0.25, 0)), off)
        val on = CarLiveMath.pieceSteps(0.25, trail = true, paused = false, runs = runs, start = 1000.0, len = 400.0)
        assertEquals(listOf(CarLiveMath.PieceStep(0.0, CarLiveMath.DRIVEN_GRAY), CarLiveMath.PieceStep(0.25, 0)), on)
    }

    @Test fun `the piece draws the line's own colors after the cut`() {
        // Free flow, then heavy from 1200 m, then free flow again from 1300 m, on a piece from 1000 m.
        val runs = listOf(CarLiveMath.Run(1000.0, 1200.0, 0), CarLiveMath.Run(1200.0, 1300.0, 2), CarLiveMath.Run(1300.0, 1400.0, 0))
        assertEquals(
            listOf(CarLiveMath.PieceStep(0.0, CarLiveMath.DRIVEN_CLEAR), CarLiveMath.PieceStep(0.25, 0),
                CarLiveMath.PieceStep(0.5, 2), CarLiveMath.PieceStep(0.75, 0)),
            CarLiveMath.pieceSteps(0.25, trail = false, paused = false, runs = runs, start = 1000.0, len = 400.0),
        )
        // The cut inside the jam: the jam's color from the cut, no free flow before it.
        assertEquals(
            listOf(CarLiveMath.PieceStep(0.0, CarLiveMath.DRIVEN_CLEAR), CarLiveMath.PieceStep(0.6, 2), CarLiveMath.PieceStep(0.75, 0)),
            CarLiveMath.pieceSteps(0.6, trail = false, paused = false, runs = runs, start = 1000.0, len = 400.0),
        )
        // Paused: lavender from the cut, no traffic.
        assertEquals(
            listOf(CarLiveMath.PieceStep(0.0, CarLiveMath.DRIVEN_GRAY), CarLiveMath.PieceStep(0.25, CarLiveMath.PAUSED)),
            CarLiveMath.pieceSteps(0.25, trail = true, paused = true, runs = runs, start = 1000.0, len = 400.0),
        )
        // At the drive's start the whole piece is the line; at its end the whole piece is driven.
        assertEquals(CarLiveMath.PieceStep(0.0, 0), CarLiveMath.pieceSteps(0.0, false, false, runs, 1000.0, 400.0).first())
        assertEquals(listOf(CarLiveMath.PieceStep(0.0, CarLiveMath.DRIVEN_CLEAR)), CarLiveMath.pieceSteps(1.0, false, false, runs, 1000.0, 400.0))
        // No runs in hand: the route's blue from the cut.
        assertEquals(
            listOf(CarLiveMath.PieceStep(0.0, CarLiveMath.DRIVEN_CLEAR), CarLiveMath.PieceStep(0.3, 0)),
            CarLiveMath.pieceSteps(0.3, false, false, emptyList(), 1000.0, 400.0),
        )
    }

    @Test fun `the first piece shows at once, a moved one waits in the other copy`() {
        val slots = CarPieceSlots()
        val route = Any()
        assertEquals(0, slots.move(0.0, 400.0, route))
        assertEquals(0, slots.shown)
        assertEquals(-1, slots.pending)
        // The piece moves on: the new one goes into the hidden copy and waits; the old one stays.
        assertEquals(1, slots.move(280.0, 680.0, route))
        assertEquals(0, slots.shown)
        assertEquals(1, slots.pending)
        assertEquals(1, slots.newest)
        assertTrue(slots.copies[1].gen > slots.copies[0].gen)
        assertEquals(0.0, slots.copies[0].start, 0.0)
    }

    @Test fun `a waiting copy shows the frame after its tiles hold it, and the old copy empties`() {
        val slots = CarPieceSlots()
        slots.move(0.0, 400.0, null)
        slots.move(280.0, 680.0, null)
        // Its geometry not in yet: the old copy keeps showing, so no new paint lands on old geometry.
        assertFalse(slots.step(blind = false) { false })
        assertEquals(0, slots.shown)
        // Seen once: still one more frame, the frame the new geometry is drawn.
        assertFalse(slots.step(blind = false) { true })
        assertEquals(1, slots.pending)
        assertTrue(slots.step(blind = false) { true })
        assertEquals("3 frames, tiles", slots.lastShown)
        assertEquals(1, slots.shown)
        assertEquals(-1, slots.pending)
        assertFalse(slots.copies[0].filled)
        assertTrue(slots.copies[1].filled)
        // Nothing waits now.
        assertFalse(slots.step(blind = false) { error("not asked") })
        // The next move goes back into the first copy.
        assertEquals(0, slots.move(560.0, 960.0, null))
    }

    @Test fun `a copy that cannot be seen shows at once, and tiles that never report stop at the backstop`() {
        val slots = CarPieceSlots()
        slots.move(0.0, 400.0, null)
        slots.move(280.0, 680.0, null)
        // Off screen or too short: the tiles are not asked.
        assertTrue(slots.step(blind = true) { error("not asked") })
        assertEquals(1, slots.shown)
        slots.move(560.0, 960.0, null)
        repeat(CarPieceSlots.MAX_PASSES - 1) { assertFalse(slots.step(blind = false) { false }) }
        assertTrue(slots.step(blind = false) { false })
        assertEquals("${CarPieceSlots.MAX_PASSES} frames, backstop", slots.lastShown)
        assertEquals(0, slots.shown)
    }

    @Test fun `a move while a copy waits replaces it, and a reset empties both`() {
        val slots = CarPieceSlots()
        slots.move(0.0, 400.0, null)
        slots.move(280.0, 680.0, null)
        assertFalse(slots.step(blind = false) { true })
        val gen = slots.copies[1].gen
        // A reroute while waiting: the same hidden copy, a new tag, the count from zero.
        assertEquals(1, slots.move(0.0, 400.0, "new route"))
        assertTrue(slots.copies[1].gen > gen)
        assertEquals("new route", slots.copies[1].route)
        assertFalse(slots.step(blind = false) { true })
        assertEquals(0, slots.shown)
        assertTrue(slots.step(blind = false) { true })
        slots.reset()
        assertEquals(-1, slots.shown)
        assertEquals(-1, slots.pending)
        assertFalse(slots.copies[0].filled || slots.copies[1].filled)
        assertEquals(0, slots.move(0.0, 400.0, null))
        assertEquals(0, slots.shown)
    }

    @Test fun `a waiting copy is blind when too short on screen or off the view`() {
        val view = doubleArrayOf(38.54, -121.76, 38.56, -121.73)
        val inView = doubleArrayOf(38.545, -121.75, 38.55, -121.74)
        val outside = doubleArrayOf(38.60, -121.70, 38.61, -121.69)
        // 400 m at 1 m a pixel is long enough to wait for.
        assertFalse(CarLiveMath.pendingBlind(400.0, 1.0, inView, view))
        // Zoomed far out the piece is under 4 px.
        assertTrue(CarLiveMath.pendingBlind(400.0, 150.0, inView, view))
        assertTrue(CarLiveMath.pendingBlind(400.0, 1.0, outside, view))
        // A view not known counts as seen.
        assertFalse(CarLiveMath.pendingBlind(400.0, 1.0, outside, null))
    }

    @Test fun `each segment takes the grade at its midpoint`() {
        val cum = doubleArrayOf(0.0, 100.0, 200.0, 300.0, 400.0)
        val spans = listOf(TrafficSpan(2, 120.0, 100.0), TrafficSpan(5, 300.0, 200.0))
        assertArrayEquals(intArrayOf(0, 2, 0, 3), CarLiveMath.segmentLevels(cum, spans))
        // End exclusive: a span ending at a midpoint does not color it.
        assertArrayEquals(intArrayOf(0, 0), CarLiveMath.segmentLevels(doubleArrayOf(0.0, 100.0, 200.0), listOf(TrafficSpan(1, 0.0, 50.0), TrafficSpan(1, 100.0, 50.0))))
    }

    @Test fun `runs merge equal grades and cut at the ends`() {
        val cum = doubleArrayOf(0.0, 100.0, 200.0, 300.0, 400.0)
        val levels = intArrayOf(0, 2, 2, 0)
        val runs = CarLiveMath.runs(cum, levels, 50.0, 350.0)
        assertEquals(
            listOf(CarLiveMath.Run(50.0, 100.0, 0), CarLiveMath.Run(100.0, 300.0, 2), CarLiveMath.Run(300.0, 350.0, 0)),
            runs,
        )
        assertEquals(listOf(CarLiveMath.Run(0.0, 400.0, 0)), CarLiveMath.runs(cum, IntArray(4), 0.0, 400.0))
        // From a vertex exactly.
        assertEquals(CarLiveMath.Run(100.0, 300.0, 2), CarLiveMath.runs(cum, levels, 100.0, 400.0).first())
        assertTrue(CarLiveMath.runs(cum, levels, 300.0, 300.0).isEmpty())
    }

    @Test fun `a slice keeps the inner vertices and cuts the ends inside their segments`() {
        val line = listOf(start, start.destinationPoint(100.0, 90.0), start.destinationPoint(200.0, 90.0))
        val cum = RouteProjection.cumulative(line)
        val s = CarLiveMath.slice(line, cum, 50.0, 150.0)
        assertEquals(3, s.size)
        assertEquals(50.0, start.distanceTo(s[0]), 0.1)
        assertEquals(line[1], s[1])
        assertEquals(150.0, start.distanceTo(s[2]), 0.1)
        assertTrue(CarLiveMath.slice(line, cum, 150.0, 150.0).isEmpty())
        assertEquals(2, CarLiveMath.slice(line, cum, -10.0, 50.0).size)
        // The binary search finds what a scan of the whole line finds, from and to vertices too.
        val long = (0..50).map { start.destinationPoint(it * 37.0, 90.0 + it) }
        val lc = RouteProjection.cumulative(long)
        for ((f, t) in listOf(0.0 to lc.last(), lc[3] to lc[10], 12.5 to 900.0, lc[49] to lc.last())) {
            val want = listOf(RouteProjection.pointAt(long, lc, f)) +
                long.indices.filter { lc[it] > f && lc[it] < t }.map { long[it] } + RouteProjection.pointAt(long, lc, t)
            assertEquals("$f to $t", want, CarLiveMath.slice(long, lc, f, t))
        }
    }

    /** The ground point at surface pixel ([x], [y]) on the panned map: north-up, flat, [c] drawn at (cx, cy). */
    private fun groundAt(c: LatLng, zoom: Double, x: Double, y: Double, cx: Double, cy: Double): LatLng {
        val mpp = CarLiveMath.metersPerPixel(c.lat, zoom)
        return c.destinationPoint((x - cx) * mpp, 90.0).destinationPoint((y - cy) * mpp, 180.0)
    }

    @Test fun `a pinch keeps the ground under the fingers where it is`() {
        val davis = LatLng(38.5449, -121.7405)
        for ((fx, fy, factor) in listOf(Triple(900f, 200f, 1.5f), Triple(150f, 650f, 0.6f), Triple(640f, 360f, 2f), Triple(1200f, 40f, 1.05f))) {
            val before = groundAt(davis, 15.0, fx.toDouble(), fy.toDouble(), 640.0, 360.0)
            val (c, z) = CarLiveMath.pinch(davis, 15.0, fx, fy, 640.0, 360.0, factor)
            assertEquals(15.0 + kotlin.math.ln(factor.toDouble()) / kotlin.math.ln(2.0), z, 1e-9)
            val after = groundAt(c, z, fx.toDouble(), fy.toDouble(), 640.0, 360.0)
            assertTrue("moved ${before.distanceTo(after)} m at $fx,$fy x$factor", before.distanceTo(after) < 0.5)
        }
    }

    @Test fun `a knob's pinch has no focus and zooms about the center, within the zoom limits`() {
        val davis = LatLng(38.5449, -121.7405)
        val (c, z) = CarLiveMath.pinch(davis, 15.0, -1f, -1f, 640.0, 360.0, 2f)
        assertEquals(davis, c)
        assertEquals(16.0, z, 1e-9)
        assertEquals(CarLiveMath.PINCH_ZOOM_MAX, CarLiveMath.pinch(davis, 19.5, 100f, 100f, 640.0, 360.0, 4f).second, 0.0)
        assertEquals(CarLiveMath.PINCH_ZOOM_MIN, CarLiveMath.pinch(davis, 2.5, 100f, 100f, 640.0, 360.0, 0.25f).second, 0.0)
    }

    @Test fun `glyph sizes follow the snapshot's sign size by zoom`() {
        val stops = CarLiveMath.glyphSizeStops(0.6f, 46)
        assertEquals(13.5f, stops.first().first, 0f)
        assertEquals(18.0f, stops.last().first, 0f)
        for ((z, size) in stops) assertEquals(CarMapRenderer.controlGlyphPx(0.6f, z.toDouble()) / 46f, size, 1e-6f)
        val tall = CarLiveMath.glyphSizeStops(0.6f, 60, CarMapRenderer.LIGHT_TALL)
        assertEquals(CarMapRenderer.controlGlyphPx(0.6f, 15.5) * CarMapRenderer.LIGHT_TALL / 60f, tall.first { it.first == 15.5f }.second, 1e-6f)
    }

    @Test fun `the corner pieces go where the stable area is visible`() {
        // Gearslip at 720 by 825: its card column on the left is in the stable area, not the visible one.
        val a = CarLiveMath.cornerArea(intArrayOf(272, 0, 654, 757), intArrayOf(0, 0, 654, 757), 720, 825)
        assertArrayEquals(intArrayOf(272, 0, 654, 757), a)
        // Its cards along the bottom.
        val b = CarLiveMath.cornerArea(intArrayOf(0, 0, 670, 369), intArrayOf(0, 0, 670, 774), 720, 825)
        assertArrayEquals(intArrayOf(0, 0, 670, 369), b)
        // A stable area inside the visible one (the map buttons over a corner) is kept as it is.
        val c = CarLiveMath.cornerArea(intArrayOf(0, 0, 1280, 720), intArrayOf(0, 0, 1180, 700), 1280, 720)
        assertArrayEquals(intArrayOf(0, 0, 1180, 700), c)
    }

    @Test fun `the badge takes the corner while the map buttons are hidden`() {
        val shown = intArrayOf(0, 0, 500, 737)
        val hidden = intArrayOf(0, 0, 617, 737)
        assertTrue(CarLiveMath.narrowsForButtons(shown, shown, 627))
        assertFalse("hidden from the start says nothing yet", CarLiveMath.narrowsForButtons(hidden, shown, 627))
        assertArrayEquals(intArrayOf(0, 0, 617, 737), CarLiveMath.cornerArea(hidden, shown, 627, 752, buttonsHide = true))
        assertArrayEquals(shown, CarLiveMath.cornerArea(shown, shown, 627, 752, buttonsHide = true))
        // A host that lays its buttons over the visible area, or has none.
        assertFalse(CarLiveMath.narrowsForButtons(intArrayOf(0, 0, 1280, 720), intArrayOf(0, 0, 1180, 700), 1280))
        assertFalse(CarLiveMath.narrowsForButtons(intArrayOf(0, 0, 1280, 720), intArrayOf(0, 0, 1280, 720), 1280))
    }

    @Test fun `the badge stands level with the host's lowest button`() {
        assertEquals(6f, CarLiveMath.badgeMargin(24f, 1f), 0f)
        assertEquals(27f, CarLiveMath.badgeMargin(0f, 1f), 0f)
        assertEquals("over a card along the bottom", 27f, CarLiveMath.badgeMargin(300f, 1f), 0f)
    }

    @Test fun `with no usable overlap the stable area, then the visible area, then the surface`() {
        assertArrayEquals(intArrayOf(0, 0, 300, 700), CarLiveMath.cornerArea(intArrayOf(310, 0, 600, 700), intArrayOf(0, 0, 300, 700), 600, 700))
        assertArrayEquals(intArrayOf(10, 10, 600, 700), CarLiveMath.cornerArea(intArrayOf(10, 10, 600, 700), intArrayOf(0, 0, 30, 30), 600, 700))
        assertArrayEquals(intArrayOf(0, 0, 800, 480), CarLiveMath.cornerArea(null, null, 800, 480))
    }

    /** The room a drive's arrow row leaves under the arrow for the road pill, at overlay scale [k]. */
    private fun pillRoom(k: Float, puckScale: Float = 1f): Double =
        Math.round(CarMapRenderer.PUCK_PX * k * puckScale) / 2.0 +
            (CarMapRenderer.PILL_GAP + CarMapRenderer.PILL_H + CarMapRenderer.PILL_LOW) * k

    @Test fun `the arrow keeps its row with no pill and where the pill already fits under it`() {
        assertEquals(412 * CarMapRenderer.PUCK_DOWN, CarLiveMath.puckRowY(0.0, 412.0, 412.0, 0.0), 1e-9)
        // Gearslip's 1280 by 720 at 160 dpi: the visible area is 652 px tall.
        val k = CarScale.of(1280, 720, 160)
        assertEquals(652 * CarMapRenderer.PUCK_DOWN, CarLiveMath.puckRowY(0.0, 652.0, 652.0, pillRoom(k)), 1e-9)
    }

    @Test fun `on a short map the arrow rises just enough for the pill, and no higher than PUCK_DOWN_MIN`() {
        // Gearslip's 800 by 480 at 160 dpi: the visible area is 412 px tall, and 0.86 leaves 58 px.
        val k = CarScale.of(800, 480, 160)
        val row = CarLiveMath.puckRowY(0.0, 412.0, 412.0, pillRoom(k))
        assertEquals(412 - pillRoom(k), row, 1e-9)
        assertTrue(row > 412 * CarMapRenderer.PUCK_DOWN_MIN && row < 412 * CarMapRenderer.PUCK_DOWN)
        // The XL arrow would have to go above 0.80 there: it keeps its row, and the pill goes beside.
        assertEquals(412 * CarMapRenderer.PUCK_DOWN, CarLiveMath.puckRowY(0.0, 412.0, 412.0, pillRoom(k, 1.5f)), 1e-9)
        // The row is measured in the visible area, the room to the corner area's bottom.
        assertEquals(420 - pillRoom(k), CarLiveMath.puckRowY(20.0, 432.0, 420.0, pillRoom(k)), 1e-9)
    }

    @Test fun `the pill sits level with the badge, drops under a low arrow, and gives up where it cannot clear it`() {
        // Level: the arrow's square ends at 340, and the pill's top at 372 leaves the gap.
        assertEquals(400f, CarLiveMath.pillUnderBottom(310f, 30f, 5f, 28f, 400f, 416f), 0f)
        // Lower, just under the square.
        assertEquals(410f, CarLiveMath.pillUnderBottom(347f, 30f, 5f, 28f, 400f, 416f), 1e-4f)
        // Down to the low edge and no further.
        assertEquals(416f, CarLiveMath.pillUnderBottom(353f, 30f, 5f, 28f, 400f, 416f), 1e-4f)
        assertTrue(CarLiveMath.pillUnderBottom(354f, 30f, 5f, 28f, 400f, 416f).isNaN())
    }

    @Test fun `in a drive the road pill goes under the arrow at the four checked car sizes`() {
        // Gearslip's visible areas on its preview: 800 by 480 at 160 dpi, 1280 by 720 at 160,
        // 1920 by 720 at 240 and 720 by 825 at 120, each with the arrow centered over the pill.
        for ((size, visBottom) in listOf(Triple(800, 480, 160) to 412.0, Triple(1280, 720, 160) to 652.0, Triple(1920, 720, 240) to 618.0, Triple(720, 825, 120) to 773.0)) {
            val k = CarScale.of(size.first, size.second, size.third)
            val half = Math.round(CarMapRenderer.PUCK_PX * k) / 2f
            val row = CarLiveMath.puckRowY(0.0, visBottom, visBottom, pillRoom(k)).toFloat()
            val bottom = CarLiveMath.pillUnderBottom(
                row, half, CarMapRenderer.PILL_GAP * k, CarMapRenderer.PILL_H * k,
                visBottom.toFloat() - CarMapRenderer.PILL_LEVEL * k, visBottom.toFloat() - CarMapRenderer.PILL_MIN * k,
            )
            assertFalse("$size: no room under the arrow", bottom.isNaN())
            // An arrow drawn a pixel below its row keeps the pill under it.
            val drift = CarLiveMath.pillUnderBottom(
                row + 1f, half, CarMapRenderer.PILL_GAP * k, CarMapRenderer.PILL_H * k,
                visBottom.toFloat() - CarMapRenderer.PILL_LEVEL * k, visBottom.toFloat() - CarMapRenderer.PILL_MIN * k,
            )
            assertFalse("$size: a pixel of drift moved the pill", drift.isNaN())
        }
    }

    @Test fun `a piece on the credit moves up off it, and one clear of it stays`() {
        val credit = floatArrayOf(280f, 732f, 370f, 750f)
        assertEquals(724f, CarLiveMath.clearOfCredit(300f, 710f, 400f, 745f, credit, 8f), 0f)
        assertEquals(745f, CarLiveMath.clearOfCredit(400f, 710f, 500f, 745f, credit, 8f), 0f)
        assertEquals(720f, CarLiveMath.clearOfCredit(300f, 690f, 400f, 720f, credit, 8f), 0f)
    }

    @Test fun `a live map that stops drawing under a moving camera is stalled after its seconds`() {
        val w = CarStallWatch()
        // The camera moved 60 times a second and the display took one frame of it.
        assertEquals(listOf(1, 2, 3, 4), (1..4).map { w.second(looped = true, steps = 60, moves = 60, frames = 1) })
        // One good second starts the count again.
        assertEquals(0, w.second(looped = true, steps = 60, moves = 60, frames = 30))
        // The loop's own callback comes once a second.
        assertEquals(1, w.second(looped = true, steps = 1, moves = 1, frames = 1))
        assertEquals(2, w.second(looped = true, steps = 0, moves = 0, frames = 0))
    }

    @Test fun `a slow, a resting and a still map are not stalled`() {
        val w = CarStallWatch()
        // A 4a in always-on display, and an emulator's software GL.
        assertEquals(0, w.second(looped = true, steps = 60, moves = 60, frames = 29))
        assertEquals(0, w.second(looped = true, steps = 59, moves = 59, frames = 6))
        // Stopped at a light: the loop goes idle.
        assertEquals(0, w.second(looped = false, steps = 3, moves = 0, frames = 0))
        // Panned away: the arrow moves over a map that does not.
        assertEquals(0, w.second(looped = true, steps = 60, moves = 0, frames = 0))
    }

    @Test fun `the stall dial`() {
        assertEquals(4, CarStallWatch.limit(CarStallWatch.STALL_S))
        assertEquals(null, CarStallWatch.limit(0.0))
        assertEquals(2, CarStallWatch.limit(1.0))
        assertEquals(30, CarStallWatch.limit(99.0))
    }
}
