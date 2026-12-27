package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Camera boxes for an opened area that never send the camera to the world view (SPEC 6.4, The open place).
 *
 * [continuous]: the box of a country across longitude 180 (Fiji 176.8 to -177.9, New Zealand, Kiribati) can have west > east;
 * MapLibre's `LatLngBounds.Builder` takes a plain min/max of the corners, so the box became the other 350 degrees and the camera
 * centered on the Atlantic. A box with east < west gets east + 360 first; [wrapLng] brings a center back into -180..180 (a
 * flight to longitude 191 is wrapped by MapLibre mid-air and read as another writer, which ends the flight zoomed out).
 *
 * [countryOf]: a country outline holds far parts (French Guiana and Reunion for France, Svalbard and Jan Mayen for Norway, the
 * Galapagos for Ecuador): framed whole, France fitted at zoom 1.96 centered off West Africa. The camera frames the MAIN BODY: the
 * largest part (by real area) and every part within reach of it, chained through parts of at least [LINK_SHARE] of its area; the
 * reach of a part is a [REACH_FRACTION] of its own diagonal, at least [FLOOR_KM]. The body is used only when it holds
 * [BODY_SHARE] of the land and the place's own point; otherwise (Malaysia, Kiribati) [FootprintBounds.of] decides as before.
 * The whole outline is still drawn.
 */
object AreaFitBounds {
    internal const val FLOOR_KM = 300.0
    internal const val REACH_FRACTION = 0.15
    internal const val LINK_SHARE = 0.01
    internal const val BODY_SHARE = 0.75
    private const val KM_PER_DEG = 111.32
    private const val SAMPLE = 96

    fun continuous(b: LatLngBounds): LatLngBounds = if (b.east < b.west) b.copy(east = b.east + 360.0) else b

    fun wrapLng(lng: Double): Double = ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** [b] made continuous and moved by whole turns into the longitudes of [ref] (so two boxes across 180 compare). */
    fun inFrameOf(b: LatLngBounds, ref: LatLngBounds): LatLngBounds {
        val c = continuous(b); val r = continuous(ref)
        val mid = (c.west + c.east) / 2.0
        val d = shift(mid, (r.west + r.east) / 2.0) - mid
        return c.copy(west = c.west + d, east = c.east + d)
    }

    private fun shift(lng: Double, ref: Double): Double {
        var v = lng
        while (v - ref > 180.0) v -= 360.0
        while (v - ref < -180.0) v += 360.0
        return v
    }

    private class Part(val ring: List<LatLng>, val s: Double, val w: Double, val n: Double, val e: Double, val km2: Double) {
        val diagKm get() = hypot((n - s) * KM_PER_DEG, (e - w) * KM_PER_DEG * cos(Math.toRadians((n + s) / 2.0)))
        fun moved(d: Double) = Part(ring.map { LatLng(it.lat, it.lng + d) }, s, w + d, n, e + d, km2)
    }

    private fun part(r: List<LatLng>): Part {
        var prev = r.first().lng
        val u = r.map { p -> prev = shift(p.lng, prev); LatLng(p.lat, prev) }
        val w = u.minOf { it.lng }; val e = u.maxOf { it.lng }
        // Shoelace on the sinusoidal (equal-area) projection around the ring's middle longitude: km2, not Mercator-inflated.
        val mid = (w + e) / 2.0
        var a = 0.0
        for (i in u.indices) {
            val p = u[i]; val q = u[(i + 1) % u.size]
            a += (p.lng - mid) * cos(Math.toRadians(p.lat)) * q.lat - (q.lng - mid) * cos(Math.toRadians(q.lat)) * p.lat
        }
        return Part(u, u.minOf { it.lat }, w, u.maxOf { it.lat }, e, abs(a / 2.0) * KM_PER_DEG * KM_PER_DEG)
    }

    /** A lower bound of the distance between two parts, from their boxes (km at the widest latitude of the two). */
    private fun boxGapKm(a: Part, b: Part): Double {
        val lat = minOf(89.0, maxOf(abs(a.s), abs(a.n), abs(b.s), abs(b.n)))
        val dy = maxOf(0.0, b.s - a.n, a.s - b.n) * KM_PER_DEG
        val dx = maxOf(0.0, b.w - a.e, a.w - b.e) * KM_PER_DEG * cos(Math.toRadians(lat))
        return hypot(dx, dy)
    }

