package app.vela.ui.map

import app.vela.core.model.LatLng

/** The preview of a turn: the turn in the middle of the screen, the road to it coming from below. */
internal const val NAV_STEP_ZOOM = 16.3
internal const val NAV_STEP_TILT = 40.0

/** Start was tapped. The map leaves for the car at once, while the drive and its bars are still being built. */
internal object NavStart {
    val taps = androidx.compose.runtime.mutableIntStateOf(0)

    /** The trip that starts or runs is a walk: its start dives and tilts first and turns last. */
    @Volatile var walk = false

    fun plan(speedMps: Double): NavFlight.Plan = if (walk) NavFlight.WALK_START else NavFlight.startPlan(speedMps)
}

/** The step after the previewed one: its tiles load while the user looks, so the next swipe lands on a drawn map. */
internal object StepAhead {
    @Volatile var at: LatLng? = null
}

/** The camera over the turn at [at]; [approachDeg] = the heading the route comes in with, null = a map that stays flat and north-up. */
internal fun stepPreviewPose(at: LatLng, approachDeg: Double?, leftInsetPx: Double = 0.0): NavFlight.Pose = NavFlight.Pose(
    at.lat, at.lng, NAV_STEP_ZOOM, if (approachDeg == null) 0.0 else NAV_STEP_TILT, approachDeg ?: 0.0, doubleArrayOf(leftInsetPx, 0.0, 0.0, 0.0),
)

/** Where on the route ([cum] = meters at each vertex of [line]) the turn at [at] sits: its nearest vertex. */
internal fun stepAlongM(line: List<LatLng>, cum: DoubleArray, at: LatLng): Double {
    val k = kotlin.math.cos(Math.toRadians(at.lat))
    val i = line.indices.minByOrNull { i ->
        val y = line[i].lat - at.lat
        val x = (line[i].lng - at.lng) * k
        x * x + y * y
    } ?: return 0.0
    return cum.getOrElse(i) { 0.0 }
}

/**
 * One camera move of a drive: the start, out to the route overview and back, to a turn ahead and back, Re-center, north up and heading up. The drive's
 * frame loop steps it with the pose it would hold anyway ([step]'s goal), so a moving car is met exactly and nothing is left to settle.
 *
 * What runs on its own curve is where the CAR stands on the screen, not the map's center: with a center that moves while the zoom
 * changes by four levels the car leaves the screen on the way. The curves were read from recorded flights on a 720 x 1,604 px phone.
 */
internal class NavFlight {
    /** What one camera frame carries; [padding] is left, top, right, bottom in px. */
    class Pose(val lat: Double, val lng: Double, val zoom: Double, val tilt: Double, val bearing: Double, val padding: DoubleArray) {
        fun flat() = CameraFlight.Pose(lat, lng, zoom, tilt, bearing)
    }

    /** The map view: [widthPx] x [heightPx] screen pixels, [density] of them per dp. */
    class View(val widthPx: Double, val heightPx: Double, val density: Double)

    /** A cubic-bezier from [delayMs] over [ms]. */
    class Track(val delayMs: Int, val ms: Int, private val x1: Double, private val y1: Double, private val x2: Double, private val y2: Double) {
        fun at(tMs: Double): Double = CameraFlight.bezier(x1, y1, x2, y2, (tMs - delayMs) / ms)
    }

    /** [car] = the car's distance from the padded center, [anchor] = the padding (the height the car sits at). [opening] = the drive's start. */
    class Plan(val car: Track, val anchor: Track, val zoom: Track, val tilt: Track, val turn: Track, val opening: Boolean = false) {
        val tracks = arrayOf(car, anchor, zoom, tilt, turn)
        val endMs: Int = tracks.maxOf { it.delayMs + it.ms }
    }

    var plan: Plan? = null
        private set
    val active: Boolean get() = plan != null
    val opening: Boolean get() = plan?.opening == true

    /** Where the flight lands while the follow camera has no pose of its own: the overview's fit, or a start before the car is on the route. */
    var aim: Pose? = null

    /** The camera belongs to the route overview (until a finger, Re-center or the drive's end): the next return to the car is [BACK]. */
    var fromOverview = false

    /** The same for the preview of a turn ([stepPreviewPose]). */
    var fromStep = false

    private var from: Pose? = null
    private var fromCar = LatLng(0.0, 0.0)
    private var tMs = 0.0
    private var lastMs = 0L
    private val done = DoubleArray(5) // the part of each track flown before the goal changed
    private var dip = Double.NaN

