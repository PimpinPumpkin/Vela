package app.vela.core.roadsurface

import app.vela.core.data.PaintedRoads
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The pavement of the streets in one window of the map, made on the phone from OpenStreetMap's ways: one outline with curbs that are rounded
 * at the corners, and the sidewalk beside it.
 *
 * All of it on a distance field over a grid of [Window.cell] meters:
 * 1. every way is its signed distance to a strip as wide as the street ([PavementWidths]), the minimum over all ways, so the strips'
 *    union is where the field is under 0 and its edges are exact to a fraction of a cell;
 * 2. the corners are rounded by closing that shape: widened by [Params.closeR] (a threshold) and narrowed again (an exact distance transform
 *    of what is outside). What this fills in is kept near a junction only, so the gap between the two halves of a divided road stays open;
 * 3. the sidewalk is what lies within [Params.sidewalkM] of the pavement of a street that has one;
 * 4. marching squares makes rings of both, thinned, each hole under the outline around it.
 */
object RoadSurface {
    class Params(
        /** The radius of a corner's curb. */
        val closeR: Double = 4.5,
        /** Sidewalk band width beyond the curb. */
        val sidewalkM: Double = 2.0,
        val simplifyM: Double = 0.12,
        val minAreaM2: Double = 1.0,
        /** A hole in the surface smaller than this is a gap the closing could not reach (a pocket between curb returns), not a traffic island: it is filled. */
        val minHoleM2: Double = 10.0,
    )

    /** The mapped window: [halfX] x [halfY] meters around the center, on a grid of [cell] meters. */
    class Window(val lat: Double, val lng: Double, val halfX: Double, val halfY: Double, val cell: Double)

    /** One polygon in window meters (east, north) from the center: interleaved x,y rings, not closed. */
    class Poly(val outer: DoubleArray, val holes: List<DoubleArray>)

    class Result(
        val window: Window, val surface: List<Poly>, val sidewalk: List<Poly>,
        val ways: Int, val cols: Int, val rows: Int, val msRaster: Long, val msField: Long, val msContour: Long,
        /** The freeways' part of it ([PavementWidths.isFreeway]), drawn over it in their own color (`fwy` in the GeoJSON). */
        val freeway: List<Poly> = emptyList(),
    ) {
        fun surfaceContains(x: Double, y: Double): Boolean = contains(surface, x, y)
        fun sidewalkContains(x: Double, y: Double): Boolean = contains(sidewalk, x, y)
        val vertices: Int get() = (surface + sidewalk).sumOf { p -> p.outer.size / 2 + p.holes.sumOf { it.size / 2 } }

        private fun contains(polys: List<Poly>, x: Double, y: Double) =
            polys.any { Rings.contains(it.outer, x, y) && it.holes.none { h -> Rings.contains(h, x, y) } }

        /** A FeatureCollection of two MultiPolygon features, `k` = `sidewalk` and `k` = `surface`. */
        fun toGeoJson(): String {
            val kx = 111_320.0 * cos(Math.toRadians(window.lat)); val ky = 110_540.0
            val sb = StringBuilder(64 * 1024)
            sb.append("{\"type\":\"FeatureCollection\",\"features\":[")
            fun feature(k: String, polys: List<Poly>, extra: String = "") {
                sb.append("{\"type\":\"Feature\",\"properties\":{\"k\":\"").append(k).append("\"").append(extra).append("},\"geometry\":{\"type\":\"MultiPolygon\",\"coordinates\":[")
                polys.forEachIndexed { pi, p ->
                    if (pi > 0) sb.append(',')
                    sb.append('[')
                    ring(sb, p.outer, kx, ky)
                    for (h in p.holes) { sb.append(','); ring(sb, h, kx, ky) }
                    sb.append(']')
                }
                sb.append("]}}")
            }
            feature("sidewalk", sidewalk); sb.append(','); feature("surface", surface)
            if (freeway.isNotEmpty()) { sb.append(','); feature("surface", freeway, ",\"fwy\":true") }
            sb.append("]}")
            return sb.toString()
        }

        private fun ring(sb: StringBuilder, r: DoubleArray, kx: Double, ky: Double) {
            sb.append('[')
            val n = r.size / 2
            for (i in 0..n) {
                val j = if (i == n) 0 else i
                if (i > 0) sb.append(',')
                sb.append('['); num(sb, window.lng + r[2 * j] / kx); sb.append(','); num(sb, window.lat + r[2 * j + 1] / ky); sb.append(']')
            }
            sb.append(']')
        }

        private fun num(sb: StringBuilder, v: Double) {
            val s = Math.round(v * 1e7)
            if (s < 0) sb.append('-')
            val a = abs(s)
            sb.append(a / 10_000_000).append('.')
            val f = (a % 10_000_000).toString()
            for (i in f.length until 7) sb.append('0')
            sb.append(f)
        }
    }

    /** Grid cell for a window of [areaM2]: [minCell], coarser when the window would pass [maxCells]. */
    fun cellFor(areaM2: Double, maxCells: Int = 600_000, minCell: Double = 0.35): Double =
        max(minCell, sqrt(areaM2 / maxCells))

