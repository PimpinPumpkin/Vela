package app.vela.ui.map

import app.vela.core.model.LatLng

/**
 * The math of the locate button's camera flights, without MapLibre types. MapLibre's `animateCamera` has one easing, moves the
 * place and the zoom together and follows the system's animator scale; these fly the place and the zoom on their own curves.
 * The curves and times were read from recorded flights on a 720 x 1,604 px phone of density 1.75.
 */
internal object CameraFlight {
    /** What one camera frame carries. The padding stays the map's own. */
    class Pose(val lat: Double, val lng: Double, val zoom: Double, val tilt: Double, val bearing: Double)

    /** A flight of [ms]; [curve] is progress to weights. */
    class Plan(val ms: Int, val curve: (Double) -> Sample)

    /** One frame: [e] weights center, tilt and bearing, [ez] the zoom, [zoomOff] is added to the zoom (the lift on the way). */
    class Sample(val e: Double, val ez: Double, val zoomOff: Double)

    /** Meters one dp spans at [zoom] and [latDeg] (MapLibre's 512 px world tile). */
    fun metersPerDp(zoom: Double, latDeg: Double): Double =
        78271.516964 * kotlin.math.cos(Math.toRadians(latDeg)).coerceAtLeast(0.01) / Math.pow(2.0, zoom)

