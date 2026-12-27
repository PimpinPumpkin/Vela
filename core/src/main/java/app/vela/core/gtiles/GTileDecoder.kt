package app.vela.core.gtiles

import kotlin.math.abs

/**
 * Reads the replies of `maps/vt/proto`, the plain vector tiles Google's own web map draws from (SPEC 3.9). Pure Kotlin, and it never throws: a reply,
 * a tile or a shape that does not parse is left out.
 */
object GTileDecoder {
    private const val MASK = 0x9b
    private const val MAX_ZOOM = 22
    /** Payload field 2.2: how many units a tile is wide. */
    private val EXTENTS = intArrayOf(0, 4096, 1024, 2048, 8192, 16384)
    private const val PLACE_FIELD = 53863091
    private const val PLAIN_FIELD = 30096869

    /** A tile of a reply as it is kept: where it lies, and its unmasked bytes for [decode]. */
    class Part(val key: GTileKey, val payload: ByteArray)

    private class Bad(why: String) : RuntimeException(why, null, false, false)

    /** Walks one protobuf level in place: [next] steps to a field, then [num], [wire] and [v] or [from]..[to] describe it. */
    private class Pb(val b: ByteArray, var i: Int = 0, val end: Int = b.size) {
        var num = 0; var wire = 0; var v = 0L; var from = 0; var to = 0

        fun varint(): Long {
            var r = 0L
            var s = 0
            while (true) {
                if (i >= end || s > 63) throw Bad("varint")
                val c = b[i++].toInt()
                r = r or ((c and 0x7f).toLong() shl s)
                if (c >= 0) return r
                s += 7
            }
        }

        fun next(): Boolean {
            if (i >= end) return false
            val k = varint()
            num = (k ushr 3).toInt(); wire = (k and 7).toInt()
            if (num == 0) throw Bad("field 0")
            when (wire) {
                0 -> v = varint()
                2 -> {
                    val n = varint()
                    if (n < 0 || n > end - i) throw Bad("length")
                    from = i; i += n.toInt(); to = i
                }
                5 -> skip(4)
                1 -> { from = i; skip(8) }
                else -> throw Bad("wire")
            }
            return true
        }

        private fun skip(n: Int) { if (n > end - i) throw Bad("length"); i += n }
        fun isMsg(field: Int) = num == field && wire == 2
        fun isInt(field: Int) = num == field && wire == 0
        fun sub() = Pb(b, from, to)
        fun text() = String(b, from, to - from, Charsets.UTF_8)

        /** The packed numbers of the current field. */
        fun ints(): IntArray {
            var n = 0
            for (k in from until to) if (b[k] >= 0) n++
            val p = sub()
            return IntArray(n) { p.varint().toInt() }
        }

        /** The current field as points: zigzag steps from the one before, made absolute x, y, x, y ... */
        fun points(): IntArray {
            val a = ints()
            val out = IntArray(a.size and 1.inv())
            var x = 0; var y = 0; var k = 0
            while (k < out.size) {
                x += (a[k] ushr 1) xor -(a[k] and 1); y += (a[k + 1] ushr 1) xor -(a[k + 1] and 1)
                out[k] = x; out[k + 1] = y; k += 2
            }
            return out
        }
    }

    private val NONE = IntArray(0)

    /** The tiles of a reply; empty for anything that is not one. The mask byte is tried first as it is today, then every other value. */
    fun split(reply: ByteArray): List<Part> = try {
        val out = ArrayList<Part>()
        var mask = MASK
        val r = Pb(reply)
        while (r.next()) {
            if (!r.isMsg(1)) continue
            val t = r.sub()
            while (t.next()) {
                if (!t.isMsg(3) || t.to == t.from) continue
                val raw = t.b.copyOfRange(t.from, t.to)
                val hit = (sequenceOf(mask) + (0..255).asSequence()).firstNotNullOfOrNull { m ->
                    val p = ByteArray(raw.size) { (raw[it].toInt() xor m).toByte() }
                    keyOf(p)?.let { mask = m; Part(it, p) }
                }
                if (hit != null) out += hit
            }
        }
        out
    } catch (e: RuntimeException) { emptyList() }

    /** Where a payload says it lies, or null when its frame does not parse as a tile's. */
    private fun keyOf(p: ByteArray): GTileKey? = try {
        val r = Pb(p)
        var key: GTileKey? = null
        while (r.next()) if (r.isMsg(1) && key == null) key = place(r.sub())
        key
    } catch (e: RuntimeException) { null }

