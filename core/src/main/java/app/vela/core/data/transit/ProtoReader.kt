package app.vela.core.data.transit

/** Reads the protobuf wire format of a GTFS-Realtime feed: varints, sub-messages and strings. Throws on a truncated or malformed message. */
internal class ProtoReader(private val b: ByteArray, private var i: Int = 0, private val end: Int = b.size) {
    fun more() = i < end

    fun varint(): Long {
        var r = 0L
        var shift = 0
        while (true) {
            if (i >= end) error("truncated")
            val c = b[i++].toInt() and 0xFF
            r = r or ((c and 0x7F).toLong() shl shift)
            if (c < 0x80) return r
            shift += 7
            if (shift > 63) error("varint")
        }
    }

    private fun len(): Int {
        val n = varint()
        if (n < 0 || n > end - i) error("bad length")
        return n.toInt()
    }

    private fun jump(n: Int) { if (n > end - i) error("truncated"); i += n }

    fun sub(): ProtoReader { val n = len(); val p = ProtoReader(b, i, i + n); i += n; return p }
    fun str(): String { val n = len(); val s = String(b, i, n, Charsets.UTF_8); i += n; return s }

    /** Calls [field] with each field's number and wire type; it reads the value and returns true, or returns false to have it skipped. */
    inline fun each(field: (number: Int, wire: Int) -> Boolean) {
        while (more()) {
            val k = varint().toInt()
            if (!field(k ushr 3, k and 7)) skip(k and 7)
        }
    }

    fun skip(wire: Int) {
        when (wire) {
            0 -> varint()
            1 -> jump(8)
            2 -> { val n = len(); jump(n) }
            5 -> jump(4)
            else -> error("wire type $wire")
        }
    }
}
