package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.bearingTo
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Straightens the short sideways jogs in a drawn route (user 2026-10-03). Where OpenStreetMap splits
 * a road for a few dozen meters around a median or an island, a route follows one side and its line
 * steps a few meters over and back, so the arrow swerves around something the car drives straight
 * past. Google and Apple draw those stretches straight.
 *
 * A stretch from vertex i to vertex j is replaced by the straight chord between them when all of
 * these hold: it is at most [MAX_SPAN_M] long; every vertex between stays within [MAX_JOG_M] of the
 * chord and projects inside it (no doubling back); at least one strays [MIN_JOG_M] or more (else
 * there is nothing to fix); and the road runs straight into i and straight out of j along the chord
 * ([HEADING_TOL_DEG] over [HEADING_PROBE_M] each side), on the same heading in and out
 * ([PARALLEL_DEG]), and back on the line it left ([REJOIN_M]). Those last rules keep real turns,
 * forks, curves and a road that moves over for good: none of them leaves and rejoins one straight
 * line. Endpoints and
 * every vertex outside a replaced stretch are kept exactly. For drawing and for the arrow that rides
 * the line, not for guidance (the engine keeps the router's line).
 */
object RouteSmoothing {
    const val MAX_SPAN_M = 140.0
    const val MAX_JOG_M = 12.0
    const val MIN_JOG_M = 1.0
    const val HEADING_PROBE_M = 20.0
    const val HEADING_TOL_DEG = 7.0
    const val REJOIN_M = 2.0
    const val PARALLEL_DEG = 3.0

    /** Zigzag pass: a vertex is dropped when both its segments are short ([ZIG_SEG_M]), the line
     *  turns there by [ZIG_TURN_DEG] or more and turns back the OTHER way at a neighbor, and it sits
     *  within [ZIG_DEV_M] of the line joining its neighbors. A wobble like that is digitizing, not
     *  road; a bend that keeps turning one way (a curve, a roundabout, a corner) is never touched. */
    const val ZIG_SEG_M = 35.0
    const val ZIG_TURN_DEG = 15.0
    const val ZIG_DEV_M = 4.0

    fun straightenJogs(poly: List<LatLng>, cum: DoubleArray = RouteProjection.cumulative(poly)): List<LatLng> =
        removeZigzags(straightenMedianJogs(poly, cum = cum))

    /**
     * For each vertex of [smoothed], how far along [original] it sits. Every rule here only drops
     * vertices, so a smoothed line's vertices are the original's own, in order. Null when one is
     * not found (a line that was not made from [original]). The unchanged line shares [cum].
     */
    fun alongOriginal(
        original: List<LatLng>, smoothed: List<LatLng>, cum: DoubleArray = RouteProjection.cumulative(original),
    ): DoubleArray? {
        if (original.isEmpty() || smoothed.isEmpty()) return null
        if (smoothed === original) return cum
        val out = DoubleArray(smoothed.size)
        var k = 0
        for (j in smoothed.indices) {
            while (k < original.size && original[k] !== smoothed[j]) k++
            if (k >= original.size) return null
            out[j] = cum[k]
        }
        return out
    }

    /**
     * The distance along the smoothed line that matches [m] along the original: [at] is
     * [alongOriginal] and [cum] the smoothed line's running length. A stretch that was straightened
     * is shorter than the stretch it replaced, so one ratio for the whole route puts everything
     * after it ahead of where it is.
     */
    fun mapAlong(at: DoubleArray, cum: DoubleArray, m: Double): Double {
        if (at.size != cum.size || at.size < 2) return m
        if (m <= at[0]) return cum[0]
        if (m >= at[at.size - 1]) return cum[cum.size - 1]
        val idx = java.util.Arrays.binarySearch(at, m)
        val j = (if (idx >= 0) idx else -idx - 1).coerceIn(1, at.size - 1)
        val span = at[j] - at[j - 1]
        val t = if (span <= 0.0) 0.0 else (m - at[j - 1]) / span
        return cum[j - 1] + (cum[j] - cum[j - 1]) * t
    }

    /** Gentle bends: a vertex turning less than this is cut by [roundBends]' passes; a sharper one
     *  is a corner, rounded by [roundCorners]. */
    const val ROUND_MAX_TURN_DEG = 45.0
    /** How far along each side a rounded vertex is cut, at most (and never more than a quarter of
     *  the shorter side). */
    const val ROUND_MAX_CUT_M = 8.0

    /** A corner turns at least [ROUND_MAX_TURN_DEG] between chords this long either side of it. */
    const val CORNER_LEG_M = 12.0
    /** Corner vertices this close together are one corner, rounded at the sharpest. */
    const val CORNER_MERGE_M = 15.0
    /** A corner's curve starts and ends this far along the line either side of it, at most. */
    const val CORNER_CUT_M = 10.0
    /** ...and no further than this share of the way to the next corner, or to the line's end. */
    const val CORNER_CUT_SHARE = 0.45
    /** A corner that leaves less than this either side to curve over keeps its point. */
    const val CORNER_MIN_CUT_M = 2.0
    /** A turn sharper than this (the line doubling back on itself) keeps its point. */
    const val CORNER_MAX_TURN_DEG = 160.0
    /** Points on a corner's curve, at most this far apart. */
    const val CORNER_STEP_M = 1.5

    /**
     * Rounds the drawn line's bends. Junction corners first ([roundCorners]), then the gentle bends
     * (2026-10-03, "too jagged"): OpenStreetMap draws a curve as straight pieces 30 to 50 m long,
     * which a road-width stripe shows as a row of corners. Two passes of corner cutting (Chaikin's,
     * bounded): each vertex under [ROUND_MAX_TURN_DEG] becomes two points [ROUND_MAX_CUT_M] (or a
     * quarter of the shorter side) along its two sides. A 15 degree bend between 40 m sides moves
     * the line about a meter. The ends stay.
     */
    fun roundBends(poly: List<LatLng>, passes: Int = 2): List<LatLng> {
        var cur = roundCorners(poly)
        val flat = Flat()
        repeat(passes) {
            if (cur.size < 3) return cur
            val out = ArrayList<LatLng>(cur.size * 2)
            out += cur[0]
            var lb = flat.meters(cur[0], cur[1])
            for (k in 1 until cur.size - 1) {
                val a = cur[k - 1]; val v = cur[k]; val b = cur[k + 1]
                val la = lb
                lb = flat.meters(v, b)
                if (la < 0.5 || lb < 0.5 || flat.dot(a, v, b) <= la * lb * ROUND_MAX_COS) { out += v; continue }
                val cut = minOf(ROUND_MAX_CUT_M, 0.25 * minOf(la, lb))
                out += lerp(v, a, cut / la)
                out += lerp(v, b, cut / lb)
            }
            out += cur.last()
            cur = out
        }
        return cur
    }

    private fun lerp(from: LatLng, to: LatLng, f: Double) =
        LatLng(from.lat + (to.lat - from.lat) * f, from.lng + (to.lng - from.lng) * f)

    /**
     * Rounds each junction corner of the drawn line into a curve, the path a car takes through
     * the turn, where the line has the two roads' centers meeting at a point. A corner is a vertex
     * whose chords [CORNER_LEG_M] long either side turn at least [ROUND_MAX_TURN_DEG] and at most
     * [CORNER_MAX_TURN_DEG], one per [CORNER_MERGE_M] (the sharpest). The line from [CORNER_CUT_M]
     * before it to [CORNER_CUT_M] after it (less near another corner or an end) becomes a
     * quadratic Bezier with the corner as its control point. A right angle's curve passes 0.35
     * times the cut, 3.5 m, inside the corner, inside the 8.5 m stripe's half width.
     */
    fun roundCorners(poly: List<LatLng>): List<LatLng> {
        if (poly.size < 3) return poly
        val cum = RouteProjection.cumulative(poly)
        val total = cum.last()
        // The corner vertices, a run turning one way merged to its sharpest. A jog (one way, then
        // back) is two corners.
        val corners = ArrayList<Pair<Int, Double>>() // vertex, signed turn
        val flat = Flat()
        var ka = 1; var kc = 1 // the segments the two chords end on, which only move forward
        for (i in 1 until poly.size - 1) {
            val m = cum[i]
            if (m < CORNER_LEG_M || total - m < CORNER_LEG_M) continue
            while (cum[ka] < m - CORNER_LEG_M) ka++
            while (kc < poly.size - 1 && cum[kc] < m + CORNER_LEG_M) kc++
            val a = onSegment(poly, cum, ka, m - CORNER_LEG_M)
            val c = onSegment(poly, cum, kc, m + CORNER_LEG_M)
            val la = flat.meters(a, poly[i]); val lc = flat.meters(poly[i], c)
            if (la < 1.0 || lc < 1.0 || flat.dot(a, poly[i], c) > la * lc * ROUND_MAX_COS) continue
            val t = flat.turn(a, poly[i], c)
            val prev = corners.lastOrNull()
            if (prev != null && m - cum[prev.first] <= CORNER_MERGE_M && t * prev.second > 0) {
                if (abs(t) > abs(prev.second)) corners[corners.size - 1] = i to t
            } else corners += i to t
        }
        if (corners.isEmpty()) return poly
        val out = ArrayList<LatLng>(poly.size + corners.size * 16)
        var k = 0 // next vertex of poly to copy
        for ((ci, pair) in corners.withIndex()) {
            val i = pair.first
            val t = abs(pair.second)
            val m = cum[i]
            val before = if (ci == 0) m else m - cum[corners[ci - 1].first]
            val after = if (ci == corners.size - 1) total - m else cum[corners[ci + 1].first] - m
            val cut = minOf(CORNER_CUT_M, CORNER_CUT_SHARE * before, CORNER_CUT_SHARE * after)
            if (t > CORNER_MAX_TURN_DEG || cut < CORNER_MIN_CUT_M) continue
            val m0 = m - cut
            val m1 = m + cut
            // Copy the line up to the curve's start (the previous curve ended before it).
            while (k < poly.size && cum[k] < m0) { if (out.isEmpty() || out.last() != poly[k]) out += poly[k]; k++ }
            val p0 = RouteProjection.pointAt(poly, cum, m0)
            val p2 = RouteProjection.pointAt(poly, cum, m1)
            val v = poly[i]
            val steps = maxOf(4, kotlin.math.ceil(2 * cut / CORNER_STEP_M).toInt())
            for (s in 0..steps) {
                val u = s.toDouble() / steps
                val w0 = (1 - u) * (1 - u); val w1 = 2 * u * (1 - u); val w2 = u * u
                out += LatLng(w0 * p0.lat + w1 * v.lat + w2 * p2.lat, w0 * p0.lng + w1 * v.lng + w2 * p2.lng)
            }
            while (k < poly.size && cum[k] <= m1) k++
        }
        while (k < poly.size) { out += poly[k]; k++ }
        return out
    }

    fun removeZigzags(poly: List<LatLng>): List<LatLng> {
        if (poly.size < 4) return poly
        var cur = poly
        val flat = Flat()
        repeat(4) {
            val keep = BooleanArray(cur.size) { true }
            var dropped = false
            var k = 1
            while (k < cur.size - 1) {
                val prev = cur[k - 1]; val here = cur[k]; val next = cur[k + 1]
                val a = flat.meters(prev, here); val b = if (a <= ZIG_SEG_M && a > 0.0) flat.meters(here, next) else 0.0
                val t = if (b > 0.0 && b <= ZIG_SEG_M && flat.dot(prev, here, next) <= a * b * ZIG_COS) flat.turn(prev, here, next) else 0.0
                if (t != 0.0) {
                    val tPrev = if (k >= 2) flat.turn(cur[k - 2], prev, here) else 0.0
                    val tNext = if (k + 2 < cur.size) flat.turn(here, next, cur[k + 2]) else 0.0
                    val back = (tPrev * t < 0 && abs(tPrev) >= ZIG_TURN_DEG) || (tNext * t < 0 && abs(tNext) >= ZIG_TURN_DEG)
                    if (back && offset(here, prev, next) <= ZIG_DEV_M) {
                        keep[k] = false; dropped = true
                        k += 2 // never drop two neighbors in one pass
                        continue
                    }
                }
                k++
            }
            if (!dropped) return cur
            cur = cur.filterIndexed { i, _ -> keep[i] }
        }
        return cur
    }

    private val ROUND_MAX_COS = cos(Math.toRadians(ROUND_MAX_TURN_DEG))
    private val ZIG_COS = cos(Math.toRadians(ZIG_TURN_DEG))

    /** Lengths and turns between neighbors of a line on a flat plane: a line across a city has
     *  thousands of vertices and asks for several of each, and on a sphere every one costs five
     *  sines. The scale east to west is taken again every 0.002 degrees north, 2 parts in 10,000
     *  off at 80 degrees. */
    private class Flat {
        private var at = 1_000.0
        private var kx = 0.0
        private fun east(lat: Double): Double {
            if (abs(lat - at) > 0.002) { at = lat; kx = M_PER_DEG * cos(Math.toRadians(lat)) }
            return kx
        }

        fun meters(a: LatLng, b: LatLng): Double {
            val x = (b.lng - a.lng) * east(a.lat); val y = (b.lat - a.lat) * M_PER_DEG
            return sqrt(x * x + y * y)
        }

        /** The dot product of a -> b and b -> c, square meters: their lengths times the turn's cosine. */
        fun dot(a: LatLng, b: LatLng, c: LatLng): Double {
            val k = east(b.lat)
            return (b.lng - a.lng) * k * ((c.lng - b.lng) * k) + (b.lat - a.lat) * M_PER_DEG * ((c.lat - b.lat) * M_PER_DEG)
        }

        /** Signed turn at b going a -> b -> c, degrees (positive = right). */
        fun turn(a: LatLng, b: LatLng, c: LatLng): Double {
            val k = east(b.lat)
            val x1 = (b.lng - a.lng) * k; val y1 = (b.lat - a.lat) * M_PER_DEG
            val x2 = (c.lng - b.lng) * k; val y2 = (c.lat - b.lat) * M_PER_DEG
            return Math.toDegrees(kotlin.math.atan2(y1 * x2 - x1 * y2, x1 * x2 + y1 * y2))
        }
    }
    private const val M_PER_DEG = 111_194.93 // the sphere distanceTo measures on

    /** The point [m] along the line, on the segment that ends at vertex [k]. */
    private fun onSegment(p: List<LatLng>, cum: DoubleArray, k: Int, m: Double): LatLng {
        val seg = cum[k] - cum[k - 1]
        return if (seg <= 0.0) p[k] else lerp(p[k - 1], p[k], ((m - cum[k - 1]) / seg).coerceIn(0.0, 1.0))
    }

    private fun offset(p: LatLng, a: LatLng, b: LatLng): Double {
        val kx = 111_320.0 * cos(Math.toRadians(a.lat)); val ky = 110_540.0
        val bx = (b.lng - a.lng) * kx; val by = (b.lat - a.lat) * ky
        val x = (p.lng - a.lng) * kx; val y = (p.lat - a.lat) * ky
        val l = sqrt(bx * bx + by * by)
        return if (l < 0.01) sqrt(x * x + y * y) else abs(x * by - y * bx) / l
    }

    /** A traffic circle on a straight street: the route follows half of a ring about 10 m across,
     *  a bulge 3 to 6 m out over 25 to 35 m, which the road-width line showed as a kink where the
     *  drawn street runs straight (2026-10-03). Short spans only: a median split is long, and
     *  straightening one put the line on the median. */
    const val CIRCLE_MAX_SPAN_M = 45.0
    const val CIRCLE_MAX_JOG_M = 8.0

    /** The drawn line's jog rule: [straightenMedianJogs] limited to traffic-circle-sized bulges. */
    fun straightenCircles(poly: List<LatLng>): List<LatLng> = straightenMedianJogs(poly, CIRCLE_MAX_SPAN_M, CIRCLE_MAX_JOG_M)

    fun straightenMedianJogs(
        poly: List<LatLng>, maxSpanM: Double = MAX_SPAN_M, maxJogM: Double = MAX_JOG_M,
        cum: DoubleArray = RouteProjection.cumulative(poly),
    ): List<LatLng> {
        if (poly.size < 4) return poly
        val n = poly.size
        val out = ArrayList<LatLng>(n)
        out += poly[0]
        var i = 0
        while (i < n - 1) {
            val best = jogEnd(poly, cum, i, maxSpanM, maxJogM)
            if (best > 0) { out += poly[best]; i = best } else { out += poly[i + 1]; i++ }
        }
        return if (out.size == n) poly else out
    }

    /**
     * The farthest vertex a jog from vertex [i] ends at, or -1. [isJog] looks at every vertex of a
     * stretch, and asking it of every pair in a window of 140 m took half a second for a drawn line
     * across San Francisco, whose rounded bends have a vertex every meter or two. So each pair is
     * first held to what [isJog] implies, from sums carried along: how far each vertex sits beside
     * the line coming in to [i]. An end more than [REJOIN_M] beside it is no jog's. With an end that
     * close, a vertex farther beside it than [REJOIN_M] and the jog together strays too far from
     * any chord, and vertices that all hug it stray too little.
     */
    private fun jogEnd(p: List<LatLng>, cum: DoubleArray, i: Int, maxSpanM: Double, maxJogM: Double): Int {
        val n = p.size
        val total = cum[n - 1]
        if (i + 2 >= n || cum[i + 2] - cum[i] > maxSpanM || cum[i] < HEADING_PROBE_M || total - cum[i + 2] < HEADING_PROBE_M) return -1
        val a = p[i]
        val kx = 111_320.0 * cos(Math.toRadians(a.lat)); val ky = 110_540.0
        val back = pointAt(p, cum, cum[i] - HEADING_PROBE_M)
        val ix = (a.lng - back.lng) * kx; val iy = (a.lat - back.lat) * ky
        val il = sqrt(ix * ix + iy * iy)
        if (il <= 0.5) return -1
        var best = -1
        var beside = 0.0 // the farthest a vertex between i and j sits beside the incoming line
        var j = i + 1
        while (j < n && cum[j] - cum[i] <= maxSpanM && total - cum[j] >= HEADING_PROBE_M) {
            val bx = (p[j].lng - a.lng) * kx; val by = (p[j].lat - a.lat) * ky
            val off = abs(bx * iy - by * ix) / il
            if (off <= REJOIN_M + EPS_M && j >= i + 2) {
                val flat = off * off <= 0.1 * (bx * bx + by * by) && (beside + off) * 1.06 < MIN_JOG_M
                if (!flat && isJog(p, cum, i, j, maxJogM)) best = j
            }
            if (off > beside) beside = off
            if (beside > REJOIN_M + maxJogM + EPS_M) break
            j++
        }
        return best
    }
    private const val EPS_M = 1e-6

    private fun isJog(p: List<LatLng>, cum: DoubleArray, i: Int, j: Int, maxJogM: Double = MAX_JOG_M): Boolean {
        if (cum[i] < HEADING_PROBE_M || cum[cum.size - 1] - cum[j] < HEADING_PROBE_M) return false
        val a = p[i]; val b = p[j]
        // Local flat frame around a (meters): fine over a 140 m stretch.
        val kx = 111_320.0 * cos(Math.toRadians(a.lat)); val ky = 110_540.0
        val bx = (b.lng - a.lng) * kx; val by = (b.lat - a.lat) * ky
        val len2 = bx * bx + by * by
        if (len2 < 1.0) return false
        var maxDev = 0.0
        for (k in i + 1 until j) {
            val x = (p[k].lng - a.lng) * kx; val y = (p[k].lat - a.lat) * ky
            val t = (x * bx + y * by) / len2
            if (t <= 0.0 || t >= 1.0) return false
            val dev = abs(x * by - y * bx) / sqrt(len2)
            if (dev > maxJogM) return false
            if (dev > maxDev) maxDev = dev
        }
        if (maxDev < MIN_JOG_M) return false
        val chord = a.bearingTo(b)
        val back = pointAt(p, cum, cum[i] - HEADING_PROBE_M)
        val inBrg = back.bearingTo(a)
        val outBrg = b.bearingTo(pointAt(p, cum, cum[j] + HEADING_PROBE_M))
        if (angle(inBrg, chord) > HEADING_TOL_DEG || angle(outBrg, chord) > HEADING_TOL_DEG) return false
        // In and out on the same heading: a curve turns between them, a jog does not.
        if (angle(inBrg, outBrg) > PARALLEL_DEG) return false
        // The stretch must come back to the line it left: j within REJOIN_M of the incoming line's
        // extension. A road that moves over and stays over (a divided road beginning) is not a jog.
        val ix = (a.lng - back.lng) * kx; val iy = (a.lat - back.lat) * ky
        val il = sqrt(ix * ix + iy * iy).takeIf { it > 0.5 } ?: return false
        return abs(bx * iy - by * ix) / il <= REJOIN_M
    }

    private fun angle(a: Double, b: Double): Double = abs(((a - b + 540.0) % 360.0) - 180.0)

    private fun pointAt(p: List<LatLng>, cum: DoubleArray, m: Double): LatLng {
        if (m <= 0.0) return p[0]
        if (m >= cum[cum.size - 1]) return p[p.size - 1]
        val k = RouteProjection.segmentEnd(cum, m)
        val seg = cum[k] - cum[k - 1]
        if (seg <= 0.0) return p[k]
        val t = (m - cum[k - 1]) / seg
        return LatLng(p[k - 1].lat + (p[k].lat - p[k - 1].lat) * t, p[k - 1].lng + (p[k].lng - p[k - 1].lng) * t)
    }
}
