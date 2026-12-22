package app.vela.core.data.footprint

import java.io.ByteArrayOutputStream

/**
 * Builds small vector tiles for the footprint tests: polygon features with string / bool / int
 * properties, written the way a tile server does (spec winding, delta + zigzag geometry). The real
 * tiles come from `src/test/resources/footprint/` (trimmed OpenFreeMap z14 tiles of Davis and Sacramento).
 */
internal object TileFixtures {
    class Ring(val pts: List<Pair<Int, Int>>, val hole: Boolean = false)
    class Feat(val layer: String, val props: Map<String, Any>, val rings: List<Ring>)

    fun res(name: String): ByteArray =
        TileFixtures::class.java.classLoader!!.getResourceAsStream("footprint/$name")!!.readBytes()

    fun rect(x0: Int, y0: Int, x1: Int, y1: Int, hole: Boolean = false) =
        Ring(listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1), hole)

    fun building(props: Map<String, Any> = emptyMap(), vararg rings: Ring) = Feat("building", props, rings.toList())

    fun encode(vararg feats: Feat): ByteArray {
        val tile = Out()
        for ((name, group) in feats.groupBy { it.layer }) {
            val keys = ArrayList<String>()
            val values = ArrayList<Any>()
            val layer = Out()
            layer.string(1, name)
            for (f in group) {
                val tags = ArrayList<Int>()
                for ((k, v) in f.props) {
                    tags += keys.indexOf(k).let { if (it >= 0) it else { keys += k; keys.size - 1 } }
                    tags += values.indexOf(v).let { if (it >= 0) it else { values += v; values.size - 1 } }
                }
                val feat = Out()
                feat.packed(2, tags)
                feat.uint(3, 3)
                feat.packed(4, geometry(f.rings))
                layer.bytes(2, feat.toBytes())
            }
            keys.forEach { layer.string(3, it) }
            for (v in values) {
                val o = Out()
                when (v) {
                    is String -> o.string(1, v)
                    is Boolean -> o.uint(7, if (v) 1 else 0)
                    is Int -> o.uint(5, v.toLong())
                    else -> error("value type")
                }
                layer.bytes(4, o.toBytes())
            }
            layer.uint(5, 4096)
            layer.uint(15, 2)
            tile.bytes(3, layer.toBytes())
        }
        return tile.toBytes()
    }

    private fun zig(n: Int) = (n shl 1) xor (n shr 31)

    private fun area(r: List<Pair<Int, Int>>): Long {
        var s = 0L
        for (i in r.indices) { val a = r[i]; val b = r[(i + 1) % r.size]; s += a.first.toLong() * b.second - b.first.toLong() * a.second }
        return s
    }

    /** Spec winding in tile coordinates (y down): an exterior ring has positive area, a hole negative. */
    private fun geometry(rings: List<Ring>): List<Int> {
        val g = ArrayList<Int>()
        var cx = 0; var cy = 0
        for (ring in rings) {
            var r = ring.pts
            if ((area(r) > 0) == ring.hole) r = r.reversed()
            g += 1 or (1 shl 3); g += zig(r[0].first - cx); g += zig(r[0].second - cy)
            cx = r[0].first; cy = r[0].second
            g += 2 or ((r.size - 1) shl 3)
            for (k in 1 until r.size) { g += zig(r[k].first - cx); g += zig(r[k].second - cy); cx = r[k].first; cy = r[k].second }
            g += 7 or (1 shl 3)
        }
        return g
    }

    private class Out {
        private val b = ByteArrayOutputStream()
        fun toBytes(): ByteArray = b.toByteArray()
        fun varint(v: Long) {
            var x = v
            while (x >= 0x80) { b.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }
            b.write(x.toInt())
        }
        fun key(f: Int, w: Int) = varint(((f shl 3) or w).toLong())
        fun bytes(f: Int, d: ByteArray) { key(f, 2); varint(d.size.toLong()); b.write(d) }
        fun string(f: Int, s: String) = bytes(f, s.toByteArray(Charsets.UTF_8))
        fun uint(f: Int, v: Long) { key(f, 0); varint(v) }
        fun packed(f: Int, ints: List<Int>) {
            val o = Out()
            ints.forEach { o.varint(it.toLong() and 0xffffffffL) }
            bytes(f, o.toBytes())
        }
    }
}
