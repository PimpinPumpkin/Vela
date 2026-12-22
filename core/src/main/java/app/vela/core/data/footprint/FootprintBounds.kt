package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds

/**
 * The camera box of an outline, antimeridian-safe. A country that straddles longitude 180 (Fiji, Kiribati, Russia's
 * Chukotka, the Aleutians) has vertices at both +179 and -179: a plain min/max spans the whole globe and its center
 * lands near longitude 0 (the Atlantic). Longitudes are first shifted by whole turns to sit within 180 degrees of the
 * largest ring's center, so the box is continuous (east may pass 180). A small ring far from the main body
 * (Chatham Islands off New Zealand, the Aleutians off the United States) is left out of the box; the outline itself still draws it.
 */
object FootprintBounds {
    /** A ring is a far outlier when it holds under this share of the total ring box area and sits farther from the main body than half its size. */
    internal const val OUTLIER_SHARE = 0.02

    private class Ring(val s: Double, val w: Double, val n: Double, val e: Double) {
        val area get() = (n - s).coerceAtLeast(1e-6) * (e - w).coerceAtLeast(1e-6)
    }

    private fun shift(lng: Double, ref: Double): Double {
        var v = lng
        while (v - ref > 180.0) v -= 360.0
        while (v - ref < -180.0) v += 360.0
        return v
    }

    fun of(rings: List<List<LatLng>>): LatLngBounds? {
        val live = rings.filter { it.isNotEmpty() }
        if (live.isEmpty()) return null
        // Ring boxes in their own unwrapped longitudes (a ring that itself crosses the line is unwrapped vertex by vertex).
        val own = live.map { r ->
            var prev = r.first().lng
            val lngs = r.map { p -> prev = shift(p.lng, prev); prev }
            Ring(r.minOf { it.lat }, lngs.min(), r.maxOf { it.lat }, lngs.max())
        }
        val main = own.maxBy { it.area }
        val ref = (main.w + main.e) / 2.0
        val placed = own.map { r ->
            val d = shift((r.w + r.e) / 2.0, ref) - (r.w + r.e) / 2.0
            Ring(r.s, r.w + d, r.n, r.e + d)
        }
        val total = placed.sumOf { it.area }
        val reach = maxOf(main.n - main.s, main.e - main.w) * 0.5
        val kept = placed.filter { r ->
            val gapLng = maxOf(0.0, r.w - main.e, main.w - r.e)
            val gapLat = maxOf(0.0, r.s - main.n, main.s - r.n)
            val outlier = r.area / total < OUTLIER_SHARE && maxOf(gapLng, gapLat) > reach
            !outlier
        }
        var w = kept.minOf { it.w }; var e = kept.maxOf { it.e }
        // Keep the box's own west inside [-180, 180]; only east may pass 180.
        if (w < -180.0) { w += 360.0; e += 360.0 }
        if (w > 180.0) { w -= 360.0; e -= 360.0 }
        return LatLngBounds(kept.minOf { it.s }, w, kept.maxOf { it.n }, e)
    }
}
