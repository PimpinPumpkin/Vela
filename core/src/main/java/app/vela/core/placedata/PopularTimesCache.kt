package app.vela.core.placedata

import app.vela.core.model.LiveBusyness
import app.vela.core.model.PopularTimes
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Popular times per place, kept 7 days in memory and on disk. They come from Google Search's
 * result page inside a hidden WebView; a place's weekly histogram changes slowly, so a place
 * opened again within a week needs no page load. "This place has no popular times" is kept too
 * ([get] returns an entry with `times == null`) for [NONE_TTL_MS], so a place without a histogram
 * is not asked again on every tap. A failed fetch is never stored: only [put] with an answer is.
 *
 * Lives in :core because the app module stays out of kotlinx.serialization. One small JSON file
 * per feature id under [dir]; a missing, unreadable or expired file is a miss.
 */
class PopularTimesCache(
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = TTL_MS,
    private val noneTtlMs: Long = NONE_TTL_MS,
) {
    /** A stored answer: [times] null = the place has none. */
    data class Entry(val times: PopularTimes?)

    @Serializable
    private data class Stored(val at: Long, val times: PopularTimes? = null)

    private val mem = HashMap<String, Stored>()
    private val json = Json { ignoreUnknownKeys = true }

    fun get(featureId: String): Entry? {
        if (featureId.isBlank()) return null
        val s = synchronized(mem) { mem[featureId] }
            ?: readDisk(featureId)?.also { synchronized(mem) { mem[featureId] = it } }
            ?: return null
        return if (fresh(s)) Entry(s.times) else null
    }

    fun put(featureId: String, times: PopularTimes?) {
        if (featureId.isBlank()) return
        val s = Stored(now(), times)
        synchronized(mem) {
            if (mem.size >= MAX_MEM) mem.clear()
            mem[featureId] = s
        }
        runCatching {
            dir.mkdirs()
            fileFor(featureId).writeText(json.encodeToString(Stored.serializer(), s))
            prune()
        }
    }

    /** Drops every cached entry in memory and on disk. */
    fun clear() {
        synchronized(mem) { mem.clear() }
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    // A week that carries a live bar is a miss once that value is stale, so the page is asked for a new one.
    private fun fresh(s: Stored): Boolean {
        val age = now() - s.at
        if (age < 0L) return s.times?.live == null
        if (s.times?.live != null && age >= LiveBusyness.FRESH_MS) return false
        return age < (if (s.times != null) ttlMs else noneTtlMs)
    }

    private fun readDisk(featureId: String): Stored? = runCatching {
        val f = fileFor(featureId)
        if (f.isFile) json.decodeFromString(Stored.serializer(), f.readText()) else null
    }.getOrNull()

    /** Past [MAX_FILES] files, the oldest go. */
    private fun prune() {
        val files = dir.listFiles() ?: return
        if (files.size <= MAX_FILES) return
        files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES).forEach { it.delete() }
    }

    private fun fileFor(featureId: String) = File(dir, key(featureId) + ".json")

    companion object {
        const val TTL_MS = 7L * 24 * 3_600_000
        const val NONE_TTL_MS = 24L * 3_600_000
        private const val MAX_MEM = 200
        private const val MAX_FILES = 400

        /** A feature id ("0x53...:0x...") as a safe file name. */
        internal fun key(featureId: String): String =
            featureId.map { if (it.isLetterOrDigit() || it == '-') it else '_' }.joinToString("")
    }
}
