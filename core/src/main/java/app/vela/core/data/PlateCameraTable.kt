package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.nav.CameraFacing
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Read gzipped `lat<TAB>lng<TAB>operator[<TAB>facing]` into flat arrays at startup.
 * The sorted index packs a 0.1 degree cell above each camera id, so a row is one contiguous range.
 */
class PlateCameraTable private constructor(
    private val lat: DoubleArray,
    private val lng: DoubleArray,
    /** Degrees clockwise from north, NaN when the camera is untagged or the file has no such column. */
    private val dir: FloatArray,
    private val op: IntArray,
    private val operators: Array<String>,
    private val index: LongArray,
) {
    val size: Int get() = lat.size

    /** Every camera in the box, by rows of cells from the south, for drawing. */
    fun inBox(south: Double, west: Double, north: Double, east: Double): List<AlprCamera> {
        val out = ArrayList<AlprCamera>()
        eachIn(south, west, north, east) { i ->
            if (lat[i] in south..north && lng[i] in west..east) out.add(camera(i))
        }
        return out
    }

    /** Cameras within [meters] of [line] that can see traffic on it ([CameraFacing.onRoute]). */
    fun along(line: List<LatLng>, meters: Double): List<AlprCamera> {
        if (line.size < 2) return emptyList()
        val near = CameraFacing.Finder(line, meters)
        val pad = 0.01
        val out = ArrayList<AlprCamera>()
        eachIn(line.minOf { it.lat } - pad, line.minOf { it.lng } - pad, line.maxOf { it.lat } + pad, line.maxOf { it.lng } + pad) { i ->
            if (near.sees(LatLng(lat[i], lng[i]), dir[i].let { if (it.isNaN()) null else it.toDouble() })) out.add(camera(i))
        }
        return out
    }

    private fun camera(i: Int) = AlprCamera(LatLng(lat[i], lng[i]), operators[op[i]], dir[i].let { if (it.isNaN()) "" else it.toInt().toString() })

    private inline fun eachIn(south: Double, west: Double, north: Double, east: Double, use: (Int) -> Unit) {
        val c0 = colOf(west); val c1 = colOf(east)
        for (r in rowOf(south)..rowOf(north)) {
            val end = (cell(r, c1) + 1L) shl 32
            var k = java.util.Arrays.binarySearch(index, cell(r, c0) shl 32).let { if (it >= 0) it else -it - 1 }
            while (k < index.size && index[k] < end) use(index[k++].toInt())
        }
    }

    companion object {
        private const val CELL = 0.1
        private const val COLS = 3602
        private fun rowOf(v: Double): Int = Math.floor(v / CELL).toInt().coerceIn(-901, 901)
        private fun colOf(v: Double): Int = Math.floor(v / CELL).toInt().coerceIn(-1801, 1800)
        private fun cell(row: Int, col: Int): Long = (row + 901).toLong() * COLS + (col + 1801)

        /** Reads a file. A line that is not a camera is left out; a file cut short throws. */
        fun read(raw: InputStream): PlateCameraTable = raw.use { Reader().read(GZIPInputStream(it, 1 shl 16)) }
    }

    private class Reader {
        private var n = 0
        private var lat = DoubleArray(140_000)
        private var lng = DoubleArray(140_000)
        private var dir = FloatArray(140_000)
        private var op = IntArray(140_000)
        // The same operator can appear thousands of times. Decode each unique name just once.
        private val names = ArrayList<ByteArray>()
        private var slots = IntArray(1 shl 14)

        fun read(from: InputStream): PlateCameraTable {
            var buf = ByteArray(1 shl 16)
            var have = 0
            while (true) {
                if (have == buf.size) buf = buf.copyOf(buf.size * 2) // a line longer than the buffer
                val got = from.read(buf, have, buf.size - have)
                if (got < 0) break
                have += got
                var start = 0
                for (i in have - got until have) if (buf[i] == NEWLINE) { line(buf, start, i); start = i + 1 }
                System.arraycopy(buf, start, buf, 0, have - start)
                have -= start
            }
            line(buf, 0, have)
            val index = LongArray(n) { i -> (cell(rowOf(lat[i]), colOf(lng[i])) shl 32) or i.toLong() }
            index.sort()
            val operators = Array(names.size) { names[it].decodeToString() }
            return PlateCameraTable(lat.copyOf(n), lng.copyOf(n), dir.copyOf(n), op.copyOf(n), operators, index)
        }

        private fun line(b: ByteArray, start: Int, endAt: Int) {
            val end = if (endAt > start && b[endAt - 1] == RETURN) endAt - 1 else endAt
            val t1 = tab(b, start, end); if (t1 <= start) return
            val t2 = tab(b, t1 + 1, end); if (t2 < 0) return
            val la = number(b, start, t1); if (la.isNaN()) return
            val lo = number(b, t1 + 1, t2); if (lo.isNaN()) return
            val t3 = tab(b, t2 + 1, end)
            if (n == lat.size) { val s = n * 2; lat = lat.copyOf(s); lng = lng.copyOf(s); dir = dir.copyOf(s); op = op.copyOf(s) }
            lat[n] = la
            lng[n] = lo
            dir[n] = if (t3 < 0) Float.NaN else number(b, t3 + 1, end).toFloat()
            op[n] = operator(b, t2 + 1, if (t3 < 0) end else t3)
            n++
        }

        private fun tab(b: ByteArray, from: Int, to: Int): Int {
            for (i in from until to) if (b[i] == TAB) return i
            return -1
        }

        /** A plain decimal of at most 15 digits is its digits over a power of ten, which divides to
         *  the same double the text reads as. Anything else goes the long way; NaN for no number. */
        private fun number(b: ByteArray, from: Int, to: Int): Double {
            var i = from
            val minus = i < to && b[i] == MINUS
            if (minus) i++
            var digits = 0L; var count = 0; var after = -1
            while (i < to) {
                val c = b[i++]
                if (c in ZERO..NINE) { digits = digits * 10 + (c - ZERO); count++; if (after >= 0) after++ }
                else if (c == POINT && after < 0) after = 0
                else return slow(b, from, to)
            }
            if (count == 0 || count > 15) return slow(b, from, to)
            val v = if (after > 0) digits / TENS[after] else digits.toDouble()
            return if (minus) -v else v
        }

        private fun slow(b: ByteArray, from: Int, to: Int): Double = String(b, from, to - from, Charsets.UTF_8).toDoubleOrNull() ?: Double.NaN

        private fun operator(b: ByteArray, from: Int, to: Int): Int {
            val slot = slotOf(b, from, to)
            if (slots[slot] != 0) return slots[slot] - 1
            names.add(b.copyOfRange(from, to))
            slots[slot] = names.size
            if (names.size * 2 > slots.size) {
                slots = IntArray(slots.size * 2)
                names.forEachIndexed { i, name -> slots[slotOf(name, 0, name.size)] = i + 1 }
            }
            return names.lastIndex
        }

        /** Each slot stores the name index plus one. Zero is free. */
        private fun slotOf(b: ByteArray, from: Int, to: Int): Int {
            var h = 17
            for (i in from until to) h = h * 31 + b[i]
            val mask = slots.size - 1
            var s = (h xor (h ushr 15)) and mask
            while (slots[s] != 0 && !same(names[slots[s] - 1], b, from, to)) s = (s + 1) and mask
            return s
        }

        private fun same(a: ByteArray, b: ByteArray, from: Int, to: Int): Boolean {
            if (a.size != to - from) return false
            for (i in a.indices) if (a[i] != b[from + i]) return false
            return true
        }

        private companion object {
            const val NEWLINE = '\n'.code.toByte()
            const val RETURN = '\r'.code.toByte()
            const val TAB = '\t'.code.toByte()
            const val MINUS = '-'.code.toByte()
            const val POINT = '.'.code.toByte()
            const val ZERO = '0'.code.toByte()
            const val NINE = '9'.code.toByte()
            val TENS = DoubleArray(16).also { t -> t[0] = 1.0; for (i in 1..15) t[i] = t[i - 1] * 10 }
        }
    }
}