    /** [lng] in -180..180. */
    fun normLng(lng: Double): Double = if (lng >= -180.0 && lng <= 180.0) lng else ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** The copy of [lng] (plus or minus whole turns) nearest [ref]: the short way from [ref] across longitude 180. */
    fun lngNear(lng: Double, ref: Double): Double = ref + ((lng - ref + 540.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** Signed shortest turn from [from] to [to], -180..180. */
    fun turn(from: Double, to: Double): Double = ((to - from + 540.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** CSS cubic-bezier(x1, y1, x2, y2) at time fraction [x], solved by bisection. */
    fun bezier(x1: Double, y1: Double, x2: Double, y2: Double, x: Double): Double {
        if (x <= 0.0) return 0.0
        if (x >= 1.0) return 1.0
        var lo = 0.0
        var hi = 1.0
        var t = x
        repeat(40) {
            val u = 1.0 - t
            val bx = 3 * u * u * t * x1 + 3 * u * t * t * x2 + t * t * t
            if (bx < x) lo = t else hi = t
            t = (lo + hi) / 2.0
        }
        val u = 1.0 - t
        return 3 * u * u * t * y1 + 3 * u * t * t * y2 + t * t * t
    }

    /** A pan of 326 dp takes 890 ms, one of 1,971 dp 1,720 ms. Between and past them the time runs on the logarithm of the pan. */
    const val LOCATE_PAN_SHORT_DP = 570.0 / 1.75
    const val LOCATE_PAN_SHORT_MS = 890
    const val LOCATE_PAN_LONG_DP = 3450.0 / 1.75
    const val LOCATE_PAN_LONG_MS = 1720
    const val LOCATE_MIN_MS = 600
    const val LOCATE_MAX_MS = 2200

    /** A flight that zooms by this many levels or more takes [LOCATE_ZOOM_MS] (5.76 levels were measured); less zoom, less time. */
    const val LOCATE_ZOOM_LEVELS = 5.0
    const val LOCATE_ZOOM_MS = 2140

    /** How far the long pan zooms out on its way; past [LOCATE_PAN_LONG_DP] it lifts one more level per doubling, or a far flight crosses blank tiles. */
    const val LOCATE_DIP_LEVELS = 0.39

    /** The locate button's flight over [panDp] screen dp (at the lower of the two zooms) that changes the zoom by [zoomChange] levels. */
    fun locatePlan(panDp: Double, zoomChange: Double): Plan {
        val long = kotlin.math.ln(panDp.coerceAtLeast(1.0) / LOCATE_PAN_SHORT_DP) / kotlin.math.ln(LOCATE_PAN_LONG_DP / LOCATE_PAN_SHORT_DP)
        val zoomed = (kotlin.math.abs(zoomChange) / LOCATE_ZOOM_LEVELS).coerceAtMost(1.0)
        val panMs = LOCATE_PAN_SHORT_MS + (LOCATE_PAN_LONG_MS - LOCATE_PAN_SHORT_MS) * long
        val zoomMs = LOCATE_MIN_MS + (LOCATE_ZOOM_MS - LOCATE_MIN_MS) * zoomed
        val w = long.coerceIn(0.0, 1.0)
        val lift = (kotlin.math.ln((panDp / LOCATE_PAN_LONG_DP).coerceAtLeast(1.0)) / kotlin.math.ln(2.0)).coerceAtMost(MAX_LIFT_LEVELS)
        val dip = LOCATE_DIP_LEVELS * maxOf(w, zoomed) + lift
        return Plan(maxOf(panMs, zoomMs).toInt().coerceIn(LOCATE_MIN_MS, LOCATE_MAX_MS)) { f ->
            val pan = bezier(0.27, 0.42, 0.0, 0.98, f) * (1.0 - w) + bezier(0.29, 0.99, 0.2, 0.99, f) * w
            val e = pan * (1.0 - zoomed) + bezier(0.2, 0.98, 0.21, 1.0, f) * zoomed
            // The dip is deepest at a sixth of the way and gone by the last third; the zoom itself is an almost steady climb.
            Sample(e, bezier(0.49, 0.0, 0.9, 1.0, f), -dip * f * Math.pow(1.0 - f, 5.0) / LOCATE_DIP_PEAK)
        }
    }

    /** The largest value of f * (1 - f)^5 (at f = 1/6). */
    private const val LOCATE_DIP_PEAK = 0.0669796

    /** The highest a flight lifts, in zoom levels. */
    private const val MAX_LIFT_LEVELS = 8.0

    /** The second tap: zoom, turn and tilt in one move. */
    val HEADING_ENTER = Plan(1090) { f -> bezier(0.23, 0.0, 0.34, 0.8, f).let { Sample(it, it, 0.0) } }

    /** The third tap: north up and flat again, most of it in the first frames. */
    val HEADING_LEAVE = Plan(420) { f -> bezier(0.0, 1.0, 0.29, 1.0, f).let { Sample(it, it, 0.0) } }

    /**
     * How much of the way from the dot to the camera is look-ahead, in meters along [courseDeg]: what the free-drive camera may keep
     * when it takes the camera back after a pinch or a flight (0 when the camera is beside or behind the dot).
     */
    fun lookAheadM(dotLat: Double, dotLng: Double, camLat: Double, camLng: Double, courseDeg: Double, maxM: Double): Double {
        val r = Math.toRadians(courseDeg)
        val north = (camLat - dotLat) * 111_320.0
        val east = (lngNear(camLng, dotLng) - dotLng) * 111_320.0 * kotlin.math.cos(Math.toRadians(dotLat))
        return (north * kotlin.math.cos(r) + east * kotlin.math.sin(r)).coerceIn(0.0, maxM)
    }

    /** The point [meters] from [lat], [lng] along [courseDeg]. */
    fun ahead(lat: Double, lng: Double, courseDeg: Double, meters: Double): LatLng {
        val r = Math.toRadians(courseDeg)
        return LatLng(
            lat + meters * kotlin.math.cos(r) / 111_320.0,
            normLng(lng + meters * kotlin.math.sin(r) / (111_320.0 * kotlin.math.cos(Math.toRadians(lat)).coerceAtLeast(0.1))),
        )
    }

    /** The lowest zoom at which the world still covers a map of [widthDp] x [heightDp] centered on [lat]. Below it MapLibre moves the camera itself. */
    fun floorZoom(lat: Double, widthDp: Double, heightDp: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val y = 0.5 - kotlin.math.ln(kotlin.math.tan(Math.PI / 4.0 + r / 2.0)) / (2.0 * Math.PI)
        val need = maxOf(widthDp, heightDp, heightDp / (2.0 * minOf(y, 1.0 - y)))
        return kotlin.math.ln(need / 512.0) / kotlin.math.ln(2.0) + 0.15
    }

    /** The pose from [from] to [goal] at [s]. The lift never goes below [floor], the landing zoom is never changed. */
    fun poseAt(from: Pose, goal: Pose, s: Sample, floor: Double): Pose {
        val base = from.zoom + (goal.zoom - from.zoom) * s.ez
        return Pose(
            from.lat + (goal.lat - from.lat) * s.e,
            normLng(from.lng + (lngNear(goal.lng, from.lng) - from.lng) * s.e),
            maxOf(base + s.zoomOff, minOf(base, floor)),
            from.tilt + (goal.tilt - from.tilt) * s.e,
            ((from.bearing + turn(from.bearing, goal.bearing) * s.e) % 360.0 + 360.0) % 360.0,
        )
    }

    /** The start that lets a flight pass on to [next] without a jump when its goal changes at [s] of the way from [from] to [goal]. */
    fun rebase(from: Pose, goal: Pose, next: Pose, s: Sample): Pose {
        val now = poseAt(from, goal, Sample(s.e, s.ez, 0.0), Double.NEGATIVE_INFINITY)
        val k = (1.0 - s.e).coerceAtLeast(0.05)
        val kz = (1.0 - s.ez).coerceAtLeast(0.05)
        fun back(cur: Double, to: Double, e: Double, left: Double) = if (left > 0.05) (cur - e * to) / left else cur
        return Pose(
            back(now.lat, next.lat, s.e, k), back(now.lng, lngNear(next.lng, now.lng), s.e, k), back(now.zoom, next.zoom, s.ez, kz), back(now.tilt, next.tilt, s.e, k),
            // Past half a turn the way round would flip: the turn then starts where it is.
            (turn(now.bearing, next.bearing) / k).let { if (kotlin.math.abs(it) < 170.0) next.bearing - it else now.bearing },
        )
    }

    /** Whether something else moved the camera since the flight's [written] frame: the flight then gives way. */
    fun movedAway(written: Pose, live: Pose): Boolean =
        kotlin.math.abs(written.lat - live.lat) > 2e-5 || kotlin.math.abs(turn(written.lng, live.lng)) > 2e-5 ||
            kotlin.math.abs(written.zoom - live.zoom) > 0.02 || kotlin.math.abs(written.tilt - live.tilt) > 0.5 ||
            kotlin.math.abs(turn(written.bearing, live.bearing)) > 0.5
}