    private fun sample(r: List<LatLng>): List<LatLng> = if (r.size <= SAMPLE) r else List(SAMPLE) { r[it * r.size / SAMPLE] }

    /** The nearest pair of (sampled) vertices of two parts, km. */
    private fun nearestKm(a: Part, b: Part): Double {
        var best = Double.MAX_VALUE
        val sb = sample(b.ring)
        for (p in sample(a.ring)) for (q in sb) {
            val dy = (p.lat - q.lat) * KM_PER_DEG
            val dx = (p.lng - q.lng) * KM_PER_DEG * cos(Math.toRadians((p.lat + q.lat) / 2.0))
            val d = dx * dx + dy * dy
            if (d < best) best = d
        }
        return sqrt(best)
    }

    /**
     * Whether [outline] is to be framed instead of [box], the reply's: a country's or a region's box can be much wider than its
     * land (Taiwan's reaches islands 400 km off). So the outline lies inside the box, within 5 percent, and covers under half of it.
     */
    fun tighter(outline: LatLngBounds, box: LatLngBounds): Boolean {
        val b = continuous(box)
        val o = inFrameOf(outline, b)
        val h = b.north - b.south
        val w = b.east - b.west
        if (h <= 0.0 || w <= 0.0) return false
        val inside = o.south >= b.south - 0.05 * h && o.north <= b.north + 0.05 * h && o.west >= b.west - 0.05 * w && o.east <= b.east + 0.05 * w
        return inside && (o.north - o.south) * (o.east - o.west) < 0.5 * h * w
    }

    /** The camera box of a country outline [rings] opened at [pin]: its main body (see the class note), else [FootprintBounds.of]. */
    fun countryOf(rings: List<List<LatLng>>, pin: LatLng?): LatLngBounds? = mainBodyOf(rings, pin, FLOOR_KM)

    /** A city's or region's reach floor, km. Tokyo's mainland (about 100 km across) has the Izu islands 80 km and more
     *  offshore; the country floor of 300 km kept them in the body and framed the city at zoom 6.0, a small shape mid-sea. */
    internal const val AREA_FLOOR_KM = 10.0

    /** The camera box of a city or region outline: the same main body as [countryOf] with the reach scaled to the place
     *  itself ([REACH_FRACTION] of its diagonal, at least [AREA_FLOOR_KM]), so far islands are drawn but do not set the zoom. */
    fun areaOf(rings: List<List<LatLng>>, pin: LatLng?): LatLngBounds? = mainBodyOf(rings, pin, AREA_FLOOR_KM)

    private fun mainBodyOf(rings: List<List<LatLng>>, pin: LatLng?, floorKm: Double): LatLngBounds? {
        val live = rings.filter { it.size >= 3 }
        if (live.size < 2) return FootprintBounds.of(rings)
        val own = live.map { part(it) }
        val mi = own.indices.maxBy { own[it].km2 }
        val ref = (own[mi].w + own[mi].e) / 2.0
        val parts = own.map { p -> val m = (p.w + p.e) / 2.0; p.moved(shift(m, ref) - m) }
        val body = hashSetOf(mi)
        val frontier = ArrayDeque(listOf(mi))
        while (frontier.isNotEmpty()) {
            val m = parts[frontier.removeFirst()]
            val reach = max(floorKm, REACH_FRACTION * m.diagKm)
            for (i in parts.indices) {
                if (i in body || boxGapKm(parts[i], m) > reach || nearestKm(parts[i], m) > reach) continue
                body += i
                if (parts[i].km2 >= LINK_SHARE * parts[mi].km2) frontier += i
            }
        }
        if (body.size == parts.size || body.sumOf { parts[it].km2 } < BODY_SHARE * parts.sumOf { it.km2 }) return FootprintBounds.of(rings)
        val kept = body.map { parts[it] }
        var w = kept.minOf { it.w }; var e = kept.maxOf { it.e }
        val s = kept.minOf { it.s }; val n = kept.maxOf { it.n }
        if (pin != null) {
            val x = shift(pin.lng, (w + e) / 2.0)
            if (pin.lat !in s..n || x !in w..e) return FootprintBounds.of(rings)
        }
        if (w < -180.0) { w += 360.0; e += 360.0 }
        if (w > 180.0) { w -= 360.0; e -= 360.0 }
        return LatLngBounds(s, w, n, e)
    }
}