    private fun place(m: Pb): GTileKey {
        var z = -1; var x = 0; var y = 0
        while (m.next()) if (m.wire == 0) when (m.num) { 1 -> z = m.v.toInt(); 2 -> x = m.v.toInt(); 3 -> y = m.v.toInt() }
        if (z !in 0..MAX_ZOOM || x !in 0 until (1 shl z) || y !in 0 until (1 shl z)) throw Bad("place")
        return GTileKey(z, x, y)
    }

    /** One tile from its [Part.payload], or null when it is damaged. A single damaged shape only leaves itself out. */
    fun decode(payload: ByteArray): GTile? = try {
        var key: GTileKey? = null
        var extent = 0
        val areas = ArrayList<GArea>(); val lines = ArrayList<GLine>(); val names = ArrayList<GName>()
        val top = Pb(payload)
        while (top.next()) {
            if (top.wire != 2) continue
            when (top.num) {
                1 -> key = place(top.sub())
                2 -> { val h = top.sub(); while (h.next()) if (h.isInt(2)) extent = EXTENTS.getOrElse(h.v.toInt()) { 0 } }
                7 -> block(top, 3, 20) { p, t -> line(p, t)?.let { lines += it } }
                8 -> block(top, 3, 17) { p, t -> area(p, t)?.let { areas += it } }
                10 -> block(top, 4, 31) { p, t -> name(p, t)?.let { names += it } }
            }
        }
        if (key == null || extent == 0) null
        else GTile(key.z, key.x, key.y, extent, areas.map { if (it.full && it.polygons.isEmpty()) whole(it, extent) else it }, lines, names)
    } catch (e: RuntimeException) { null }

    private fun whole(a: GArea, e: Int) = GArea(a.type, a.style, true, listOf(listOf(intArrayOf(0, 0, e, 0, e, e, 0, e))), a.id)

    /** One block of shapes: the type chains it shares ([chains] is their field) and each shape, which names its chain by number in field [ref]. */
    private inline fun block(top: Pb, chains: Int, ref: Int, each: (Pb, IntArray) -> Unit) {
        val types = ArrayList<IntArray>()
        val b = top.sub()
        while (b.next()) if (b.isMsg(chains)) {
            val c = b.sub()
            var type = NONE
            while (c.next()) if (c.isMsg(1)) type = c.ints()
            types += type
        }
        val s = top.sub()
        while (s.next()) if (s.isMsg(1)) try {
            val look = s.sub()
            var type = NONE
            while (look.next()) if (look.isInt(ref)) type = types.getOrElse(look.v.toInt()) { NONE }
            each(s.sub(), type)
        } catch (e: RuntimeException) { /* this shape only */ }
    }

    private fun area(f: Pb, type: IntArray): GArea? {
        var style = -1; var full = false; var id = 0L
        val polygons = ArrayList<List<IntArray>>()
        while (f.next()) when {
            f.isInt(8) -> style = f.v.toInt()
            f.isInt(7) -> full = f.v != 0L
            f.isMsg(PLACE_FIELD) -> id = fixed(f.sub(), 4)
            f.isMsg(1) -> {
                // Three groups of points, any of them: rings (with triangles over them, not needed: they cover the same ground), fans and strips.
                var rings = NONE; var cuts = NONE; var fans = NONE; var fanCuts = NONE; var strips = NONE; var stripCuts = NONE
                val m = f.sub()
                while (m.next()) if (m.wire == 2) when (m.num) {
                    1 -> rings = m.points(); 4 -> cuts = m.ints()
                    8 -> fans = m.points(); 9 -> fanCuts = m.ints()
                    10 -> strips = m.points(); 11 -> stripCuts = m.ints()
                }
                polygons += nest(pieces(rings, cuts, 3))
                for (r in pieces(fans, fanCuts, 3) + pieces(strips, stripCuts, 3).map { outline(it) }) if (ringArea(r) != 0L) polygons.add(listOf(r))
            }
        }
        return if (polygons.isEmpty() && !full) null else GArea(type, style, full, polygons, id)
    }

    /** The 8 byte number in field [field] of [m], 0 when it has none. */
    private fun fixed(m: Pb, field: Int): Long {
        while (m.next()) if (m.num == field && m.wire == 1) {
            var v = 0L
            for (k in 7 downTo 0) v = (v shl 8) or (m.b[m.from + k].toLong() and 0xff)
            return v
        }
        return 0L
    }

    private fun line(f: Pb, type: IntArray): GLine? {
        var style = -1; var points = NONE; var cuts = NONE
        while (f.next()) when { f.isInt(11) -> style = f.v.toInt(); f.isMsg(1) -> points = f.points(); f.isMsg(2) -> cuts = f.ints() }
        val paths = pieces(points, cuts, 2)
        return if (paths.isEmpty()) null else GLine(type, style, paths)
    }

