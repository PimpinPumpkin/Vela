package app.vela.core.data.footprint

import app.vela.core.model.LatLng
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The land part of an administrative polygon. An OSM city or region relation reaches out over the sea
 * (Helsinki's boundary is a land border plus two straight lines to a point offshore); so only the
 * land is drawn: every peninsula, bay and island on its own, nothing over open water. [land] cuts the basemap's
 * `ocean` polygons out of the boundary on a raster (so a bay, an island, a polygon that touches itself or a
 * ring that crosses another one cannot break it, which a polygon-difference routine would), then traces the
 * mask's edges back into rings. Lakes and rivers are not ocean and stay land.
 */
internal object LandClip {
    /** The raster's longer side in cells: Helsinki (about 40 km) is 20 m a cell, a region at z5 about 500 m. */
    const val GRID = 2048
    /** Most basemap tiles one area may read, and the zoom range they are read at (a tile is 33 to 115 KB). */
    const val MAX_TILES = 24
    const val MAX_Z = 12
    const val MIN_Z = 3
    /** Rings kept (largest first) so the dotted layer stays cheap; vertices are capped by the caller. */
    const val MAX_RINGS = 150

    class Plan(val z: Int, val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        val tiles: List<Pair<Int, Int>> get() = (y0..y1).flatMap { y -> (x0..x1).map { it to y } }
    }

    private fun bounds(parts: List<RemoteArea>): DoubleArray? {
        var x0 = Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y1 = -Double.MAX_VALUE
        for (p in parts) for (q in p.outer) {
            val w = PlaceFootprint.toWorld(q)
            x0 = min(x0, w.x); x1 = max(x1, w.x); y0 = min(y0, w.y); y1 = max(y1, w.y)
        }
        return if (x0 > x1) null else doubleArrayOf(x0, y0, x1, y1)
    }

    /** The finest zoom (up to [MAX_Z]) at which the boundary's box needs at most [MAX_TILES] tiles; null for a box
     *  too big even at [MIN_Z]. */
    fun plan(parts: List<RemoteArea>): Plan? {
        val b = bounds(parts) ?: return null
        for (z in MAX_Z downTo MIN_Z) {
            val size = 4096.0 * (1 shl (14 - z))
            val x0 = floor(b[0] / size).toInt(); val x1 = floor(b[2] / size).toInt()
            val y0 = floor(b[1] / size).toInt(); val y1 = floor(b[3] / size).toInt()
            if ((x1 - x0 + 1) * (y1 - y0 + 1) <= MAX_TILES) return Plan(z, x0, y0, x1, y1)
        }
        return null
    }

    /** The share (0..1) of the boundary's area lying on [ocean]-class polygons, by direct point tests on an [n] by [n] grid over its box
     *  (no raster, no bundled land). An untouched cut with a share above a few percent did not do its work. 0 under 20 points inside. */
    fun oceanOverlap(admin: List<RemoteArea>, ocean: List<FpPoly>, n: Int = 32): Double {
        val b = bounds(admin) ?: return 0.0
        val sea = ocean.filter { it.cls == "ocean" && !(it.maxX < b[0] || it.minX > b[2] || it.maxY < b[1] || it.minY > b[3]) }
        if (sea.isEmpty()) return 0.0
        val rings = admin.map { p -> p.outer.map { PlaceFootprint.toWorld(it) } to p.holes.map { r -> r.map { PlaceFootprint.toWorld(it) } } }
        var inside = 0; var wet = 0
        for (i in 0 until n) for (j in 0 until n) {
            val p = Pt(b[0] + (b[2] - b[0]) * (i + 0.5) / n, b[1] + (b[3] - b[1]) * (j + 0.5) / n)
            if (rings.none { (o, hs) -> PlaceFootprint.ringContains(o, p) && hs.none { PlaceFootprint.ringContains(it, p) } }) continue
            inside++
            if (sea.any { p.x >= it.minX && p.x <= it.maxX && p.y >= it.minY && p.y <= it.maxY && it.contains(p) }) wet++
        }
        return if (inside < 20) 0.0 else wet.toDouble() / inside
    }

    private const val ADMIN = 1
    private const val SEA = 2
    private const val LAKE = 4

    /** Parts of [admin] that are land: the boundary minus [ocean]. Rings under 4 cells across are dropped as specks,
     *  the rest simplified to a cell, islands are their own parts, an enclosed bay is a hole. [ocean] empty (or not
     *  touching the boundary) returns [admin] untouched. */
    fun land(admin: List<RemoteArea>, ocean: List<FpPoly>, grid: Int = GRID): List<RemoteArea> {
        val b = bounds(admin) ?: return admin
        val w = b[2] - b[0]; val h = b[3] - b[1]
        val cell = max(w, h) / grid
        if (cell <= 0.0) return admin
        val nx = ceil(w / cell).toInt() + 2; val ny = ceil(h / cell).toInt() + 2
        val ox = b[0] - cell; val oy = b[1] - cell
        val mask = ByteArray(nx * ny)
        for (p in admin) fill(mask, nx, ny, ox, oy, cell, listOf(p.outer.map { PlaceFootprint.toWorld(it) }) + p.holes.map { r -> r.map { PlaceFootprint.toWorld(it) } }, ADMIN)
        for (o in ocean) {
            if (o.maxX < b[0] || o.minX > b[2] || o.maxY < b[1] || o.minY > b[3]) continue
            fill(mask, nx, ny, ox, oy, cell, listOf(o.outer) + o.holes, if (o.cls == "ocean") SEA else LAKE)
        }
        floodLakes(mask, nx, ny)
        var adminCells = 0; var seaCells = 0
        for (m in mask) { val v = m.toInt(); if ((v and ADMIN) != 0) { adminCells++; if ((v and SEA) != 0) seaCells++ } }
        if (seaCells == 0 || adminCells == 0) return admin
        fun isLand(i: Int, j: Int) = i in 0 until nx && j in 0 until ny && (mask[j * nx + i].toInt() and 3) == ADMIN
        val rings = trace(nx, ny, ::isLand)
        val tpl = admin.first()
        val shaped = rings.mapNotNull { r ->
            val world = r.map { Pt(ox + it.first * cell, oy + it.second * cell) }
            val a = PlaceFootprint.signedArea(world)
            if (abs(a) < 16 * cell * cell) null else simplify(world, cell * 0.8) to a
        }.filter { it.first.size >= 3 }
        if (shaped.isEmpty()) return emptyList()
        val outerSign = shaped.maxBy { abs(it.second) }.second >= 0
        val outers = shaped.filter { (it.second >= 0) == outerSign }.sortedByDescending { abs(it.second) }.take(MAX_RINGS)
        val holes = shaped.filter { (it.second >= 0) != outerSign }
        return outers.map { o ->
            val mine = holes.filter { hl -> PlaceFootprint.ringContains(o.first, hl.first[0]) && abs(hl.second) < abs(o.second) }
            RemoteArea(o.first.map { PlaceFootprint.toLatLng(it) }, mine.map { hl -> hl.first.map { PlaceFootprint.toLatLng(it) } }, tpl.name, tpl.typeText, tpl.featureId, tpl.aliases)
        }
    }

    /** A lake or dock that touches the sea (within two cells: two polygon sources rarely share an edge exactly) is sea too, one that
     *  does not stays land. Stockholm's inner waters are lake polygons that open into the Baltic;
     *  a lake in the hills is not outlined. */
    private fun floodLakes(mask: ByteArray, nx: Int, ny: Int) {
        if (mask.none { (it.toInt() and LAKE) != 0 }) return
        var stack = IntArray(1 shl 14); var n = 0
        fun push(i: Int) { if (n == stack.size) stack = stack.copyOf(n * 2); stack[n++] = i }
        fun lakeNear(x: Int, y: Int, visit: Boolean): Boolean {
            for (dy in -2..2) for (dx in -2..2) {
                val xx = x + dx; val yy = y + dy
                if (xx !in 0 until nx || yy !in 0 until ny) continue
                val k = yy * nx + xx
                val v = mask[k].toInt()
                if ((v and LAKE) != 0 && (v and SEA) == 0) {
                    if (!visit) return true
                    mask[k] = (v or SEA).toByte(); push(k)
                }
            }
            return false
        }
        for (y in 0 until ny) for (x in 0 until nx) { if ((mask[y * nx + x].toInt() and SEA) != 0 && lakeNear(x, y, false)) push(y * nx + x) }
        while (n > 0) { val i = stack[--n]; lakeNear(i % nx, i / nx, true) }
    }

    /** Douglas-Peucker on an open ring: within [tol] of the line, the cell staircase of a diagonal shore becomes one segment. */
    private fun simplify(ring: List<Pt>, tol: Double): List<Pt> {
        if (ring.size < 4) return ring
        val keep = BooleanArray(ring.size)
        keep[0] = true; keep[ring.size - 1] = true
        val stack = ArrayList<IntArray>()
        stack += intArrayOf(0, ring.size - 1)
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeAt(stack.size - 1)
            var far = -1; var farD = tol
            val dx = ring[b].x - ring[a].x; val dy = ring[b].y - ring[a].y
            val l2 = dx * dx + dy * dy
            for (i in a + 1 until b) {
                val t = if (l2 == 0.0) 0.0 else (((ring[i].x - ring[a].x) * dx + (ring[i].y - ring[a].y) * dy) / l2).coerceIn(0.0, 1.0)
                val d = Math.hypot(ring[a].x + t * dx - ring[i].x, ring[a].y + t * dy - ring[i].y)
                if (d > farD) { farD = d; far = i }
            }
            if (far >= 0) { keep[far] = true; stack += intArrayOf(a, far); stack += intArrayOf(far, b) }
        }
        return ring.filterIndexed { i, _ -> keep[i] }
    }

    /** Scanline even-odd fill of [rings] (outer ring plus holes of one polygon) into [bit] of the cells whose centers fall inside. */
    private fun fill(mask: ByteArray, nx: Int, ny: Int, ox: Double, oy: Double, cell: Double, rings: List<List<Pt>>, bit: Int) {
        val rows = arrayOfNulls<ArrayList<Double>>(ny)
        for (r in rings) {
            if (r.size < 3) continue
            for (i in r.indices) {
                val a = r[i]; val c = r[(i + 1) % r.size]
                if (a.y == c.y) continue
                val lo = min(a.y, c.y); val hi = max(a.y, c.y)
                // rows whose center line (oy + (j + 0.5) * cell) is in [lo, hi)
                val j0 = max(0, ceil((lo - oy) / cell - 0.5).toInt()); val j1 = min(ny - 1, ceil((hi - oy) / cell - 0.5).toInt() - 1)
                for (j in j0..j1) {
                    val y = oy + (j + 0.5) * cell
                    (rows[j] ?: ArrayList<Double>().also { rows[j] = it }).add(a.x + (y - a.y) / (c.y - a.y) * (c.x - a.x))
                }
            }
        }
        for (j in 0 until ny) {
            val xs = rows[j] ?: continue
            xs.sort()
            var k = 0
            while (k + 1 < xs.size) {
                val i0 = max(0, ceil((xs[k] - ox) / cell - 0.5).toInt()); val i1 = min(nx - 1, ceil((xs[k + 1] - ox) / cell - 0.5).toInt() - 1)
                for (i in i0..i1) mask[j * nx + i] = (mask[j * nx + i].toInt() or bit).toByte()
                k += 2
            }
        }
    }

    /** Crack following: every edge between a land cell and a non-land cell, joined into closed rings of cell corners (x, y in
     *  cells). Land stays on one side of each directed edge, so outer rings and holes wind opposite ways; at a corner where two
     *  land cells only touch diagonally the walk turns toward its own land, which keeps them two rings. */
    private fun trace(nx: Int, ny: Int, land: (Int, Int) -> Boolean): List<List<Pair<Int, Int>>> {
        val stride = nx + 1
        val out = HashMap<Int, Int>() // corner -> bitmask of outgoing directions (0 E, 1 S, 2 W, 3 N)
        fun add(x: Int, y: Int, d: Int) { val k = y * stride + x; out[k] = (out[k] ?: 0) or (1 shl d) }
        for (j in 0 until ny) for (i in 0 until nx) {
            if (!land(i, j)) continue
            if (!land(i, j - 1)) add(i, j, 0)
            if (!land(i + 1, j)) add(i + 1, j, 1)
            if (!land(i, j + 1)) add(i + 1, j + 1, 2)
            if (!land(i - 1, j)) add(i, j + 1, 3)
        }
        val dx = intArrayOf(1, 0, -1, 0); val dy = intArrayOf(0, 1, 0, -1)
        val rings = ArrayList<List<Pair<Int, Int>>>()
        while (out.isNotEmpty()) {
            val startKey = out.keys.first()
            var d = Integer.numberOfTrailingZeros(out.getValue(startKey))
            var x = startKey % stride; var y = startKey / stride
            val ring = ArrayList<Pair<Int, Int>>()
            ring += x to y
            while (true) {
                val k = y * stride + x
                val left = (out.getValue(k) and (1 shl d).inv())
                if (left == 0) out.remove(k) else out[k] = left
                x += dx[d]; y += dy[d]
                val nk = y * stride + x
                if (nk == startKey) break
                val m = out[nk] ?: break
                val nd = listOf((d + 1) % 4, d, (d + 3) % 4).firstOrNull { (m and (1 shl it)) != 0 } ?: break
                if (nd != d) ring += x to y
                d = nd
            }
            if (ring.size >= 3) rings += ring
        }
        return rings
    }
}
