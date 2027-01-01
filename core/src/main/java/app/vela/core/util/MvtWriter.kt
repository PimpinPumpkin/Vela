package app.vela.core.util

/**
 * Writes a vector tile (Mapbox Vector Tile 2.1): lines and points with whole-number properties, for
 * tiles Vela makes on the phone. [MvtLines] is the reader. Every layer is [EXTENT] units a side.
 */
class MvtWriter {
    private class Layer {
        val features = Pb()
        val keys = LinkedHashMap<String, Int>()
        val values = LinkedHashMap<Int, Int>()
    }

    private val layers = LinkedHashMap<String, Layer>()

    // Reuse temporary buffers after copying each feature into its layer.
    private val geometry = Pb()
    private val tags = Pb()
    private val scratch = Pb()

    /** A line `x0, y0, x1, y1, ...`; one with fewer than two different points is left out. */
    fun line(layer: String, xy: IntArray, props: Map<String, Int>) {
        val to = scratch.clear()
        var n = 0
        var px = xy[0]; var py = xy[1]
        for (i in 1 until xy.size / 2) {
            val x = xy[2 * i]; val y = xy[2 * i + 1]
            if (x == px && y == py) continue
            to.zigzag(x - px); to.zigzag(y - py)
            px = x; py = y; n++
        }
        if (n == 0) return
        val geom = moveTo(xy[0], xy[1])
        geom.varint((n shl 3) or 2)
        geom.raw(to)
        feature(layer, 2, geom, props)
    }

    fun point(layer: String, x: Int, y: Int, props: Map<String, Int>) = feature(layer, 1, moveTo(x, y), props)

    private fun moveTo(x: Int, y: Int) = geometry.clear().apply {
        varint((1 shl 3) or 1)
        zigzag(x); zigzag(y)
    }

    private fun feature(layer: String, type: Int, geom: Pb, props: Map<String, Int>) {
        val l = layers.getOrPut(layer) { Layer() }
        tags.clear()
        for ((k, v) in props) {
            tags.varint(l.keys.getOrPut(k) { l.keys.size })
            tags.varint(l.values.getOrPut(v) { l.values.size })
        }
        l.features.bytes(2, scratch.clear().apply {
            bytes(2, tags)
            number(3, type)
            bytes(4, geom)
        })
    }

    fun bytes(): ByteArray {
        val tile = Pb()
        for ((name, l) in layers) {
            val p = Pb()
            p.number(15, 2)
            p.text(1, name)
            p.raw(l.features)
            l.keys.keys.forEach { p.text(3, it) }
            l.values.keys.forEach { v -> p.bytes(4, Pb().apply { varint(6 shl 3); zigzag(v) }) }
            p.number(5, EXTENT)
            tile.bytes(3, p)
        }
        return tile.copy()
    }

    private class Pb {
        var b = ByteArray(64)
        var n = 0
        private fun room(k: Int) { if (n + k > b.size) b = b.copyOf(maxOf(b.size * 2, n + k)) }
        fun varint(v: Int) {
            room(5)
            var r = v
            while (r and 0x7f.inv() != 0) { b[n++] = ((r and 0x7f) or 0x80).toByte(); r = r ushr 7 }
            b[n++] = r.toByte()
        }
        fun number(field: Int, v: Int) { varint(field shl 3); varint(v) }
        fun zigzag(v: Int) = varint((v shl 1) xor (v shr 31))
        fun raw(o: Pb) { room(o.n); System.arraycopy(o.b, 0, b, n, o.n); n += o.n }
        fun bytes(field: Int, o: Pb) { varint((field shl 3) or 2); varint(o.n); raw(o) }
        fun text(field: Int, s: String) {
            val t = s.toByteArray()
            varint((field shl 3) or 2); varint(t.size)
            room(t.size); System.arraycopy(t, 0, b, n, t.size); n += t.size
        }
        fun clear() = apply { n = 0 }
        fun copy() = b.copyOf(n)
    }

    companion object { const val EXTENT = 4096 }
}
