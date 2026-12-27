package app.vela.core.data.transit

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream

/**
 * The three small tables of a schedule zip on a server ([GtfsIndex.TABLES]) without the whole zip: its directory sits at the end
 * of the file, so a few byte-range reads give the tables alone, about 1 to 3 MB of a 20 to 80 MB file. The tables go to files in
 * the cache, a piece at a time, so neither the zip nor a table is ever held in memory; they are fetched again only when the
 * server's version of the zip changes.
 */
internal object GtfsZipTables {
    interface Source {
        /** Bytes `a-b` (or `-n`, the last n) and the file's size; throws when the server ignores ranges. */
        fun range(url: String, range: String, max: Int): Pair<Long, ByteArray>
        /** The file from its start; the caller closes it. */
        fun stream(url: String): InputStream
        /** What the server says the file's version is (ETag or date), or null when it says nothing. */
        fun version(url: String): String? = null
    }

    /** The most read of a zip whose server takes no ranges. */
    const val STREAM_MAX = 8L * 1024 * 1024
    private const val TAIL = 65_536 + 22
    private const val PIECE = 512 * 1024

    /** The schedule at [url], its tables kept under [root]. Throws when it cannot be had whole. */
    fun index(url: String, src: Source, root: File = File(System.getProperty("java.io.tmpdir") ?: ".", "gtfs")): GtfsIndex {
        val dir = File(root, MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })
        val version = runCatching { src.version(url) }.getOrNull()
        val kept = File(dir, "version")
        if (version == null || !kept.isFile || kept.readText() != version) {
            dir.deleteRecursively()
            check(dir.mkdirs()) { "no cache folder" }
            try {
                runCatching { byRanges(url, src, dir) }.getOrElse { e ->
                    if (e is TooBig) throw e
                    dir.listFiles()?.forEach { it.delete() } // half a table from a failed range read must not stay
                    fromStart(url, src, dir)
                }
            } catch (e: Exception) {
                dir.deleteRecursively()
                throw e
            }
            if (version != null) kept.writeText(version)
        }
        return GtfsIndex.of { name -> File(dir, name).takeIf { it.isFile }?.reader() }
    }

    private class TooBig(name: String) : Exception("$name is too big for the phone")

    /** [from] into [to], at most [GtfsIndex.MAX_TABLE] bytes. */
    private fun save(from: InputStream, to: File) = to.outputStream().use { out ->
        val buf = ByteArray(32 * 1024)
        var total = 0L
        while (true) {
            val n = from.read(buf)
            if (n < 0) break
            total += n
            if (total > GtfsIndex.MAX_TABLE) throw TooBig(to.name)
            out.write(buf, 0, n)
        }
    }

    /** The zip from its start, at most [STREAM_MAX] bytes of it, until the three tables have passed. */
    private fun fromStart(url: String, src: Source, dir: File) {
        src.stream(url).use { raw ->
            ZipInputStream(Limited(raw, STREAM_MAX)).use { z ->
                val got = HashSet<String>()
                while (got.size < GtfsIndex.TABLES.size) {
                    val e = z.nextEntry ?: break
                    if (e.name in GtfsIndex.TABLES) { save(z, File(dir, e.name)); got += e.name }
                }
                check("routes.txt" in got || "stops.txt" in got) { "no tables" }
            }
        }
    }

    /** [length] bytes of [url] from [at], asked for a [PIECE] at a time. */
    private fun piece(url: String, src: Source, at: Long, length: Long): InputStream = object : InputStream() {
        private var next = at
        private val end = at + length
        private var buf = ByteArray(0)
        private var i = 0
        private fun more(): Boolean {
            if (i < buf.size) return true
            if (next >= end) return false
            val n = minOf(PIECE.toLong(), end - next).toInt()
            buf = src.range(url, "$next-${next + n - 1}", n).second.also { require(it.size == n) }
            next += n; i = 0
            return true
        }
        override fun read(): Int = if (more()) buf[i++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!more()) return -1
            val n = minOf(len, buf.size - i)
            buf.copyInto(b, off, i, i + n); i += n
            return n
        }
    }

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xff) or ((b[i + 1].toInt() and 0xff) shl 8)
    private fun u32(b: ByteArray, i: Int) = u16(b, i).toLong() or (u16(b, i + 2).toLong() shl 16)

    /** The tables by byte ranges into [dir]. Throws for a server without ranges and for a zip64 or damaged file. */
    private fun byRanges(url: String, src: Source, dir: File) {
        fun read(offset: Long, n: Int) = src.range(url, "$offset-${offset + n - 1}", n).second.also { require(it.size == n) }
        val (total, tail) = src.range(url, "-$TAIL", TAIL)
        var e = tail.size - 22
        while (e >= 0 && u32(tail, e) != 0x06054b50L) e--
        require(e >= 0) { "no directory" }
        val size = u32(tail, e + 12); val at = u32(tail, e + 16)
        require(at != 0xFFFFFFFFL && size in 1..GtfsIndex.MAX_TABLE) { "zip64" }
        val tailAt = total - tail.size
        val list = if (at >= tailAt) tail.copyOfRange((at - tailAt).toInt(), (at - tailAt + size).toInt()) else read(at, size.toInt())
        val found = HashMap<String, Triple<Int, Long, Long>>()
        var i = 0
        while (i + 46 <= list.size && u32(list, i) == 0x02014b50L) {
            val method = u16(list, i + 10); val packed = u32(list, i + 20); val plain = u32(list, i + 24); val local = u32(list, i + 42)
            val nameLen = u16(list, i + 28)
            val name = String(list, i + 46, nameLen, Charsets.UTF_8).substringAfterLast('/').lowercase()
            i += 46 + nameLen + u16(list, i + 30) + u16(list, i + 32)
            if (name !in GtfsIndex.TABLES || name in found || packed < 1) continue
            // Known from the directory, before anything of the table is fetched.
            if (packed > GtfsIndex.MAX_TABLE || plain > GtfsIndex.MAX_TABLE) throw TooBig(name)
            found[name] = Triple(method, packed, local)
        }
        require("routes.txt" in found || "stops.txt" in found) { "no tables" }
        for ((name, where) in found) {
            val (method, packed, local) = where
            val head = read(local, 30)
            val data = piece(url, src, local + 30 + u16(head, 26) + u16(head, 28), packed)
            val inflater = if (method == 0) null else Inflater(true)
            try {
                save(inflater?.let { InflaterInputStream(data, it, 32 * 1024) } ?: data, File(dir, name))
            } finally {
                inflater?.end()
            }
        }
    }

    /** Ends after [left] bytes. */
    private class Limited(private val from: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else from.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            if (left <= 0) -1 else from.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        override fun close() = from.close()
    }
}
