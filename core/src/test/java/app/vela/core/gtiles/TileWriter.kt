package app.vela.core.gtiles

import java.io.ByteArrayOutputStream

/** Writes the bytes of a tile and of a reply the way [GTileDecoder] reads them, so the tests make their own small tiles. Nothing here came from a server. */
internal class Bytes {
    private val out = ByteArrayOutputStream()
    fun done(): ByteArray = out.toByteArray()

    fun varint(v: Long): Bytes = apply { var n = v; while (n and 0x7fL.inv() != 0L) { out.write((n and 0x7f).toInt() or 0x80); n = n ushr 7 }; out.write(n.toInt()) }
    fun int(field: Int, v: Int) = varint(field.toLong() shl 3).varint(v.toLong())
    fun bytes(field: Int, v: ByteArray): Bytes { varint(field.toLong() shl 3 or 2).varint(v.size.toLong()); out.write(v); return this }
    fun text(field: Int, s: String) = bytes(field, s.toByteArray())
    fun msg(field: Int, build: Bytes.() -> Unit) = bytes(field, Bytes().apply(build).done())
    fun packed(field: Int, v: List<Int>) = bytes(field, Bytes().apply { v.forEach { varint(it.toLong() and 0xffffffffL) } }.done())

    /** Points as zigzag steps from the one before. */
    fun points(field: Int, xy: IntArray): Bytes {
        var x = 0; var y = 0
        fun zig(d: Int) = (d shl 1) xor (d shr 31)
        return packed(field, xy.toList().chunked(2).flatMap { (px, py) -> listOf(zig(px - x), zig(py - y)).also { x = px; y = py } })
    }
}

/** One tile to write: shapes in tile units, types as the chains of numbers a real tile carries. */
internal class TileWriter(val z: Int, val x: Int, val y: Int, val extent: Int = 1024) {
    private val areas = ArrayList<Pair<IntArray, Bytes.() -> Unit>>()
    private val lines = ArrayList<Pair<IntArray, Bytes.() -> Unit>>()
    private val names = ArrayList<Pair<IntArray, Bytes.() -> Unit>>()

    /** An area of rings; [cut]: the point numbers its rings end at. */
    fun area(vararg type: Int, style: Int = 1, rings: List<IntArray>, level: Int = 0) = apply {
        areas += type to {
            int(8, style); if (level != 0) int(4, level)
            msg(1) { points(1, rings.fold(IntArray(0)) { a, r -> a + r }); packed(4, rings.runningFold(0) { n, r -> n + r.size / 2 }.drop(1).dropLast(1)) }
        }
    }
    fun full(vararg type: Int, style: Int = 1) = apply { areas += type to { int(8, style); int(7, 1) } }
    /** Field 8 a fan, field 10 a strip. */
    fun mesh(vararg type: Int, field: Int, points: IntArray) = apply { areas += type to { msg(1) { points(field, points) } } }
    fun line(vararg type: Int, style: Int = 1, paths: List<IntArray>) = apply {
        lines += type to {
            int(11, style); points(1, paths.fold(IntArray(0)) { a, r -> a + r }); packed(2, paths.runningFold(0) { n, r -> n + r.size / 2 }.drop(1).dropLast(1))
        }
    }
    /** [first] and [second]: text and letter style, an empty text is an icon. */
    fun name(
        vararg type: Int, at: IntArray? = null, path: IntArray? = null, first: List<Pair<String, Int>> = emptyList(), second: List<Pair<String, Int>> = emptyList(),
        rank: Int = 0, style: Int = 0, id: String? = null, hidden: String? = null, plain: String? = null,
        side: Int = 0, back: Boolean = false,
    ) = apply {
        names += type to {
            int(11, style); int(5, rank); if (back) int(12, 4)
            fun block(field: Int, l: List<Pair<String, Int>>, mark: Int = 0) { if (l.isNotEmpty()) msg(field) { l.forEach { (t, s) -> msg(1) { text(1, t); int(4, s) } }; if (mark > 0) int(4, mark) } }
            block(1, first); block(2, second, side)
            at?.let { p -> msg(3) { msg(1) { points(1, p) } } }
            path?.let { p -> msg(4) { points(1, p) } }
            plain?.let { p -> msg(30096869) { msg(1) { text(2, p) } } }
            if (id != null || hidden != null) msg(53863091) { hidden?.let { text(5, it) }; id?.let { i -> msg(20) { msg(1) { text(1, i) } } } }
        }
    }

    fun payload(): ByteArray = Bytes().apply {
        msg(1) { int(1, z); int(2, x); int(3, y) }
        msg(2) { int(2, mapOf(4096 to 1, 1024 to 2, 2048 to 3, 8192 to 4, 16384 to 5).getValue(extent)) }
        fun block(field: Int, chains: Int, ref: Int, all: List<Pair<IntArray, Bytes.() -> Unit>>) {
            if (all.isEmpty()) return
            val types = all.map { it.first.toList() }.distinct()
            msg(field) {
                types.forEach { t -> msg(chains) { packed(1, t) } }
                all.forEach { (t, body) -> msg(1) { int(ref, types.indexOf(t.toList())); body() } }
            }
        }
        block(7, 3, 20, lines); block(8, 3, 17, areas); block(10, 4, 31, names)
    }.done()

    fun tile(): GTile = checkNotNull(GTileDecoder.decode(payload()))

    companion object {
        /** A closed box as a ring; [hole]: turned the other way. */
        fun box(x0: Int, y0: Int, x1: Int, y1: Int, hole: Boolean = false): IntArray =
            if (hole) intArrayOf(x0, y0, x0, y1, x1, y1, x1, y0) else intArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)

        fun reply(tiles: List<TileWriter>, mask: Int = 0x9b): ByteArray =
            Bytes().apply { tiles.forEach { t -> msg(1) { bytes(3, ByteArray(0)); bytes(3, t.payload().map { b -> (b.toInt() xor mask).toByte() }.toByteArray()) } } }.done()
    }
}
