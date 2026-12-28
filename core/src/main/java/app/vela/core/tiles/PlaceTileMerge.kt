package app.vela.core.tiles

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

/**
 * Builds one vector map tile out of the four tiles one zoom deeper, with nothing in it but some points of one
 * layer. A basemap carries small place names only from the zoom they are meant for; this gives them to the
 * zoom above ([app.vela.offline.HoodTiles] in the app).
 */
object PlaceTileMerge {
    /** A tile larger than this, packed or not, is not read. */
    const val MAX_TILE_BYTES = 8 shl 20

    /**
     * The four children of tile (z, x, y), child `c` at (2x + c % 2, 2y + c / 2), gzip or plain, null for one that
     * failed or does not exist, merged into ONE tile of zoom z that holds only the point features of layer
     * [layerName] whose string tag [classKey] is in [classes]. Points are rescaled into the parent's frame; a point
     * outside its child's own extent (the buffer, which belongs to a neighbor) is dropped so none appears twice.
     * Every tag of a kept point is kept. Null only when every child is null or unreadable; a tile with nothing in it
     * is zero bytes, which is a valid tile.
     */
    fun mergeUp(children: Array<ByteArray?>, layerName: String, classKey: String, classes: Set<String>): ByteArray? {
        require(children.size == 4) { "children ${children.size}" }
        val keyIds = HashMap<String, Int>(); val valIds = HashMap<String, Int>()
        val keys = Out(); val vals = Out(); val feats = Out()
        var nKeys = 0; var nVals = 0; var nFeats = 0
        var head: ByteArray? = null
        var readable = 0
        val t = Out(); val g = Out(); val feat = Out()
        for (c in 0 until 4) {
            val layers = children[c]?.let { parsed(it) } ?: continue
            readable++
            val layer = layers.firstOrNull { nameOf(it.head) == layerName } ?: continue
            val ox = c % 2; val oy = c / 2
            if (head == null) head = layer.head
            val ck = layer.keyOff.indices.firstOrNull { rawString(layer.src, layer.keyOff[it], layer.keyEnd[it]) == classKey } ?: continue
            val wanted = BooleanArray(layer.valOff.size) { rawString(layer.src, layer.valOff[it], layer.valEnd[it]) in classes }
            val extent = layer.extent
            for (f in layer.feats) {
                var ok = false
                var k = 0
                while (k + 1 < f.tags.size) { if (f.tags[k] == ck && f.tags[k + 1] < wanted.size && wanted[f.tags[k + 1]]) ok = true; k += 2 }
                if (!ok) continue
                t.size = 0
                k = 0
                while (k + 1 < f.tags.size) {
                    val a = f.tags[k]; val v = f.tags[k + 1]
                    if (a < layer.keyOff.size && v < layer.valOff.size) {
                        val ka = String(layer.src, layer.keyOff[a], layer.keyEnd[a] - layer.keyOff[a], Charsets.ISO_8859_1)
                        val va = String(layer.src, layer.valOff[v], layer.valEnd[v] - layer.valOff[v], Charsets.ISO_8859_1)
                        val ki = keyIds.getOrPut(ka) { keys.raw(layer.src, layer.keyOff[a], layer.keyEnd[a]); nKeys++ }
                        val vi = valIds.getOrPut(va) { vals.raw(layer.src, layer.valOff[v], layer.valEnd[v]); nVals++ }
                        t.varint(ki.toLong()); t.varint(vi.toLong())
                    }
                    k += 2
                }
                var i = 0
                while (i + 1 < f.xy.size) {
                    val x = f.xy[i]; val y = f.xy[i + 1]; i += 2
                    if (x < 0 || x >= extent || y < 0 || y >= extent) continue
                    val px = (x + ox * extent) / 2; val py = (y + oy * extent) / 2
                    feat.size = 0
                    feat.raw(f.head, 0, f.head.size)
                    if (t.size > 0) feat.field(2, t)
                    g.size = 0; g.varint(1L or (1L shl 3)); g.varint(zze(px).toLong() and 0xffffffffL); g.varint(zze(py).toLong() and 0xffffffffL)
                    feat.field(4, g)
                    feats.field(2, feat)
                    nFeats++
                }
            }
        }
        if (readable == 0) return null
        if (nFeats == 0 || head == null) return ByteArray(0)
        val l = Out()
        l.raw(head, 0, head.size)
        l.raw(keys.buf, 0, keys.size); l.raw(vals.buf, 0, vals.size); l.raw(feats.buf, 0, feats.size)
        val out = Out(); out.field(3, l)
        return out.bytes()
    }

    /** Field 1 (name) of a layer head. */
    private fun nameOf(head: ByteArray): String? {
        val r = Reader(head, 0, head.size)
        while (r.more()) {
            val key = r.varint().toInt()
            if (key == (1 shl 3 or 2)) { val len = r.varint().toInt(); return String(head, r.pos, len) } else r.skip(key and 7)
        }
        return null
    }

    /** The string inside a key (field 3) or value (field 4, string_value) entry spanning [from, to) of [b]; null if it holds none. */
    private fun rawString(b: ByteArray, from: Int, to: Int): String? {
        val r = Reader(b, from, to)
        val tag = r.varint().toInt(); val len = r.varint().toInt()
        if (tag == (3 shl 3 or 2)) return String(b, r.pos, len)
        if (r.varint().toInt() != (1 shl 3 or 2)) return null // a value that is not a string
        val n = r.varint().toInt()
        return String(b, r.pos, n)
    }

