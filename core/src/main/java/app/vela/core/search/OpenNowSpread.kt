package app.vela.core.search

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Where to ask Google's open now answer again when the first answer is short (SPEC 5.6).
 *
 * Google answers "restaurants open now" with the open places among its best 60 or so for the
 * window, and those all sit near the window's middle however large the window is. Late at night
 * that is a handful of places within a few kilometers, while open places a little farther out in
 * the view are never in it. The same words asked with the window moved find them. The spots are a
 * grid around the point the search was made around, one cell apart, nearest first, inside the
 * view, so the places nearest the search are looked for first.
 */
object OpenNowSpread {
    /** A spot to ask at: the middle of a grid cell, and the window's height for that ask. */
    class Cell(val center: LatLng, val spanM: Double)

    /** The smallest cell: a grid finer than this asks the same places again. */
    const val MIN_CELL_M = 2_000.0

    /**
     * The cells to ask, nearest [near] first, at most [max]: a grid of cells about [cellM] on a
     * side (at most a third of the view's longer side, at least [MIN_CELL_M]) centered on [near],
     * keeping the cells whose middle is inside [view] (south, west, north, east) and leaving out
     * [near]'s own cell, which the first answer covered. Empty when no other cell is in the view.
     */
    fun cells(view: DoubleArray?, near: LatLng, cellM: Double, max: Int): List<Cell> {
        if (view == null || view.size < 4 || max <= 0) return emptyList()
        val (s, w, n, e) = listOf(view[0], view[1], view[2], view[3])
        if (n <= s || e <= w) return emptyList()
        val midLat = (s + n) / 2
        val heightM = LatLng(s, w).distanceTo(LatLng(n, w))
        val widthM = LatLng(midLat, w).distanceTo(LatLng(midLat, e))
        val cell = min(cellM, max(heightM, widthM) / 3).coerceAtLeast(MIN_CELL_M)
        val dLat = cell / M_PER_DEG_LAT
        val dLng = cell / (M_PER_DEG_LAT * cos(Math.toRadians(near.lat)).coerceAtLeast(0.01))
        // Enough rings to reach every corner of the view from near.
        val rings = floor(max(max(near.lat - s, n - near.lat) / dLat, max(near.lng - w, e - near.lng) / dLng)).toInt().coerceIn(0, 20)
        val out = ArrayList<LatLng>()
        for (i in -rings..rings) for (j in -rings..rings) {
            if (i == 0 && j == 0) continue
            val c = LatLng(near.lat + i * dLat, near.lng + j * dLng)
            if (c.lat in s..n && c.lng in w..e) out += c
        }
        return out.sortedBy { it.distanceTo(near) }.take(max).map { Cell(it, cell) }
    }

    /**
     * The area to spread over: [view] (south, west, north, east) joined with the window the search
     * was asked over, [spanM] tall around [near] with the view's shape. The camera framing the
     * results can leave a view much smaller than the area searched. Null with neither.
     */
    fun area(view: DoubleArray?, near: LatLng, spanM: Double?): DoubleArray? {
        val v = view?.takeIf { it.size >= 4 && it[2] > it[0] && it[3] > it[1] }
        if (spanM == null || spanM <= 0.0) return v
        val aspect = v?.let {
            val mid = (it[0] + it[2]) / 2
            LatLng(mid, it[1]).distanceTo(LatLng(mid, it[3])) / LatLng(it[0], it[1]).distanceTo(LatLng(it[2], it[1]))
        } ?: 0.5
        val dLat = spanM / 2 / M_PER_DEG_LAT
        val dLng = spanM * aspect / 2 / (M_PER_DEG_LAT * cos(Math.toRadians(near.lat)).coerceAtLeast(0.01))
        val w = doubleArrayOf(near.lat - dLat, near.lng - dLng, near.lat + dLat, near.lng + dLng)
        return if (v == null) w else doubleArrayOf(min(v[0], w[0]), min(v[1], w[1]), max(v[2], w[2]), max(v[3], w[3]))
    }

    private const val M_PER_DEG_LAT = 111_320.0
}
