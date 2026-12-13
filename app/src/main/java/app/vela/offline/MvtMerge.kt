package app.vela.offline

import java.io.ByteArrayOutputStream

/**
 * Joins vector tiles (Mapbox Vector Tile 2.x) of the same z/x/y from several region files into
 * one tile, so a tile across the border between two downloaded regions draws both sides (#902).
 *
 * A tile is a list of layers. A layer that only one tile has is copied as it is. A layer name
 * that several tiles have becomes one layer: the keys and values tables are joined, and each
 * later tile's features have their tag indexes moved onto the joined tables. Geometry is copied
 * byte for byte. Two tiles cannot simply be put one after the other: a reader keeps only the
 * first layer of a name.
 *
 * A layer whose extent or version differs from the first one of its name is kept from the first
 * tile only.
 */
object MvtMerge {
    private class Layer(
        val name: String,
        val version: Long,
        val extent: Long,
        val keys: List<String>,
        val values: List<ByteArray>,
        val features: List<ByteArray>,
        val raw: ByteArray,
    )

    /** The tiles joined into one, or the only non-empty one as it is. Null when none can be read. */
    fun merge(tiles: List<ByteArray>): ByteArray? {
        val usable = tiles.filter { it.isNotEmpty() }
        if (usable.isEmpty()) return null
        if (usable.size == 1) return usable[0]
        val readable = usable.mapNotNull { t -> runCatching { layers(t) }.getOrNull()?.let { t to it } }
        if (readable.isEmpty()) return null
        if (readable.size == 1) return readable[0].first
        val parsed = readable.map { it.second }
        val order = LinkedHashMap<String, MutableList<Layer>>()
        for (tile in parsed) for (l in tile) order.getOrPut(l.name) { ArrayList() } += l
        val out = ByteArrayOutputStream()
        for ((_, group) in order) {
            val body = if (group.size == 1) group[0].raw else joined(group)
            writeTag(out, 3, 2)
            writeVarint(out, body.size.toLong())
            out.write(body)
        }
        return out.toByteArray()
    }

    private fun joined(group: List<Layer>): ByteArray {
        val first = group[0]
        val same = group.filter { it.extent == first.extent && it.version == first.version }
        val keys = ArrayList(first.keys)
        val keyAt = HashMap<String, Int>().apply { first.keys.forEachIndexed { i, k -> putIfAbsent(k, i) } }
        val values = ArrayList(first.values)
        val valueAt = HashMap<String, Int>().apply { first.values.forEachIndexed { i, v -> putIfAbsent(v.toKey(), i) } }
        val features = ArrayList<ByteArray>(first.features)
        for (l in same.drop(1)) {
            val kMap = IntArray(l.keys.size) { i -> keyAt.getOrPut(l.keys[i]) { keys += l.keys[i]; keys.size - 1 } }
            val vMap = IntArray(l.values.size) { i ->
                val k = l.values[i].toKey()
                valueAt.getOrPut(k) { values += l.values[i]; values.size - 1 }
            }
            for (f in l.features) retag(f, kMap, vMap)?.let { features += it }
        }
        val out = ByteArrayOutputStream()
        writeTag(out, 15, 0); writeVarint(out, first.version)
        val name = first.name.toByteArray()
        writeTag(out, 1, 2); writeVarint(out, name.size.toLong()); out.write(name)
        for (f in features) { writeTag(out, 2, 2); writeVarint(out, f.size.toLong()); out.write(f) }
        for (k in keys) { val b = k.toByteArray(); writeTag(out, 3, 2); writeVarint(out, b.size.toLong()); out.write(b) }
        for (v in values) { writeTag(out, 4, 2); writeVarint(out, v.size.toLong()); out.write(v) }
        writeTag(out, 5, 0); writeVarint(out, first.extent)
        return out.toByteArray()
    }

