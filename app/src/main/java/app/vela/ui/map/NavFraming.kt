package app.vela.ui.map

import app.vela.core.model.bearingTo
import app.vela.core.model.distanceTo
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tan

/**
 * Where the drive camera puts the arrow and how far its speed zoom pulls back, from the part of
 * the map the drive's chrome leaves visible (SPEC 4.7, "Framing").
 *
 * At the default display and font size the frame is the old one: the arrow [DEFAULT_PAD] down
 * (72.5 percent of the map) and the speed's zoom. A large display size or large text grows the
 * turn card down and the bottom chrome up. The arrow then rises until what hangs under it (the
 * road-name pill) clears the bottom chrome, and the zoom pulls back by how much shorter the map
 * between the card and the arrow is than on the same phone at default size.
 */
internal object NavFraming {
    /** Camera top padding as a fraction of the map height at default size: the arrow sits 72.5 percent down. */
    const val DEFAULT_PAD = 0.45

    /** Where Google Maps holds the car in a drive, as a top padding: 77.7 percent down (1,246 of 1,604 px on a moto g). The
     *  frame's own [DEFAULT_PAD] still measures the look-ahead; [seatPad] is what the camera is given. */
    const val SEAT_PAD = 0.554

    /** Kept clear besides: the car is drawn a few px under the padding it was given. */
    const val SEAT_SLACK_PX = 8.0

    /** Google Maps 26.44 looks down more steeply at a turn: from [TURN_NEAR_M] before it until the car is through, the tilt
     *  goes from 55 to [TURN_TILT] and the map comes [TURN_ZOOM_IN] levels closer. Filmed at 18, 30 and 40 km/h it starts
     *  at the same distance; turns closer together than that keep it. A freeway exit taken at speed stays tilted. */
    const val TURN_NEAR_M = 125.0
    const val TURN_TILT = 32.0
    const val TURN_ZOOM_IN = 0.4
    const val TURN_MAX_MPS = 16.7

    /** Whether the drive looks down at the turn [distM] ahead: a [turn] of the car's own (not a ramp, fork, keep or merge),
     *  near, and not at speed. */
    fun nearTurn(turn: Boolean, distM: Double, speedMps: Double): Boolean = turn && distM <= TURN_NEAR_M && speedMps <= TURN_MAX_MPS

    /** The step is counted done some meters before the corner: the look stays until the car is this far past it. */
    const val TURN_PAST_M = 8.0

    /** Whether the car at [progressM] along the route is still going through the turn at [turnAtM] (NaN with none). */
    fun throughTurn(progressM: Double, turnAtM: Double, speedMps: Double): Boolean =
        speedMps <= TURN_MAX_MPS && progressM > turnAtM - TURN_NEAR_M && progressM < turnAtM + TURN_PAST_M

    /** The most top padding MapLibre is given. Above it MapLibre holds the pitch under a ceiling (about 50 degrees at 0.45),
     *  so for the rest the camera aims ahead of the car instead ([leadMeters]). */
    const val APPLIED_PAD_MAX = 0.34

    /** The padding that puts the arrow in Google's place. A [framePad] under the default (large chrome, north-up) stays, and
     *  what hangs under the arrow ([underPx]: the arrow and its name pill) keeps clear of the bottom chrome's edge
     *  [bottomPx] (0 when nothing covers it). */
    fun seatPad(framePad: Double, bottomPx: Double, underPx: Double, heightPx: Double): Double {
        if (framePad < DEFAULT_PAD || heightPx <= 0.0) return framePad
        val seat = heightPx * (1 + SEAT_PAD) / 2
        val y = if (bottomPx > 0.0) min(seat, bottomPx - underPx - SEAT_SLACK_PX) else seat
        return max(2 * y / heightPx - 1, framePad)
    }

    /** What MapLibre is given of [pad]. */
    fun appliedPad(pad: Double): Double = pad.coerceIn(0.0, APPLIED_PAD_MAX)

    /** How far ahead of the car the camera aims, meters, so the car stands at [pad] on a map [heightPx] tall tilted [tiltDeg]
     *  while MapLibre has [appliedPad] of it. [metersPerDp] as MapLibre reports it at the camera. 0.375 is the tangent its
     *  projection was measured with and 1.03 makes up for the camera trailing a moving car. */
    fun leadMeters(pad: Double, heightPx: Double, metersPerDp: Double, density: Double, tiltDeg: Double): Double {
        val rest = pad - appliedPad(pad)
        if (rest <= 1e-5 || heightPx <= 0.0 || metersPerDp <= 0.0 || density <= 0.0) return 0.0
        val rad = Math.toRadians(tiltDeg.coerceIn(0.0, 65.0))
        val down = rest * 1.03
        return 0.5 * down * heightPx * (metersPerDp / density) / max(cos(rad) + down * 0.375 * sin(rad), 0.25)
    }

    /** The arrow never rises above this fraction of the map, whatever sits under it. */
    const val MIN_PUCK_FRAC = 0.55

    /** The turn card's bottom edge at default display and font size, in dp from the map's top
     *  (status bar included). The reference the look-ahead is measured against. */
    const val REF_TOP_DP = 230.0

    /** On a screen too short for [REF_TOP_DP] the reference look-ahead is this fraction of the map. */
    const val REF_MIN_AHEAD_FRAC = 0.25

    /** Room below the arrow's point that its glyph takes; the road-name pill hangs this far under it. */
    const val ARROW_BELOW_PX = 62

    /** Half the arrow's width at the default arrow size (the 202 px puck bitmap). */
    const val ARROW_HALF_PX = 101f

    /** Kept between the arrow (or the pill under it) and the bottom chrome. */
    const val MARGIN_DP = 8.0

    /** The road-name pill above the bar sits this far over the bar's top edge. */
    const val BAR_PILL_GAP_DP = 10.0

    /** Look-ahead at or above this share of the default needs no zoom change, so a lane strip or a
     *  "Then" tab at default size leaves the zoom alone. */
    const val DEAD_RATIO = 0.8

    /** At or below this share the zoom makes up the whole difference. Between the two it ramps. */
    const val FULL_RATIO = 0.6

    /** The most the zoom pulls back, in zoom levels. */
    const val MAX_ZOOM_OUT = 1.5

    /** The pull-back never takes the camera's own zoom below this. Lights and stop signs draw from
     *  z15.4 and the minor street callouts from z15.2. */
    const val ZOOM_FLOOR = 15.5

    /** A change in the measured chrome is adopted once it has held this long, so a bar being
     *  dragged or a card animating in does not walk the camera. */
    const val SETTLE_MS = 400L

    /** "Zoom to the next turn" (issue #781) never takes the camera below this. At z12 the basemap
     *  still draws motorways through minor roads and the route line; street names, lights and
     *  stop signs do not draw, which the option accepts. A turn farther than fits at z12 sits off
     *  the top until it is near enough. */
    const val ZOOM_TURN_MIN = 12.0

    /** The next turn is framed this far under the top chrome's edge: room for the turn callout,
     *  a bubble about 40 dp tall anchored on the corner, or up to 60 m past it when a light
     *  stands there, which 24 dp did not hold
     *  (it sat half under the card on a drive, #781). */
    const val TURN_MARGIN_DP = 72.0