    val landed: Boolean get() = tMs >= (plan?.endMs ?: 0)

    /** The car's place on the screen is final: only the turn may still run. */
    val carParked: Boolean get() = plan?.let { tMs >= maxOf(it.car.ms, it.anchor.ms, it.zoom.ms, it.tilt.delayMs + it.tilt.ms) } ?: true

    fun start(plan: Plan, from: Pose, car: LatLng, aim: Pose?, nowMs: Long) {
        this.plan = plan; this.from = from; this.aim = aim; fromCar = car
        tMs = FIRST_FRAME_MS; lastMs = nowMs; dip = Double.NaN; done.fill(0.0)
    }

    /** From here the goal is a different one (the follow camera took over, or a better estimate): the rest of the way leads there from [live], without a jump. */
    fun retarget(live: Pose, car: LatLng, aim: Pose?, nowMs: Long) {
        val p = plan ?: return
        if (p.zoom.at(tMs) > 0.8) { start(RECENTER, live, car, aim, nowMs); return } // too little of it is left to hide the difference
        from = live; fromCar = car; this.aim = aim; dip = 0.0
        p.tracks.forEachIndexed { i, tr -> done[i] = tr.at(tMs) }
    }

    fun end() { plan = null; aim = null }

    /** The camera now, on the way to [goal]; the clock runs by frame, at most [MAX_STEP_MS] each, so a stall pauses the move instead of skipping it. */
    fun step(goal: Pose, car: LatLng, view: View, nowMs: Long): Pose {
        val p = plan ?: return goal
        val a = from ?: return goal
        tMs += (nowMs - lastMs).coerceIn(0L, MAX_STEP_MS); lastMs = nowMs
        if (landed) return goal
        fun w(i: Int): Double = if (done[i] > 0.999) 1.0 else ((p.tracks[i].at(tMs) - done[i]) / (1.0 - done[i])).coerceIn(0.0, 1.0)
        val e = w(0)
        val pad = DoubleArray(4) { k -> a.padding[k] + (goal.padding[k] - a.padding[k]) * w(1) }
        var zoom = a.zoom + (goal.zoom - a.zoom) * w(2)
        val tilt = a.tilt + (goal.tilt - a.tilt) * w(3)
        val brg = ((a.bearing + CameraFlight.turn(a.bearing, goal.bearing) * w(4)) % 360.0 + 360.0) % 360.0
        val s0 = carOnScreen(a, fromCar, view)
        val s1 = carOnScreen(goal, car, view)
        val at = if (s0 != null && s1 != null) {
            centerFor(car, s0[0] + (s1[0] - s0[0]) * e, s0[1] + (s1[1] - s0[1]) * e, zoom, tilt, brg, view)
        } else {
            // The car is far outside the view (a start planned from another part of the map): the center travels, over a lift like every other flight.
            if (dip.isNaN()) dip = lift(a, goal, view)
            val l = CameraFlight.poseAt(a.flat(), goal.flat(), CameraFlight.Sample(e, e, 0.0), 0.0)
            val floor = minOf(zoom, CameraFlight.floorZoom(l.lat, view.widthPx / view.density, view.heightPx / view.density))
            zoom = maxOf(zoom - dip * kotlin.math.sin(Math.PI * e), floor)
            LatLng(l.lat, l.lng)
        }
        return Pose(at.lat, at.lng, zoom, tilt, brg, pad)
    }

