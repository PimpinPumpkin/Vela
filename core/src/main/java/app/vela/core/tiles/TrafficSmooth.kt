package app.vela.core.tiles

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.PI

/**
 * Smoothing of the per-sample traffic classes along one road, so a road reads as a few long runs instead of a speckled line.
 * Pure JVM. Classes are [TrafficSampler]'s 0 (none) to 4 (dark red); samples are [stepM] meters apart.
 */
object TrafficSmooth {
    /** Shortest run that holds at zoom 12 and below, and from zoom 14 up; scaled linearly in between. */
    const val MIN_RUN_LOW_M = 120.0
    const val MIN_RUN_HIGH_M = 60.0

    fun minRunMeters(zoom: Double): Double = when {
        zoom <= 12.0 -> MIN_RUN_LOW_M
        zoom >= 14.0 -> MIN_RUN_HIGH_M
        else -> MIN_RUN_LOW_M + (MIN_RUN_HIGH_M - MIN_RUN_LOW_M) * (zoom - 12.0) / 2.0
    }

    /** Meters one world pixel covers at tile zoom [zw] (256 px tiles) at latitude [latDeg]. */
    fun metersPerPixel(zw: Int, latDeg: Double): Double = 2 * PI * 6378137.0 * cos(Math.toRadians(latDeg)) / (256.0 * (1L shl zw))

    private class Run(var cls: Int, var len: Int)

    /**
     * Runs of [sev] after the rules, as a new array of the same size:
     * 1. a run shorter than its holding length is absorbed by a neighbor: when it was worse than both neighbors it takes the worse of
     *    the two, otherwise the longer neighbor's class (a neighbor of class none is never a target while a real one exists);
     * 2. an isolated worse sample between two equal better runs is the same case with length 1;
     * 3. a "none" gap shorter than the minimum between two colored runs takes the surrounding class (the longer neighbor's when they differ);
     * 4. hysteresis: the holding length is [minM] when the run differs by one class from a neighbor, half of it when both neighbors are
     *    two or more classes away (green to red); with [fullHold] it is [minM] in both cases, because a short dark red or red dash in
     *    a green road is a junction or an edge pixel of the raster far more often than a jam.
     * A road whose samples all fit one short run is left alone, and a run at either end of the road has one neighbor.
     */
    fun smooth(sev: IntArray, stepM: Double, minM: Double, fullHold: Boolean = false): IntArray {
        if (sev.size < 2 || stepM <= 0.0 || minM <= 0.0) return sev
        val minN = max(1, ceil(minM / stepM).toInt())
        val runs = ArrayList<Run>()
        for (c in sev) { val l = runs.lastOrNull(); if (l != null && l.cls == c) l.len++ else runs += Run(c, 1) }
        while (runs.size > 1) {
            var pick = -1
            for (i in runs.indices) {
                val r = runs[i]
                if (r.len >= need(runs, i, minN, fullHold)) continue
                if (r.cls == TrafficSampler.NONE && (i == 0 || i == runs.size - 1)) continue // road ends without data stay without data
                if (pick < 0 || r.len < runs[pick].len) pick = i
            }
            if (pick < 0) break
            val r = runs[pick]
            val prev = runs.getOrNull(pick - 1); val next = runs.getOrNull(pick + 1)
            r.cls = target(r, prev, next)
            var i = 0
            while (i < runs.size - 1) { if (runs[i].cls == runs[i + 1].cls) { runs[i].len += runs[i + 1].len; runs.removeAt(i + 1) } else i++ }
        }
        val out = IntArray(sev.size)
        var p = 0
        for (r in runs) { for (k in 0 until r.len) out[p++] = r.cls }
        return out
    }

    /** Holding length of run [i] in samples. */
    private fun need(runs: List<Run>, i: Int, minN: Int, full: Boolean): Int {
        val r = runs[i]
        val a = runs.getOrNull(i - 1); val b = runs.getOrNull(i + 1)
        if (r.cls == TrafficSampler.NONE || a?.cls == TrafficSampler.NONE || b?.cls == TrafficSampler.NONE) return minN
        val d = minOf(a?.let { Math.abs(it.cls - r.cls) } ?: 99, b?.let { Math.abs(it.cls - r.cls) } ?: 99)
        return if (d >= 2 && !full) max(1, minN / 2) else minN
    }

    private fun target(r: Run, prev: Run?, next: Run?): Int {
        if (prev == null) return next!!.cls
        if (next == null) return prev.cls
        if (r.cls == TrafficSampler.NONE) return if (prev.len >= next.len) prev.cls else next.cls // bridge: the longer side's class
        if (prev.cls == TrafficSampler.NONE && next.cls != TrafficSampler.NONE) return next.cls
        if (next.cls == TrafficSampler.NONE && prev.cls != TrafficSampler.NONE) return prev.cls
        if (prev.cls == TrafficSampler.NONE) return TrafficSampler.NONE // a fragment between two gaps
        if (r.cls > prev.cls && r.cls > next.cls) return maxOf(prev.cls, next.cls)
        return if (prev.len >= next.len) prev.cls else next.cls
    }
}