    private fun name(f: Pb, type: IntArray): GName? {
        var style = -1; var rank = 0
        var main = emptyList<GText>(); var second = emptyList<GText>()
        var at: IntArray? = null; var path: IntArray? = null; var id: String? = null; var hidden: String? = null; var plain: String? = null
        while (f.next()) when {
            f.isInt(11) -> style = f.v.toInt()
            f.isInt(5) -> rank = f.v.toInt()
            f.isMsg(1) -> main = texts(f.sub())
            f.isMsg(2) -> second = texts(f.sub())
            f.isMsg(3) -> dig(f.sub(), 1, 1)?.let { p -> at = p.points().takeIf { it.size >= 2 }?.copyOf(2) }
            f.isMsg(4) -> dig(f.sub(), 1)?.let { p -> path = p.points().takeIf { it.size >= 4 } }
            f.isMsg(PLAIN_FIELD) -> plain = dig(f.sub(), 1, 2)?.text()
            f.isMsg(PLACE_FIELD) -> { id = dig(f.sub(), 20, 1, 1)?.text(); hidden = dig(f.sub(), 5)?.text() }
        }
        return if (at == null && path == null) null else GName(type, style, rank, main, second, at, path, id, hidden, plain)
    }

    private fun texts(m: Pb): List<GText> {
        val out = ArrayList<GText>()
        while (m.next()) if (m.isMsg(1) && m.to > m.from) {
            var text = ""; var style = -1
            val t = m.sub()
            while (t.next()) if (t.isMsg(1)) text = t.text() else if (t.isInt(4)) style = t.v.toInt()
            out += GText(text, style)
        }
        return out
    }

    /** Stands on the first message field down the [way], or null. */
    private fun dig(m: Pb, vararg way: Int): Pb? {
        var p = m
        for ((k, field) in way.withIndex()) {
            while (true) { if (!p.next()) return null; if (p.isMsg(field)) break }
            if (k < way.size - 1) p = p.sub()
        }
        return p
    }

    /** [points] cut at the point numbers [cuts]; pieces under [least] points are dropped. */
    private fun pieces(points: IntArray, cuts: IntArray, least: Int): List<IntArray> {
        val n = points.size / 2
        val out = ArrayList<IntArray>(cuts.size + 1)
        var from = 0
        for (k in 0..cuts.size) {
            val to = if (k == cuts.size) n else cuts[k]
            if (to !in 1..n) continue
            if (to - from >= least) out += points.copyOfRange(from * 2, to * 2)
            from = maxOf(from, to)
        }
        return out
    }

    /** The edge of a triangle strip: its even points up, its odd points back. */
    private fun outline(s: IntArray): IntArray {
        val n = s.size / 2
        val out = IntArray(s.size)
        var o = 0
        for (k in 0 until n step 2) { out[o++] = s[2 * k]; out[o++] = s[2 * k + 1] }
        for (k in (if (n % 2 == 0) n - 1 else n - 2) downTo 1 step 2) { out[o++] = s[2 * k]; out[o++] = s[2 * k + 1] }
        return out
    }

    /** Twice the signed area. */
    internal fun ringArea(r: IntArray): Long {
        var s = 0L
        for (i in r.indices step 2) { val j = if (i + 2 < r.size) i + 2 else 0; s += r[i].toLong() * r[j + 1] - r[j].toLong() * r[i + 1] }
        return s
    }

    /** Rings to polygons: every ring that turns like the largest one is an outer ring, the others are holes of the smallest outer ring round them. */
    internal fun nest(rings: List<IntArray>): List<List<IntArray>> {
        if (rings.isEmpty()) return emptyList()
        val sized = rings.map { it to ringArea(it) }.filter { it.second != 0L }
        val up = (sized.maxByOrNull { abs(it.second) } ?: return emptyList()).second > 0
        val (outer, holes) = sized.partition { (it.second > 0) == up }
        val out = outer.map { arrayListOf(it.first) }
        for ((h, _) in holes) {
            var best = -1
            for (k in outer.indices) if (inside(h[0], h[1], outer[k].first) && (best < 0 || abs(outer[k].second) < abs(outer[best].second))) best = k
            out[maxOf(best, 0)] += h
        }
        return out
    }

    private fun inside(x: Int, y: Int, r: IntArray): Boolean {
        var c = false
        var j = r.size - 2
        for (i in r.indices step 2) {
            if ((r[i + 1] > y) != (r[j + 1] > y) && x < (r[j] - r[i]).toDouble() * (y - r[i + 1]) / (r[j + 1] - r[i + 1]) + r[i]) c = !c
            j = i
        }
        return c
    }
}
