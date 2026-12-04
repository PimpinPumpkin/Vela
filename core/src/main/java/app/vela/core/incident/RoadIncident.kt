package app.vela.core.incident

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo

/** What a road incident is, in Google's own icon families: the construction worker sign, the red no-entry
 *  sign (closed road), the lane-closure sign, a crash and a hazard triangle. */
enum class IncidentKind(val key: String, val label: String, val rank: Int) {
    CLOSURE("closed", "Road closed", 0),
    LANE_CLOSURE("lane", "Lane closure", 1),
    ACCIDENT("crash", "Crash", 2),
    WEATHER("weather", "Weather hazard", 3),
    CONSTRUCTION("work", "Construction", 4),
    HAZARD("hazard", "Hazard", 5),
}

/** One live road incident. [line] is the affected stretch when the source gives one (the icon sits at
 *  [lat], [lng]); [endMs] is the planned end when known; [source] is the feed id shown as attribution. */
data class RoadIncident(
    val id: String,
    val kind: IncidentKind,
    val lat: Double,
    val lng: Double,
    val title: String,
    val detail: String = "",
    val source: String,
    val line: List<LatLng> = emptyList(),
    val endMs: Long? = null,
    /** Where the full text lives when the feed only lists points (Castle Rock 511 sites). */
    val textUrl: String? = null,
) {
    val point: LatLng get() = LatLng(lat, lng)
}

