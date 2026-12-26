package app.vela.core.location

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pulls the no-route dot onto the road under it (issue #803). With a route the arrow rides the
 * route line. With none it is the fix, and a weak GPS (a head unit's) puts it a lane or a row of
 * houses off the road.
 *
 * Each fix while driving is matched against the drawn roads near it ([Road], read by the map) and
 * moves onto the nearest one that runs the way the car is going. Nothing moves when no road
 * agrees (a turn, a parking lot), when two different roads are about as near (a fork, a frontage
 * road), or under [START_MPS]. A snap held through one fix with no answer lets go on the next.
 * Slowing or stopping keeps the offset until the fix has moved [HOLD_M] from where it was set,
 * so the dot stays on the road at a red light.
 *
 * The result is an offset in degrees ([offLat], [offLng]) for the caller to ease in and out, and
 * the snapped road's direction at the car ([roadDeg], issue #1131), which [heading] blends with
 * the GPS course so the view can turn with the road instead of the course's noise.
 */
class RoadSnap {
    /** One drawn road line. [oneway] 1 runs with the points, -1 against them, 0 both ways.
     *  [penaltyM] is added to its distance, so a service road loses to a street a little farther. */
    class Road(val lats: DoubleArray, val lngs: DoubleArray, val oneway: Int, val penaltyM: Double)

    var offLat = 0.0
        private set
    var offLng = 0.0
        private set
    val snapped: Boolean get() = offLat != 0.0 || offLng != 0.0
    /** Meters from the last fix to the road it was moved onto, or NaN with no snap on it. */
    var lastDistM = Double.NaN
        private set
    /** The road the last fix was moved onto, its direction at the foot point in degrees, the way the
     *  car is going on it (a one-way road's own way). Taken over a stretch of the line around the
     *  foot ([stretchBearing]), so one jagged piece of the line does not turn it. NaN unless that
     *  fix itself snapped: a fix with no road, a held stop, under [START_MPS] or after a let-go. */
    var roadDeg = Double.NaN
        private set

    private var setLat = Double.NaN // the fix the held offset was set at
    private var setLng = Double.NaN
    private var footLat = Double.NaN // where that fix landed on the road
    private var footLng = Double.NaN
    private var footAtMs = 0L
    private var misses = 0

    fun clear() {
        offLat = 0.0; offLng = 0.0; lastDistM = Double.NaN; roadDeg = Double.NaN
        setLat = Double.NaN; setLng = Double.NaN; footLat = Double.NaN; footLng = Double.NaN
        footAtMs = 0L; misses = 0
    }

    /** Takes one fix. [roads] null means the map could not say (no style, the fix off screen),
     *  which counts as no answer. [spanM] and [bendDeg] shape [roadDeg] ([stretchBearing]). With
     *  [vertexNotRival], a piece of line whose nearest point to the fix is one of its ends is not a
     *  rival for [AMBIGUOUS_M]: the line goes on from that vertex. Without it, on a line with a
     *  vertex every 10 m the line's own next piece counts as a second road, as does the other half
     *  of a road drawn in two pieces, and the snap lets go. Returns whether an offset is applied
     *  after it. */
    fun onFix(
        lat: Double, lng: Double, speedMps: Double, courseDeg: Double?, roads: List<Road>?, nowMs: Long,
        spanM: Double = HEADING_SPAN_M, bendDeg: Double = HEADING_BEND_DEG, vertexNotRival: Boolean = false,
    ): Boolean {
        roadDeg = Double.NaN
        val moving = courseDeg != null && speedMps >= START_MPS
        if (!moving) {
            // Slow or stopped: hold the road while the car is still about where it was put on it.
            if (snapped && !setLat.isNaN() && meters(lat, lng, setLat, setLng) > HOLD_M) clear()
            lastDistM = Double.NaN
            return snapped
        }
        val hit = if (roads == null) null else pick(lat, lng, courseDeg!!, speedMps, roads, nowMs, spanM, bendDeg, vertexNotRival)
        if (hit == null) {
            lastDistM = Double.NaN
            if (++misses >= RELEASE_MISSES) clear()
            return snapped
        }
        misses = 0
        offLat = hit[0] - lat; offLng = hit[1] - lng
        lastDistM = meters(lat, lng, hit[0], hit[1])
        roadDeg = hit[2]
        setLat = lat; setLng = lng; footLat = hit[0]; footLng = hit[1]; footAtMs = nowMs
        return true
    }

    /** The bearing the view turns by for a fix with GPS course [courseDeg]: [steer] of [roadDeg]
     *  and the course, so the course alone when this fix did not snap. */
    fun heading(courseDeg: Double, holdDeg: Double = HEADING_HOLD_DEG, leaveDeg: Double = HEADING_LEAVE_DEG): Double =
        steer(roadDeg, courseDeg, holdDeg, leaveDeg)

    /** The point on the chosen road and the road's direction there ([lat, lng, deg]), or null.
     *  Local flat frame in meters around the fix. */
    private fun pick(
        lat: Double, lng: Double, course: Double, speed: Double, roads: List<Road>, nowMs: Long,
        spanM: Double, bendDeg: Double, vertexNotRival: Boolean,
    ): DoubleArray? {
        val ky = M_PER_DEG
        val kx = M_PER_DEG * cos(Math.toRadians(lat))
        // Where the last snap would be now, moved along the course: a road that continues it is
        // preferred, so the dot does not hop between two lines that both nearly fit.
        var predX = Double.NaN; var predY = Double.NaN
        if (!footLat.isNaN() && nowMs - footAtMs <= STICK_FRESH_MS) {
            val run = speed * (nowMs - footAtMs) / 1000.0
            val br = Math.toRadians(course)
            predX = (footLng - lng) * kx + run * sin(br)
            predY = (footLat - lat) * ky + run * cos(br)
        }
        val effs = ArrayList<Double>(); val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        val atVertex = ArrayList<Boolean>()
        var best = -1
        var bestRoad: Road? = null; var bestSeg = 0; var bestT = 0.0
        for (r in roads) {
            val n = minOf(r.lats.size, r.lngs.size)
            for (i in 0 until n - 1) {
                val ax = (r.lngs[i] - lng) * kx; val ay = (r.lats[i] - lat) * ky
                val bx = (r.lngs[i + 1] - lng) * kx; val by = (r.lats[i + 1] - lat) * ky
                val dx = bx - ax; val dy = by - ay
                val len2 = dx * dx + dy * dy
                if (len2 < MIN_SEG_M * MIN_SEG_M) continue
                val t = ((-ax) * dx + (-ay) * dy) / len2
                val tc = t.coerceIn(0.0, 1.0)
                val fx = ax + dx * tc; val fy = ay + dy * tc
                val d = hypot(fx, fy)
                if (d > MAX_M) continue
                val segBr = Math.toDegrees(atan2(dx, dy))
                val off = when (r.oneway) {
                    1 -> angle(segBr, course)
                    -1 -> angle(segBr + 180.0, course)
                    else -> minOf(angle(segBr, course), angle(segBr + 180.0, course))
                }
                if (off > MAX_ANGLE_DEG) continue
                var eff = d + r.penaltyM
                if (!predX.isNaN() && hypot(fx - predX, fy - predY) <= STICK_M) eff -= STICK_BONUS_M
                effs.add(eff); xs.add(fx); ys.add(fy); atVertex.add(t != tc)
                if (best < 0 || eff < effs[best]) { best = effs.size - 1; bestRoad = r; bestSeg = i; bestT = tc }
            }
        }
        if (best < 0) return null
        // Another road about as near, somewhere else: a fork or a parallel road. Do not guess.
        for (j in effs.indices) {
            if (j == best || (vertexNotRival && atVertex[j])) continue
            if (effs[j] <= effs[best] + AMBIGUOUS_M && hypot(xs[j] - xs[best], ys[j] - ys[best]) > SAME_ROAD_M) return null
        }
        val r = bestRoad!!
        val along = stretchBearing(r, bestSeg, bestT, lat, lng, kx, ky, spanM, bendDeg)
        val deg = when (r.oneway) {
            1 -> along
            -1 -> along + 180.0
            else -> if (angle(along, course) <= 90.0) along else along + 180.0
        }
        return doubleArrayOf(lat + ys[best] / ky, lng + xs[best] / kx, (deg % 360.0 + 360.0) % 360.0)
    }

    /**
     * The direction of [r] in its own point order at the foot point ([t] along segment [seg]), over
     * up to [spanM] of the line, half behind the foot and half ahead: the least-squares line through
     * points every [FIT_STEP_M] along that stretch, so a jagged line's zigzags cancel and a curve
     * gives its tangent at the foot. Each half ends at the line's end, and at the first vertex where
     * the line from the foot to it and the line from it to the half's end differ by more than
     * [bendDeg]: a corner the car may drive straight past. Compared over those two stretches, not
     * piece by piece, so a zigzag of short pieces is not a corner. A stretch under [MIN_SEG_M]
     * gives the foot segment's direction.
     */
    private fun stretchBearing(
        r: Road, seg: Int, t: Double, lat0: Double, lng0: Double, kx: Double, ky: Double, spanM: Double, bendDeg: Double,
    ): Double {
        val n = minOf(r.lats.size, r.lngs.size)
        fun x(k: Int) = (r.lngs[k] - lng0) * kx
        fun y(k: Int) = (r.lats[k] - lat0) * ky
        val segDeg = Math.toDegrees(atan2(x(seg + 1) - x(seg), y(seg + 1) - y(seg)))
        val half = spanM / 2.0
        if (!(half > 0.0)) return segDeg
        val footX = x(seg) + (x(seg + 1) - x(seg)) * t
        val footY = y(seg) + (y(seg + 1) - y(seg)) * t
        // One half: the points from the foot toward vertex [first], then on by [step] (+1 ahead, -1
        // behind), to [half] meters or the line's end, cut at the first corner. [xs], [ys] get them
        // from the foot out, the foot left out.
        fun walk(first: Int, step: Int, xs: ArrayList<Double>, ys: ArrayList<Double>) {
            val px = ArrayList<Double>(); val py = ArrayList<Double>()
            px.add(footX); py.add(footY)
            var left = half
            var k = first
            while (k in 0 until n) {
                val ax = px.last(); val ay = py.last()
                val qx = x(k); val qy = y(k)
                val d = hypot(qx - ax, qy - ay)
                if (d >= left) { val f = left / d; px.add(ax + (qx - ax) * f); py.add(ay + (qy - ay) * f); break }
                left -= d; px.add(qx); py.add(qy)
                k += step
            }
            var last = px.size - 1
            for (v in 1 until px.size - 1) {
                val inX = px[v] - footX; val inY = py[v] - footY
                val outX = px.last() - px[v]; val outY = py.last() - py[v]
                if (hypot(inX, inY) < MIN_SEG_M || hypot(outX, outY) < MIN_SEG_M) continue
                if (angle(Math.toDegrees(atan2(inX, inY)), Math.toDegrees(atan2(outX, outY))) > bendDeg) { last = v; break }
            }
            for (v in 1..last) { xs.add(px[v]); ys.add(py[v]) }
        }
        val aheadX = ArrayList<Double>(); val aheadY = ArrayList<Double>()
        val behindX = ArrayList<Double>(); val behindY = ArrayList<Double>()
        walk(seg + 1, 1, aheadX, aheadY)
        walk(seg, -1, behindX, behindY)
        // The stretch from its back end to its front end, in the line's order.
        val lx = ArrayList<Double>(); val ly = ArrayList<Double>()
        for (v in behindX.indices.reversed()) { lx.add(behindX[v]); ly.add(behindY[v]) }
        lx.add(footX); ly.add(footY)
        lx.addAll(aheadX); ly.addAll(aheadY)
        val cx = lx.last() - lx.first(); val cy = ly.last() - ly.first()
        if (hypot(cx, cy) < MIN_SEG_M) return segDeg
        // Points every FIT_STEP_M along it, then the axis they spread along.
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var syy = 0.0; var sxy = 0.0; var m = 0
        fun add(px: Double, py: Double) { sx += px; sy += py; sxx += px * px; syy += py * py; sxy += px * py; m++ }
        var carry = 0.0 // meters into the current piece where the next point falls
        for (v in 0 until lx.size - 1) {
            val dx = lx[v + 1] - lx[v]; val dy = ly[v + 1] - ly[v]
            val len = hypot(dx, dy)
            var at = carry
            while (at < len) { add(lx[v] + dx * at / len, ly[v] + dy * at / len); at += FIT_STEP_M }
            carry = at - len
        }
        add(lx.last(), ly.last())
        val mx = sx / m; val my = sy / m
        val vxx = sxx / m - mx * mx; val vyy = syy / m - my * my; val vxy = sxy / m - mx * my
        // The major axis, as a compass bearing (x east, y north), turned to run with the stretch.
        val axis = 0.5 * atan2(2.0 * vxy, vxx - vyy)
        val deg = Math.toDegrees(atan2(cos(axis), sin(axis)))
        val chordDeg = Math.toDegrees(atan2(cx, cy))
        return if (angle(deg, chordDeg) <= 90.0) deg else deg + 180.0
    }

    companion object {
        /** Speed at which a snap starts, m/s (about 14 km/h). Under it a snap is only held. */
        const val START_MPS = 4.0
        /** Farthest a fix is moved onto a road. */
        const val MAX_M = 30.0
        /** Road direction against the GPS course, degrees. */
        const val MAX_ANGLE_DEG = 35.0
        /** A second road within this many meters of the best one, elsewhere, makes it a guess. */
        const val AMBIGUOUS_M = 8.0
        /** Two foot points closer than this are the same road (its casing, the next piece). */
        const val SAME_ROAD_M = 6.0
        /** Bonus for the road that continues the last snap, and how near the prediction it must be. */
        const val STICK_BONUS_M = 6.0
        const val STICK_M = 10.0
        const val STICK_FRESH_MS = 3_000L
        /** Fixes in a row with no road before the snap lets go. */
        const val RELEASE_MISSES = 2
        /** How far a slow or stopped car may move before a held snap lets go. */
        const val HOLD_M = 25.0
        /** Added to a service road's distance. */
        const val SERVICE_PENALTY_M = 20.0
        /** The stretch of line [roadDeg] is taken over, centered on the foot point. */
        const val HEADING_SPAN_M = 40.0
        /** The line turning more than this at a vertex, over the stretch on either side of it, ends
         *  that stretch: a corner, not a jagged line. */
        const val HEADING_BEND_DEG = 30.0
        /** [steer]: the road's direction while the course is within this of it... */
        const val HEADING_HOLD_DEG = 10.0
        /** ...and the course alone from this far off it, a turn. */
        const val HEADING_LEAVE_DEG = 25.0
        private const val MIN_SEG_M = 0.5
        /** Spacing of the points the road's direction is fitted to. */
        private const val FIT_STEP_M = 1.0
        private const val M_PER_DEG = 111_320.0

        /**
         * The bearing to turn the view by, from the snapped road's direction [roadDeg] and the GPS
         * course [courseDeg]: the road's while the course is within [holdDeg] of it, so the course's
         * noise on a straight road does not swing the view; the course from [leaveDeg] off, so a
         * turn wins at once; between them a straight blend, so neither edge is a step. The course
         * when [roadDeg] is NaN. Degrees, 0 to 360.
         */
        fun steer(roadDeg: Double, courseDeg: Double, holdDeg: Double = HEADING_HOLD_DEG, leaveDeg: Double = HEADING_LEAVE_DEG): Double {
            val course = (courseDeg % 360.0 + 360.0) % 360.0
            if (roadDeg.isNaN() || courseDeg.isNaN()) return course
            val d = ((courseDeg - roadDeg) % 360.0 + 540.0) % 360.0 - 180.0 // signed, road to course
            val off = abs(d)
            if (off >= leaveDeg) return course
            if (off <= holdDeg) return (roadDeg % 360.0 + 360.0) % 360.0
            val w = (off - holdDeg) / (leaveDeg - holdDeg)
            return ((roadDeg + d * w) % 360.0 + 360.0) % 360.0
        }

        /** The penalty for an OpenMapTiles `transportation` line, or null for one a car does not
         *  drives at speed (paths, tracks, busways, rail, ferries, construction, driveways and
         *  parking aisles). */
        fun penaltyFor(cls: String?, service: String?): Double? = when (cls) {
            "motorway", "trunk", "primary", "secondary", "tertiary", "minor" -> 0.0
            "service" -> if (service == "driveway" || service == "parking_aisle") null else SERVICE_PENALTY_M
            else -> null
        }

        private fun angle(a: Double, b: Double): Double {
            val d = abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0)
            return d
        }

        private fun meters(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
            val ky = M_PER_DEG; val kx = M_PER_DEG * cos(Math.toRadians(aLat))
            return hypot((bLat - aLat) * ky, (bLng - aLng) * kx)
        }
    }
}