    /** Heading-up with the camera not turned toward the turn, the turn is kept this far in from
     *  the map's side edge: half the turn callout's width and a gap. */
    const val TURN_SIDE_MARGIN_DP = 48.0

    /** MapLibre's world at z0 is 512 px wide; the equator in meters. Zoom, latitude and meters
     *  per dp relate through these two. */
    const val WORLD_PX_Z0 = 512.0
    const val EARTH_CIRCUMFERENCE_M = 40_075_016.686

    class Frame(val pad: Double, val zoomOffset: Double)

    val DEFAULT = Frame(DEFAULT_PAD, 0.0)

    /**
     * The frame for a map [mapHeightPx] tall at [density] px per dp, on a phone whose default
     * density is [defaultDensity]. [topPx] is the bottom edge of the chrome over the map's top (0
     * when none), [bottomPx] the top edge of the chrome under the arrow's column (0 when none),
     * [belowPuckPx] what must fit between the arrow's point and that edge.
     */
    fun frame(
        mapHeightPx: Double,
        density: Double,
        defaultDensity: Double,
        topPx: Double,
        bottomPx: Double,
        belowPuckPx: Double,
        northUp: Boolean = false,
    ): Frame {
        if (mapHeightPx <= 0.0 || density <= 0.0) return DEFAULT
        val h = mapHeightPx
        if (northUp) {
            // North-up, the road ahead can run any way on screen, so the arrow takes the middle of
            // the map the chrome leaves, never lower than its heading-up place.
            val bottom = if (bottomPx > 0.0) bottomPx else h
            val y = ((topPx.coerceIn(0.0, h) + bottom) / 2).coerceIn(h / 2, h * (1 + DEFAULT_PAD) / 2)
            return Frame(2 * y / h - 1, 0.0)
        }
        val lowest = if (bottomPx > 0.0) bottomPx - belowPuckPx - MARGIN_DP * density else h
        val defaultY = h * (1 + DEFAULT_PAD) / 2
        val y = min(defaultY, lowest).coerceAtLeast(h * MIN_PUCK_FRAC)
        val pad = if (y >= defaultY) DEFAULT_PAD else 2 * y / h - 1
        val aheadDp = (y - topPx.coerceIn(0.0, y)) / density
        val defaultDp = h / (if (defaultDensity > 0.0) defaultDensity else density)
        val refAheadDp = max(defaultDp * (1 + DEFAULT_PAD) / 2 - REF_TOP_DP, defaultDp * REF_MIN_AHEAD_FRAC)
        return Frame(pad, zoomOffset(aheadDp / refAheadDp))
    }

    /** Zoom levels to pull back for a look-ahead [ratio] of the default (1 = the same). */
    fun zoomOffset(ratio: Double): Double {
        if (ratio >= DEAD_RATIO) return 0.0
        val w = ((DEAD_RATIO - ratio) / (DEAD_RATIO - FULL_RATIO)).coerceAtMost(1.0)
        val full = kotlin.math.ln(ratio.coerceAtLeast(1e-3)) / kotlin.math.ln(2.0)
        return (w * full).coerceAtLeast(-MAX_ZOOM_OUT)
    }

    /** The speed's zoom pulled back by [offset], not below [ZOOM_FLOOR] on that account. */
    fun zoom(speedZoom: Double, offset: Double): Double =
        max(speedZoom + offset, min(speedZoom, ZOOM_FLOOR))

    /**
     * The top of the bottom chrome under the arrow's column, in px, 0 when nothing is known: the
     * bar, the road-name pill when it sits above the bar, and the speed box when large text has
     * widened it under the arrow (at default size it stays in the corner).
     */
    fun bottomEdge(
        mapWidthPx: Double,
        density: Double,
        barTopPx: Double,
        pillAboveBar: Boolean,
        pillHeightPx: Double,
        speedTopPx: Double,
        speedRightPx: Double,
        arrowHalfPx: Double,
    ): Double {
        var b = if (barTopPx > 0.0) barTopPx else Double.MAX_VALUE
        if (barTopPx > 0.0 && pillAboveBar && pillHeightPx > 0.0) b -= BAR_PILL_GAP_DP * density + pillHeightPx
        if (speedTopPx > 0.0 && speedRightPx + MARGIN_DP * density > mapWidthPx / 2 - arrowHalfPx) b = min(b, speedTopPx)
        return if (b == Double.MAX_VALUE) 0.0 else b
    }

    /** What hangs under the arrow's point: its own glyph, and the road-name pill when that is pinned under it. */
    fun belowPuck(pillUnderArrow: Boolean, pillHeightPx: Double): Double =
        ARROW_BELOW_PX + if (pillUnderArrow) pillHeightPx else 0.0

    /** Meters in one dp of map at the camera's center, at [zoom] and latitude [latDeg]. */
    fun metersPerDp(zoom: Double, latDeg: Double): Double =
        EARTH_CIRCUMFERENCE_M * cos(Math.toRadians(latDeg)) / (WORLD_PX_Z0 * 2.0.pow(zoom))

    /**
     * Ground dp, at the center's scale, from the arrow to the screen row [upDp] above it, on a map
     * [heightDp] tall tilted [tiltDeg], the arrow [belowCenterDp] under the view's center (0 on the
     * phone, whose padding puts the center of the view on the arrow). Flat, that is [upDp] itself. Tilted, the ground beyond the
     * arrow is drawn smaller, so a screen row reaches farther. The mirror of
     * `CarFraming.targetOffset`, for a row above the center: a point g beyond the center sits
     * `atan((d sin p + g) / (d cos p)) - p` above the view axis, shown at `tan(angle) d` pixels,
     * solved for g. Infinite at the horizon and past it.
     */
    fun groundAhead(upDp: Double, tiltDeg: Double, heightDp: Double, belowCenterDp: Double = 0.0): Double {
        if (tiltDeg <= 0.0 || heightDp <= 0.0) return upDp
        val p = Math.toRadians(tiltDeg)
        val d = cameraDistanceDp(heightDp)
        // An arrow [belowCenterDp] under the view's center (the car's snapshot, which moves the
        // target instead of padding the view): the row is that much less above the center, and
        // the ground from the arrow up to the center is added.
        val a = p + atan((upDp - belowCenterDp) / d)
        if (a >= Math.PI / 2 - 1e-6) return Double.POSITIVE_INFINITY
        val fromCenter = d * cos(p) * tan(a) - d * sin(p)
        if (belowCenterDp == 0.0) return fromCenter
        return fromCenter + app.vela.car.CarFraming.targetOffset(belowCenterDp, 0.0, tiltDeg, heightDp).first
    }

    /** The screen row above the arrow that a ground point [aheadDp] beyond it lands on: the
     *  forward projection of [groundAhead], for checking it. */
    fun screenUp(aheadDp: Double, tiltDeg: Double, heightDp: Double): Double {
        if (tiltDeg <= 0.0) return aheadDp
        val p = Math.toRadians(tiltDeg)
        val d = cameraDistanceDp(heightDp)
        return d * tan(atan((d * sin(p) + aheadDp) / (d * cos(p))) - p)
    }