    /** [f] with its tags (field 2, packed key/value index pairs) moved onto the joined tables.
     *  Null for a feature whose tags point outside its own layer's tables. */
    private fun retag(f: ByteArray, kMap: IntArray, vMap: IntArray): ByteArray? {
        val out = ByteArrayOutputStream()
        val r = Reader(f)
        while (r.more()) {
            val tag = r.varint()
            val field = (tag shr 3).toInt()
            val wire = (tag and 7).toInt()
            if (field == 2 && wire == 2) {
                val packed = Reader(r.bytes(r.varint().toInt()))
                val tags = ByteArrayOutputStream()
                var i = 0
                while (packed.more()) {
                    val idx = packed.varint().toInt()
                    val moved = if (i % 2 == 0) kMap.getOrNull(idx) else vMap.getOrNull(idx)
                    writeVarint(tags, (moved ?: return null).toLong())
                    i++
                }
                writeTag(out, 2, 2); writeVarint(out, tags.size().toLong()); tags.writeTo(out)
            } else r.copyField(wire, tag, out)
        }
        return out.toByteArray()
    }

    private fun layers(tile: ByteArray): List<Layer> {
        val r = Reader(tile)
        val out = ArrayList<Layer>()
        while (r.more()) {
            val tag = r.varint()
            val wire = (tag and 7).toInt()
            if ((tag shr 3).toInt() == 3 && wire == 2) out += layer(r.bytes(r.varint().toInt()))
            else r.skip(wire)
        }
        return out
    }

    private fun layer(raw: ByteArray): Layer {
        val r = Reader(raw)
        var name = ""
        var version = 1L
        var extent = 4096L
        val keys = ArrayList<String>()
        val values = ArrayList<ByteArray>()
        val features = ArrayList<ByteArray>()
        while (r.more()) {
            val tag = r.varint()
            val wire = (tag and 7).toInt()
            when ((tag shr 3).toInt() to wire) {
                1 to 2 -> name = String(r.bytes(r.varint().toInt()))
                2 to 2 -> features += r.bytes(r.varint().toInt())
                3 to 2 -> keys += String(r.bytes(r.varint().toInt()))
                4 to 2 -> values += r.bytes(r.varint().toInt())
                5 to 0 -> extent = r.varint()
                15 to 0 -> version = r.varint()
                else -> r.skip(wire)
            }
        }
        return Layer(name, version, extent, keys, values, features, raw)
    }

    private fun ByteArray.toKey(): String = java.util.Base64.getEncoder().encodeToString(this)

    private fun writeTag(out: ByteArrayOutputStream, field: Int, wire: Int) = writeVarint(out, (field.toLong() shl 3) or wire.toLong())

    internal fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private class Reader(private val b: ByteArray) {
        private var i = 0
        fun more() = i < b.size
        fun varint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                if (i >= b.size) throw IllegalStateException("truncated varint")
                val c = b[i++].toInt() and 0xFF
                result = result or ((c and 0x7F).toLong() shl shift)
                if (c and 0x80 == 0) return result
                shift += 7
                if (shift > 63) throw IllegalStateException("varint too long")
            }
        }
        fun bytes(n: Int): ByteArray {
            if (n < 0 || i + n > b.size) throw IllegalStateException("truncated field")
            return b.copyOfRange(i, i + n).also { i += n }
        }
        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> bytes(8)
                2 -> bytes(varint().toInt())
                5 -> bytes(4)
                else -> throw IllegalStateException("wire type $wire")
            }
        }
        /** The rest of a field whose tag was read, written to [out] with its tag. */
        fun copyField(wire: Int, tag: Long, out: ByteArrayOutputStream) {
            writeVarint(out, tag)
            when (wire) {
                0 -> writeVarint(out, varint())
                1 -> out.write(bytes(8))
                2 -> { val body = bytes(varint().toInt()); writeVarint(out, body.size.toLong()); out.write(body) }
                5 -> out.write(bytes(4))
                else -> throw IllegalStateException("wire type $wire")
            }
        }
    }
}
