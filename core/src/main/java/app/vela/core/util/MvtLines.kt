package app.vela.core.util

import app.vela.core.model.LatLng
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/**
 * The line features of ONE layer of a vector tile, with their properties, read straight from the
 * protobuf (Tile.layers 3 -> Layer name 1, features 2, keys 3, values 4, extent 5 -> Feature tags
 * 2, type 3, geometry 4). For data Vela reads itself instead of mounting on the map: a mounted
 * source loads every tile the tilted view covers, where a lookup under the car needs one.
 */
object MvtLines {
    class Line(val props: Map<String, String>, val points: List<LatLng>)

    /** A line in the tile's own units, [extent] to a side: `x0, y0, x1, y1, ...`. */
    class Raw(val props: Map<String, String>, val xy: IntArray, val extent: Int)

    fun decode(raw: ByteArray, z: Int, x: Int, y: Int, layer: String): List<Line> {
        val n = (1 shl z).toDouble()
        fun toLatLng(gx: Int, gy: Int, extent: Int): LatLng {
            val lng = (x + gx.toDouble() / extent) / n * 360.0 - 180.0
            val my = PI * (1 - 2 * (y + gy.toDouble() / extent) / n)
            return LatLng(Math.toDegrees(atan(sinh(my))), lng)
        }
        return decodeRaw(raw, layer).map { r ->
            Line(r.props, List(r.xy.size / 2) { toLatLng(r.xy[2 * it], r.xy[2 * it + 1], r.extent) })
        }
    }

    /** The lines of [layer] as the tile holds them, for work in the tile's own grid. With [want], only
     *  the features whose properties it takes: the rest are left out before their geometry is read. */
    fun decodeRaw(raw: ByteArray, layer: String, want: ((Map<String, String>) -> Boolean)? = null): List<Raw> {
        val b = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte())
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() } else raw
        val out = ArrayList<Raw>()
        val tile = Pb(b, 0, b.size)
        while (tile.more()) {
            val key = tile.key()
            if (key == bytesKey(3)) tile.field { start, end -> readLayer(b, start, end, layer, want, out) }
            else tile.skip(key and 7)
        }
        return out
    }

    private fun readLayer(b: ByteArray, s: Int, e: Int, layer: String, want: ((Map<String, String>) -> Boolean)?, out: MutableList<Raw>) {
        var name = ""
        var features = IntArray(256) // from, to
        var count = 0
        val keys = ArrayList<String>()
        val values = ArrayList<String?>()
        var extent = 4096
        val p = Pb(b, s, e)
        while (p.more()) {
            when (val key = p.key()) {
                // The name comes first in every tile known, so another layer is left at once.
                bytesKey(1) -> { name = p.string(); if (name != layer) return }
                bytesKey(2) -> p.field { start, end ->
                    if (count == features.size) features = features.copyOf(count * 2)
                    features[count++] = start
                    features[count++] = end
                }
                bytesKey(3) -> keys += p.string()
                bytesKey(4) -> p.field { start, end -> values += readValue(b, start, end) }
                5 shl 3 -> extent = p.varint().toInt()
                else -> p.skip(key and 7)
            }
        }
        if (name != layer) return
        var part = IntArray(64)
        for (i in 0 until count step 2) {
            val f = Pb(b, features[i], features[i + 1])
            var tags = 0; var tagsEnd = 0; var geom = 0; var geomEnd = 0
            var type = 0
            while (f.more()) {
                when (val key = f.key()) {
                    bytesKey(2) -> f.field { start, end -> tags = start; tagsEnd = end }
                    3 shl 3 -> type = f.varint().toInt()
                    bytesKey(4) -> f.field { start, end -> geom = start; geomEnd = end }
                    else -> f.skip(key and 7)
                }
            }
            if (type != 2) continue // lines only
            val props = HashMap<String, String>()
            val t = Pb(b, tags, tagsEnd)
            while (t.more()) {
                val k = keys.getOrNull(t.varint().toInt())
                if (!t.more()) break
                val v = values.getOrNull(t.varint().toInt())
                if (k != null && v != null) props[k] = v
            }
            if (want != null && !want(props)) continue
            // Geometry commands: MoveTo (1) starts a part, LineTo (2) extends it; zigzag deltas.
            val g = Pb(b, geom, geomEnd)
            var cx = 0; var cy = 0
            var n = 0
            while (g.more()) {
                val word = g.varint().toInt()
                val cmd = word and 7
                if (cmd != 1 && cmd != 2) continue
                var k = word ushr 3
                while (k > 0 && g.more()) {
                    val dx = zigzag(g.varint().toInt())
                    if (!g.more()) break
                    cx += dx; cy += zigzag(g.varint().toInt())
                    if (cmd == 1) { if (n >= 4) out += Raw(props, part.copyOf(n), extent); n = 0 }
                    if (n + 2 > part.size) part = part.copyOf(part.size * 2)
                    part[n++] = cx; part[n++] = cy
                    k--
                }
            }
            if (n >= 4) out += Raw(props, part.copyOf(n), extent)
        }
    }

    private fun bytesKey(field: Int) = (field shl 3) or 2

    /** A value as text: strings as they are, numbers printed (a whole number without ".0"). */
    private fun readValue(b: ByteArray, s: Int, e: Int): String? {
        val p = Pb(b, s, e)
        while (p.more()) {
            val key = p.key()
            val field = key ushr 3; val wire = key and 7
            when {
                field == 1 && wire == 2 -> return p.string()
                field == 2 && wire == 5 -> return num(java.lang.Float.intBitsToFloat(p.fixed32()).toDouble())
                field == 3 && wire == 1 -> return num(java.lang.Double.longBitsToDouble(p.fixed64()))
                (field == 4 || field == 5) && wire == 0 -> return p.varint().toString()
                field == 6 && wire == 0 -> return p.varint().let { (it ushr 1) xor -(it and 1) }.toString()
                field == 7 && wire == 0 -> return (p.varint() != 0L).toString()
                else -> p.skip(wire)
            }
        }
        return null
    }

    private fun num(d: Double) = if (d == Math.rint(d) && kotlin.math.abs(d) < 1e15) d.toLong().toString() else d.toString()

    private fun zigzag(n: Int) = (n ushr 1) xor -(n and 1)

    private class Pb(val b: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            if (pos < end) { val c = b[pos].toInt(); if (c >= 0) { pos++; return c.toLong() } }
            var r = 0L; var shift = 0
            while (pos < end) {
                val c = b[pos++].toInt()
                r = r or ((c and 0x7f).toLong() shl shift)
                if (c and 0x80 == 0) break
                shift += 7
            }
            return r
        }
        fun fixed32(): Int { var r = 0; for (i in 0 until 4) r = r or ((b[pos + i].toInt() and 0xff) shl (8 * i)); pos += 4; return r }
        fun fixed64(): Long { var r = 0L; for (i in 0 until 8) r = r or ((b[pos + i].toLong() and 0xff) shl (8 * i)); pos += 8; return r }
        /** The field's number and, in the last three bits, how it is written. */
        fun key(): Int = varint().toInt()
        fun len(): Int = varint().toInt().coerceIn(0, end - pos)
        inline fun <T> field(read: (Int, Int) -> T): T {
            val n = len()
            pos += n
            return read(pos - n, pos)
        }
        fun string() = field { start, end -> b.decodeToString(start, end) }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> pos += 8
                2 -> { val n = len(); pos += n }
                5 -> pos += 4
                else -> pos = end
            }
        }
    }
}
