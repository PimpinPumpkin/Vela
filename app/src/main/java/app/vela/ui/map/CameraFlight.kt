package app.vela.ui.map

import app.vela.core.model.LatLng

/**
 * The math of a camera flight, without MapLibre types. MapLibre's `animateCamera` has one easing, moves the place and the zoom
 * together and follows the system's animator scale; a flight here takes its time and its curves from [CameraMoves].
 */
internal object CameraFlight {
    /**
     * What one camera frame carries. The padding stays the map's own, but for a fit's ([padAt]). [goalLngNear] and [goalBearingNear] are set only on a start
     * that [rebase] made: the goal's longitude and bearing are then taken as the copy nearest them (the way round the flight
     * already chose), because such a start lies behind the camera and may be more than half a turn from the goal.
     */
    class Pose(
        val lat: Double, val lng: Double, val zoom: Double, val tilt: Double, val bearing: Double,
        val goalLngNear: Double = Double.NaN, val goalBearingNear: Double = Double.NaN,
    )

    /** A flight of [ms]; [curve] is progress to weights. */
    class Plan(val ms: Int, val curve: (Double) -> Sample)

    /** One frame: [e] weights the center, [ez] the zoom, [rest] tilt and bearing; [zoomOff] is added to the zoom (the lift on the way). */
    class Sample(val e: Double, val ez: Double, val zoomOff: Double, val rest: Double = e)

    /** A map view: [widthDp] x [heightDp]. */
    class Viewport(val widthDp: Double, val heightDp: Double)

    /** MapLibre's world is this many dp square at zoom 0. */
    const val WORLD_DP = 512.0

    /** Web Mercator y of [lat], 0 at the world's north edge to 1 at its south edge. */
    fun mercatorY(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0511287798, 85.0511287798))
        return (0.5 - kotlin.math.ln(kotlin.math.tan(Math.PI / 4.0 + r / 2.0)) / (2.0 * Math.PI)).coerceIn(1e-9, 1.0 - 1e-9)
    }

    /** [lng] in -180..180. */
    fun normLng(lng: Double): Double = if (lng >= -180.0 && lng <= 180.0) lng else ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** The copy of [lng] (plus or minus whole turns) nearest [ref]: the short way from [ref] across longitude 180. */
    fun lngNear(lng: Double, ref: Double): Double = ref + ((lng - ref + 540.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** Signed shortest turn from [from] to [to], -180..180. */
    fun turn(from: Double, to: Double): Double = ((to - from + 540.0) % 360.0 + 360.0) % 360.0 - 180.0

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
        val lng = lngNear(goal.lng, if (from.goalLngNear.isNaN()) from.lng else from.goalLngNear)
        val swing = if (from.goalBearingNear.isNaN()) turn(from.bearing, goal.bearing)
        else from.goalBearingNear + turn(from.goalBearingNear, goal.bearing) - from.bearing
        return Pose(
            from.lat + (goal.lat - from.lat) * s.e,
            normLng(from.lng + (lng - from.lng) * s.e),
            maxOf(base + s.zoomOff, minOf(base, floor)),
            from.tilt + (goal.tilt - from.tilt) * s.rest,
            ((from.bearing + swing * s.rest) % 360.0 + 360.0) % 360.0,
        )
    }

    /** The camera padding (left, top, right, bottom) at [share] of the way from [from] to a fit's [to]. */
    fun padAt(from: DoubleArray, to: DoubleArray, share: Double): DoubleArray = DoubleArray(4) { from[it] + (to[it] - from[it]) * share }

    /** From this share of the way on a flight keeps its goal: the start [rebase] works out would lie too far behind. */
    const val REAIM_UNTIL = 0.95

    /** The start that lets a flight pass on to [next] without a jump when its goal changes at [s] of the way from [from] to [goal]. */
    fun rebase(from: Pose, goal: Pose, next: Pose, s: Sample): Pose {
        val now = poseAt(from, goal, Sample(s.e, s.ez, 0.0, s.rest), Double.NEGATIVE_INFINITY)
        fun back(cur: Double, to: Double, e: Double) = (cur - e * to) / (1.0 - e)
        // The new goal is reached the short way from where the camera is; the start behind it carries that choice.
        val lng = lngNear(next.lng, now.lng)
        return Pose(
            back(now.lat, next.lat, s.e), back(now.lng, lng, s.e), back(now.zoom, next.zoom, s.ez), back(now.tilt, next.tilt, s.rest),
            next.bearing - turn(now.bearing, next.bearing) / (1.0 - s.rest), lng, next.bearing,
        )
    }

    /** Speed of center, zoom, tilt and turn, per ms, from [a] to [b] in [ms]. */
    fun speed(a: Pose, b: Pose, ms: Double): DoubleArray =
        doubleArrayOf(b.lat - a.lat, lngNear(b.lng, a.lng) - a.lng, b.zoom - a.zoom, b.tilt - a.tilt, turn(a.bearing, b.bearing)).also { for (i in it.indices) it[i] /= ms }

    /** A camera aimed again in the air keeps its speed: what it had more ([was]) than the new course asks for ([now]) dies out within [ms]. */
    class Drift(private val was: DoubleArray, private val now: DoubleArray, private val ms: Double) {
        fun at(p: Pose, sinceMs: Double): Pose {
            if (sinceMs <= 0.0 || sinceMs >= ms) return p
            val k = sinceMs * (1.0 - sinceMs / ms) * (1.0 - sinceMs / ms)
            fun d(i: Int) = (was[i] - now[i]) * k
            return Pose(p.lat + d(0), normLng(p.lng + d(1)), p.zoom + d(2), (p.tilt + d(3)).coerceAtLeast(0.0), ((p.bearing + d(4)) % 360.0 + 360.0) % 360.0)
        }
    }

    /** Whether something else moved the camera since the flight's [written] frame: the flight then gives way. */
    fun movedAway(written: Pose, live: Pose): Boolean =
        kotlin.math.abs(written.lat - live.lat) > 2e-5 || kotlin.math.abs(turn(written.lng, live.lng)) > 2e-5 ||
            kotlin.math.abs(written.zoom - live.zoom) > 0.02 || kotlin.math.abs(written.tilt - live.tilt) > 0.5 ||
            kotlin.math.abs(turn(written.bearing, live.bearing)) > 0.5
}