    /** The camera's distance to the point it looks at, in dp of a map [heightDp] tall. */
    fun cameraDistanceDp(heightDp: Double): Double = 0.5 * heightDp / tan(app.vela.car.CarFraming.FOV_RAD / 2.0)

    /**
     * The zoom at which a point [groundM] meters from the arrow, taken as straight ahead, lands
     * [upDp] above the arrow's row, with the camera tilted [tiltDeg] over a map [heightDp] tall
     * at latitude [latDeg]. A turn off to the side lands lower than that row, never higher. NaN
     * when there is nothing to frame (no distance, no room above the arrow). Not floored.
     */
    fun turnZoom(groundM: Double, upDp: Double, heightDp: Double, tiltDeg: Double, latDeg: Double, belowCenterDp: Double = 0.0): Double {
        if (groundM <= 0.0 || upDp <= 0.0 || heightDp <= 0.0) return Double.NaN
        val g = groundAhead(upDp, tiltDeg, heightDp, belowCenterDp)
        if (!g.isFinite() || g <= 0.0) return Double.NaN
        return log2(EARTH_CIRCUMFERENCE_M * cos(Math.toRadians(latDeg)) * g / (WORLD_PX_Z0 * groundM))
    }

    /**
     * The zoom at which a point [groundM] meters from the arrow and [offDeg] off its heading sits
     * [halfWidthDp] to the side of the arrow's column: the side fit of a heading-up camera that
     * is not turned toward the turn ("Turn toward the next turn" off, issue #1122). Tilted
     * [tiltDeg], a point g ground dp beyond the view's center is `d + g sin p` from the camera
     * along its axis, so a ground offset l across it is drawn `l d / (d + g sin p)` dp from the
     * column, `d` being [cameraDistanceDp]; [belowCenterDp] is the arrow under the center, as in
     * [groundAhead]. Solved for the meters per dp. NaN when the point fits at any zoom (straight
     * ahead, or far enough up a tilted view) or there is no room.
     */
    fun sideZoom(groundM: Double, offDeg: Double, halfWidthDp: Double, tiltDeg: Double, heightDp: Double, latDeg: Double, belowCenterDp: Double = 0.0): Double {
        val off = Math.toRadians(offDeg)
        val side = groundM * abs(sin(off))
        if (side < 1.0 || halfWidthDp <= 0.0 || heightDp <= 0.0) return Double.NaN
        val aheadM = max(0.0, groundM * cos(off))
        val sp = sin(Math.toRadians(tiltDeg.coerceIn(0.0, 89.0)))
        val d = cameraDistanceDp(heightDp)
        // Ground dp from the arrow up to the view's center: none on the phone.
        val c = if (belowCenterDp == 0.0) 0.0 else if (tiltDeg <= 0.0) belowCenterDp else app.vela.car.CarFraming.targetOffset(belowCenterDp, 0.0, tiltDeg, heightDp).first
        val room = halfWidthDp * (d - c * sp)
        if (room <= 0.0) return Double.NaN
        val mPerDp = (side * d - halfWidthDp * aheadM * sp) / room
        if (mPerDp <= 0.0) return Double.NaN
        return log2(EARTH_CIRCUMFERENCE_M * cos(Math.toRadians(latDeg)) / (WORLD_PX_Z0 * mPerDp))
    }

    /**
     * [aheadZoom] (the turn's zoom from [turnZoomFlattening]) with the side fit: no closer than
     * [sideZoom] at the tilt the camera has at the answer ([tiltAt]). A lower zoom lies flatter
     * and draws the side wider, so the fit is iterated down to its fixed point. NaN when there is
     * nothing ahead to frame.
     */
    fun withSide(aheadZoom: Double, groundM: Double, offDeg: Double, halfWidthDp: Double, tiltWantedDeg: Double, heightDp: Double, latDeg: Double, belowCenterDp: Double = 0.0): Double {
        if (aheadZoom.isNaN()) return aheadZoom
        var z = aheadZoom
        repeat(SIDE_FIT_ROUNDS) {
            val side = sideZoom(groundM, offDeg, halfWidthDp, tiltAt(z, tiltWantedDeg), heightDp, latDeg, belowCenterDp)
            val next = if (side.isNaN()) aheadZoom else min(aheadZoom, side)
            if (abs(next - z) < 1e-4) return next
            z = next
        }
        return z
    }

    /** At most this many rounds for [withSide]'s fixed point; it moves one way only and settles
     *  inside a few. */
    private const val SIDE_FIT_ROUNDS = 12

    /**
     * North-up (the compass or "Keep north up") the camera is flat with north at the top, and the
     * turn can lie any way from the arrow. The zoom at which a point [groundM] meters from the
     * arrow at [bearingDeg] stays inside the box [upDp] above the arrow, [downDp] below it and
     * [halfWidthDp] to either side, at latitude [latDeg]. Flat, a dp is the same ground anywhere on
     * the map, so the meters per dp are the larger of the point's north or south meters over the
     * room that way and its east-west meters over [halfWidthDp]. NaN with nothing to frame, or
     * with no room toward the point. Not floored.
     */
    fun northUpZoom(groundM: Double, bearingDeg: Double, upDp: Double, downDp: Double, halfWidthDp: Double, latDeg: Double): Double =
        northUpZoom(groundM, bearingDeg, upDp, downDp, halfWidthDp, halfWidthDp, latDeg)

    /** [northUpZoom] with the arrow off the middle: [leftDp] of room to the west and [rightDp] to the east. */
    fun northUpZoom(groundM: Double, bearingDeg: Double, upDp: Double, downDp: Double, leftDp: Double, rightDp: Double, latDeg: Double): Double {
        if (groundM <= 0.0) return Double.NaN
        val b = Math.toRadians(bearingDeg)
        val north = groundM * cos(b)
        val east = groundM * sin(b)
        var mPerDp = 0.0
        if (abs(north) >= 1.0) {
            val room = if (north > 0.0) upDp else downDp
            if (room <= 0.0) return Double.NaN
            mPerDp = abs(north) / room
        }
        if (abs(east) >= 1.0) {
            val room = if (east > 0.0) rightDp else leftDp
            if (room <= 0.0) return Double.NaN
            mPerDp = max(mPerDp, abs(east) / room)
        }
        if (mPerDp <= 0.0) return Double.NaN
        return log2(EARTH_CIRCUMFERENCE_M * cos(Math.toRadians(latDeg)) / (WORLD_PX_Z0 * mPerDp))
    }

    /** North-up with Zoom to the next turn, the most the arrow slides from the middle away from the
     *  next turn, dp (dial `northUpSlideMax`). On the fixture it is what the room behind leaves
     *  up and down, so a turn north or south takes the whole of it. */
    const val SLIDE_MAX_DP = 160.0

    /** The visible map kept behind the slid arrow, dp, to the first chrome or the map's edge the
     *  way it slid (dial `northUpSlideBehind`). Heading-up at default size the arrow has 105 dp of
     *  map between it and the bar on the fixture; at z15.8 (30 m/s) 100 dp is 107 m of road, a
     *  Davis block and its cross street. */
    const val SLIDE_BEHIND_DP = 100.0