object IncidentMath {
    /** [lng] brought into -180..180 (values already inside are returned untouched). */
    fun wrapLng(lng: Double): Double = if (lng >= -180.0 && lng <= 180.0) lng else ((lng + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

    /** A longitude difference the short way round, so two points either side of the antimeridian are close. */
    private fun dLng(d: Double): Double = wrapLng(d)

    /** Distance in meters from [p] to the polyline [line] (local flat projection, good to a few meters at city scale). */
    fun distToLineM(p: LatLng, line: List<LatLng>): Double {
        if (line.isEmpty()) return Double.MAX_VALUE
        if (line.size == 1) return p.distanceTo(line[0])
        val k = Math.cos(Math.toRadians(p.lat)) * 111320.0
        val m = 110540.0
        var best = Double.MAX_VALUE
        for (i in 0 until line.size - 1) {
            val ax = dLng(line[i].lng - p.lng) * k; val ay = (line[i].lat - p.lat) * m
            val bx = dLng(line[i + 1].lng - p.lng) * k; val by = (line[i + 1].lat - p.lat) * m
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-9) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val d = Math.hypot(ax + t * dx, ay + t * dy)
            if (d < best) best = d
        }
        return best
    }

    /** The incidents lying on [route] (within [maxM] of its line, or whose own stretch does), worst kind first,
     *  at most [limit]. A closure on a parallel street 300 m away is not on the route. */
    fun onRoute(all: List<RoadIncident>, route: List<LatLng>, maxM: Double = 40.0, limit: Int = 12): List<RoadIncident> {
        if (route.size < 2 || all.isEmpty()) return emptyList()
        var s = 90.0; var w = 1e9; var n = -90.0; var e = -1e9
        // The route in one continuous longitude frame (a route over the antimeridian runs on past 180), and each
        // stretch brought into the same frame, so the box test below does not span the globe at the seam.
        var prev = route[0].lng
        val rl = DoubleArray(route.size) { i -> if (i > 0) prev += dLng(route[i].lng - prev); prev }
        for (i in route.indices) { s = minOf(s, route[i].lat); n = maxOf(n, route[i].lat); w = minOf(w, rl[i]); e = maxOf(e, rl[i]) }
        val midLng = (w + e) / 2
        // A weather report is pinned to the street, not to a carriageway, so a wide road still matches it.
        val weatherPadM = maxOf(maxM, 75.0)
        val padLat = (weatherPadM + 20.0) / 110540.0
        val padLng = (weatherPadM + 20.0) / (111320.0 * Math.cos(Math.toRadians((s + n) / 2)).coerceAtLeast(0.05))
        val sampled = thin(route, 80)
        return all.mapNotNull { inc ->
            val pts = if (inc.line.size >= 2) inc.line else listOf(inc.point)
            var is_ = 90.0; var iw = 180.0; var in_ = -90.0; var ie = -180.0
            for (p in pts) { val pl = midLng + dLng(p.lng - midLng); is_ = minOf(is_, p.lat); in_ = maxOf(in_, p.lat); iw = minOf(iw, pl); ie = maxOf(ie, pl) }
            // A stretch counts when its own box meets the route's box, not only when its middle does.
            if (in_ < s - padLat || is_ > n + padLat || ie < w - padLng || iw > e + padLng) return@mapNotNull null
            val d = distOf(pts, route, sampled)
            val limitM = if (inc.kind == IncidentKind.WEATHER) weatherPadM else maxM
            if (d <= limitM) inc to d else null
        }.sortedWith(compareBy({ it.first.kind.rank }, { it.second })).take(limit).map { it.first }
    }

    /** Boxes along the route, each at most 0.4 by 0.5 degrees, consecutive boxes sharing their joining point, cut
     *  at the antimeridian (so none spans the globe), then merged pairwise (first and last kept) down to [maxBoxes]:
     *  every stretch of the route stays inside some box, none is dropped to save a request. */
    fun boxesAlong(line: List<LatLng>, maxBoxes: Int = 10): List<IncidentBox> {
        val raw = ArrayList<DoubleArray>() // south, west, north, east in one continuous longitude frame
        var s = 91.0; var w = 1e9; var n = -91.0; var e = -1e9
        fun grow(lat: Double, lng: Double) { s = minOf(s, lat); n = maxOf(n, lat); w = minOf(w, lng); e = maxOf(e, lng) }
        fun reset() { s = 91.0; w = 1e9; n = -91.0; e = -1e9 }
        fun flush() { if (n >= s) raw.add(doubleArrayOf(s - 0.02, w - 0.02, n + 0.02, e + 0.02)) }
        var prev = 0.0
        for ((i, p) in line.withIndex()) {
            val lng = if (i == 0) p.lng else prev + dLng(p.lng - prev)
            prev = lng
            grow(p.lat, lng)
            if (n - s > 0.4 || e - w > 0.5) { flush(); reset(); grow(p.lat, lng) }
        }
        flush()
        var out: List<IncidentBox> = raw.flatMap { IncidentBox(it[0], it[1], it[2], it[3]).split() }
        while (out.size > maxBoxes) {
            val merged = ArrayList<IncidentBox>()
            var i = 0
            var changed = false
            while (i < out.size) {
                val a = out[i]; val b = out.getOrNull(i + 1)
                // Never join across the seam: that box would span the globe.
                if (b != null && Math.abs((a.west + a.east) / 2 - (b.west + b.east) / 2) < 180.0) {
                    merged.add(IncidentBox(minOf(a.south, b.south), minOf(a.west, b.west), maxOf(a.north, b.north), maxOf(a.east, b.east)))
                    changed = true; i += 2
                } else { merged.add(a); i++ }
            }
            if (!changed) break
            out = merged
        }
        return out
    }

    private fun thin(l: List<LatLng>, max: Int): List<LatLng> {
        if (l.size <= max) return l
        val step = (l.size + max - 1) / max
        return l.filterIndexed { i, _ -> i % step == 0 || i == l.lastIndex }
    }

    /** Closest approach of two lines, both ways: each thinned point of the stretch against the route, and each thinned point
     *  of the route against the stretch, so a short stretch that crosses the route between its two ends still counts. */
    private fun distOf(stretch: List<LatLng>, route: List<LatLng>, routeSample: List<LatLng>): Double {
        var best = Double.MAX_VALUE
        for (p in thin(stretch, 40)) best = minOf(best, distToLineM(p, route))
        if (stretch.size >= 2) {
            for (p in routeSample) best = minOf(best, distToLineM(p, stretch))
            if (best > 0.0 && crosses(thin(stretch, 40), route)) best = 0.0
        }
        return best
    }

    /** Whether any segment of [a] crosses any segment of [b] (local flat projection around the first point of [a]). */
    private fun crosses(a: List<LatLng>, b: List<LatLng>): Boolean {
        val k = Math.cos(Math.toRadians(a[0].lat)) * 111320.0
        val m = 110540.0
        fun x(p: LatLng) = dLng(p.lng - a[0].lng) * k
        fun y(p: LatLng) = (p.lat - a[0].lat) * m
        fun side(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double) = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)
        for (i in 0 until a.size - 1) {
            val ax = x(a[i]); val ay = y(a[i]); val bx = x(a[i + 1]); val by = y(a[i + 1])
            for (j in 0 until b.size - 1) {
                val cx = x(b[j]); val cy = y(b[j]); val dx = x(b[j + 1]); val dy = y(b[j + 1])
                if (maxOf(ax, bx) < minOf(cx, dx) || maxOf(cx, dx) < minOf(ax, bx) || maxOf(ay, by) < minOf(cy, dy) || maxOf(cy, dy) < minOf(ay, by)) continue
                val d1 = side(ax, ay, bx, by, cx, cy); val d2 = side(ax, ay, bx, by, dx, dy)
                val d3 = side(cx, cy, dx, dy, ax, ay); val d4 = side(cx, cy, dx, dy, bx, by)
                if (d1 * d2 <= 0 && d3 * d4 <= 0) return true
            }
        }
        return false
    }

