package app.vela.core.nav

import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.SavedRoute
import app.vela.core.model.TravelMode
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Turning a saved route (issue #622) back into a live one. A saved route is offered when a trip
 * starts near where it started and ends near where it ended, in the same mode. It is rebuilt by
 * asking the router for the trip THROUGH a few via points on its line, placed only where the line
 * leaves the router's own answer: one in the middle of each stretch that differs (more on a long
 * one). Few vias, each on the saved road away from where the two routes meet, give the router the
 * least room to snap one onto the wrong road.
 */
object SavedRoutes {
    /** A saved route's end may sit this far from the trip's (its line starts on the road, the
     *  trip at a door). */
    const val DEST_M = 250.0
    /** The start can be farther: the same commute starts from the driveway or the corner. */
    const val ORIGIN_M = 1_000.0
    /** A sample of the saved line this far from the router's line is on a different road. */
    const val OFF_M = 60.0
    /** A stretch shorter than this is the two lines disagreeing about one junction, not a
     *  different way. */
    const val MIN_RUN_M = 150.0
    /** One extra via per this much of a long differing stretch, so the router cannot cut its
     *  middle short. */
    const val VIA_EVERY_M = 2_500.0
    const val MAX_VIAS = 8
    /** Stops on one trip: a run saves at most this many, and the chooser adds no more. */
    const val MAX_STOPS = 10
    private const val STEP_M = 25.0
    private const val END_SKIP_M = 150.0

    /** Where a saved route opens from: the place it was planned from, at the start of its line, or
     *  null for one planned from the phone's position (no start name), which starts from wherever
     *  the phone is now. */
    fun startOf(r: SavedRoute): Place? =
        r.originLabel.trim().takeIf { it.isNotEmpty() }?.let { Place(id = "saved-route:${r.id}:start", name = it, location = r.origin) }

    /** A run is started from the list, never offered as an alternate: that would add its stops to
     *  a plain trip. */
    fun matches(r: SavedRoute, origin: LatLng, dest: LatLng, mode: TravelMode): Boolean =
        !r.isRun && r.mode == mode.name && dist(r.dest, dest) <= DEST_M && dist(r.origin, origin) <= ORIGIN_M

    /** Via points on [saved] where it leaves [reference]; empty when the two are the same way.
     *  A stretch longer than [maxRunM] is left out: the closure-detour caller wants the few
     *  blocks where one route steps around something, not a different road for miles. */
    fun viasAgainst(saved: List<LatLng>, reference: List<LatLng>, maxRunM: Double = Double.MAX_VALUE): List<LatLng> {
        if (saved.size < 2 || reference.size < 2) return emptyList()
        val samples = densify(saved)
        val total = samples.last().second
        // Runs of consecutive samples off the reference line, as [startM, endM] along the saved line.
        val runs = mutableListOf<Pair<Int, Int>>()
        val near = NearLine(reference)
        var start = -1
        for ((i, s) in samples.withIndex()) {
            val inside = s.second > END_SKIP_M && s.second < total - END_SKIP_M
            val off = inside && !near.holds(s.first)
            if (off && start < 0) start = i
            if (!off && start >= 0) { runs += start to i - 1; start = -1 }
        }
        if (start >= 0) runs += start to samples.size - 1
        val vias = mutableListOf<LatLng>()
        for ((a, b) in runs) {
            val len = samples[b].second - samples[a].second
            if (len < MIN_RUN_M || len > maxRunM) continue
            val n = 1 + (len / VIA_EVERY_M).toInt()
            for (k in 1..n) {
                val at = samples[a].second + len * k / (n + 1)
                vias += samples.minByOrNull { kotlin.math.abs(it.second - at) }!!.first
            }
        }
        if (vias.size <= MAX_VIAS) return vias
        // Too many: keep evenly spaced ones (first and last included).
        return (0 until MAX_VIAS).map { vias[it * (vias.size - 1) / (MAX_VIAS - 1)] }
    }

    /** A drive at least this long can be offered for saving. */
    const val MIN_DRIVE_M = 500.0