    /** Unpacked under [MAX_TILE_BYTES] and read, or null (too big, bad gzip, malformed). */
    private fun parsed(tile: ByteArray): List<Layer>? = runCatching {
        val packed = tile.size > 1 && tile[0] == 0x1f.toByte() && tile[1] == 0x8b.toByte()
        val raw = if (packed) GZIPInputStream(ByteArrayInputStream(tile)).use { readAtMost(it) } ?: return null else tile
        if (raw.size > MAX_TILE_BYTES) null else parse(raw)
    }.getOrNull()

    /** The whole stream, or null once it passes [MAX_TILE_BYTES]. */
    fun readAtMost(stream: java.io.InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = stream.read(buf)
            if (n < 0) return out.toByteArray()
            out.write(buf, 0, n)
            if (out.size() > MAX_TILE_BYTES) return null
        }
    }

    /** [head] is every field but tags and geometry, as it came; [xy] the points in tile units. */
    internal class Feat(val head: ByteArray, val tags: IntArray, val type: Int, val xy: IntArray)

    /** Offsets of the key and value entries in [src]; [head] is the layer's own fields. */
    internal class Layer(
        val src: ByteArray, val head: ByteArray, val extent: Int,
        val keyOff: IntArray, val keyEnd: IntArray, val valOff: IntArray, val valEnd: IntArray,
        val feats: List<Feat>,
    )

    internal fun parse(b: ByteArray): List<Layer> {
        val out = ArrayList<Layer>()
        val r = Reader(b, 0, b.size)
        while (r.more()) {
            val key = r.varint().toInt()
            if (key == (3 shl 3 or 2)) { val len = r.varint().toInt(); out += parseLayer(b, r.pos, r.pos + len); r.pos += len } else r.skip(key and 7)
        }
        return out
    }

    private fun parseLayer(b: ByteArray, from: Int, to: Int): Layer {
        val head = Out()
        var extent = 4096
        val ko = IntList(); val ke = IntList(); val vo = IntList(); val ve = IntList()
        val feats = ArrayList<Feat>()
        val r = Reader(b, from, to)
        while (r.more()) {
            val st = r.pos
            val key = r.varint().toInt(); val f = key ushr 3; val wt = key and 7
            when {
                f == 2 && wt == 2 -> { val len = r.varint().toInt(); parseFeature(b, r.pos, r.pos + len)?.let { feats += it }; r.pos += len }
                f == 3 && wt == 2 -> { r.skip(wt); ko.add(st); ke.add(r.pos) }
                f == 4 && wt == 2 -> { r.skip(wt); vo.add(st); ve.add(r.pos) }
                else -> {
                    if (f == 5 && wt == 0) { extent = r.varint().toInt() } else r.skip(wt)
                    head.raw(b, st, r.pos)
                }
            }
        }
        return Layer(b, head.bytes(), extent, ko.toArray(), ke.toArray(), vo.toArray(), ve.toArray(), feats)
    }

    /** A point feature, or null for a line or an area. */
    private fun parseFeature(b: ByteArray, from: Int, to: Int): Feat? {
        val head = Out()
        var tags = IntArray(0); var type = 0
        var geometry: Reader? = null
        val r = Reader(b, from, to)
        while (r.more()) {
            val st = r.pos
            val key = r.varint().toInt(); val f = key ushr 3; val wt = key and 7
            when {
                f == 4 && wt == 2 -> { val len = r.varint().toInt(); geometry = Reader(b, r.pos, r.pos + len); r.pos += len }
                f == 2 && wt == 2 -> { val len = r.varint().toInt(); tags = Reader(b, r.pos, r.pos + len).packed(); r.pos += len }
                else -> {
                    if (f == 3 && wt == 0) type = r.varint().toInt() else r.skip(wt)
                    head.raw(b, st, r.pos)
                }
            }
        }
        val g = geometry ?: return null
        if (type != 1) return null
        val xy = IntList()
        var x = 0; var y = 0
        while (g.more()) {
            val command = g.varint().toInt()
            if (command and 7 != 1) return null // a point has only MoveTo
            repeat(command ushr 3) {
                x += zz(g.varint().toInt()); y += zz(g.varint().toInt())
                xy.add(x); xy.add(y)
            }
        }
        return Feat(head.bytes(), tags, type, xy.toArray())
    }

    private fun zz(v: Int) = (v ushr 1) xor -(v and 1)
    private fun zze(v: Int) = (v shl 1) xor (v shr 31)

    private class Reader(val b: ByteArray, var pos: Int, val end: Int) {
        fun more() = pos < end
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) { val c = b[pos++].toInt() and 0xff; r = r or ((c and 0x7f).toLong() shl s); if (c < 0x80) return r; s += 7 }
        }
        fun skip(wt: Int) {
            when (wt) { 0 -> varint(); 1 -> pos += 8; 2 -> { val l = varint().toInt(); pos += l }; 5 -> pos += 4; else -> error("wire type $wt") }
        }
        fun packed(): IntArray { val o = IntList(); while (more()) o.add(varint().toInt()); return o.toArray() }
    }

    internal class Out {
        var buf = ByteArray(64); var size = 0
        private fun need(n: Int) { if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n)) }
        fun varint(v0: Long) { var v = v0; need(10); while (v and 0x7fL.inv() != 0L) { buf[size++] = ((v and 0x7f) or 0x80).toByte(); v = v ushr 7 }; buf[size++] = v.toByte() }
        fun raw(src: ByteArray, from: Int, to: Int) { val n = to - from; need(n); System.arraycopy(src, from, buf, size, n); size += n }
        fun field(f: Int, msg: Out) { varint(((f shl 3) or 2).toLong()); varint(msg.size.toLong()); raw(msg.buf, 0, msg.size) }
        fun bytes() = buf.copyOf(size)
    }

    internal class IntList {
        var data = IntArray(16); var size = 0
        fun add(v: Int) { if (size == data.size) data = data.copyOf(size * 2); data[size++] = v }
        fun toArray() = data.copyOf(size)
    }
}