    /** The slide is solved again when the bearing to the same next turn has moved this far
     *  (dial `northUpSlideDeg`), so the GPS's and the arrow's wander never move it. */
    const val SLIDE_DEAD_DEG = 20.0

    /** The slide eases to a new place in this long (95 percent of the way): a critically damped
     *  spring, so it starts and ends gently and a new target mid-way keeps its speed. */
    const val SLIDE_EASE_S = 1.2

    /**
     * The map the drive chrome leaves for the north-up slide, in dp from the map's top left. The
     * map's edges are the turn card's bottom ([top], 0 with no card), the bar's top or the road-name
     * pill over it ([bottom], the map's bottom with neither) and the map's sides. Two corners are
     * chrome too: the speed box bottom left (right edge [speedRight], 0 when it is not shown, top
     * [speedTop]) and the button column on the right with the compass over it (left edge
     * [fabLeft], top [fabTop], 0 when not measured). Around the arrow's point: [side] for half its
     * glyph and a gap, [below] for the glyph, the road-name pill when it hangs under the arrow and a
     * gap, [pillHalf] for half that pill's width.
     */
    class SlideRoom {
        var width = 0.0
        var height = 0.0
        var top = 0.0
        var bottom = 0.0
        var speedRight = 0.0
        var speedTop = 0.0
        var fabLeft = 0.0
        var fabTop = 0.0
        var side = 0.0
        var below = 0.0
        var pillHalf = 0.0
    }

    /** How far a ray from ([x], [y]) along ([dx], [dy]) runs before it leaves the box [l], [t],
     *  [r], [b] through a side it heads for. Negative when the point is already past that side. */
    fun rayExit(x: Double, y: Double, dx: Double, dy: Double, l: Double, t: Double, r: Double, b: Double): Double {
        var s = Double.POSITIVE_INFINITY
        if (dx > 1e-9) s = min(s, (r - x) / dx) else if (dx < -1e-9) s = min(s, (l - x) / dx)
        if (dy > 1e-9) s = min(s, (b - y) / dy) else if (dy < -1e-9) s = min(s, (t - y) / dy)
        return s
    }

    /** How far a ray from ([x], [y]) along ([dx], [dy]) runs before it enters the box [l], [t],
     *  [r], [b]: 0 when the point is inside, infinite when the ray misses it. */
    fun rayEnter(x: Double, y: Double, dx: Double, dy: Double, l: Double, t: Double, r: Double, b: Double): Double {
        var lo = 0.0
        var hi = Double.POSITIVE_INFINITY
        if (abs(dx) < 1e-9) {
            if (x < l || x > r) return Double.POSITIVE_INFINITY
        } else {
            val a = (l - x) / dx
            val c = (r - x) / dx
            lo = max(lo, min(a, c))
            hi = min(hi, max(a, c))
        }
        if (abs(dy) < 1e-9) {
            if (y < t || y > b) return Double.POSITIVE_INFINITY
        } else {
            val a = (t - y) / dy
            val c = (b - y) / dy
            lo = max(lo, min(a, c))
            hi = min(hi, max(a, c))
        }
        return if (lo > hi) Double.POSITIVE_INFINITY else lo
    }

    /**
     * North-up, how much farther than the arrow's middle place ([room]'s half width, [homeY] down)
     * leaves toward a next turn [groundM] meters away at [bearingDeg] the turn needs, in dp, for it to
     * stay inside its box (as [northUpZoom]) at [speedZoom]. 0 or less: it fits with the arrow in
     * the middle. Flat, sliding the arrow away from the turn by s adds exactly s to that reach, so the
     * answer is also the slide that lets the zoom stay at the speed's. NaN with nothing to frame.
     */
    fun slideNeed(groundM: Double, bearingDeg: Double, speedZoom: Double, latDeg: Double, room: SlideRoom, homeY: Double): Double {
        if (groundM <= 0.0 || room.width <= 0.0 || room.height <= 0.0) return Double.NaN
        val b = Math.toRadians(bearingDeg)
        val tx = sin(b)
        val ty = -cos(b)
        val bottom = if (room.bottom > 0.0) room.bottom else room.height
        val reach = rayExit(room.width / 2, homeY, tx, ty, TURN_SIDE_MARGIN_DP, room.top + TURN_MARGIN_DP, room.width - TURN_SIDE_MARGIN_DP, bottom - TURN_SIDE_MARGIN_DP)
        if (!(reach > 0.0)) return Double.NaN
        return groundM / metersPerDp(speedZoom, latDeg) - reach
    }

    /**
     * The most the arrow may slide from its middle place ([room]'s half width, [homeY] down) away
     * from a turn at [bearingDeg], in dp, not over [maxDp]. It stays inside the turn's own box, so
     * the reach toward the turn grows by the whole slide; its glyph and what hangs under it stay on
     * the map between the card and the bar and clear of the speed box and the button column; and
     * [behindDp] of map is kept behind it, to the first chrome or edge the way it slid.
     */
    fun slideLimit(bearingDeg: Double, room: SlideRoom, homeY: Double, behindDp: Double, maxDp: Double): Double {
        if (room.width <= 0.0 || room.height <= 0.0 || maxDp <= 0.0) return 0.0
        val b = Math.toRadians(bearingDeg)
        val ux = -sin(b)
        val uy = cos(b)
        val x0 = room.width / 2
        val w = room.width
        val bottom = if (room.bottom > 0.0) room.bottom else room.height
        val inf = Double.POSITIVE_INFINITY
        var s = maxDp
        // Inside the turn's box.
        s = min(s, rayExit(x0, homeY, ux, uy, TURN_SIDE_MARGIN_DP, room.top + TURN_MARGIN_DP, w - TURN_SIDE_MARGIN_DP, bottom - TURN_SIDE_MARGIN_DP))
        // The glyph and what hangs under it between the chrome.
        s = min(s, rayExit(x0, homeY, ux, uy, room.side, room.top + room.side, w - room.side, bottom - room.below))
        // Map behind it, to the first chrome the way back meets.
        var edge = rayExit(x0, homeY, ux, uy, 0.0, room.top, w, bottom)
        val speed = room.speedRight > 0.0 && room.speedTop > 0.0
        val fab = room.fabTop > 0.0 && room.fabLeft > 0.0 && room.fabLeft < w
        if (speed) edge = min(edge, rayEnter(x0, homeY, ux, uy, -inf, room.speedTop, room.speedRight, inf))
        if (fab) edge = min(edge, rayEnter(x0, homeY, ux, uy, room.fabLeft, room.fabTop, inf, inf))
        s = min(s, edge - behindDp)
        // Clear of the corner chrome: each corner grown by the arrow's footprint, its pill's half
        // width included.
        val half = max(room.side, room.pillHalf + MARGIN_DP)
        if (speed) s = min(s, rayEnter(x0, homeY, ux, uy, -inf, room.speedTop - room.below, room.speedRight + half, inf))
        if (fab) s = min(s, rayEnter(x0, homeY, ux, uy, room.fabLeft - half, room.fabTop - room.below, inf, inf))
        return if (s > 0.0) s else 0.0
    }

