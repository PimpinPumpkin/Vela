package app.vela.core.nav

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The lanes of a junction approach, read off a road's painted lanes (SPEC 4.7c).
 *
 * The approach (the route line up to the maneuver) is cut across every [STATION_M] meters. Every painted line that runs along
 * the road and crosses the cut is a lane boundary; ordered left to right, those between the carriageway's two hard edges (a curb
 * or the center line) give its lanes. Narrow strips at either end (a bike lane, a buffer) are not lanes.
 *
 * The route's lane list (left to right, this direction only) is laid onto the lanes found. When the counts differ near the stop
 * line the result is a reason, never a guess. Right-hand traffic, as [app.vela.core.data.PaintedRoads] paints.
 */
object LaneFinder {
    enum class Kind { DASH, SOLID, CENTER, CURB }

    class PaintLine(val kind: Kind, val pts: List<LatLng>)

    class Result(
        /** Lanes the paint shows at the stop line (null: none found). */
        val paintLanes: Int?,
        /** The highlight: one ring per run of adjacent valid lanes, closed (first point repeated). */
        val highlight: List<List<LatLng>>,
        /** Why nothing is drawn, null when [highlight] is the answer. */
        val reason: String?,
        /** Where the highlight ends, meters along the approach (the crosswalk's near side or the end of the lane paint). */
        val stopAlong: Double,
        /** How the stop was found: "crosswalk" or "paint end". */
        val stopBy: String,
        /** Meters of approach the highlight covers. */
        val lengthM: Double,
    )

    const val STATION_M = 4.0
    const val DASH_BAND_M = 2.0
    const val SOLID_BAND_M = 1.5
    const val MAX_OFFSET_M = 22.0
    const val MERGE_M = 0.5
    const val MIN_LANE_M = 2.0
    const val MAX_LANE_M = 5.5
    /** The highlight runs back this far from the stop line, at most. */
    const val HIGHLIGHT_M = 60.0
    /** A crosswalk counts as the stop when it is at most this far before the maneuver point. */
    const val STOP_SEARCH_M = 60.0
    /** The highlight needs the right lane count over at least this much approach next to the stop. */
    const val MIN_RUN_M = 16.0
    /** Without a crosswalk, the lane paint must reach this close to the maneuver point. */
    const val PAINT_END_MAX_M = 30.0
    private const val PARALLEL_COS = 0.906 // 25 degrees
    private const val CENTER_ON_ROUTE_M = 1.0

