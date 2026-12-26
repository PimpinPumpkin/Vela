package app.vela.core.gtiles

import kotlin.math.floor

/** Shapes in the units of one tile of Google's ([z], [x], [y], [extent] units wide, y down), ready to go into tiles of the map
 *  ([GMapTile]). Never changed once made. */
class GShapes(val z: Int, val x: Int, val y: Int, val extent: Int, val list: List<Shape>) {
    /**
     * [form]: 1 a point, 2 lines, 3 one polygon, its outer ring first. [kind]: the value of the property `c`. [tags]: further properties, texts and whole
     * numbers from 0. [whole]: a line that is never cut, the path a name is written along.
     */
    class Shape(val kind: String, val form: Int, val parts: List<IntArray>, val tags: List<Pair<String, Any>> = emptyList(), val whole: Boolean = false) {
        val x0: Int; val y0: Int; val x1: Int; val y1: Int
        init {
            var a = Int.MAX_VALUE; var b = Int.MAX_VALUE; var c = Int.MIN_VALUE; var d = Int.MIN_VALUE
            for (p in parts) for (i in 0 until p.size - 1 step 2) { a = minOf(a, p[i]); c = maxOf(c, p[i]); b = minOf(b, p[i + 1]); d = maxOf(d, p[i + 1]) }
            x0 = a; y0 = b; x1 = c; y1 = d
        }
    }

    private val x0 = list.minOfOrNull { it.x0 } ?: 0
    private val y0 = list.minOfOrNull { it.y0 } ?: 0
    private val x1 = list.maxOfOrNull { it.x1 } ?: 0
    private val y1 = list.maxOfOrNull { it.y1 } ?: 0
    /** About as long as the same shapes are as GeoJSON text: what is kept and drawn at a time is counted in it. */
    val size: Int = list.sumOf { s -> 100 + 20 * s.tags.size + s.parts.sumOf { it.size } * 13 }
    /** The same for the same shapes, whenever they were read. */
    val sum: Int = list.fold(31 * (31 * z + x) + y) { h, s -> 31 * (31 * (31 * h + s.kind.hashCode()) + s.tags.hashCode()) + s.parts.fold(1) { a, p -> 31 * a + p.contentHashCode() } }

    /** Whether something of it reaches the map tile [tz]/[tx]/[ty] or its rim. */
    fun near(tz: Int, tx: Int, ty: Int): Boolean = list.isNotEmpty() && Frame(this, tz, tx, ty).reaches(x0, y0, x1, y1)

    /** From the units of [g] to those of a map tile. */
    internal class Frame(g: GShapes, tz: Int, tx: Int, ty: Int) {
        private val n = Math.scalb(1.0, g.z - tz) // tiles of Google's zoom across one of the map's
        val scale = GMapTile.UNITS / (g.extent * n)
        val dx = (g.x - tx * n) * GMapTile.UNITS / n
        val dy = (g.y - ty * n) * GMapTile.UNITS / n
        fun reaches(x0: Int, y0: Int, x1: Int, y1: Int) =
            dx + scale * x1 >= -GMapTile.RIM && dx + scale * x0 <= GMapTile.UNITS + GMapTile.RIM && dy + scale * y1 >= -GMapTile.RIM && dy + scale * y0 <= GMapTile.UNITS + GMapTile.RIM
        fun holds(x0: Int, y0: Int, x1: Int, y1: Int) =
            dx + scale * x0 >= -GMapTile.RIM && dx + scale * x1 <= GMapTile.UNITS + GMapTile.RIM && dy + scale * y0 >= -GMapTile.RIM && dy + scale * y1 <= GMapTile.UNITS + GMapTile.RIM
    }
}

/**
 * Writes a tile of the map (a Mapbox Vector Tile) out of [GShapes], so the engine reads each piece of ground once and never again
 * while it stays the same. What lies across a tile's edge goes into both tiles and is cut [RIM] beyond the edge, out of sight;
 * a point stands in one tile only, and so does a name's path, uncut: in the tile that holds its middle, where the name is written.
 * All shapes go into the layer [LAYER], each with its kind as the property `c` and its [GShapes.Shape.tags].
 */
object GMapTile {
    /** A tile's width: the engine's own unit. */
    const val UNITS = 8192
    /** 16 dp at the tile's own zoom: wider than half of any line drawn from these tiles. */
    internal const val RIM = 256
    const val LAYER = "a"