    /** The tilt the drive camera takes at [zoom] when it wants [wantedDeg]: flatter below
     *  `NAV_TILT_FULL_ZOOM` (`navTiltCap`), whether a pinch or the zoom to the next turn took it there. */
    fun tiltAt(zoom: Double, wantedDeg: Double): Double = min(wantedDeg, navTiltCap(zoom))

    /**
     * [turnZoom] with the tilt the camera will have at the answer ([tiltAt]): below z15 the
     * camera lies flatter, a flatter camera reaches less ground per row, and the zoom has to go
     * out further still. The fixed point is bisected between the flat answer and the one at the
     * wanted tilt; twelve halvings leave less than 0.001 of a level.
     */
    fun turnZoomFlattening(groundM: Double, upDp: Double, heightDp: Double, tiltWantedDeg: Double, latDeg: Double, belowCenterDp: Double = 0.0): Double {
        val atWanted = turnZoom(groundM, upDp, heightDp, tiltWantedDeg, latDeg, belowCenterDp)
        if (atWanted.isNaN() || tiltAt(atWanted, tiltWantedDeg) >= tiltWantedDeg - 1e-9) return atWanted
        var lo = turnZoom(groundM, upDp, heightDp, 0.0, latDeg, belowCenterDp)
        var hi = atWanted
        repeat(12) {
            val mid = (lo + hi) / 2
            if (turnZoom(groundM, upDp, heightDp, tiltAt(mid, tiltWantedDeg), latDeg, belowCenterDp) > mid) lo = mid else hi = mid
        }
        return (lo + hi) / 2
    }

    /** The drive zoom with "Zoom to the next turn" on: never closer than the speed's [speedZoom]
     *  (its pull-back and floor included), never below [floor] ([ZOOM_TURN_MIN], or the
     *  `turnZoomMin` dial). No turn to frame (NaN) leaves the speed's. */
    fun withTurn(speedZoom: Double, turnZoom: Double, floor: Double = ZOOM_TURN_MIN): Double =
        if (turnZoom.isNaN()) speedZoom else min(speedZoom, max(turnZoom, floor))

    /** The floor in use: the user's pick under Navigation (`ZoomToTurn.floor`), else the
     *  `turnZoomMin` dial (8 to [ZOOM_FLOOR]), [ZOOM_TURN_MIN] without either. Read every frame. */
    fun turnFloor(): Double =
        app.vela.ui.ZoomToTurn.floor.value.takeIf { it > 0.0 }
            ?: app.vela.ui.AppTune.value("turnZoomMin", ZOOM_TURN_MIN).coerceIn(8.0, ZOOM_FLOOR)

    /** The camera turns toward the maneuver it frames by at most this, off the heading (#781): a
     *  turn anywhere ahead of the car can be brought to the top of the frame. A cap of 45 left a
     *  turn farther round than that off the side of the screen on a curving road; past 90 the
     *  maneuver is behind the car and the frame would show the road driven, not the road ahead. */
    const val TURN_YAW_MAX_DEG = 90.0

    /** The yaw comes in over this many zoom levels of the turn's zoom under the speed's: none
     *  while the speed zoom governs (the turn is near), all of it a level out. */
    const val TURN_YAW_BLEND_LEVELS = 1.0

    /**
     * Degrees the drive camera turns off the arrow's [headingDeg] toward a maneuver that lies at
     * [toTurnDeg] from the arrow, positive clockwise, at most [TURN_YAW_MAX_DEG] either way, scaled
     * by [yawWeight]. Zero with nothing to frame, while the speed zoom governs, or straight ahead.
     */
    fun turnYaw(headingDeg: Double, toTurnDeg: Double, speedZoom: Double, turnZoom: Double): Double {
        val w = yawWeight(speedZoom, turnZoom)
        if (w <= 0.0) return 0.0
        val off = ((toTurnDeg - headingDeg + 540.0) % 360.0) - 180.0
        return off.coerceIn(-TURN_YAW_MAX_DEG, TURN_YAW_MAX_DEG) * w
    }

    /** How much of the yaw applies, 0 to 1, from how far the unfloored [turnZoom] sits under [speedZoom]. */
    fun yawWeight(speedZoom: Double, turnZoom: Double): Double =
        if (turnZoom.isNaN() || speedZoom.isNaN()) 0.0 else ((speedZoom - turnZoom) / TURN_YAW_BLEND_LEVELS).coerceIn(0.0, 1.0)
}

/**
 * The point of the next maneuver the drive camera zooms out to (NavFraming, "Zoom to the next
 * turn"), written by `NavController` as the step changes and read per frame by the drive ticker.
 * Null while no drive is on or the route has no maneuver ahead. A continue or straight step the
 * voice is silent for (no genuine lane fork, `continueHasGenuineFork`, NavEngine's own rule) asks
 * nothing of the driver, so the point is the first step past those; a straight step with a fork
 * the voice announces is a target, and the arrival counts as a turn.
 */
internal object NavTurnTarget {
    @JvmField var point: app.vela.core.model.LatLng? = null
    private var route: app.vela.core.model.Route? = null
    private var step = -1

    /** Whether that point is a turn the car makes, the kind the camera looks down at ([NavFraming.nearTurn]). */
    @JvmField var turn = false

    /** Where along the route that turn is, and the one of the step before (NaN with none, or on a new route). */
    private var turnAtM = Double.NaN
    @JvmField var leftAtM = Double.NaN

    fun update(route: app.vela.core.model.Route?, stepIndex: Int) {
        if (route === this.route && stepIndex == step) return
        leftAtM = if (route === this.route) turnAtM else Double.NaN
        this.route = route
        step = stepIndex
        point = pointFor(route, stepIndex)
        val at = route?.maneuvers?.indexOfFirst { it.location === point } ?: -1
        turn = point != null && at >= 0 && route!!.maneuvers[at].type in TURNS
        turnAtM = if (turn) route!!.maneuvers.take(at).sumOf { it.distanceMeters } else Double.NaN
    }

    private val TURNS = setOf(
        app.vela.core.model.ManeuverType.TURN_LEFT, app.vela.core.model.ManeuverType.TURN_RIGHT,
        app.vela.core.model.ManeuverType.SLIGHT_LEFT, app.vela.core.model.ManeuverType.SLIGHT_RIGHT,
        app.vela.core.model.ManeuverType.SHARP_LEFT, app.vela.core.model.ManeuverType.SHARP_RIGHT,
        app.vela.core.model.ManeuverType.UTURN,
    )

    /** The point a drive on [route] at [stepIndex] frames, null with none; the car reads it too. */
    fun pointFor(route: app.vela.core.model.Route?, stepIndex: Int): app.vela.core.model.LatLng? = route?.let { r ->
        var i = stepIndex
        while (i < r.maneuvers.size && quiet(r.maneuvers[i])) i++
        r.maneuvers.getOrNull(i)?.location
    }

    /** A continue or straight step the voice says nothing for: NavEngine's test without its
     *  roundabout part. A roundabout's exit stays a target, so the camera frames where the ring is left. */
    private fun quiet(m: app.vela.core.model.Maneuver): Boolean =
        (m.type == app.vela.core.model.ManeuverType.CONTINUE || m.type == app.vela.core.model.ManeuverType.STRAIGHT) &&
            !app.vela.core.model.continueHasGenuineFork(m.lanes)
}

