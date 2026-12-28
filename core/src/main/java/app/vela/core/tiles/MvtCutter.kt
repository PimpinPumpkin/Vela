package app.vela.core.tiles

/**
 * Cuts one Mapbox Vector Tile into the tiles one or two zooms below it (SPEC 6.1, basemap sub-tiles).
 *
 * The online basemap stops at zoom 14; above it MapLibre lays out the WHOLE z14 tile again at every
 * integer zoom and places all of its labels. A z16 child holds a sixteenth of that. Geometry is moved
 * into the child's frame and clipped to the child's extent plus [buffer] (child units): points outside
 * are dropped, lines are cut into the parts inside, polygon rings are clipped (Sutherland-Hodgman, so a
 * ring keeps its winding and a hole stays a hole). Layer names, extents, versions, feature ids, types and
 * attributes are kept byte for byte; each child carries only the keys and values its features use.
 * A child with nothing in it is an empty tile (zero bytes), which is a valid MVT.
 *
 * Pure JVM, no allocation per coordinate beyond the output arrays; one parse serves every child.
 */
object MvtCutter {
    const val DEFAULT_BUFFER = 128

    /** Largest parent accepted, packed or unpacked (a dense z14 tile unpacked is well under 1 MB). Over it, or
     *  for a tile that does not parse, every cut returns null and the caller answers with an error. */
    const val MAX_TILE_BYTES = 8 shl 20

    /** Every child [depth] levels below [parent] (gzip or plain), index `oy * n + ox` with `n = 1 shl depth`. */
    fun cut(parent: ByteArray, depth: Int, buffer: Int = DEFAULT_BUFFER): Array<ByteArray>? {
        require(depth in 1..4) { "depth $depth" }
        val tile = parsed(parent) ?: return null
        val n = 1 shl depth
        return runCatching { Array(n * n) { i -> encodeChild(tile, depth, i % n, i / n, buffer) } }.getOrNull()
    }