    /** The map tile [z]/[x]/[y]. Empty when nothing lies there. */
    fun make(z: Int, x: Int, y: Int, of: List<GShapes>): ByteArray {
        val keys = LinkedHashMap<String, Int>(); val values = LinkedHashMap<Any, Int>()
        val feats = Proto(); val geom = Proto(); val tags = Proto(); val feat = Proto()
        val pen = Pen(geom)
        for (g in of) {
            if (!g.near(z, x, y)) continue
            val f = GShapes.Frame(g, z, x, y)
            for (s in g.list) {
                if (!f.reaches(s.x0, s.y0, s.x1, s.y1)) continue
                geom.size = 0; pen.x = 0; pen.y = 0
                val all = f.holds(s.x0, s.y0, s.x1, s.y1)
                for ((i, p) in s.parts.withIndex()) {
                    if (s.form == 3) {
                        val q = moved(p, f)
                        if (!pen.ring(if (all) q else ring(q), outer = i == 0) && i == 0) break // no outer ring left: no holes either
                    } else if (s.form == 1) {
                        val at = moved(p, f)
                        if (home(at[0], at[1])) pen.point(round(at[0]), round(at[1]))
                    } else if (s.whole) {
                        val m = GStreets.middle(p)
                        if (home(f.dx + f.scale * m[0], f.dy + f.scale * m[1])) pen.line(moved(p, f))
                    } else if (all) pen.line(moved(p, f))
                    else lines(moved(p, f)) { pen.line(it) }
                }
                if (geom.size == 0) continue
                tags.size = 0
                fun tag(key: String, value: Any) { tags.varint(keys.getOrPut(key) { keys.size }.toLong()); tags.varint(values.getOrPut(value) { values.size }.toLong()) }
                tag("c", s.kind)
                for ((key, value) in s.tags) tag(key, value)
                feat.size = 0
                feat.field(2, tags); feat.varint(3L shl 3); feat.varint(s.form.toLong()); feat.field(4, geom)
                feats.field(2, feat)
            }
        }
        if (feats.size == 0) return ByteArray(0)
        val layer = Proto()
        layer.varint(15L shl 3); layer.varint(2L) // version 2: polygons are taken as they are, not joined and cut again
        layer.text(1, LAYER)
        layer.raw(feats.buf, 0, feats.size)
        for (k in keys.keys) layer.text(3, k)
        val value = Proto()
        for (v in values.keys) {
            value.size = 0
            if (v is Int) { value.varint(5L shl 3); value.varint(v.toLong()) } else value.text(1, v.toString())
            layer.field(4, value)
        }
        layer.varint(5L shl 3); layer.varint(UNITS.toLong())
        return Proto().apply { field(3, layer) }.bytes()
    }

    private fun home(x: Double, y: Double) = x >= 0 && x < UNITS && y >= 0 && y < UNITS
    private fun round(v: Double) = floor(v + 0.5).toInt()
    private fun moved(p: IntArray, f: GShapes.Frame) = DoubleArray(p.size and 1.inv()) { if (it % 2 == 0) f.dx + f.scale * p[it] else f.dy + f.scale * p[it] }