/**
 * The measured edges of the drive chrome the camera keeps the arrow clear of, written in the layout
 * callbacks of the composables that draw them and read by the drive ticker. Window px, 0 = not
 * measured. Values stay when the element hides (the step list, a pan), so the arrow does not move
 * each time it does. File-level like the other nav edges in MapScreen.kt: that function has no room
 * for another remember.
 */
internal object NavChromeEdges {
    /** The turn card's bottom edge, its "Then" tab and lanes included. */
    @JvmField var bannerBottomPx = 0

    @JvmField var speedTopPx = 0
    @JvmField var speedRightPx = 0

    /** The road-name pill's height at full text size: the tallest measured at the current density
     *  and font scale (the text shrinks to 80 percent for a long name). */
    @JvmField var pillHeightPx = 0

    /** The road-name pill's width as last measured, for the north-up slide. */
    @JvmField var pillWidthPx = 0
    private var pillKey = Float.NaN

    fun pill(heightPx: Int, densityKey: Float) {
        if (densityKey != pillKey) {
            pillKey = densityKey
            pillHeightPx = heightPx
        } else if (heightPx > pillHeightPx) {
            pillHeightPx = heightPx
        }
    }
}

/**
 * The drive ticker's side of [NavFraming]: holds the frame in use and adopts a new one only when
 * the inputs have moved by a dp or more and then held still for [NavFraming.SETTLE_MS]. The first
 * frame is adopted at once. Called every following frame; no allocation.
 */
internal class NavFramer {
    var pad = NavFraming.DEFAULT_PAD
        private set
    var zoomOffset = 0.0
        private set

    /** The top chrome's bottom edge the frame was taken with, px; 0 when nothing covers the arrow's column. */
    var chromeTopPx = 0.0
        private set

    /** The bottom chrome's top edge a north-up turn is kept above, px, as the frame was taken: the
     *  bar, or the road-name pill above it; 0 when nothing covers the map's bottom. */
    var chromeBottomPx = 0.0
        private set

    /** What hung under the arrow when the frame was taken, px: the arrow, and its name pill where that hangs there. */
    var underPx = NavFraming.ARROW_BELOW_PX.toDouble()
        private set

    /** North-up with Zoom to the next turn (SPEC 4.7, Framing): the arrow's offset from its middle
     *  place, px, right and down, as drawn this frame. 0 and 0 otherwise. */
    var slideX = 0.0
        private set
    var slideY = 0.0
        private set
    private var slideVX = 0.0
    private var slideVY = 0.0
    /** Where the slide is easing to, px, right and down. */
    var slideTgtX = 0.0
        private set
    var slideTgtY = 0.0
        private set

    /** What the slide was last solved for: the turn's point (by identity), the bearing to it, the
     *  room's adoption count and the dials; null while the slide is off. */
    private var slideFor: app.vela.core.model.LatLng? = null
    private var slideBrg = 0.0
    private var slideEpoch = -1
    private var slideMaxDp = Double.NaN
    private var slideBehindDp = Double.NaN

    /** Landscape or picture-in-picture as the last [track] saw it: no slide there. */
    private var clearNow = false

    /** Counts adoptions of the frame and of the slide's room; a new count solves the slide again. */
    private var epoch = 0

    /** The slide's room, dp, as last adopted ([NavFraming.SlideRoom]), and the pill's half width as
     *  last measured, which is read when the slide is solved but does not trigger it. */
    private val room = NavFraming.SlideRoom()
    private var pillHalfDp = 0.0

    // The slide room's inputs, dp: [width, height, top, bottom, speed right, speed top, fab left,
    // fab top, side, below], adopted like the frame's: after they hold still for SETTLE_MS.
    private val roomCur = FloatArray(10)
    private val roomSeen = FloatArray(10) { Float.NaN }
    private val roomAdopted = FloatArray(10) { Float.NaN }
    private var roomSeenAtMs = 0L

    // [map height dp, density x 100, default density x 100, top dp, bottom dp, below-puck dp, north-up x 100, turn bottom dp]
    private val cur = FloatArray(8)
    private val seen = FloatArray(8) { Float.NaN }
    private val adopted = FloatArray(8) { Float.NaN }
    private var seenAtMs = 0L
    private var adoptedOnce = false

    /** Returns true when the frame changed. */
    fun update(
        nowMs: Long,
        mapHeightPx: Int,
        density: Float,
        defaultDensity: Float,
        topPx: Float,
        bottomPx: Float,
        belowPuckPx: Float,
        northUp: Boolean = false,
        turnBottomPx: Float = bottomPx,
    ): Boolean {
        if (density <= 0f) return false
        cur[0] = mapHeightPx / density
        cur[1] = density * 100f
        cur[2] = defaultDensity * 100f
        cur[3] = topPx / density
        cur[4] = bottomPx / density
        cur[5] = belowPuckPx / density
        cur[6] = if (northUp) 100f else 0f
        cur[7] = turnBottomPx / density
        if (differs(cur, seen)) {
            cur.copyInto(seen)
            seenAtMs = nowMs
        }
        if (!differs(seen, adopted)) return false
        if (adoptedOnce && nowMs - seenAtMs < NavFraming.SETTLE_MS) return false
        val f = NavFraming.frame(
            mapHeightPx.toDouble(), density.toDouble(), defaultDensity.toDouble(),
            topPx.toDouble(), bottomPx.toDouble(), belowPuckPx.toDouble(), northUp,
        )
        seen.copyInto(adopted)
        adoptedOnce = true
        epoch++
        val changed = abs(f.pad - pad) > 1e-6 || abs(f.zoomOffset - zoomOffset) > 1e-6
        pad = f.pad
        zoomOffset = f.zoomOffset
        chromeTopPx = topPx.coerceAtLeast(0f).toDouble()
        chromeBottomPx = turnBottomPx.coerceAtLeast(0f).toDouble()
        underPx = belowPuckPx.toDouble()
        return changed
    }

