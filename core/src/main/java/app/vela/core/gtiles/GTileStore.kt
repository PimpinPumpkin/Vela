package app.vela.core.gtiles

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * The tiles kept on the phone, one small file each, for [KEEP_MS] and up to [limit] bytes. Every read is checked, so a half-written file is only a missing
 * tile. One language beside another, because the names are in it. Not for the main thread.
 */
class GTileStore(private val dir: File, private val limit: Long = 48L * 1024 * 1024, private val now: () -> Long = System::currentTimeMillis) {
    private var puts = 0

    private fun file(lang: String, k: GTileKey) = File(dir, "${lang}_${k.z}_${k.x}_${k.y}")

    fun has(lang: String, k: GTileKey): Boolean { val f = file(lang, k); return f.length() > HEAD && now() - f.lastModified() < KEEP_MS }

    fun get(lang: String, k: GTileKey): ByteArray? {
        if (!has(lang, k)) return null
        val b = runCatching { file(lang, k).readBytes() }.getOrNull() ?: return null
        val body = if (b.size > HEAD) b.copyOfRange(HEAD, b.size) else return null
        return if (ByteBuffer.wrap(b).long == sum(body)) body else null.also { remove(lang, k) }
    }

    @Synchronized fun put(lang: String, k: GTileKey, body: ByteArray) {
        runCatching {
            dir.mkdirs()
            val part = File(dir, PART)
            val out = ByteArrayOutputStream(body.size + HEAD)
            DataOutputStream(out).writeLong(sum(body))
            out.write(body)
            part.writeBytes(out.toByteArray())
            part.setLastModified(now())
            val to = file(lang, k)
            if (!part.renameTo(to)) { to.delete(); part.renameTo(to) }
        }
        if (puts++ % 64 == 0) trim()
    }

    fun remove(lang: String, k: GTileKey) { file(lang, k).delete() }

    /** Drops what is too old, then the oldest until a fifth of the limit is free again. */
    fun trim() {
        val all = dir.listFiles()?.filter { it.name != GTileSource.STATE }?.map { Triple(it, it.lastModified(), it.length()) }?.sortedBy { it.second } ?: return
        var size = all.sumOf { it.third }
        val over = size > limit
        for ((f, at, n) in all) if (now() - at >= KEEP_MS || (over && size > limit / 5 * 4)) { if (f.delete()) size -= n }
    }

    private fun sum(b: ByteArray) = CRC32().apply { update(b) }.value

    companion object {
        const val KEEP_MS = 30L * 24 * 3_600_000
        private const val HEAD = 8
        private const val PART = "part"
    }
}