    private class Strip(val xs: DoubleArray, val ys: DoubleArray, val hw: Double, val sidewalk: Boolean)
    private class Junction(var ways: Int = 0, var lastWay: Int = -1, var maxHw: Double = 0.0, var x: Double = 0.0, var y: Double = 0.0)

    private const val BIG = 1e4f
    /** The closing fills only cells within this share of R of a strip: a curb return stays under 0.41 R from the corner, so a median wider than 1.2 R stays open. */
    private const val FILL_REACH = 0.5f
    /** The distance transform is off by up to half a cell; a straight edge comes from the analytic distance, so the transform must beat it by this much to count. */
    private const val NOISE_M = 0.3f

    /** The surface and sidewalk of the street [ways] inside [win], or null when no street reaches it. */
    fun build(ways: List<PaintedRoads.Way>, win: Window, p: Params = Params()): Result? {
        val all = buildOne(ways, win, p) ?: return null
        val fw = ways.filter { PavementWidths.isFreeway(it.tags) && PavementWidths.drawn(it.tags) }
        if (fw.isEmpty()) return all
        val only = buildOne(fw, win, p) ?: return all
        return Result(all.window, all.surface, all.sidewalk, all.ways, all.cols, all.rows, all.msRaster + only.msRaster, all.msField + only.msField, all.msContour + only.msContour, only.surface)
    }