    /** Two reports of one event: the same kind, or a crash one feed lists as a crash and another feed as a closure or a hazard. */
    private fun sameEvent(a: RoadIncident, b: RoadIncident): Boolean = a.kind == b.kind ||
        a.source != b.source && (a.kind == IncidentKind.ACCIDENT && b.kind in CRASH_ELSEWHERE || b.kind == IncidentKind.ACCIDENT && a.kind in CRASH_ELSEWHERE)

    private val CRASH_ELSEWHERE = setOf(IncidentKind.CLOSURE, IncidentKind.LANE_CLOSURE, IncidentKind.HAZARD)

    /** Drops a later incident within [radiusM] of an earlier one that reports the same event ([sameEvent]), so what two feeds
     *  both list shows once. Pass the worst kind first: that is the one that stays. */
    fun dedupe(sorted: List<RoadIncident>, radiusM: Double = 120.0): List<RoadIncident> {
        val out = ArrayList<RoadIncident>(sorted.size)
        for (c in sorted) {
            val dLat = radiusM / 110540.0
            val dLngPad = radiusM / (111320.0 * Math.cos(Math.toRadians(c.lat)).coerceAtLeast(0.05))
            if (out.none { sameEvent(it, c) && Math.abs(it.lat - c.lat) < dLat && Math.abs(dLng(it.lng - c.lng)) < dLngPad && it.point.distanceTo(c.point) < radiusM }) out.add(c)
        }
        return out
    }

    /** The credit a source's terms ask for (CityAlert); null for an official feed. */
    fun credit(i: RoadIncident): String? = if (i.source == "cityalert.live") "CityAlert.live" else null

    /** Planner wording: weather hazards ("Unplowed road reported ahead"), else
     *  "Road closed", "Lane closure", "Construction" with the road or place when the feed names it. */
    fun rowText(i: RoadIncident): String {
        val t = i.title.trim()
        if (i.kind == IncidentKind.WEATHER) {
            val head = t.substringBefore(" · ").trim()
            return when {
                head.equals("Unplowed road", ignoreCase = true) -> "Unplowed road reported ahead"
                head.equals("Snow on road", ignoreCase = true) -> "Snow on road reported ahead"
                head.equals("Ice on road", ignoreCase = true) -> "Ice on road reported ahead"
                head.equals("Freezing rain", ignoreCase = true) -> "Freezing rain reported ahead"
                head.equals("Flooded road", ignoreCase = true) -> "Flooded road reported ahead"
                head.equals("Fog", ignoreCase = true) -> "Fog reported ahead"
                head.equals("Hail", ignoreCase = true) -> "Hail reported ahead"
                t.isNotEmpty() -> t
                else -> "Weather hazard reported ahead"
            }
        }
        return if (t.isEmpty() || t.equals(i.kind.label, true)) i.kind.label else "${i.kind.label}: $t"
    }
}
