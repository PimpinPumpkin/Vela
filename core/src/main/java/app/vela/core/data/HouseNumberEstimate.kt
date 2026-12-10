package app.vela.core.data

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The house number at a point between two mapped houses of one street, for a dropped pin with no
 * mapped house within [OfflineAddressStore.REV_ADDR_M] ([OfflineAddressStore.reverseHit]).
 *
 * Per street name, from the houses and centerline points within [REACH_M]: the street's line is
 * fitted through both; the point and each house are placed along it and to one side of the
 * centerline. The nearest numbered houses before and after the point along the street are
 * blended by distance and the result rounded to a number strictly between theirs. When a side of
 * the street shows one parity, the point's side keeps it: odd or even neighbors on that side
 * when it has both, and the rounding takes its parity either way.
 *
 * No estimate: no centerline of that name nearby, a street that bends more than [STRAIGHT_M],
 * a point over [OFF_STREET_M] from the centerline or nearer another street, a missing neighbor
 * on either side, neighbors over [MAX_GAP_M] apart, another street meeting this one between them,
 * numbers that run the other way past either neighbor, or no number left between the two.
 */
internal object HouseNumberEstimate {
    /** Houses and centerline points this far from the point are read. */
    const val REACH_M = 250.0
    /** The two neighbors at most this far apart along the street, as for forward interpolation. */
    const val MAX_GAP_M = 300.0
    /** The point at most this far from the street's centerline. */
    const val OFF_STREET_M = 50.0
    /** A house farther than this from the centerline is not on this stretch of the street. */
    const val HOUSE_OFF_M = 80.0
    /** Every centerline point within this of the fitted line, or the street bends here. */
    const val STRAIGHT_M = 25.0
    /** Centerline points spanning at least this give the street's direction by themselves. */
    const val LINE_SPAN_M = 60.0
    /** Another street's point this near the line meets the street there. */
    const val CROSS_NEAR_M = 20.0
    /** Two points of one street at most this far apart are read as one stretch of it. */
    const val CHORD_M = 250.0
    /** A side shows a parity when at least this share of its houses, two or more, have it. */
    const val PARITY_SHARE = 0.8

    private const val M_PER_DEG = 6_371_000.0 * Math.PI / 180.0

    /** A plain house number ("1451", "1451A", "1451 B"); anything else is left out of the blend. */
    private val PLAIN = Regex("""^(\d{1,6}) ?[A-Za-z]?$""")