    private fun buildOne(ways: List<PaintedRoads.Way>, win: Window, p: Params): Result? {
        val t0 = System.nanoTime()
        val kx = 111_320.0 * cos(Math.toRadians(win.lat)); val ky = 110_540.0
        val c = win.cell
        val x0 = -win.halfX; val y0 = -win.halfY
        val w = Math.ceil(2 * win.halfX / c).toInt().coerceAtLeast(2); val h = Math.ceil(2 * win.halfY / c).toInt().coerceAtLeast(2)
        val n = w * h
        val strips = ArrayList<Strip>()
        val junctions = HashMap<Long, Junction>()
        fun key(lat: Double, lng: Double, layer: Int) =
            (Math.round(lat * 1e7) * 3_600_000_000L + Math.round(lng * 1e7)) xor (layer.toLong() * 0x9E3779B97F4A7C15UL.toLong())
        for (way in ways) {
            if (!PavementWidths.drawn(way.tags) || way.points.size < 2) continue
            val hw = PavementWidths.widthM(way.tags) / 2
            val xs = DoubleArray(way.points.size) { (way.points[it].lng - win.lng) * kx }
            val ys = DoubleArray(way.points.size) { (way.points[it].lat - win.lat) * ky }
            val reach = hw + p.closeR + p.sidewalkM + 2 * c
            if (xs.max() + reach < x0 || xs.min() - reach > -x0 || ys.max() + reach < y0 || ys.min() - reach > -y0) continue
            val id = strips.size
            val layer = PaintedRoads.paintLayer(way.tags)
            strips.add(Strip(xs, ys, hw, PavementWidths.hasSidewalk(way.tags)))
            for (i in way.points.indices) {
                val j = junctions.getOrPut(key(way.points[i].lat, way.points[i].lng, layer)) { Junction(x = xs[i], y = ys[i]) }
                if (j.lastWay != id) { j.lastWay = id; j.ways++ }
                if (hw > j.maxHw) j.maxHw = hw
            }
        }
        if (strips.isEmpty()) return null

        // 1. signed distance to the nearest strip edge; flag bit 0 = the nearest strip has a sidewalk, bit 1 = near a junction
        val f = FloatArray(n) { BIG }
        val flags = ByteArray(n) { 1 }
        for (s in strips) {
            val reach = s.hw + p.closeR + 2 * c
            val bit: Byte = if (s.sidewalk) 1 else 0
            for (k in 0 until s.xs.size - 1) {
                val ax = s.xs[k]; val ay = s.ys[k]; val bx = s.xs[k + 1]; val by = s.ys[k + 1]
                val dx = bx - ax; val dy = by - ay
                val l2 = dx * dx + dy * dy
                val i0 = Math.floor((minOf(ax, bx) - reach - x0) / c).toInt().coerceAtLeast(0)
                val i1 = Math.ceil((maxOf(ax, bx) + reach - x0) / c).toInt().coerceAtMost(w - 1)
                val j0 = Math.floor((minOf(ay, by) - reach - y0) / c).toInt().coerceAtLeast(0)
                val j1 = Math.ceil((maxOf(ay, by) + reach - y0) / c).toInt().coerceAtMost(h - 1)
                for (j in j0..j1) {
                    val py = y0 + (j + 0.5) * c
                    for (i in i0..i1) {
                        val px = x0 + (i + 0.5) * c
                        val t = if (l2 <= 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
                        val ex = px - (ax + t * dx); val ey = py - (ay + t * dy)
                        val v = (sqrt(ex * ex + ey * ey) - s.hw).toFloat()
                        val idx = j * w + i
                        if (v < f[idx]) { f[idx] = v; flags[idx] = ((flags[idx].toInt() and 1.inv()) or bit.toInt()).toByte() }
                    }
                }
            }
        }
        for (jn in junctions.values) {
            if (jn.ways < 2) continue
            val r = jn.maxHw * 1.5 + p.closeR + 2
            val i0 = Math.floor((jn.x - r - x0) / c).toInt().coerceAtLeast(0); val i1 = Math.ceil((jn.x + r - x0) / c).toInt().coerceAtMost(w - 1)
            val j0 = Math.floor((jn.y - r - y0) / c).toInt().coerceAtLeast(0); val j1 = Math.ceil((jn.y + r - y0) / c).toInt().coerceAtMost(h - 1)
            for (j in j0..j1) for (i in i0..i1) {
                val ex = x0 + (i + 0.5) * c - jn.x; val ey = y0 + (j + 0.5) * c - jn.y
                if (ex * ex + ey * ey <= r * r) { val idx = j * w + i; flags[idx] = (flags[idx].toInt() or 2).toByte() }
            }
        }
        val t1 = System.nanoTime()

        // 2. closing: dilate by R is f < R; erode by R is the distance to the complement >= R. Result field s: inside > 0.
        val rr = p.closeR.toFloat()
        val s = FloatArray(n)
        if (p.closeR > 0) {
            for (i in 0 until n) s[i] = if (f[i] >= rr) 0f else Edt.INF
            Edt.squared(s, w, h)
        }
        val half = (0.5 * c).toFloat()
        val cf = c.toFloat()
        for (i in 0 until n) {
            val negf = (-f[i]).coerceIn(-2 * rr, 60f)
            var v = negf
            if (p.closeR > 0 && (flags[i].toInt() and 2) != 0 && f[i] < FILL_REACH * rr) {
                val d2 = s[i]
                val eff = (if (d2 <= 0f) 0f else sqrt(d2) * cf) - half
                v = max(v, eff - rr - NOISE_M)
            }
            s[i] = v
        }
        // 3. sidewalk: within sidewalkM of a surface cell of a street that has one. Along a way the analytic strip distance gives a
        // straight edge; the distance transform (quantized to half a cell) only adds where it beats that by more than NOISE_M, at curb returns.
        val sw = p.sidewalkM.toFloat()
        val an = FloatArray(n) { if ((flags[it].toInt() and 1) != 0) sw - f[it] else -BIG }
        for (i in 0 until n) f[i] = if (s[i] > 0f && (flags[i].toInt() and 1) != 0) 0f else Edt.INF
        Edt.squared(f, w, h)
        for (i in 0 until n) {
            val d2 = f[i]
            val eff = (if (d2 <= 0f) 0f else sqrt(d2) * cf) - half
            f[i] = max(an[i], sw - eff - NOISE_M)
        }
        val t2 = System.nanoTime()

        // 4. rings
        val surface = assemble(Contour(s, w, h).rings(x0, y0, c), p)
        val sidewalk = assemble(Contour(f, w, h).rings(x0, y0, c), p)
        val t3 = System.nanoTime()
        return Result(win, surface, sidewalk, strips.size, w, h, (t1 - t0) / 1_000_000, (t2 - t1) / 1_000_000, (t3 - t2) / 1_000_000)
    }

    private fun assemble(rings: List<DoubleArray>, p: Params): List<Poly> {
        class R(val pts: DoubleArray, val area: Double, val minX: Double, val minY: Double, val maxX: Double, val maxY: Double)
        val outers = ArrayList<R>(); val holes = ArrayList<R>()
        for (raw in rings) {
            val a = Rings.area(raw)
            if (abs(a) < (if (a < 0) p.minHoleM2 else p.minAreaM2)) continue
            val r = Rings.simplify(raw, p.simplifyM)
            if (r.size < 6) continue
            var mnx = Double.MAX_VALUE; var mny = Double.MAX_VALUE; var mxx = -Double.MAX_VALUE; var mxy = -Double.MAX_VALUE
            for (i in 0 until r.size / 2) { mnx = minOf(mnx, r[2 * i]); mxx = maxOf(mxx, r[2 * i]); mny = minOf(mny, r[2 * i + 1]); mxy = maxOf(mxy, r[2 * i + 1]) }
            (if (a > 0) outers else holes).add(R(r, abs(a), mnx, mny, mxx, mxy))
        }
        val owned = Array(outers.size) { ArrayList<DoubleArray>() }
        for (hole in holes) {
            val x = hole.pts[0]; val y = hole.pts[1]
            var best = -1
            for ((k, o) in outers.withIndex()) {
                if (x < o.minX || x > o.maxX || y < o.minY || y > o.maxY) continue
                if (o.area < hole.area) continue
                if (!Rings.contains(o.pts, x, y)) continue
                if (best < 0 || o.area < outers[best].area) best = k
            }
            if (best >= 0) owned[best].add(hole.pts)
        }
        return outers.mapIndexed { k, o -> Poly(o.pts, owned[k]) }
    }
}
