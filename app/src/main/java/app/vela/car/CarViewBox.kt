package app.vela.car

import app.vela.core.model.LatLng

/**
 * The ground a car map snapshot can show, as a latitude and longitude box with a margin, so the
 * frame projects only the route and the corridor glyphs that can land on it. Each projection is a
 * call into MapLibre, and a long route has thousands of points: projected whole on every
 * snapshot, the route and all its lights and signs cost the car screen its frame rate.
 */
internal class CarViewBox(val south: Double, val west: Double, val north: Double, val east: Double) {
    fun contains(p: LatLng): Boolean = p.lat in south..north && p.lng in west..east

    /** This box grown by half its size on every side: the area the car map reads the plate
     *  cameras in view for, so a moving view keeps them for a while. */
    fun padded(): CarViewBox {
        val dLat = (north - south) * 0.5; val dLng = (east - west) * 0.5
        return CarViewBox(south - dLat, west - dLng, north + dLat, east + dLng)
    }

    /** Whether cameras read for this box still serve [view]: the view lies inside it, with its
     *  center in the middle half (a quarter of the size in from every side), as the phone's map
     *  decides for its no-route plate cameras. */
    fun serves(view: CarViewBox): Boolean {
        val inLat = (north - south) * 0.25; val inLng = (east - west) * 0.25
        val cLat = (view.south + view.north) / 2; val cLng = (view.west + view.east) / 2
        return cLat in (south + inLat)..(north - inLat) && cLng in (west + inLng)..(east - inLng) &&
            view.south >= south && view.north <= north && view.west >= west && view.east <= east
    }

    /** The segment from [a] to [b] may cross the box (its own box overlaps it). */
    fun touches(a: LatLng, b: LatLng): Boolean =
        maxOf(a.lat, b.lat) >= south && minOf(a.lat, b.lat) <= north &&
            maxOf(a.lng, b.lng) >= west && minOf(a.lng, b.lng) <= east

    /**
     * Which points of [poly] over [range] to draw, the ends given as [first] and [last]: a point
     * whose segment before or after it touches the box. A segment between two points that are
     * both kept is drawn even when it misses the box, which only draws a little off screen.
     */
    fun keep(poly: List<LatLng>, range: IntRange, first: LatLng, last: LatLng): BooleanArray {
        val out = BooleanArray(range.last - range.first + 1)
        fun at(i: Int) = when (i) {
            range.first -> first
            range.last -> last
            else -> poly[i]
        }
        if (range.first == range.last) { out[0] = contains(first); return out }
        for (i in range.first until range.last) {
            if (touches(at(i), at(i + 1))) {
                out[i - range.first] = true
                out[i + 1 - range.first] = true
            }
        }
        return out
    }

    companion object {
        /** The box around the ground at the snapshot's corners, grown by [MARGIN] of its size on
         *  every side for line widths and glyphs. Null (draw everything) when a corner has no
         *  ground under it or the box crosses the antimeridian. */
        fun around(corners: List<LatLng?>): CarViewBox? {
            if (corners.isEmpty() || corners.any { it == null || it.lat.isNaN() || it.lng.isNaN() }) return null
            val pts = corners.filterNotNull()
            val s = pts.minOf { it.lat }; val n = pts.maxOf { it.lat }
            val w = pts.minOf { it.lng }; val e = pts.maxOf { it.lng }
            if (e - w > 180.0) return null
            val dLat = (n - s) * MARGIN; val dLng = (e - w) * MARGIN
            return CarViewBox(s - dLat, w - dLng, n + dLat, e + dLng)
        }

        const val MARGIN = 0.25
    }
}
