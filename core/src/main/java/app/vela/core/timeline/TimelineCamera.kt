package app.vela.core.timeline

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Where a Timeline map's camera goes for a tapped visit, trip or city (no map types, so it is unit tested).
 * One spot (or points a few steps apart) goes to a close street view, the way Google's Timeline zooms to a
 * visit; several spread-out points fit all of them.
 */
object TimelineCamera {
    /** Vela zoom of Google's z17 place view (the browse map's place zoom 15.97 plus 0.35). */
    const val VISIT_ZOOM = 16.3

    /** Points closer together than this count as one spot. */
    const val SAME_SPOT_M = 60.0

    sealed interface Target {
        /** Center on [at] at [zoom]. */
        data class Point(val at: LatLng, val zoom: Double) : Target

        /** Fit the box with padding. */
        data class Fit(val south: Double, val west: Double, val north: Double, val east: Double) : Target
    }

    /** The target for [points]; null when there are none (a point that is not a real coordinate is ignored). */
    fun targetFor(points: List<LatLng>): Target? {
        val ok = points.filter { it.lat.isFinite() && it.lng.isFinite() && abs(it.lat) <= 90.0 && abs(it.lng) <= 180.0 }
        if (ok.isEmpty()) return null
        val south = ok.minOf { it.lat }
        val north = ok.maxOf { it.lat }
        // The box leaves out the widest empty stretch of longitude (across the 180 degree line or not), so a trip stays the short way round.
        val sorted = ok.map { it.lng }.sorted()
        var cut = 0
        var widest = sorted.first() + 360.0 - sorted.last()
        for (i in 1 until sorted.size) if (sorted[i] - sorted[i - 1] > widest) { widest = sorted[i] - sorted[i - 1]; cut = i }
        val west = sorted[cut]
        val east = if (cut == 0) sorted.last() else sorted[cut - 1] + 360.0
        val heightM = (north - south) * M_PER_DEG
        val widthM = (east - west) * M_PER_DEG * cos(Math.toRadians((south + north) / 2.0))
        if (heightM < SAME_SPOT_M && widthM < SAME_SPOT_M) {
            val mid = (west + east) / 2.0
            return Target.Point(LatLng((south + north) / 2.0, if (mid > 180.0) mid - 360.0 else mid), VISIT_ZOOM)
        }
        return Target.Fit(south, west, north, east)
    }

    /** Cheap hash of rounded coordinates: same geometry gives the same key, one moved point changes it. */
    fun geometryKey(points: List<LatLng>): Int {
        var h = points.size
        for (p in points) {
            h = 31 * h + (p.lat * 10_000.0).roundToInt()
            h = 31 * h + (p.lng * 10_000.0).roundToInt()
        }
        return h
    }

    private const val M_PER_DEG = 111_320.0
}