    /** Protocol buffer bytes. */
    private class Proto {
        var buf = ByteArray(64); var size = 0
        private fun need(n: Int) { if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n)) }
        fun varint(v0: Long) { var v = v0; need(10); while (v and 0x7fL.inv() != 0L) { buf[size++] = ((v and 0x7f) or 0x80).toByte(); v = v ushr 7 }; buf[size++] = v.toByte() }
        fun raw(src: ByteArray, from: Int, to: Int) { val n = to - from; need(n); System.arraycopy(src, from, buf, size, n); size += n }
        fun field(f: Int, msg: Proto) { varint(((f shl 3) or 2).toLong()); varint(msg.size.toLong()); raw(msg.buf, 0, msg.size) }
        fun text(f: Int, s: String) { val b = s.toByteArray(Charsets.UTF_8); varint(((f shl 3) or 2).toLong()); varint(b.size.toLong()); raw(b, 0, b.size) }
        fun bytes() = buf.copyOf(size)
    }

    /** The drawing commands of one shape; points that fall together are one. */
    private class Pen(val to: Proto) {
        var x = 0; var y = 0
        private var pts = IntArray(64); private var n = 0
        private fun go(nx: Int, ny: Int) { val dx = nx - x; val dy = ny - y; to.varint(((dx shl 1) xor (dx shr 31)).toLong() and 0xffffffffL); to.varint(((dy shl 1) xor (dy shr 31)).toLong() and 0xffffffffL); x = nx; y = ny }
        private fun take(p: DoubleArray) {
            n = 0
            if (pts.size < p.size) pts = IntArray(p.size * 2)
            for (i in 0 until p.size - 1 step 2) {
                val a = round(p[i]); val b = round(p[i + 1])
                if (n > 0 && pts[n - 2] == a && pts[n - 1] == b) continue
                pts[n++] = a; pts[n++] = b
            }
        }
        private fun put() {
            to.varint(9); go(pts[0], pts[1])
            to.varint(((n / 2 - 1) shl 3 or 2).toLong())
            for (i in 2 until n step 2) go(pts[i], pts[i + 1])
        }
        fun point(a: Int, b: Int) { to.varint(9); go(a, b) }
        fun line(p: DoubleArray) { take(p); if (n >= 4) put() }
        /**
         * False when nothing of the ring is left. The winding says what a ring is: [outer] ones are written with a positive area
         * and holes with a negative one, whichever way they came.
         */
        fun ring(p: DoubleArray, outer: Boolean): Boolean {
            take(p)
            while (n >= 4 && pts[0] == pts[n - 2] && pts[1] == pts[n - 1]) n -= 2
            if (n < 6) return false
            var area = 0L
            var j = n - 2
            for (i in 0 until n step 2) { area += pts[j].toLong() * pts[i + 1] - pts[i].toLong() * pts[j + 1]; j = i }
            if (area == 0L) return false
            if ((area > 0) != outer) {
                var a = 0; var b = n - 2
                while (a < b) {
                    val px = pts[a]; val py = pts[a + 1]
                    pts[a] = pts[b]; pts[a + 1] = pts[b + 1]; pts[b] = px; pts[b + 1] = py
                    a += 2; b -= 2
                }
            }
            put(); to.varint(15)
            return true
        }
    }

    private const val LOW = -RIM.toDouble()
    private const val HIGH = (UNITS + RIM).toDouble()

    /** A ring cut to the tile and its rim, one side after the other. */
    private fun ring(p: DoubleArray): DoubleArray {
        var r = p
        for (side in 0..3) {
            val axis = side / 2; val low = side % 2 == 0
            val n = r.size / 2
            if (n == 0) return r
            val out = DoubleArray(r.size * 2 + 4); var o = 0
            fun depth(i: Int) = if (low) r[2 * i + axis] - LOW else HIGH - r[2 * i + axis]
            var j = n - 1
            for (i in 0 until n) {
                val a = depth(j); val b = depth(i)
                if ((a < 0) != (b < 0)) { val f = a / (a - b); for (k in 0..1) out[o++] = r[2 * j + k] + f * (r[2 * i + k] - r[2 * j + k]) }
                if (b >= 0) { out[o++] = r[2 * i]; out[o++] = r[2 * i + 1] }
                j = i
            }
            r = out.copyOf(o)
        }
        return r
    }

    /** The parts of a line in the tile and its rim. */
    private inline fun lines(p: DoubleArray, each: (DoubleArray) -> Unit) {
        var run = DoubleArray(p.size + 2); var n = 0
        for (i in 0 until p.size - 3 step 2) {
            val x = p[i]; val y = p[i + 1]; val dx = p[i + 2] - x; val dy = p[i + 3] - y
            var a = 0.0; var b = 1.0
            for (side in 0..3) {
                val d = when (side) { 0 -> -dx; 1 -> dx; 2 -> -dy; else -> dy }
                val q = when (side) { 0 -> x - LOW; 1 -> HIGH - x; 2 -> y - LOW; else -> HIGH - y }
                if (d == 0.0) { if (q < 0) { a = 1.0; b = 0.0 } } else if (d < 0) a = maxOf(a, q / d) else b = minOf(b, q / d)
            }
            if (a >= b) { if (n >= 4) each(run.copyOf(n)); n = 0; continue }
            if (a > 0 || n == 0) { if (n >= 4) each(run.copyOf(n)); run[0] = x + a * dx; run[1] = y + a * dy; n = 2 }
            if (run.size < n + 2) run = run.copyOf(run.size * 2)
            run[n++] = x + b * dx; run[n++] = y + b * dy
            if (b < 1) { if (n >= 4) each(run.copyOf(n)); n = 0 }
        }
        if (n >= 4) each(run.copyOf(n))
    }
}