    /** "Save the way you drove": the [trace] of a finished drive went its own way, leaving the
     *  route planned at the start ([planned]) for a real stretch (the same test that places vias,
     *  so a one-junction wobble or GPS scatter does not count), and is long enough to keep. */
    fun droveOwnWay(trace: List<LatLng>, planned: List<LatLng>): Boolean {
        if (trace.size < 2 || planned.size < 2) return false
        var len = 0.0
        for (i in 1 until trace.size) len += dist(trace[i - 1], trace[i])
        return len >= MIN_DRIVE_M && viasAgainst(trace, planned).isNotEmpty()
    }

    /** True when every sample of [a] lies within [OFF_M] of [b]: the same way. */
    fun sameWay(a: List<LatLng>, b: List<LatLng>): Boolean {
        if (a.size < 2 || b.size < 2) return false
        val near = NearLine(b)
        return densify(a).all { near.holds(it.first) }
    }

    /** Whether a point lies within [OFF_M] of [line]. One sample's segment is nearly always the
     *  last one's or the next, so those are asked first; the rest go by the boxes of their pieces. */
    private class NearLine(private val line: List<LatLng>) {
        private val pieces = (line.size - 2) / PIECE + 1
        private val box = DoubleArray(pieces * 4).also { b ->
            for (k in 0 until pieces) {
                var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
                for (i in k * PIECE..minOf((k + 1) * PIECE, line.size - 1)) {
                    val p = line[i]
                    if (p.lat < s) s = p.lat; if (p.lat > n) n = p.lat
                    if (p.lng < w) w = p.lng; if (p.lng > e) e = p.lng
                }
                b[k * 4] = s; b[k * 4 + 1] = w; b[k * 4 + 2] = n; b[k * 4 + 3] = e
            }
        }
        private var last = 1

        fun holds(p: LatLng): Boolean {
            val kx = 111_320.0 * cos(Math.toRadians(p.lat))
            for (i in last until minOf(last + AHEAD, line.size)) if (within(p, i, kx)) { last = i; return true }
            val dLat = OFF_M / KY; val dLng = OFF_M / kx
            for (k in 0 until pieces) {
                if (p.lat < box[k * 4] - dLat || p.lng < box[k * 4 + 1] - dLng || p.lat > box[k * 4 + 2] + dLat || p.lng > box[k * 4 + 3] + dLng) continue
                for (i in k * PIECE + 1..minOf((k + 1) * PIECE, line.size - 1)) if (within(p, i, kx)) { last = i; return true }
            }
            return false
        }

        private fun within(p: LatLng, i: Int, kx: Double) = distToSegment2(p, line[i - 1], line[i], kx) <= OFF_M * OFF_M
    }
    private const val PIECE = 32
    private const val AHEAD = 12
    private const val KY = 110_540.0

    /** The line resampled every [STEP_M], each point with its distance along the line. */
    private fun densify(line: List<LatLng>): List<Pair<LatLng, Double>> {
        val out = mutableListOf(line[0] to 0.0)
        var along = 0.0
        for (i in 1 until line.size) {
            val a = line[i - 1]; val b = line[i]
            val d = dist(a, b)
            var t = STEP_M - (along % STEP_M)
            while (t < d) {
                val f = t / d
                out += LatLng(a.lat + (b.lat - a.lat) * f, a.lng + (b.lng - a.lng) * f) to along + t
                t += STEP_M
            }
            along += d
        }
        out += line.last() to along
        return out
    }

    /** The square of [p]'s distance from the segment [a] to [b], in a flat frame around it. */
    private fun distToSegment2(p: LatLng, a: LatLng, b: LatLng, kx: Double): Double {
        val ax = (a.lng - p.lng) * kx; val ay = (a.lat - p.lat) * KY
        val bx = (b.lng - p.lng) * kx; val by = (b.lat - p.lat) * KY
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
        val x = ax + dx * t; val y = ay + dy * t
        return x * x + y * y
    }

    private fun dist(a: LatLng, b: LatLng): Double {
        val kx = 111_320.0 * cos(Math.toRadians((a.lat + b.lat) / 2))
        val dx = (a.lng - b.lng) * kx
        val dy = (a.lat - b.lat) * 110_540.0
        return sqrt(dx * dx + dy * dy)
    }
}