    /**
     * [approach] runs to (and a little past) the maneuver at [maneuverAlong] meters along it. [lines] and [zebras]
     * (crosswalk bar polygons, outer rings) are the painted lines near the junction, in any order, duplicates
     * allowed (vector tiles repeat a feature in every tile it touches).
     */
    fun find(
        approach: List<LatLng>,
        maneuverAlong: Double,
        valid: List<Boolean>,
        lines: List<PaintLine>,
        zebras: List<List<LatLng>>,
    ): Result {
        fun fail(reason: String, lanes: Int? = null, stop: Double = Double.NaN, by: String = "") =
            Result(lanes, emptyList(), reason, stop, by, 0.0)
        if (approach.size < 2 || valid.size < 2) return fail("no lanes on the route")
        val origin = approach.last()
        val kx = 111_320.0 * cos(Math.toRadians(origin.lat))
        val ky = 110_540.0
        fun xy(p: LatLng) = doubleArrayOf((p.lng - origin.lng) * kx, (p.lat - origin.lat) * ky)
        fun ll(x: Double, y: Double) = LatLng(origin.lat + y / ky, origin.lng + x / kx)
        val path = approach.map { xy(it) }
        val cum = DoubleArray(path.size)
        for (i in 1 until path.size) cum[i] = cum[i - 1] + hypot(path[i][0] - path[i - 1][0], path[i][1] - path[i - 1][1])
        fun at(m: Double): DoubleArray {
            val s = m.coerceIn(0.0, cum.last())
            var i = 1
            while (i < cum.size - 1 && cum[i] < s) i++
            val seg = cum[i] - cum[i - 1]
            val f = if (seg > 0) (s - cum[i - 1]) / seg else 0.0
            return doubleArrayOf(path[i - 1][0] + (path[i][0] - path[i - 1][0]) * f, path[i - 1][1] + (path[i][1] - path[i - 1][1]) * f)
        }
        fun tangent(m: Double): DoubleArray {
            val a = at(m - 3.0); val b = at(m + 3.0)
            val d = hypot(b[0] - a[0], b[1] - a[1]).takeIf { it > 0.01 } ?: 1.0
            return doubleArrayOf((b[0] - a[0]) / d, (b[1] - a[1]) / d)
        }
        val firstM = (maneuverAlong - STOP_SEARCH_M - HIGHLIGHT_M - 8.0).coerceAtLeast(0.0)
        if (maneuverAlong - firstM < MIN_RUN_M + 8.0) return fail("approach too short")

        // Segments near the approach window, in meters.
        val lo = path.filterIndexed { i, _ -> cum[i] >= firstM - 10.0 && cum[i] <= maneuverAlong + 10.0 } +
            listOf(at(firstM - 10.0), at(maneuverAlong + 10.0))
        val minX = lo.minOf { it[0] } - MAX_OFFSET_M; val maxX = lo.maxOf { it[0] } + MAX_OFFSET_M
        val minY = lo.minOf { it[1] } - MAX_OFFSET_M; val maxY = lo.maxOf { it[1] } + MAX_OFFSET_M
        class Seg(val kind: Kind, val ax: Double, val ay: Double, val bx: Double, val by: Double)
        val segs = ArrayList<Seg>()
        for (l in lines) {
            var prev: DoubleArray? = null
            for (p in l.pts) {
                val q = xy(p)
                val a = prev
                prev = q
                if (a == null) continue
                if (maxOf(a[0], q[0]) < minX || minOf(a[0], q[0]) > maxX || maxOf(a[1], q[1]) < minY || minOf(a[1], q[1]) > maxY) continue
                segs += Seg(l.kind, a[0], a[1], q[0], q[1])
            }
        }
        if (segs.none { it.kind == Kind.DASH || it.kind == Kind.SOLID }) return fail("no lane paint")

        // The stop: the first crosswalk the route enters in the last STOP_SEARCH_M before the maneuver.
        val zs = zebras.map { r -> r.map { xy(it) } }.filter { r ->
            r.size >= 3 && r.any { it[0] in minX..maxX && it[1] in minY..maxY }
        }
        var stopAlong = Double.NaN
        var m = maneuverAlong - STOP_SEARCH_M
        while (m <= minOf(maneuverAlong + 5.0, cum.last()) && zs.isNotEmpty()) {
            val p = at(m)
            if (zs.any { inside(p, it) || nearRing(p, it, 0.35) }) { stopAlong = m - 0.5; break }
            m += 0.5
        }
        val stopBy = if (stopAlong.isNaN()) "paint end" else "crosswalk"

        // Lane boundaries at every station, left to right: meters left of the route line.
        fun stationAt(s: Double): List<Double>? {
            val p = at(s); val t = tangent(s)
            val nx = -t[1]; val ny = t[0]
            val hits = ArrayList<Pair<Double, Kind>>()
            for (g in segs) {
                val dx = g.bx - g.ax; val dy = g.by - g.ay
                val len = hypot(dx, dy)
                if (len < 0.05) continue
                if (abs((dx * t[0] + dy * t[1]) / len) < PARALLEL_COS) continue
                val ua = (g.ax - p[0]) * t[0] + (g.ay - p[1]) * t[1]
                val ub = (g.bx - p[0]) * t[0] + (g.by - p[1]) * t[1]
                val band = if (g.kind == Kind.DASH) DASH_BAND_M else SOLID_BAND_M
                if (maxOf(ua, ub) < -band || minOf(ua, ub) > band) continue
                val va = (g.ax - p[0]) * nx + (g.ay - p[1]) * ny
                val vb = (g.bx - p[0]) * nx + (g.by - p[1]) * ny
                val f = if (abs(ub - ua) > 1e-6) ((0.0 - ua) / (ub - ua)).coerceIn(0.0, 1.0) else 0.5
                val v = va + (vb - va) * f
                if (abs(v) <= MAX_OFFSET_M) hits += v to g.kind
            }
            if (hits.isEmpty()) return null
            // One boundary per painted line: hits within MERGE_M are the same line (tile copies, a double line).
            hits.sortByDescending { it.first }
            val merged = ArrayList<Pair<Double, Kind>>()
            var groupV = ArrayList<Double>(); var groupK = Kind.DASH
            for ((v, k) in hits) {
                if (groupV.isNotEmpty() && groupV.last() - v > MERGE_M) {
                    merged += groupV.average() to groupK; groupV = ArrayList(); groupK = Kind.DASH
                }
                groupV += v; if (k.ordinal > groupK.ordinal) groupK = k
            }
            merged += groupV.average() to groupK
            // The carriageway: from the hard edge on the route's left (a center line on the route counts) to the next
            // hard edge on its right.
            val hard = merged.filter { it.second == Kind.CURB || it.second == Kind.CENTER }
            val left = hard.filter { it.first >= -CENTER_ON_ROUTE_M && (it.first > 0.0 || it.second == Kind.CENTER) }.minByOrNull { it.first }
                ?: return null
            val right = hard.filter { it.first < left.first - MIN_LANE_M && it.first < 0.0 }.maxByOrNull { it.first } ?: return null
            val inner = merged.filter { it.first < left.first && it.first > right.first && (it.second == Kind.DASH || it.second == Kind.SOLID) }
            val b = ArrayList<Double>()
            b += left.first; inner.forEach { b += it.first }; b += right.first
            // Narrow strips at the ends are bike lanes or buffers, not traffic lanes.
            while (b.size >= 3 && b[0] - b[1] < MIN_LANE_M) b.removeAt(0)
            while (b.size >= 3 && b[b.size - 2] - b[b.size - 1] < MIN_LANE_M) b.removeAt(b.size - 1)
            for (i in 1 until b.size) {
                val w = b[i - 1] - b[i]
                if (w < MIN_LANE_M || w > MAX_LANE_M) return null
            }
            return b
        }

        // Stations from the stop backwards (no crosswalk: from the maneuver backwards, then the stop is where the
        // lane paint ends).
        val endM = if (stopAlong.isNaN()) maneuverAlong - 2.0 else stopAlong
        val rows = ArrayList<Pair<Double, List<Double>?>>()
        var s = endM
        while (s >= firstM && endM - s <= HIGHLIGHT_M + STOP_SEARCH_M) { rows += s to stationAt(s); s -= STATION_M }
        val n = valid.size
        val counts = rows.map { it.second?.let { b -> b.size - 1 } }
        // The run of stations with the route's lane count closest to the stop (paint end: the first one found).
        val firstMatch = counts.indexOfFirst { it == n }
        val nearStop = rows.indices.filter { endM - rows[it].first <= 12.0 }
        val seen = counts.filterNotNull()
        val paintLanes = (if (nearStop.isNotEmpty()) nearStop.mapNotNull { counts[it] } else emptyList()).ifEmpty { seen }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        if (firstMatch < 0) {
            return fail(if (seen.isEmpty()) "no carriageway in the paint" else "paint shows $paintLanes lanes, route lists $n", paintLanes, endM, stopBy)
        }
        if (stopAlong.isNaN() && endM - rows[firstMatch].first > PAINT_END_MAX_M) {
            return fail("paint shows $n lanes only ${(endM - rows[firstMatch].first).toInt()} m before the junction", paintLanes, endM, stopBy)
        }
        if (!stopAlong.isNaN() && firstMatch !in nearStop) {
            return fail("paint shows $paintLanes lanes at the stop line, route lists $n", paintLanes, endM, stopBy)
        }
        val stop = if (stopAlong.isNaN()) (rows[firstMatch].first + DASH_BAND_M).coerceAtMost(maneuverAlong - 2.0) else stopAlong
        // Walk back from the first match while the count holds (one missing station is bridged).
        val run = ArrayList<Pair<Double, List<Double>>>()
        var gap = 0
        for (i in firstMatch until rows.size) {
            val (sm, b) = rows[i]
            if (stop - sm > HIGHLIGHT_M) break
            if (b != null && b.size - 1 == n) { run += sm to b; gap = 0 } else if (++gap > 1) break
        }
        val lengthM = stop - run.last().first
        if (lengthM < MIN_RUN_M) return fail("paint shows $n lanes for only ${lengthM.toInt()} m", n, stop, stopBy)

        // One strip per run of adjacent valid lanes, between its two boundary lines, from the far station to the stop.
        val rowsNearToFar = listOf(stop to run.first().second) + run
        val rings = ArrayList<List<LatLng>>()
        var k = 0
        while (k < n) {
            if (!valid[k]) { k++; continue }
            var e = k
            while (e + 1 < n && valid[e + 1]) e++
            val leftSide = ArrayList<LatLng>(); val rightSide = ArrayList<LatLng>()
            for ((sm, b) in rowsNearToFar.asReversed()) {
                val p = at(sm); val t = tangent(sm)
                val nx = -t[1]; val ny = t[0]
                val vl = b[k] - INSET_M; val vr = b[e + 1] + INSET_M
                leftSide += ll(p[0] + nx * vl, p[1] + ny * vl)
                rightSide += ll(p[0] + nx * vr, p[1] + ny * vr)
            }
            rings += leftSide + rightSide.asReversed() + leftSide.first()
            k = e + 1
        }
        if (rings.isEmpty()) return fail("no valid lane", n, stop, stopBy)
        return Result(n, rings, null, stop, stopBy, lengthM)
    }

    /** The strip stays this far inside the painted lines, so the lines still show. */
    private const val INSET_M = 0.2

    private fun inside(p: DoubleArray, ring: List<DoubleArray>): Boolean {
        var c = false
        var j = ring.size - 1
        for (i in ring.indices) {
            val a = ring[i]; val b = ring[j]
            if ((a[1] > p[1]) != (b[1] > p[1]) && p[0] < (b[0] - a[0]) * (p[1] - a[1]) / (b[1] - a[1]) + a[0]) c = !c
            j = i
        }
        return c
    }

    private fun nearRing(p: DoubleArray, ring: List<DoubleArray>, d: Double): Boolean {
        for (i in 1 until ring.size) {
            val a = ring[i - 1]; val b = ring[i]
            val dx = b[0] - a[0]; val dy = b[1] - a[1]; val l2 = dx * dx + dy * dy
            val t = if (l2 > 0) (((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            if (hypot(a[0] + dx * t - p[0], a[1] + dy * t - p[1]) <= d) return true
        }
        return false
    }
}