    fun number(hn: String?): Int? = hn?.trim()?.let { PLAIN.matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull()

    private class Pt(val x: Double, val y: Double)

    /** A numbered house in a street's frame: [a] along the line, [o] from the centerline. */
    private class House(val n: Int, val a: Double, val o: Double, val city: String?)

    /** The estimate at [loc] from the reverse scan's rows, on the street the point is nearest. */
    fun at(loc: LatLng, houses: List<OfflineAddressStore.AddrRow>, streets: List<OfflineAddressStore.StreetPt>): OfflineAddressStore.ReverseHit? {
        val kx = M_PER_DEG * cos(Math.toRadians(loc.lat))
        fun pt(lat: Double, lng: Double) = Pt((lng - loc.lng) * kx, (lat - loc.lat) * M_PER_DEG)
        val lines = streets
            .map { OfflineAddressStore.normalizeStreet(it.street) to pt(it.lat, it.lng) }
            .filter { (_, p) -> hypot(p.x, p.y) <= REACH_M }
            .groupBy({ it.first }, { it.second })
        val named = houses
            .filter { !it.street.isNullOrBlank() && number(it.hn) != null }
            .groupBy { OfflineAddressStore.normalizeStreet(it.street!!) }
        var best: Pair<Double, OfflineAddressStore.ReverseHit>? = null
        for ((key, rows) in named) {
            val hit = onStreet(key, rows, lines, ::pt) ?: continue
            if (best == null || hit.first < best.first) best = hit
        }
        return best?.second
    }

    /** The estimate on the street [key], with the point's distance from its centerline. */
    private fun onStreet(
        key: String,
        rows: List<OfflineAddressStore.AddrRow>,
        lines: Map<String, List<Pt>>,
        pt: (Double, Double) -> Pt,
    ): Pair<Double, OfflineAddressStore.ReverseHit>? {
        val line = lines[key]?.takeIf { it.size >= 2 } ?: return null
        val placed = rows.map { it to pt(it.lat, it.lng) }.filter { (_, p) -> hypot(p.x, p.y) <= REACH_M }
        // The street's direction: the main axis of its centerline points, with its houses too when
        // the points span less than LINE_SPAN_M (two ends of a short way side by side).
        val span = line.maxOf { p -> line.maxOf { q -> hypot(q.x - p.x, q.y - p.y) } }
        val all = if (span >= LINE_SPAN_M) line else line + placed.map { it.second }
        val mx = all.sumOf { it.x } / all.size
        val my = all.sumOf { it.y } / all.size
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        for (p in all) { val dx = p.x - mx; val dy = p.y - my; sxx += dx * dx; syy += dy * dy; sxy += dx * dy }
        val theta = 0.5 * atan2(2 * sxy, sxx - syy)
        val ux = cos(theta); val uy = sin(theta)
        fun along(p: Pt) = (p.x - mx) * ux + (p.y - my) * uy
        fun across(p: Pt) = -(p.x - mx) * uy + (p.y - my) * ux
        val center = line.sumOf { across(it) } / line.size
        if (line.any { abs(across(it) - center) > STRAIGHT_M }) return null
        val origin = Pt(0.0, 0.0)
        val pA = along(origin)
        val pO = across(origin) - center
        if (abs(pO) > OFF_STREET_M) return null
        if (otherStreetWithin(key, lines, abs(pO))) return null

        val homes = placed.mapNotNull { (r, p) ->
            val o = across(p) - center
            if (abs(o) > HOUSE_OFF_M) null else House(number(r.hn)!!, along(p), o, r.city)
        }
        val side = if (pO >= 0) 1 else -1
        fun sideOf(h: House) = if (h.o >= 0) 1 else -1
        val mine = homes.filter { sideOf(it) == side }
        fun parityOf(s: Int): Int? {
            val hs = homes.filter { sideOf(it) == s }
            if (hs.size < 2) return null
            val odd = hs.count { it.n % 2 == 1 }
            return when {
                odd >= PARITY_SHARE * hs.size -> 1
                hs.size - odd >= PARITY_SHARE * hs.size -> 0
                else -> null
            }
        }
        // The point's side: its own parity, else the other parity of the far side when this side
        // has at most one house and that one does not contradict it.
        val parity = parityOf(side) ?: if (mine.size >= 2) null else parityOf(-side)?.let { q -> (1 - q).takeIf { mine.none { it.n % 2 == q } } }

        fun brackets(pool: List<House>) = pool.any { it.a < pA } && pool.any { it.a > pA }
        val pool = parity?.let { p -> mine.filter { it.n % 2 == p } }?.takeIf(::brackets) ?: homes
        val before = pool.filter { it.a < pA }.sortedByDescending { it.a }
        val after = pool.filter { it.a > pA }.sortedBy { it.a }
        val b = before.firstOrNull() ?: return null
        val f = after.firstOrNull() ?: return null
        if (f.a - b.a > MAX_GAP_M || b.n == f.n) return null
        fun crossed(from: Double, to: Double) = crossedBetween(key, lines, from, to, ::along, ::across, center)
        if (crossed(b.a, f.a)) return null
        // The numbers keep running the same way past each neighbor, on the same block (same
        // parity, so across the street does not count): a restart or a stray number is no
        // stretch to blend.
        val up = f.n > b.n
        before.firstOrNull { it !== b && it.n % 2 == b.n % 2 && it.n != b.n }
            ?.let { if (!crossed(it.a, b.a) && (b.n > it.n) != up) return null }
        after.firstOrNull { it !== f && it.n % 2 == f.n % 2 && it.n != f.n }
            ?.let { if (!crossed(f.a, it.a) && (it.n > f.n) != up) return null }

        val t = (pA - b.a) / (f.a - b.a)
        val n = round(b.n + t * (f.n - b.n), parity, min(b.n, f.n) + 1, max(b.n, f.n) - 1) ?: return null
        val street = rows.first().street!!
        val line1 = "$n $street"
        val city = b.city?.takeIf { it == f.city }
        val label = listOfNotNull(line1, city).joinToString(", ")
        return abs(pO) to OfflineAddressStore.ReverseHit(line1, label, house = false, at = null, estimate = true)
    }

    /** The whole number nearest [est] in [lo]..[hi], of [parity] (1 odd, 0 even) when given. */
    internal fun round(est: Double, parity: Int?, lo: Int, hi: Int): Int? {
        if (lo > hi) return null
        if (parity == null) return Math.round(est).toInt().coerceIn(lo, hi)
        var k = (Math.floor((est - parity) / 2.0 + 0.5) * 2 + parity).toInt()
        if (k < lo) k += 2
        if (k > hi) k -= 2
        return k.takeIf { it in lo..hi }
    }

    /** Whether a street other than [key] passes within [d] of the point (origin). */
    private fun otherStreetWithin(key: String, lines: Map<String, List<Pt>>, d: Double): Boolean {
        for ((k, pts) in lines) {
            if (k == key) continue
            for (i in pts.indices) {
                if (hypot(pts[i].x, pts[i].y) < d) return true
                for (j in i + 1 until pts.size) {
                    val p = pts[i]; val q = pts[j]
                    if (hypot(q.x - p.x, q.y - p.y) <= CHORD_M && segmentDistance(p, q) < d) return true
                }
            }
        }
        return false
    }

    /** Whether another street meets this one strictly between along-positions [from] and [to]. */
    private fun crossedBetween(
        key: String,
        lines: Map<String, List<Pt>>,
        from: Double,
        to: Double,
        along: (Pt) -> Double,
        across: (Pt) -> Double,
        center: Double,
    ): Boolean {
        for ((k, pts) in lines) {
            if (k == key) continue
            val a = pts.map(along)
            val o = pts.map { across(it) - center }
            for (i in pts.indices) {
                if (abs(o[i]) <= CROSS_NEAR_M && a[i] > from && a[i] < to) return true
                for (j in i + 1 until pts.size) {
                    if (o[i] * o[j] >= 0) continue
                    if (hypot(pts[j].x - pts[i].x, pts[j].y - pts[i].y) > CHORD_M) continue
                    val at = a[i] + (a[j] - a[i]) * o[i] / (o[i] - o[j])
                    if (at > from && at < to) return true
                }
            }
        }
        return false
    }

    /** Distance from the origin to the segment [p]..[q]. */
    private fun segmentDistance(p: Pt, q: Pt): Double {
        val dx = q.x - p.x; val dy = q.y - p.y
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else ((-p.x) * dx + (-p.y) * dy) / len2
        val c = t.coerceIn(0.0, 1.0)
        return hypot(p.x + c * dx, p.y + c * dy)
    }
}
