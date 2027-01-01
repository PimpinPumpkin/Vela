package app.vela.core.data.transit

import app.vela.core.data.transit.Transitous.MapLine
import app.vela.core.data.transit.Transitous.Tier
import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Geometry prepared off the UI thread after selecting the best piece per line and stop pair. */
object TransitLineGeometry {

    // Copy partial runs so a short branch doesn't retain an entire route.
    private fun List<LatLng>.runFrom(start: Int, end: Int) =
        if (start == 0 && end == lastIndex) this else List(end - start + 1) { get(start + it) }

    /** Splits [pts] into runs that enter the box `[south, north] x [west, east]`, keeping one
     *  vertex outside each crossing so lines join seamlessly across neighboring cells. */
    fun clipToBox(pts: List<LatLng>, south: Double, west: Double, north: Double, east: Double): List<List<LatLng>> {
        if (pts.size < 2) return emptyList()
        val out = ArrayList<List<LatLng>>()
        var start = 0
        for (i in 1..pts.lastIndex) {
            val end = pts[i]
            if (i < pts.lastIndex && end.lat in south..north && end.lng in west..east) continue
            // With no interior vertex the segment can still cross the box.
            val a = pts[start]
            val crosses = maxOf(a.lat, end.lat) >= south && minOf(a.lat, end.lat) <= north &&
                maxOf(a.lng, end.lng) >= west && minOf(a.lng, end.lng) <= east
            if (i - start > 1 || crosses) out += pts.runFrom(start, i)
            start = i
        }
        return out
    }

    private fun undirectedBearingBin(a: LatLng, b: LatLng): Int {
        val k = cos(Math.toRadians((a.lat + b.lat) * 0.5))
        val dy = b.lat - a.lat
        val dx = (b.lng - a.lng) * k
        var deg = Math.toDegrees(atan2(dy, dx)) % 180.0
        if (deg < 0.0) deg += 180.0
        return (deg / 30.0).roundToInt() % 6
    }

    /** Sample the bearing and position of each grid crossing, bounding work on long hops. */
    private inline fun sample(
        a: LatLng, b: LatLng, gridLat: Double, gridLng: Double, limit: Int, visit: (Long) -> Unit,
    ): Int {
        val bin = undirectedBearingBin(a, b)
        val steps = maxOf(abs(b.lat - a.lat) * gridLat, abs(b.lng - a.lng) * gridLng).toInt().coerceIn(1, limit)
        for (s in 0..steps) {
            val t = s.toDouble() / steps
            val yi = floor((a.lat + (b.lat - a.lat) * t) * gridLat).toInt()
            val xi = floor((a.lng + (b.lng - a.lng) * t) * gridLng).toInt()
            // The low three bits hold the bearing. Offsetting both axes allows ±1 neighbor steps.
            visit(((yi + 1_000_000L) shl 35) or ((xi + 1_000_000L) shl 3) or bin.toLong())
        }
        return steps + 1
    }

    private fun directionalKeys(pts: List<LatLng>, gridLat: Double, gridLng: Double): Set<Long> {
        val keys = HashSet<Long>(pts.size * 2)
        for (i in 1 until pts.size) sample(pts[i - 1], pts[i], gridLat, gridLng, 64) { keys.add(it) }
        return keys
    }

    // Reuse each owner's overlap count across candidate lines in this tier.
    private class Owner(val index: Int, val size: Int) {
        var candidate = -1
        var hits = 0
    }

    private fun nearbyOwner(key: Long, owners: Map<Long, Owner>, tolerance: Int = 1): Owner? {
        val bin = (key and 7L).toInt()
        for (dy in -1..1) for (dx in -1..1) {
            val cell = key - bin + (dy.toLong() shl 35) + (dx shl 3)
            for (db in -tolerance..tolerance) owners[cell + (bin + db + 6) % 6]?.let { return it }
        }
        return null
    }

    /** Find the dominant owner only while the required overlap is still attainable. */
    private fun coveredBy(keys: Set<Long>, owners: Map<Long, Owner>, threshold: Double, candidate: Int): Owner? {
        if (owners.isEmpty()) return null
        var possible = keys.size
        var best: Owner? = null
        for (key in keys) {
            val owner = nearbyOwner(key, owners)
            if (owner == null) {
                if ((--possible).toDouble() / keys.size < threshold) return null
                continue
            }
            if (owner.candidate != candidate) {
                owner.candidate = candidate
                owner.hits = 0
            }
            if (++owner.hits > (best?.hits ?: 0)) best = owner
        }
        return best
    }

