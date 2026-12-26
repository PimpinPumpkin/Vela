package app.vela.core.net

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** Reads that stop at a byte cap, so a hostile or broken body can never grow a ByteArray without bound. */
object BoundedRead {
    /** Everything [input] holds, or null when it holds more than [cap] bytes. */
    fun readAtMost(input: InputStream, cap: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size().toLong() + n > cap) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    /** [raw] unpacked when it starts with the gzip magic (else returned as is); null when the result passes [cap] bytes or is not valid gzip. */
    fun gunzipAtMost(raw: ByteArray, cap: Int): ByteArray? {
        if (raw.size <= 2 || raw[0] != 0x1f.toByte() || raw[1] != 0x8b.toByte()) return if (raw.size > cap) null else raw
        return try {
            GZIPInputStream(ByteArrayInputStream(raw)).use { readAtMost(it, cap) }
        } catch (e: java.io.IOException) {
            null
        }
    }
}
