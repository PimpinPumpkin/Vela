package app.vela.core.transit

/**
 * The parts of a ZIP archive needed to fetch single members with HTTP range requests (pure JVM, tested by ZipDirectoryTest): the end-of-central-directory
 * record found in the last bytes of the file, the central directory it points to, and the length of a member's local header.
 * A zip64 archive (a 0xFFFFFFFF field) is not read; the caller then downloads the whole file as before.
 */
object ZipDirectory {
    data class Eocd(val entries: Int, val dirSize: Long, val dirOffset: Long)
    data class Member(val name: String, val method: Int, val compressed: Long, val uncompressed: Long, val localOffset: Long)

    private const val EOCD_SIG = 0x06054b50
    private const val CEN_SIG = 0x02014b50
    private const val LOC_SIG = 0x04034b50
    const val LOCAL_FIXED = 30
    /** Bytes asked from the end of the file: the record is 22 bytes plus a comment of at most 65535. */
    const val TAIL_BYTES = 65_536

    private fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun u32(b: ByteArray, i: Int) = (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)

    fun eocd(tail: ByteArray): Eocd? {
        var i = tail.size - 22
        while (i >= 0) {
            if (u32(tail, i) == (EOCD_SIG.toLong() and 0xFFFFFFFFL)) {
                val n = u16(tail, i + 10); val size = u32(tail, i + 12); val off = u32(tail, i + 16)
                if (n == 0xFFFF || size == 0xFFFFFFFFL || off == 0xFFFFFFFFL) return null
                return Eocd(n, size, off)
            }
            i--
        }
        return null
    }

    fun members(dir: ByteArray, entries: Int): List<Member> {
        val out = ArrayList<Member>(entries)
        var p = 0
        repeat(entries) {
            if (p + 46 > dir.size || u32(dir, p) != (CEN_SIG.toLong() and 0xFFFFFFFFL)) return out
            val method = u16(dir, p + 10); val csz = u32(dir, p + 20); val usz = u32(dir, p + 24)
            val nl = u16(dir, p + 28); val el = u16(dir, p + 30); val cl = u16(dir, p + 32); val off = u32(dir, p + 42)
            if (p + 46 + nl > dir.size) return out
            out += Member(String(dir, p + 46, nl, Charsets.UTF_8), method, csz, usz, off)
            p += 46 + nl + el + cl
        }
        return out
    }

    /** Offset of a member's data from its local header's start, given the first [LOCAL_FIXED] bytes of that header; -1 when they are not a local header. */
    fun dataOffset(localHeader: ByteArray): Int =
        if (localHeader.size < LOCAL_FIXED || u32(localHeader, 0) != (LOC_SIG.toLong() and 0xFFFFFFFFL)) -1
        else LOCAL_FIXED + u16(localHeader, 26) + u16(localHeader, 28)
}
