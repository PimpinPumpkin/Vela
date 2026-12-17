package app.vela.core.inspect

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** In-memory plus one small JSON file per key under [dir] (null = memory only). A hit lives 7 days, a miss 1 day, and a miss only while the matching inputs it was made with ([fp]) are the ones asked now. */
class InspectionCache(private val dir: File?, private val clock: () -> Long = System::currentTimeMillis) {
    @Serializable
    private class Stored(val at: Long, val record: InspectionRecord?, val fp: String? = null)

    /** [record] null is a cached miss. */
    class Found(val record: InspectionRecord?)

    private val mem = HashMap<String, Stored>()
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized fun get(key: String, fp: String? = null): Found? {
        val s = mem[key] ?: readDisk(key)?.also { mem[key] = it } ?: return null
        // a miss made with other inputs (or an old file with no fingerprint) says nothing about these inputs
        if (s.record == null && (s.fp == null || s.fp != fp)) return null
        val ttl = if (s.record == null) MISS_TTL_MS else HIT_TTL_MS
        return if (clock() - s.at in 0..ttl) Found(s.record) else null
    }

    @Synchronized fun put(key: String, record: InspectionRecord?, fp: String? = null) {
        val s = Stored(clock(), record, if (record == null) fp else null)
        mem[key] = s
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            fileFor(d, key).writeText(json.encodeToString(Stored.serializer(), s))
        }
    }

    private fun readDisk(key: String): Stored? = runCatching {
        val d = dir ?: return null
        val f = fileFor(d, key)
        if (!f.exists() || f.length() > 200_000) null else json.decodeFromString(Stored.serializer(), f.readText())
    }.getOrNull()

    private fun fileFor(d: File, key: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(d, "$h.json")
    }

    companion object {
        const val HIT_TTL_MS = 7L * 24 * 3600 * 1000
        const val MISS_TTL_MS = 24L * 3600 * 1000
    }
}