    /** Share one centerline for parallel tracks. Bearing bins keep crossing lines separate. */
    fun deduplicateCorridors(lines: List<MapLine>): List<MapLine> {
        if (lines.size <= 1) return lines
        val out = ArrayList<MapLine>(lines.size)
        var suburbanCovered: Map<Long, Owner> = emptyMap()

        for (tier in Tier.entries) {
            val group = lines.filterTo(ArrayList()) { it.tier == tier }
            if (group.isEmpty()) continue
            // Fullest color bundles and longest stretches establish the corridor centerline first.
            group.sortWith(compareByDescending<MapLine> { it.colors.size }.thenByDescending { it.points.size })
            val gridLat = if (tier == Tier.RAIL) 1800.0 else 3200.0
            val gridLng = if (tier == Tier.RAIL) 1200.0 else 2100.0
            val threshold = if (tier == Tier.RAIL) 0.78 else 0.72
            val owners = HashMap<Long, Owner>()
            if (tier == Tier.SUBURBAN) suburbanCovered = owners
            val mergeColors = tier == Tier.SUBWAY || tier == Tier.SUBURBAN
            for ((i, line) in group.withIndex()) {
                val keys = directionalKeys(line.points, gridLat, gridLng)
                val match = coveredBy(keys, owners, threshold, i)
                if (match != null) {
                    // Merge colors only for mutual overlap (at least 45% of the dominant owner).
                    if (mergeColors && match.hits * 20 >= match.size * 9 && (line.colors.isNotEmpty() || line.labels.isNotEmpty())) {
                        val owner = out[match.index]
                        val labels = (owner.labels + line.labels).distinctBy { it.first }
                        out[match.index] = owner.copy(colors = strands(owner.colors + line.colors), labels = sortedLabels(labels))
                    }
                    continue
                }
                // Hide the plain rail line where colored suburban trains already use this track.
                if (tier == Tier.RAIL && line.colors.isEmpty() && suburbanCovered.isNotEmpty()) {
                    if (coveredBy(directionalKeys(line.points, 3200.0, 2100.0), suburbanCovered, 0.75, i) != null) continue
                }
                val owner = Owner(out.size, keys.size)
                if (tier == Tier.TRAM && owners.isNotEmpty()) {
                    for (run in trimCoveredRuns(line.points, owners, gridLat, gridLng)) {
                        for (k in directionalKeys(run, gridLat, gridLng)) owners[k] = owner
                        out.add(line.copy(points = run))
                    }
                } else {
                    for (k in keys) owners.putIfAbsent(k, owner)
                    out.add(line)
                }
            }
        }
        return out
    }

    /** Splits [pts] into uncovered sub-runs, keeping one bridging segment on each side where a
     *  branch leaves or rejoins a shared street so tram intersections meet flush without gaps. */
    private fun trimCoveredRuns(pts: List<LatLng>, owners: Map<Long, Owner>, gridLat: Double, gridLng: Double): List<List<LatLng>> {
        val out = ArrayList<List<LatLng>>()
        var start = 0
        var end = -1
        for (i in 0 until pts.lastIndex) {
            var hits = 0
            val total = sample(pts[i], pts[i + 1], gridLat, gridLng, 32) {
                if (nearbyOwner(it, owners, tolerance = 0) != null) hits++
            }
            if (hits * 4 >= total * 3) continue
            val from = maxOf(0, i - 1)
            if (from > end) {
                if (end >= 0) out += pts.runFrom(start, end)
                start = from
            }
            end = minOf(pts.lastIndex, i + 2)
        }
        if (end >= 0) out += pts.runFrom(start, end)
        return out
    }

    private data class GroupKey(val kind: Transitous.Kind, val tier: Tier, val colors: List<String>)

    private fun strands(colors: List<String>) = if (colors.size < 2) colors
        else dedupeSimilarColors(colors.distinct().sorted()).take(Transitous.MAX_LINE_COLORS)

    private fun sortedLabels(labels: List<Pair<String, String>>) = labels.sortedWith(Transitous.labelOrder).take(Transitous.MAX_LABELS)

    // ~15 m snap grid bridges station-platform track gaps without joining separate streets.
    private fun snapKey(p: LatLng, grid: Double = 7_500.0): Long {
        val yi = (p.lat * grid).roundToLong() + 100_000_000L
        val xi = (p.lng * grid).roundToLong() + 100_000_000L
        return (yi shl 32) or (xi and 0xFFFFFFFFL)
    }

