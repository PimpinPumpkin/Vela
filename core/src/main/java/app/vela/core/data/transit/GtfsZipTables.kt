package app.vela.core.data.transit

import java.io.InputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * The three small tables of a schedule zip on a server ([GtfsIndex.TABLES]) without the whole zip: its directory sits at the end
 * of the file, so a few byte-range reads give the tables alone, about 1 to 3 MB of a 20 to 80 MB file.
 */
internal object GtfsZipTables {
    interface Source {
        /** Bytes `a-b` (or `-n`, the last n) and the file's size; throws when the server ignores ranges. */
        fun range(url: String, range: String, max: Int): Pair<Long, ByteArray>
        /** The file from its start; the caller closes it. */
        fun stream(url: String): InputStream
    }

    /** The most read of a zip whose server takes no ranges. */
    const val STREAM_MAX = 8L * 1024 * 1024
    private const val TAIL = 65_536 + 22

    fun index(url: String, src: Source): GtfsIndex {
        runCatching { tables(url, src) }.getOrNull()?.let { return GtfsIndex.parse(it) }
        return src.stream(url).use { GtfsIndex.fromZip(Limited(it, STREAM_MAX)) }
    }

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)

    /** File name to text. Throws for a zip64 or damaged file, or one with neither routes nor stops. */
    internal fun tables(url: String, src: Source): Map<String, String> {
        fun read(offset: Long, n: Int) = src.range(url, "$offset-${offset + n - 1}", n).second.also { require(it.size == n) }
        val (total, tail) = src.range(url, "-$TAIL", TAIL)
        var e = tail.size - 22
        while (e >= 0 && u32(tail, e) != 0x06054b50L) e--
        require(e >= 0) { "no directory" }
        val size = u32(tail, e + 12); val at = u32(tail, e + 16)
        require(at != 0xFFFFFFFFL && size in 1..GtfsIndex.MAX_TABLE) { "zip64" }
        val tailAt = total - tail.size
        val dir = if (at >= tailAt) tail.copyOfRange((at - tailAt).toInt(), (at - tailAt + size).toInt()) else read(at, size.toInt())
        val out = HashMap<String, String>()
        var i = 0
        while (i + 46 <= dir.size && u32(dir, i) == 0x02014b50L) {
            val method = u16(dir, i + 10); val packed = u32(dir, i + 20); val local = u32(dir, i + 42)
            val nameLen = u16(dir, i + 28)
            val name = String(dir, i + 46, nameLen, Charsets.UTF_8).substringAfterLast('/').lowercase()
            i += 46 + nameLen + u16(dir, i + 30) + u16(dir, i + 32)
            if (name !in GtfsIndex.TABLES || name in out || packed !in 1..GtfsIndex.MAX_TABLE) continue
            val head = read(local, 30)
            val data = read(local + 30 + u16(head, 26) + u16(head, 28), packed.toInt())
            val plain = if (method == 0) data.inputStream() else InflaterInputStream(data.inputStream(), Inflater(true))
            GtfsIndex.atMost(plain, GtfsIndex.MAX_TABLE)?.let { out[name] = it.toString(Charsets.UTF_8) }
        }
        require("routes.txt" in out || "stops.txt" in out) { "no tables" }
        return out
    }

    /** Ends after [left] bytes. */
    private class Limited(private val from: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else from.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (left <= 0) -1 else from.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        override fun close() = from.close()
    }
}