    /** Children at every depth 1..[maxDepth] from ONE parse: element d-1 is [cut] at depth d. */
    fun cutLevels(parent: ByteArray, maxDepth: Int, buffer: Int = DEFAULT_BUFFER): List<Array<ByteArray>>? {
        require(maxDepth in 1..4) { "depth $maxDepth" }
        val tile = parsed(parent) ?: return null
        return runCatching { (1..maxDepth).map { d -> val n = 1 shl d; Array(n * n) { i -> encodeChild(tile, d, i % n, i / n, buffer) } } }.getOrNull()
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

    /** One child, for tests and single requests. */
    fun cutOne(parent: ByteArray, depth: Int, ox: Int, oy: Int, buffer: Int = DEFAULT_BUFFER): ByteArray? {
        val tile = parsed(parent) ?: return null
        return runCatching { encodeChild(tile, depth, ox, oy, buffer) }.getOrNull()
    }

    /** A parent parsed once, cut at any depth later (each depth costs one re-encode of the parent). */
    class Parsed internal constructor(internal val layers: List<Layer>) {
        /** Like [MvtCutter.cut]; null if the parent turns out malformed. */
        fun cut(depth: Int, buffer: Int = DEFAULT_BUFFER): Array<ByteArray>? {
            require(depth in 1..4) { "depth $depth" }
            val n = 1 shl depth
            return runCatching { Array(n * n) { i -> encodeChild(layers, depth, i % n, i / n, buffer) } }.getOrNull()
        }

        /** One child alone, column [ox] and row [oy] of its depth. The layers named in [wide] reach that far beyond the edge instead: a name laid along
         *  a road needs the road beyond the edge, or none could stand near one. Several threads may cut at once. */
        fun child(depth: Int, ox: Int, oy: Int, buffer: Int = DEFAULT_BUFFER, wide: Map<String, Int> = emptyMap()): ByteArray? {
            require(depth in 1..4) { "depth $depth" }
            return runCatching { encodeChild(layers, depth, ox, oy, buffer, wide) }.getOrNull()
        }
    }

    /** [parent] unpacked (capped) and parsed, or null (too big, bad gzip, malformed protobuf). */
    fun open(parent: ByteArray): Parsed? = parsed(parent)?.let { Parsed(it) }

    /** Unpacked under the [MAX_TILE_BYTES] cap and parsed, or null (too big, bad gzip, malformed protobuf). */
    private fun parsed(parent: ByteArray): List<Layer>? {
        val raw = app.vela.core.net.BoundedRead.gunzipAtMost(parent, MAX_TILE_BYTES) ?: return null
        return runCatching { parse(raw) }.getOrNull()
    }

    // ---------------- parsed form ----------------

    internal class Feat(
        val head: ByteArray, val tags: IntArray, val type: Int,
        val xy: IntArray, val partEnd: IntArray, val closed: BooleanArray,
        val minX: Int, val minY: Int, val maxX: Int, val maxY: Int,
    )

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

    private fun parseFeature(b: ByteArray, from: Int, to: Int): Feat? {
        val head = Out()
        var tags = IntArray(0); var type = 0
        var gFrom = -1; var gTo = -1
        val r = Reader(b, from, to)
        while (r.more()) {
            val st = r.pos
            val key = r.varint().toInt(); val f = key ushr 3; val wt = key and 7
            when {
                f == 4 && wt == 2 -> { val len = r.varint().toInt(); gFrom = r.pos; gTo = r.pos + len; r.pos += len }
                f == 2 && wt == 2 -> { val len = r.varint().toInt(); tags = Reader(b, r.pos, r.pos + len).packed(); r.pos += len }
                else -> {
                    if (f == 3 && wt == 0) { type = r.varint().toInt() } else r.skip(wt)
                    head.raw(b, st, r.pos)
                }
            }
        }
        if (gFrom < 0 || type !in 1..3) return null
        // decode the command stream into absolute coordinates, one part per MoveTo
        val g = Reader(b, gFrom, gTo)
        val xy = IntList(); val ends = IntList(); val closed = ArrayList<Boolean>()
        var x = 0; var y = 0
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE
        while (g.more()) {
            val ci = g.varint().toInt(); val cmd = ci and 7; val cnt = ci ushr 3
            when (cmd) {
                1, 2 -> repeat(cnt) {
                    if (cmd == 1) { if (xy.size > 0) ends.add(xy.size); closed += false }
                    x += zz(g.varint().toInt()); y += zz(g.varint().toInt())
                    xy.add(x); xy.add(y)
                    if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
                }
                7 -> if (closed.isNotEmpty()) closed[closed.size - 1] = true
                else -> return null
            }
        }
        if (xy.size == 0) return null
        ends.add(xy.size)
        return Feat(head.bytes(), tags, type, xy.toArray(), ends.toArray(), closed.toBooleanArray(), minX, minY, maxX, maxY)
    }

    // ---------------- cutting ----------------

    private fun encodeChild(tile: List<Layer>, depth: Int, ox: Int, oy: Int, narrow: Int, wide: Map<String, Int> = emptyMap()): ByteArray {
        val out = Out()
        val geom = IntList(); val partBuf = IntList(); val parts = ArrayList<IntArray>()
        val work = Clip()
        val feat = Out(); val t = Out(); val g = Out() // scratch, reset per feature
        for (layer in tile) {
            val buffer = if (wide.isEmpty()) narrow else wide[nameOf(layer.head)] ?: narrow
            val scale = 1 shl depth
            val span = layer.extent / scale
            // child rect in PARENT units, widened by the buffer (rounded outward)
            val bufP = (buffer + scale - 1) / scale
            val pMinX = ox * span - bufP; val pMaxX = (ox + 1) * span + bufP
            val pMinY = oy * span - bufP; val pMaxY = (oy + 1) * span + bufP
            val lo = -buffer.toDouble(); val hi = (layer.extent + buffer).toDouble()
            val keyMap = IntArray(layer.keyOff.size) { -1 }; val valMap = IntArray(layer.valOff.size) { -1 }
            val usedK = IntList(); val usedV = IntList()
            val feats = Out()
            var nFeats = 0
            for (f in layer.feats) {
                if (f.maxX < pMinX || f.minX > pMaxX || f.maxY < pMinY || f.minY > pMaxY) continue
                parts.clear()
                val dx = ox * span; val dy = oy * span
                val inside = f.minX >= pMinX && f.maxX <= pMaxX && f.minY >= pMinY && f.maxY <= pMaxY
                var start = 0
                var exteriorSign = 0; var dropHoles = false
                for (p in f.partEnd.indices) {
                    val end = f.partEnd[p]
                    partBuf.clear()
                    when (f.type) {
                        1 -> {
                            var i = start
                            while (i < end) {
                                val cx = (f.xy[i] - dx) * scale; val cy = (f.xy[i + 1] - dy) * scale
                                if (cx >= lo && cx <= hi && cy >= lo && cy <= hi) { partBuf.add(cx); partBuf.add(cy) }
                                i += 2
                            }
                            if (partBuf.size > 0) parts += partBuf.toArray()
                        }
                        2 -> {
                            if (inside) {
                                transform(f.xy, start, end, dx, dy, scale, partBuf); dedupe(partBuf, false)
                                if (partBuf.size >= 4) parts += partBuf.toArray()
                            } else work.line(f.xy, start, end, dx, dy, scale, lo, hi) { pts -> if (pts.size >= 4) parts += pts }
                        }
                        3 -> {
                            val area = ringArea(f.xy, start, end)
                            val isExterior = if (exteriorSign == 0) { exteriorSign = if (area >= 0) 1 else -1; true } else (area >= 0) == (exteriorSign > 0)
                            if (isExterior || !dropHoles) {
                                if (inside) transform(f.xy, start, end, dx, dy, scale, partBuf) else work.ring(f.xy, start, end, dx, dy, scale, lo, hi, partBuf)
                                dedupe(partBuf, true)
                                val ok = partBuf.size >= 6 && ringArea(partBuf.data, 0, partBuf.size) != 0L
                                if (ok) parts += partBuf.toArray()
                                if (isExterior) dropHoles = !ok
                            }
                        }
                    }
                    start = end
                }
                if (parts.isEmpty()) continue
                // geometry commands
                geom.clear()
                encodeGeometry(f.type, f.closed, parts, geom)
                // tags re-indexed into this child's tables
                feat.size = 0
                feat.raw(f.head, 0, f.head.size)
                if (f.tags.isNotEmpty()) {
                    t.size = 0
                    var k = 0
                    while (k + 1 < f.tags.size) {
                        val a = f.tags[k]; val v = f.tags[k + 1]
                        if (a < keyMap.size && v < valMap.size) {
                            if (keyMap[a] < 0) { keyMap[a] = usedK.size; usedK.add(a) }
                            if (valMap[v] < 0) { valMap[v] = usedV.size; usedV.add(v) }
                            t.varint(keyMap[a].toLong()); t.varint(valMap[v].toLong())
                        }
                        k += 2
                    }
                    feat.field(2, t)
                }
                g.size = 0; for (i in 0 until geom.size) g.varint(geom.data[i].toLong() and 0xffffffffL)
                feat.field(4, g)
                feats.field(2, feat)
                nFeats++
            }
            if (nFeats == 0) continue
            val l = Out()
            l.raw(layer.head, 0, layer.head.size)
            for (i in 0 until usedK.size) { val k = usedK.data[i]; l.raw(layer.src, layer.keyOff[k], layer.keyEnd[k]) }
            for (i in 0 until usedV.size) { val v = usedV.data[i]; l.raw(layer.src, layer.valOff[v], layer.valEnd[v]) }
            l.raw(feats.buf, 0, feats.size)
            out.field(3, l)
        }
        return out.bytes()
    }

    private fun transform(xy: IntArray, from: Int, to: Int, dx: Int, dy: Int, scale: Int, out: IntList) {
        var i = from
        while (i < to) { out.add((xy[i] - dx) * scale); out.add((xy[i + 1] - dy) * scale); i += 2 }
    }

    /** Twice the signed area (shoelace), y down: MVT exterior rings are positive. */
    internal fun ringArea(xy: IntArray, from: Int, to: Int): Long {
        var s = 0L
        var i = from
        while (i < to) {
            val j = if (i + 2 < to) i + 2 else from
            s += xy[i].toLong() * xy[j + 1] - xy[j].toLong() * xy[i + 1]
            i += 2
        }
        return s
    }

    private fun dedupe(p: IntList, closed: Boolean) {
        if (p.size < 4) return
        var w = 2
        var i = 2
        while (i < p.size) {
            if (p.data[i] != p.data[w - 2] || p.data[i + 1] != p.data[w - 1]) { p.data[w] = p.data[i]; p.data[w + 1] = p.data[i + 1]; w += 2 }
            i += 2
        }
        if (closed && w >= 4 && p.data[0] == p.data[w - 2] && p.data[1] == p.data[w - 1]) w -= 2
        p.size = w
    }

    private fun encodeGeometry(type: Int, closedIn: BooleanArray, parts: List<IntArray>, g: IntList) {
        var cx = 0; var cy = 0
        if (type == 1) {
            var n = 0; for (p in parts) n += p.size / 2
            g.add(1 or (n shl 3))
            for (p in parts) { var i = 0; while (i < p.size) { g.add(zze(p[i] - cx)); g.add(zze(p[i + 1] - cy)); cx = p[i]; cy = p[i + 1]; i += 2 } }
            return
        }
        for (p in parts) {
            g.add(1 or (1 shl 3)); g.add(zze(p[0] - cx)); g.add(zze(p[1] - cy)); cx = p[0]; cy = p[1]
            val rest = p.size / 2 - 1
            if (rest > 0) {
                g.add(2 or (rest shl 3))
                var i = 2
                while (i < p.size) { g.add(zze(p[i] - cx)); g.add(zze(p[i + 1] - cy)); cx = p[i]; cy = p[i + 1]; i += 2 }
            }
            if (type == 3) g.add(7 or (1 shl 3))
        }
    }

    /** Reusable clip buffers. */
    private class Clip {
        private var a = DoubleArray(256); private var b = DoubleArray(256)
        private var na = 0; private var nb = 0
        private val lineBuf = IntList()
        private var t0 = 0.0; private var t1 = 1.0; private var ok = true

        private fun edge(p: Double, q: Double) {
            if (!ok) return
            if (p == 0.0) { if (q < 0) ok = false; return }
            val t = q / p
            if (p < 0) { if (t > t1) ok = false else if (t > t0) t0 = t } else { if (t < t0) ok = false else if (t < t1) t1 = t }
        }

        /** Liang-Barsky per segment; [emit] gets each run of the line inside the box (rounded, deduplicated). */
        fun line(xy: IntArray, from: Int, to: Int, dx: Int, dy: Int, scale: Int, lo: Double, hi: Double, emit: (IntArray) -> Unit) {
            val cur = lineBuf; cur.clear()
            var open = false
            var i = from
            while (i + 2 < to) {
                val x0 = ((xy[i] - dx) * scale).toDouble(); val y0 = ((xy[i + 1] - dy) * scale).toDouble()
                val x1 = ((xy[i + 2] - dx) * scale).toDouble(); val y1 = ((xy[i + 3] - dy) * scale).toDouble()
                i += 2
                val ddx = x1 - x0; val ddy = y1 - y0
                t0 = 0.0; t1 = 1.0; ok = true
                edge(-ddx, x0 - lo); edge(ddx, hi - x0); edge(-ddy, y0 - lo); edge(ddy, hi - y0)
                val t0 = this.t0; val t1 = this.t1
                if (!ok) { if (open) { flush(cur, emit); open = false }; continue }
                if (!open || t0 > 0.0) {
                    if (open) flush(cur, emit)
                    cur.add(Math.round(x0 + t0 * ddx).toInt()); cur.add(Math.round(y0 + t0 * ddy).toInt()); open = true
                }
                cur.add(Math.round(x0 + t1 * ddx).toInt()); cur.add(Math.round(y0 + t1 * ddy).toInt())
                if (t1 < 1.0) { flush(cur, emit); open = false }
            }
            if (open) flush(cur, emit)
        }

        private fun flush(cur: IntList, emit: (IntArray) -> Unit) {
            dedupe(cur, false)
            if (cur.size >= 4) emit(cur.toArray())
            cur.clear()
        }

        /** Sutherland-Hodgman against the four box edges; result into [out] (rounded). */
        fun ring(xy: IntArray, from: Int, to: Int, dx: Int, dy: Int, scale: Int, lo: Double, hi: Double, out: IntList) {
            val n = to - from
            if (a.size < n * 2 + 16) { a = DoubleArray(n * 2 + 16); b = DoubleArray(n * 2 + 16) }
            na = 0
            var i = from
            while (i < to) { a[na++] = ((xy[i] - dx) * scale).toDouble(); a[na++] = ((xy[i + 1] - dy) * scale).toDouble(); i += 2 }
            for (e in 0 until 4) {
                clipEdge(e, if (e == 0 || e == 2) lo else hi)
                val t = a; a = b; b = t; na = nb
                if (na == 0) break
            }
            var k = 0
            while (k < na) { out.add(Math.round(a[k]).toInt()); out.add(Math.round(a[k + 1]).toInt()); k += 2 }
        }

        // e: 0 x>=c, 1 x<=c, 2 y>=c, 3 y<=c ; reads a[0,na) writes b
        private fun clipEdge(e: Int, c: Double) {
            nb = 0
            if (na == 0) return
            if (b.size < na * 2 + 8) b = DoubleArray(na * 2 + 8)
            var px = a[na - 2]; var py = a[na - 1]
            var pin = inside(e, px, py, c)
            var i = 0
            while (i < na) {
                val x = a[i]; val y = a[i + 1]
                val cin = inside(e, x, y, c)
                if (cin != pin) {
                    if (e < 2) { val t = (c - px) / (x - px); b[nb++] = c; b[nb++] = py + (y - py) * t }
                    else { val t = (c - py) / (y - py); b[nb++] = px + (x - px) * t; b[nb++] = c }
                }
                if (cin) { b[nb++] = x; b[nb++] = y }
                px = x; py = y; pin = cin
                i += 2
            }
        }

        private fun inside(e: Int, x: Double, y: Double, c: Double) = when (e) { 0 -> x >= c; 1 -> x <= c; 2 -> y >= c; else -> y <= c }
    }

    // ---------------- protobuf ----------------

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
        fun clear() { size = 0 }
        fun toArray() = data.copyOf(size)
    }
}