    /**
     * The zoom that puts the next maneuver ([NavTurnTarget]) [NavFraming.TURN_MARGIN_DP] under the
     * top chrome this frame was taken with (the top of the map when nothing is there), seen from
     * the arrow at [from] with the camera wanting [tiltDeg]. With [headingDeg] (the camera is not
     * turned toward the turn) it also stays [NavFraming.TURN_SIDE_MARGIN_DP] in from the side of a
     * map [mapWidthPx] wide ([NavFraming.sideZoom]); NaN leaves that out. [northUp] (flat, north at
     * the top) keeps it inside the box around the arrow instead ([NavFraming.northUpZoom]), and
     * [tiltDeg] and [headingDeg] are not read. NaN with no maneuver ahead or no room. Per frame, no
     * allocation; the floor and the speed zoom are applied by [NavFraming.withTurn].
     */
    fun turnZoom(context: android.content.Context, mapWidthPx: Int, mapHeightPx: Int, from: app.vela.core.model.LatLng, tiltDeg: Double, headingDeg: Double, northUp: Boolean = false): Double {
        val target = NavTurnTarget.point ?: return Double.NaN
        val d = context.resources.displayMetrics.density
        if (d <= 0f || mapHeightPx <= 0) return Double.NaN
        val groundM = from.distanceTo(target)
        val arrowY = mapHeightPx * (1 + pad) / 2
        val upDp = (arrowY - chromeTopPx) / d - NavFraming.TURN_MARGIN_DP
        if (northUp) {
            // From where the arrow is drawn: slid away from the turn by [slideX], [slideY].
            val ay = arrowY + slideY
            val ax = mapWidthPx / 2.0 + slideX
            val bottomPx = if (chromeBottomPx > 0.0) chromeBottomPx else mapHeightPx.toDouble()
            val downDp = (bottomPx - ay) / d - NavFraming.TURN_SIDE_MARGIN_DP
            val leftDp = ax / d - NavFraming.TURN_SIDE_MARGIN_DP
            val rightDp = (mapWidthPx - ax) / d - NavFraming.TURN_SIDE_MARGIN_DP
            return NavFraming.northUpZoom(groundM, from.bearingTo(target), upDp + slideY / d, downDp, leftDp, rightDp, from.lat)
        }
        val heightDp = mapHeightPx / d.toDouble()
        val ahead = NavFraming.turnZoomFlattening(groundM, upDp, heightDp, tiltDeg, from.lat)
        if (headingDeg.isNaN()) return ahead
        val halfDp = mapWidthPx / 2.0 / d - NavFraming.TURN_SIDE_MARGIN_DP
        return NavFraming.withSide(ahead, groundM, from.bearingTo(target) - headingDeg, halfDp, tiltDeg, heightDp, from.lat)
    }

    /** Reads the measured chrome and calls [update]. In landscape (the chrome is a left column) and
     *  in picture-in-picture nothing covers the arrow's column. */
    fun track(nowMs: Long, context: android.content.Context, mapWidthPx: Int, mapHeightPx: Int, barTopPx: Float, northUp: Boolean = false): Boolean {
        val dm = context.resources.displayMetrics
        val d = dm.density
        val defaultD = android.util.DisplayMetrics.DENSITY_DEVICE_STABLE / 160f
        val clear = mapWidthPx > mapHeightPx || app.vela.ui.PipMode.active.value
        val mode = app.vela.ui.RoadLabel.mode.value
        val pillH = NavChromeEdges.pillHeightPx.toDouble()
        val bottom = if (clear) 0.0 else NavFraming.bottomEdge(
            mapWidthPx.toDouble(), d.toDouble(), barTopPx.toDouble(),
            pillAboveBar = mode == app.vela.ui.RoadLabel.BAR,
            pillHeightPx = pillH,
            speedTopPx = if (app.vela.ui.SpeedDisplay.on.value) NavChromeEdges.speedTopPx.toDouble() else 0.0,
            speedRightPx = NavChromeEdges.speedRightPx.toDouble(),
            arrowHalfPx = (NavFraming.ARROW_HALF_PX * app.vela.ui.PuckStyle.phoneScale()).toDouble(),
        )
        val below = NavFraming.belowPuck(mode == app.vela.ui.RoadLabel.PUCK, pillH)
        val top = if (clear) 0 else NavChromeEdges.bannerBottomPx
        // North-up the arrow centers between the card and the bar itself: the pill and the speed
        // box sit under a low arrow, and the middle is clear of both.
        val edge = if (northUp && !clear && barTopPx > 0f) barTopPx.toDouble() else bottom
        clearNow = clear
        if (northUp && !clear) trackRoom(nowMs, d, mapWidthPx, mapHeightPx, top, barTopPx, mode, pillH, below)
        // A north-up turn below the arrow is kept above the bar and the pill over it.
        return update(nowMs, mapHeightPx, d, if (defaultD > 0f) defaultD else d, top.toFloat(), edge.toFloat(), below.toFloat(), northUp, bottom.toFloat())
    }

    /** The north-up slide's room ([NavFraming.SlideRoom]) from the measured chrome, adopted after
     *  it holds still for [NavFraming.SETTLE_MS] like the frame. The speed box and the button column
     *  are corners here, not a bottom edge: the slide can take the arrow sideways. */
    private fun trackRoom(nowMs: Long, d: Float, mapWidthPx: Int, mapHeightPx: Int, topPx: Int, barTopPx: Float, mode: String, pillH: Double, belowPx: Double) {
        if (d <= 0f) return
        val bottom = NavFraming.bottomEdge(
            mapWidthPx.toDouble(), d.toDouble(), barTopPx.toDouble(),
            pillAboveBar = mode == app.vela.ui.RoadLabel.BAR, pillHeightPx = pillH,
            speedTopPx = 0.0, speedRightPx = 0.0, arrowHalfPx = 0.0,
        )
        val speedOn = app.vela.ui.SpeedDisplay.on.value && NavChromeEdges.speedTopPx > 0 && NavChromeEdges.speedRightPx > 0
        // The drive's button column, measured by its top; the compass stands 56 + 10 dp over it.
        val fabTop = navFabTopPx.intValue
        val pillW = NavChromeEdges.pillWidthPx
        roomUpdate(
            nowMs, mapWidthPx / d, mapHeightPx / d, topPx / d, (bottom / d).toFloat(),
            if (speedOn) NavChromeEdges.speedRightPx / d else 0f,
            if (speedOn) NavChromeEdges.speedTopPx / d else 0f,
            if (fabTop > 0) mapWidthPx / d - NAV_FAB_COLUMN_DP.value else 0f,
            if (fabTop > 0) (fabTop / d - COMPASS_STEP_DP).coerceAtLeast(1f) else 0f,
            NavFraming.ARROW_HALF_PX * app.vela.ui.PuckStyle.phoneScale() / d + NavFraming.MARGIN_DP.toFloat(),
            (belowPx / d + NavFraming.MARGIN_DP).toFloat(),
            if (mode == app.vela.ui.RoadLabel.PUCK && pillW > 0) pillW / 2.0 / d else 0.0,
        )
    }

    /** [trackRoom]'s settle and adoption, in dp, in the order of [NavFraming.SlideRoom]; the
     *  pill's half width is taken as it is. */
    internal fun roomUpdate(
        nowMs: Long, width: Float, height: Float, top: Float, bottom: Float, speedRight: Float, speedTop: Float,
        fabLeft: Float, fabTop: Float, side: Float, below: Float, pillHalf: Double,
    ) {
        roomCur[0] = width
        roomCur[1] = height
        roomCur[2] = top
        roomCur[3] = bottom
        roomCur[4] = speedRight
        roomCur[5] = speedTop
        roomCur[6] = fabLeft
        roomCur[7] = fabTop
        roomCur[8] = side
        roomCur[9] = below
        pillHalfDp = pillHalf
        if (differs(roomCur, roomSeen)) {
            roomCur.copyInto(roomSeen)
            roomSeenAtMs = nowMs
        }
        if (!differs(roomSeen, roomAdopted)) return
        if (!roomAdopted[0].isNaN() && nowMs - roomSeenAtMs < NavFraming.SETTLE_MS) return
        roomSeen.copyInto(roomAdopted)
        epoch++
        room.width = roomAdopted[0].toDouble()
        room.height = roomAdopted[1].toDouble()
        room.top = roomAdopted[2].toDouble()
        room.bottom = roomAdopted[3].toDouble()
        room.speedRight = roomAdopted[4].toDouble()
        room.speedTop = roomAdopted[5].toDouble()
        room.fabLeft = roomAdopted[6].toDouble()
        room.fabTop = roomAdopted[7].toDouble()
        room.side = roomAdopted[8].toDouble()
        room.below = roomAdopted[9].toDouble()
    }

