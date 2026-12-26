package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** In-memory plus one small JSON file per key under [dir] (null = memory only). A hit lives 30 days, a miss 1 day, and a miss only while the matching inputs it was made with ([fp]) are the ones asked now. */
class InspectionCache(private val dir: File?, private val clock: () -> Long = System::currentTimeMillis) {
    @Serializable
    private class Stored(val at: Long, val record: InspectionRecord?, val fp: String? = null)

    /** [record] null is a cached miss. [fp] are the inputs it was made with, when they were kept. */
    class Found(val record: InspectionRecord?, val fp: String? = null)

    private val mem = HashMap<String, Stored>()
    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized fun get(key: String, fp: String? = null): Found? {
        val s = mem[key] ?: readDisk(key)?.also { mem[key] = it } ?: return null
        // a miss made with other inputs (or an old file with no fingerprint) says nothing about these inputs
        if (s.record == null && (s.fp == null || s.fp != fp)) return null
        val ttl = if (s.record == null) MISS_TTL_MS else HIT_TTL_MS
        return if (clock() - s.at in 0..ttl) Found(s.record, s.fp) else null
    }

    /** This run's hit for [name] (lower case) within [NEAR_M]: a map pin and the listing it opens are meters apart and have two keys. */
    @Synchronized fun near(name: String, lat: Double, lng: Double): Found? = mem.entries.firstOrNull { (k, s) ->
        val p = k.split('|', limit = 3)
        s.record != null && clock() - s.at in 0..HIT_TTL_MS && p.size == 3 && p[2] == name &&
            LatLng(p[0].toDouble(), p[1].toDouble()).distanceTo(LatLng(lat, lng)) <= NEAR_M
    }?.value?.let { Found(it.record, it.fp) }

    @Synchronized fun put(key: String, record: InspectionRecord?, fp: String? = null) {
        val s = Stored(clock(), record, fp)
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

    /** The sources that refused a request, with the time: one small file beside the answers, so that opening the app anew does not ask them again. */
    private val refusals: HashMap<String, Long> by lazy {
        val m = HashMap<String, Long>()
        runCatching { dir?.let { File(it, REFUSALS) }?.takeIf { it.exists() && it.length() < 20_000 }?.forEachLine { l -> l.split(' ').let { w -> w.getOrNull(1)?.toLongOrNull()?.let { m[w[0]] = it } } } }
        m
    }

    @Synchronized fun refusedToday(source: String): Boolean = refusals[source]?.let { clock() - it in 0 until REFUSED_TTL_MS } == true

    @Synchronized fun refused(source: String) {
        refusals[source] = clock()
        val d = dir ?: return
        runCatching {
            d.mkdirs()
            File(d, REFUSALS).writeText(refusals.entries.joinToString("\n") { "${it.key} ${it.value}" })
        }
    }

    private fun fileFor(d: File, key: String): File {
        val h = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(d, "$h.json")
    }

    companion object {
        const val HIT_TTL_MS = 30L * 24 * 3600 * 1000
        /** How far a tapped pin may sit from the listing it opens. */
        const val NEAR_M = 60.0
        const val REFUSED_TTL_MS = 24L * 3600 * 1000
        private const val REFUSALS = "refused.txt"
        const val MISS_TTL_MS = 24L * 3600 * 1000
    }
}