    companion object {
        /** The first write is already one frame along: the view answers in the frame of the tap. */
        private const val FIRST_FRAME_MS = 16.0
        private const val MAX_STEP_MS = 100L

        private val ZOOM_OUT = Track(0, 950, .15, .59, .01, .82)
        private val LEVEL_OUT = Track(0, 1100, .40, .06, .25, .55)

        /** Out to the overview: the zoom goes first (three quarters in .26 s), the map levels and turns north, the car glides up to its place in the fit. */
        val OVERVIEW = Plan(Track(0, 980, .54, .99, .13, .56), Track(0, 2530, .45, .0, .38, .59), ZOOM_OUT, LEVEL_OUT, LEVEL_OUT)

        /** The live overview tightening to the road still ahead. */
        val REFIT = Track(0, 600, .4, .0, .2, 1.0).let { Plan(it, it, it, it, it) }

        private val ZOOM_BACK = Track(0, 1750, .48, .26, .61, .94)

        /** Back to the car: it is centered at once (.45 at .1 s, .84 at .4 s), zoom, tilt and turn come in evenly behind it. */
        val BACK = Plan(Track(0, 1200, .16, .65, .18, .98), ZOOM_BACK, ZOOM_BACK, Track(0, 1480, .36, .12, .69, .94), Track(0, 2200, .32, .18, .67, 1.0))

        /** Re-center after a finger: the car is back in .12 s (all there is after a plain pan); a changed zoom, tilt or heading eases in .5, .75 and 1.65 s. */
        val RECENTER = Track(0, 120, .2, .7, .3, 1.0).let {
            Plan(it, it, Track(0, 500, .25, .1, .25, 1.0), Track(0, 750, .42, .0, .58, 1.0), Track(0, 1650, .26, .02, .60, .79))
        }

        private val STEP_GLIDE = Track(0, 1400, .54, .39, .30, .97)

        /** To a turn ahead (a swipe or a tap on the turn card): there in about 1 s. */
        val STEP = Plan(STEP_GLIDE, STEP_GLIDE, Track(0, 1700, .45, .15, .15, .85), Track(0, 1000, .35, .2, .4, 1.0), Track(0, 1000, .45, .05, .60, .95))

        private val STEP_RETURN = Track(0, 1750, .0, .12, .15, .95)

        /** From the turn back to the car: half the way in .3 s, settled after 1.75 s; the tilt comes last. */
        val STEP_BACK = Plan(STEP_RETURN, STEP_RETURN, Track(0, 1900, .61, 1.0, .42, .69), Track(0, 1300, .58, .0, .49, .46), Track(0, 1750, .22, .73, .63, .91))

        private val NORTH_GLIDE = Track(0, 1990, .33, .11, .51, .82)
        private val NORTH_TURN = Track(0, 1730, .46, .50, .38, .91)

        /** The compass in a drive: flat and north up, and back behind the car. */
        val NORTH_UP = Plan(NORTH_GLIDE, NORTH_GLIDE, ZOOM_OUT, NORTH_TURN, NORTH_TURN)
        private val HEADING_TURN = Track(0, 1440, .41, .11, .55, .78)
        val HEADING_UP = Plan(HEADING_TURN, HEADING_TURN, Track(0, 1220, .54, .67, .43, .78), HEADING_TURN, HEADING_TURN)

        private val WALK_GLIDE = Track(0, 2000, .96, .81, .58, .74)

        /** The start of a walk: the dive and the tilt first, the turn from 1 s on. */
        val WALK_START = Plan(WALK_GLIDE, WALK_GLIDE, Track(0, 2100, .36, .05, .07, .60), Track(120, 800, .79, .39, .0, .25), Track(1000, 1450, .58, .28, .50, .84), opening = true)

        private val START_GLIDE = Track(0, 1500, .15, .39, .72, 1.0)
        private val START_ZOOM = Track(0, 1250, .0, .11, .90, .90)
        private val START_TILT = Track(500, 650, .40, .53, .0, .86)

        /** The start of a parked car: down to the car, then the map turns to the road. A rolling one turns on the way. */
        val START = Plan(START_GLIDE, START_GLIDE, START_ZOOM, START_TILT, Track(1750, 1850, .41, .29, .37, .91), opening = true)
        val START_ROLLING = Plan(START_GLIDE, START_GLIDE, START_ZOOM, START_TILT, START_GLIDE, opening = true)

        fun startPlan(speedMps: Double): Plan = if (speedMps > 1.5) START_ROLLING else START

        /** How far a flight lifts so that both ends fit about one screen on the way; 0 while they already do. */
        private fun lift(a: Pose, b: Pose, view: View): Double {
            val lat = (a.lat + b.lat) / 2.0
            val x = (CameraFlight.lngNear(b.lng, a.lng) - a.lng) * 111_320.0 * kotlin.math.cos(Math.toRadians(lat))
            val screens = kotlin.math.hypot(x, (b.lat - a.lat) * 111_320.0) / metersPerPx(minOf(a.zoom, b.zoom), lat, view) / kotlin.math.hypot(view.widthPx, view.heightPx)
            return if (screens <= 1.0) 0.0 else (kotlin.math.ln(screens) / kotlin.math.ln(2.0) + 0.5).coerceAtMost(8.0)
        }

        /** Web Mercator y of [lat], 0 at the north edge to 1 at the south edge. */
        private fun mercatorY(lat: Double): Double {
            val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
            return 0.5 - kotlin.math.ln(kotlin.math.tan(Math.PI / 4.0 + r / 2.0)) / (2.0 * Math.PI)
        }

        /** MapLibre's camera stands 1.5 screen heights from the center it looks at. */
        private fun distance(view: View) = 1.5 * view.heightPx

        private fun metersPerPx(zoom: Double, lat: Double, view: View) = CameraFlight.metersPerDp(zoom, lat) / view.density.coerceAtLeast(0.1)

        /** Where [car] shows in [p], in px right of and above the padded center; null when it is behind the camera or far off the screen. */
        fun carOnScreen(p: Pose, car: LatLng, view: View): DoubleArray? {
            val mpp = metersPerPx(p.zoom, car.lat, view)
            val east = (CameraFlight.lngNear(car.lng, p.lng) - p.lng) * 111_320.0 * kotlin.math.cos(Math.toRadians(car.lat)) / mpp
            val north = (car.lat - p.lat) * 111_320.0 / mpp
            val b = Math.toRadians(p.bearing)
            val t = Math.toRadians(p.tilt)
            val right = east * kotlin.math.cos(b) - north * kotlin.math.sin(b)
            val fwd = east * kotlin.math.sin(b) + north * kotlin.math.cos(b)
            val d = distance(view)
            val depth = d + fwd * kotlin.math.sin(t)
            if (depth < 0.25 * d) return null
            val x = d * right / depth
            val y = d * fwd * kotlin.math.cos(t) / depth
            return if (kotlin.math.abs(x) > view.heightPx || kotlin.math.abs(y) > 0.75 * view.heightPx) null else doubleArrayOf(x, y)
        }

        /** The center that shows [car] at [x], [y] ([carOnScreen] the other way round). */
        fun centerFor(car: LatLng, x: Double, y: Double, zoom: Double, tilt: Double, bearing: Double, view: View): LatLng {
            val d = distance(view)
            val b = Math.toRadians(bearing)
            val t = Math.toRadians(tilt)
            val fwd = d * y / (d * kotlin.math.cos(t) - y * kotlin.math.sin(t)).coerceAtLeast(0.05 * d)
            val right = x * (d + fwd * kotlin.math.sin(t)) / d
            val mpp = metersPerPx(zoom, car.lat, view)
            val east = (right * kotlin.math.cos(b) + fwd * kotlin.math.sin(b)) * mpp
            val north = (fwd * kotlin.math.cos(b) - right * kotlin.math.sin(b)) * mpp
            return LatLng(
                car.lat - north / 111_320.0,
                CameraFlight.normLng(car.lng - east / (111_320.0 * kotlin.math.cos(Math.toRadians(car.lat)).coerceAtLeast(0.01))),
            )
        }

        /** The route overview: flat, north up, [pts] fitted into the part of the screen the insets (px) leave free. No camera padding: the center is shifted instead. */
        fun overviewPose(pts: List<LatLng>, view: View, left: Double, top: Double, right: Double, bottom: Double): Pose? {
            if (pts.isEmpty() || view.widthPx <= 0.0 || view.heightPx <= 0.0) return null
            val ref = pts.first().lng
            var west = Double.MAX_VALUE; var east = -Double.MAX_VALUE; var north = Double.MAX_VALUE; var south = -Double.MAX_VALUE
            for (p in pts) {
                val x = CameraFlight.lngNear(p.lng, ref) / 360.0
                val y = mercatorY(p.lat)
                west = minOf(west, x); east = maxOf(east, x); north = minOf(north, y); south = maxOf(south, y)
            }
            val freeW = (view.widthPx - left - right).coerceAtLeast(1.0) / view.density
            val freeH = (view.heightPx - top - bottom).coerceAtLeast(1.0) / view.density
            val world = minOf(freeW / (east - west).coerceAtLeast(1e-9), freeH / (south - north).coerceAtLeast(1e-9)) / 512.0
            val zoom = (kotlin.math.ln(world) / kotlin.math.ln(2.0)).coerceIn(1.0, OVERVIEW_MAX_ZOOM)
            val px = 512.0 * Math.pow(2.0, zoom) * view.density
            val cx = (west + east) / 2.0 - (left - right) / 2.0 / px
            val cy = (north + south) / 2.0 - (top - bottom) / 2.0 / px
            val lat = Math.toDegrees(2.0 * kotlin.math.atan(kotlin.math.exp(Math.PI * (1.0 - 2.0 * cy))) - Math.PI / 2.0)
            return Pose(lat, CameraFlight.normLng(cx * 360.0), zoom, 0.0, 0.0, DoubleArray(4))
        }

        /** The last meters of a route are not blown up past street zoom. */
        const val OVERVIEW_MAX_ZOOM = 18.0
    }
}