    /**
     * The north-up slide's target (SPEC 4.7, Framing), solved again only when what it depends on
     * changed: a new next turn, the bearing to it moved past the dead band (`northUpSlideDeg`), the
     * frame or the room adopted anew, a dial changed, or the slide just came on. A move of the
     * bearing alone while the turn fits with the arrow in the middle keeps the slide where it is,
     * so the arrow does not swing back and forth through the last of a turn. [on]: north-up with
     * Zoom to the next turn; with the `northUpSlide` dial off, in landscape, in picture-in-picture
     * or with no turn ahead the target is the middle. [hold] (a pinch's zoom in force) keeps the
     * target. [speedZoom] is the zoom the turn should fit at, [d] the px per dp. Per frame, no
     * allocation.
     */
    fun slideTarget(d: Float, on: Boolean, hold: Boolean, from: app.vela.core.model.LatLng, speedZoom: Double, mapHeightPx: Int) {
        val target = NavTurnTarget.point
        if (!on || clearNow || target == null || d <= 0f || room.width <= 0.0 || mapHeightPx <= 0 ||
            !app.vela.ui.AppTune.on("northUpSlide", true)
        ) {
            slideTgtX = 0.0
            slideTgtY = 0.0
            slideFor = null
            return
        }
        if (hold) return
        val maxDp = app.vela.ui.AppTune.value("northUpSlideMax", NavFraming.SLIDE_MAX_DP).coerceIn(0.0, 400.0)
        val behindDp = app.vela.ui.AppTune.value("northUpSlideBehind", NavFraming.SLIDE_BEHIND_DP).coerceIn(48.0, 400.0)
        val deadDeg = app.vela.ui.AppTune.value("northUpSlideDeg", NavFraming.SLIDE_DEAD_DEG).coerceIn(5.0, 90.0)
        val brg = from.bearingTo(target)
        val fresh = target !== slideFor || epoch != slideEpoch || maxDp != slideMaxDp || behindDp != slideBehindDp
        if (!fresh && abs(((brg - slideBrg + 540.0) % 360.0) - 180.0) <= deadDeg) return
        val homeY = mapHeightPx * (1 + pad) / 2 / d
        room.pillHalf = pillHalfDp
        val need = NavFraming.slideNeed(from.distanceTo(target), brg, speedZoom, from.lat, room, homeY)
        slideBrg = brg
        if (!fresh && !(need > 0.0)) return
        slideFor = target
        slideEpoch = epoch
        slideMaxDp = maxDp
        slideBehindDp = behindDp
        val s = if (need > 0.0) min(need, NavFraming.slideLimit(brg, room, homeY, behindDp, maxDp)) else 0.0
        val b = Math.toRadians(brg)
        slideTgtX = -sin(b) * s * d
        slideTgtY = cos(b) * s * d
    }

    /** Eases the drawn slide toward its target over [NavFraming.SLIDE_EASE_S]: the exact step of a
     *  critically damped spring over [dtS], so a long frame cannot overshoot. False once it rests. */
    fun easeSlide(dtS: Double): Boolean {
        if (slideX == slideTgtX && slideY == slideTgtY && slideVX == 0.0 && slideVY == 0.0) return false
        val w = SLIDE_OMEGA
        val dt = dtS.coerceAtLeast(0.0)
        val e = kotlin.math.exp(-w * dt)
        val ex = slideX - slideTgtX
        val cx = slideVX + w * ex
        slideX = slideTgtX + (ex + cx * dt) * e
        slideVX = (slideVX - w * cx * dt) * e
        val ey = slideY - slideTgtY
        val cy = slideVY + w * ey
        slideY = slideTgtY + (ey + cy * dt) * e
        slideVY = (slideVY - w * cy * dt) * e
        if (abs(slideX - slideTgtX) < 0.5 && abs(slideY - slideTgtY) < 0.5 && abs(slideVX) < 3.0 && abs(slideVY) < 3.0) {
            slideX = slideTgtX
            slideY = slideTgtY
            slideVX = 0.0
            slideVY = 0.0
        }
        return true
    }

    /**
     * A camera re-attached to the car takes the slide from the [livePadding] it holds (left, top,
     * right, bottom), the left inset [leftInsetPx] and the top padding the eased pad is seeded
     * with, so the arrow does not jump; the slide then eases to its target. With the slide off
     * ([on] false) it is put back to the middle at once, as the padding always was.
     */
    fun seedSlide(livePadding: DoubleArray?, leftInsetPx: Double, on: Boolean) {
        slideVX = 0.0
        slideVY = 0.0
        if (!on || clearNow || livePadding == null || livePadding.size < 4 || !app.vela.ui.AppTune.on("northUpSlide", true)) {
            slideX = 0.0
            slideY = 0.0
            return
        }
        slideX = (livePadding[0] - livePadding[2] - leftInsetPx) / 2
        slideY = -livePadding[3] / 2
    }

    /** The arrow back in the middle at once, the target kept: the drive's start and its cut back from far out. */
    fun slideHome() {
        slideX = 0.0
        slideY = 0.0
        slideVX = 0.0
        slideVY = 0.0
    }

    /** All of the slide forgotten: the drive ended. */
    fun resetSlide() {
        slideHome()
        slideTgtX = 0.0
        slideTgtY = 0.0
        slideFor = null
    }

    /** The camera padding that puts the arrow where it is drawn: the padding without the slide
     *  ([baseLeftPx], [baseTopPx]) moved by twice the slide, a negative side going to the right or
     *  the bottom. With no slide these are the base padding and zero. */
    fun padLeft(baseLeftPx: Double): Double = max(baseLeftPx + 2 * slideX, 0.0)
    fun padRight(baseLeftPx: Double): Double = max(-(baseLeftPx + 2 * slideX), 0.0)
    fun padTop(baseTopPx: Double): Double = max(baseTopPx + 2 * slideY, 0.0)
    fun padBottom(baseTopPx: Double): Double = max(-(baseTopPx + 2 * slideY), 0.0)

    private companion object {
        /** The spring's rate: a critically damped step is 95 percent of the way at 4.744 / w. */
        const val SLIDE_OMEGA = 4.744 / NavFraming.SLIDE_EASE_S

        /** The drive's compass stands this far over the button column's top (`compassTopPx`). */
        const val COMPASS_STEP_DP = 66f
    }

    private fun differs(a: FloatArray, b: FloatArray): Boolean {
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (x.isNaN() != y.isNaN()) return true
            if (!x.isNaN() && abs(x - y) >= 1f) return true
        }
        return false
    }
}