    /** Join stretches of the same style, then align parallel strands through station junctions. */
    fun mergeAndOrient(lines: List<MapLine>): List<MapLine> {
        if (lines.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<GroupKey, MutableList<MapLine>>()
        for (l in lines) {
            if (l.points.size < 2) continue
            grouped.getOrPut(GroupKey(l.kind, l.tier, strands(l.colors))) { ArrayList() }.add(l)
        }
        val out = ArrayList<MapLine>(lines.size)
        for ((key, group) in grouped) {
            if (group.size == 1) {
                val only = group[0]
                out.add(only.copy(points = orientCanonical(only.points), colors = key.colors))
                continue
            }
            val n = group.size
            val used = BooleanArray(n)
            val adj = HashMap<Long, MutableList<Int>>(n * 2)
            for (i in 0 until n) {
                val pts = group[i].points
                adj.getOrPut(snapKey(pts.first())) { ArrayList(2) }.add(i)
                adj.getOrPut(snapKey(pts.last())) { ArrayList(2) }.add(i)
            }
            for (seed in 0 until n) {
                if (used[seed]) continue
                used[seed] = true
                val chain = ArrayDeque(group[seed].points)
                val labels = LinkedHashMap<String, String>()
                group[seed].labels.forEach { (name, c) -> labels.putIfAbsent(name, c) }
                var hops = 1

                fun extend(prepend: Boolean) {
                    while (hops < MAX_STITCH_HOPS && chain.size < MAX_STITCH_POINTS) {
                        val end = snapKey(if (prepend) chain.first() else chain.last())
                        val neighbors = adj[end] ?: break
                        if (neighbors.size > 2) break // A branch, no unambiguous continuation.
                        val next = neighbors.firstOrNull { !used[it] } ?: break
                        used[next] = true
                        val pts = group[next].points
                        val reverse = if (prepend) snapKey(pts.last()) == end else snapKey(pts.first()) != end
                        for (i in 1..pts.lastIndex) {
                            val point = pts[if (reverse) pts.lastIndex - i else i]
                            if (prepend) chain.addFirst(point) else chain.addLast(point)
                        }
                        group[next].labels.forEach { (name, c) -> labels.putIfAbsent(name, c) }
                        hops++
                    }
                }
                extend(prepend = false)
                extend(prepend = true)
                val mergedLabels = sortedLabels(labels.toList())
                out.add(MapLine(orientCanonical(chain), key.colors, key.kind, mergedLabels, tier = key.tier))
            }
        }
        alignTouchingChains(out)
        return out
    }

    /** Orient touching multi-color chains tail to head within a coarser (~25 m) junction grid. */
    private fun alignTouchingChains(lines: MutableList<MapLine>) {
        val multi = lines.indices.filter { lines[it].colors.size > 1 }
        if (multi.size <= 1) return
        fun junction(p: LatLng) = snapKey(p, 4_500.0)
        val byEnd = HashMap<Long, MutableList<Int>>(multi.size * 2)
        for (idx in multi) {
            val pts = lines[idx].points
            byEnd.getOrPut(junction(pts.first())) { ArrayList(2) }.add(idx)
            byEnd.getOrPut(junction(pts.last())) { ArrayList(2) }.add(idx)
        }
        val visited = HashSet<Int>(multi.size)
        val queue = ArrayDeque<Int>()
        fun visit(end: Long, tail: Boolean) {
            for (i in byEnd.getValue(end)) {
                if (!visited.add(i)) continue
                val pts = lines[i].points
                if (junction(if (tail) pts.first() else pts.last()) != end) lines[i] = lines[i].copy(points = pts.asReversed())
                queue.addLast(i)
            }
        }
        for (seed in multi) {
            if (!visited.add(seed)) continue
            queue.addLast(seed)
            while (queue.isNotEmpty()) {
                val pts = lines[queue.removeFirst()].points
                visit(junction(pts.last()), tail = true)
                visit(junction(pts.first()), tail = false)
            }
        }
    }

    /** Orients [pts] so the first endpoint precedes the last by `(lat, lng)` (or clockwise for a
     *  closed loop), keeping parallel `lineOffset` strands on a stable side across segments. */
    fun orientCanonical(pts: List<LatLng>): List<LatLng> {
        if (pts.size < 2) return pts
        val a = pts.first(); val b = pts.last()
        val cmp = a.lat.compareTo(b.lat).let { if (it != 0) it else a.lng.compareTo(b.lng) }
        if (cmp < 0) return pts
        if (cmp > 0) return pts.asReversed()
        var area = 0.0
        for (i in 0 until pts.lastIndex) {
            area += (pts[i + 1].lng - pts[i].lng) * (pts[i + 1].lat + pts[i].lat)
        }
        return if (area >= 0.0) pts else pts.asReversed()
    }

    /** Douglas-Peucker simplification followed by Chaikin corner cutting with fixed endpoints. */
    fun smoothCurve(pts: List<LatLng>, simplifyTolM: Double, passes: Int = 2): List<LatLng> {
        if (pts.size <= 2) return pts
        var cur = if (simplifyTolM > 0.0) Transitous.simplify(pts, simplifyTolM) else pts
        if (cur.size <= 2 || passes <= 0) return cur
        repeat(passes) {
            val next = ArrayList<LatLng>(cur.size * 2)
            next.add(cur.first())
            for (i in 1 until cur.lastIndex) {
                val a = cur[i - 1]; val b = cur[i]; val c = cur[i + 1]
                next.add(LatLng(0.25 * a.lat + 0.75 * b.lat, 0.25 * a.lng + 0.75 * b.lng))
                next.add(LatLng(0.75 * b.lat + 0.25 * c.lat, 0.75 * b.lng + 0.25 * c.lng))
            }
            next.add(cur.last())
            cur = next
        }
        return cur
    }

    /** Returns the point at [fraction] (in `0.0..1.0`) along the arc length of [pts]. */
    fun pointAtFraction(pts: List<LatLng>, fraction: Double): LatLng {
        if (pts.size <= 1) return pts.first()
        val cosLat = cos(Math.toRadians(pts[0].lat))
        val cum = DoubleArray(pts.size)
        for (i in 1 until pts.size) {
            val dLat = pts[i].lat - pts[i - 1].lat
            val dLng = (pts[i].lng - pts[i - 1].lng) * cosLat
            cum[i] = cum[i - 1] + hypot(dLat, dLng)
        }
        val total = cum.last()
        if (total <= 0.0) return pts[pts.size / 2]
        val target = (total * fraction.coerceIn(0.0, 1.0))
        val i = cum.indexOfFirst { it >= target }.let { if (it <= 0) 1 else it }
        val seg = cum[i] - cum[i - 1]
        if (seg <= 0.0) return pts[i]
        val t = (target - cum[i - 1]) / seg
        return LatLng(
            pts[i - 1].lat + (pts[i].lat - pts[i - 1].lat) * t,
            pts[i - 1].lng + (pts[i].lng - pts[i - 1].lng) * t,
        )
    }

    /** Keep the first of several nearly identical shades on the same track (redmean distance). */
    fun dedupeSimilarColors(colors: List<String>): List<String> {
        if (colors.size <= 1) return colors
        val rgb = IntArray(colors.size)
        var count = 0
        return colors.filter { hex ->
            val color = hex.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16) ?: return@filter true
            if ((0 until count).any { redmeanDistSq(rgb[it], color) < SIMILAR_COLOR_THRESHOLD_SQ }) return@filter false
            rgb[count++] = color
            true
        }
    }

    private fun redmeanDistSq(a: Int, b: Int): Double {
        val rMean = ((a shr 16) + (b shr 16)) * 0.5
        val dr = (a shr 16) - (b shr 16)
        val dg = ((a shr 8) and 255) - ((b shr 8) and 255)
        val db = (a and 255) - (b and 255)
        return (2.0 + rMean / 256.0) * dr * dr + 4.0 * dg * dg + (2.0 + (255.0 - rMean) / 256.0) * db * db
    }

    private const val SIMILAR_COLOR_THRESHOLD_SQ = 95.0 * 95.0
    private const val MAX_STITCH_HOPS = 64
    private const val MAX_STITCH_POINTS = 1024

    /** Berlin and Munich use one network color even when the feed assigns colors per line. */
    fun cityTramColor(lat: Double, lng: Double): String? = when {
        lat in 52.33..52.68 && lng in 13.00..13.77 -> "#ca1214"
        lat in 48.05..48.25 && lng in 11.35..11.73 -> "#e30613"
        else -> null
    }
}
