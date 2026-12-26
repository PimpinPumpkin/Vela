package app.vela.core.indoor

import app.vela.core.data.LowDataMode
import app.vela.core.model.LatLng
import java.io.File
import kotlin.math.floor
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/** The answer to "is there an indoor venue here". */
sealed interface IndoorLookup {
    data class Found(val venue: IndoorVenue) : IndoorLookup

    /** Looked (now or within the cache window) and nothing indoor-mappable encloses the point. */
    object None : IndoorLookup

    /** No answer, and none was cached: nothing was asked or the ask failed. Never cached as "none". */
    data class Unavailable(val reason: Reason) : IndoorLookup

    enum class Reason { OFFLINE, LOW_DATA, BACKOFF, FAILED, TOO_LARGE }
}

/**
 * One Overpass call per venue, remembered. Lookup order: in-memory LRU, then the on-disk cache (30 days),
 * then the network. The network step is gated and throttled:
 *
 *  - offline ([isOnline] false) and Low data mode ([lowData]) never touch the network; cached venues are
 *    still served;
 *  - ONE request in flight, and at least [minGapMs] between two of them (no bursts when the user flicks the map);
 *  - a failure (every mirror failed, or a 429) backs off exponentially, 30 s doubling up to 15 min, honoring
 *    the server's `Retry-After` when it sent one; a failure is never cached as "no venue";
 *  - a reply over the size cap is cached as "no venue here" (the point is not asked again for [NONE_TTL_MS]).
 */
class IndoorRepository(
    private val dir: File,
    private val fetcher: IndoorFetcher,
    private val isOnline: () -> Boolean = { true },
    private val lowData: () -> Boolean = { LowDataMode.enabled },
    private val countryOf: (lat: Double, lng: Double) -> String? = IndoorCountry::of,
    private val clock: () -> Long = System::currentTimeMillis,
    private val minGapMs: Long = MIN_GAP_MS,
) {
    private class Mem(val venue: IndoorVenue, val fetchedAtMs: Long)

    @Serializable
    private data class IdxVenue(
        val id: String, val fetchedAtMs: Long,
        val south: Double, val west: Double, val north: Double, val east: Double,
    )

    @Serializable
    private data class IdxNone(val cell: String, val atMs: Long)

    @Serializable
    private data class Index(val v: Int = VERSION, val venues: List<IdxVenue> = emptyList(), val none: List<IdxNone> = emptyList())

    @Serializable
    private data class CachedVenue(val v: Int = VERSION, val fetchedAtMs: Long, val venue: IndoorVenue)

    private val json = Json { ignoreUnknownKeys = true }
    private val net = Mutex()
    private val lock = Any()
    private val lru = object : LinkedHashMap<String, Mem>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Mem>?) = size > MEMORY_VENUES
    }
    private val noneMem = HashMap<String, Long>()
    private var index: Index? = null

    private var failures = 0
    private var backoffUntilMs = 0L
    private var lastNetEndMs = 0L

    /** The venue at the point, or null when there is none or no answer (see [lookup] to tell them apart). */
    suspend fun venueAt(lat: Double, lng: Double): IndoorVenue? = (lookup(lat, lng) as? IndoorLookup.Found)?.venue

    suspend fun lookup(lat: Double, lng: Double): IndoorLookup {
        val p = LatLng(lat, lng)
        cached(p)?.let { return it }
        gate()?.let { return IndoorLookup.Unavailable(it) }
        return net.withLock {
            // The previous holder may have just fetched this very venue, or been throttled.
            cached(p)?.let { return@withLock it }
            gate()?.let { return@withLock IndoorLookup.Unavailable(it) }
            val wait = minGapMs - (clock() - lastNetEndMs)
            if (wait > 0 && lastNetEndMs != 0L) delay(wait)
            val out = withContext(Dispatchers.IO) { fetcher.fetch(lat, lng, countryOf(lat, lng)) }
            lastNetEndMs = clock()
            when (out) {
                is IndoorFetch.Done -> {
                    failures = 0
                    backoffUntilMs = 0L
                    val v = out.venue
                    if (v != null) {
                        remember(v)
                        IndoorLookup.Found(v)
                    } else {
                        rememberNone(p)
                        IndoorLookup.None
                    }
                }
                is IndoorFetch.TooLarge -> {
                    rememberNone(p)
                    IndoorLookup.Unavailable(IndoorLookup.Reason.TOO_LARGE)
                }
                is IndoorFetch.Failed -> {
                    failures++
                    val wait2 = out.retryAfterMs ?: min(BACKOFF_BASE_MS shl min(failures - 1, 10), BACKOFF_MAX_MS)
                    backoffUntilMs = clock() + min(wait2, BACKOFF_MAX_MS)
                    IndoorLookup.Unavailable(IndoorLookup.Reason.FAILED)
                }
            }
        }
    }

    private fun gate(): IndoorLookup.Reason? = when {
        !isOnline() -> IndoorLookup.Reason.OFFLINE
        lowData() -> IndoorLookup.Reason.LOW_DATA
        clock() < backoffUntilMs -> IndoorLookup.Reason.BACKOFF
        else -> null
    }

    // ---- cache -------------------------------------------------------------------------------------

    private suspend fun cached(p: LatLng): IndoorLookup? {
        val now = clock()
        synchronized(lock) {
            for (m in lru.values) {
                if (now - m.fetchedAtMs < TTL_MS && serves(m.venue, p)) return IndoorLookup.Found(m.venue)
            }
            noneMem[cellOf(p)]?.let { if (now - it < NONE_TTL_MS) return IndoorLookup.None }
        }
        return withContext(Dispatchers.IO) { fromDisk(p, now) }
    }

    private fun fromDisk(p: LatLng, now: Long): IndoorLookup? = try {
        val idx = loadIndex()
        val cell = cellOf(p)
        val none = idx.none.firstOrNull { it.cell == cell && now - it.atMs < NONE_TTL_MS }
        val padLat = IndoorParser.NEAR_M / 111_320.0
        val padLng = padLat / kotlin.math.cos(Math.toRadians(p.lat)).coerceAtLeast(0.1)
        val hit = idx.venues.filter {
            now - it.fetchedAtMs < TTL_MS && p.lat in (it.south - padLat)..(it.north + padLat) && p.lng in (it.west - padLng)..(it.east + padLng)
        }.firstNotNullOfOrNull { e ->
            readVenue(e.id)?.takeIf { serves(it.venue, p) }
        }
        when {
            hit != null -> {
                synchronized(lock) { lru[hit.venue.id] = Mem(hit.venue, hit.fetchedAtMs) }
                IndoorLookup.Found(hit.venue)
            }
            none != null -> {
                synchronized(lock) { noneMem[cell] = none.atMs }
                IndoorLookup.None
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** A cached venue answers for a point inside it or within [IndoorParser.NEAR_M] of it (how the fetch picks one). */
    private fun serves(v: IndoorVenue, p: LatLng): Boolean = IndoorShapes.distanceM(v.outline, p) <= IndoorParser.NEAR_M

    private fun remember(v: IndoorVenue) {
        val now = clock()
        synchronized(lock) { lru[v.id] = Mem(v, now) }
        try {
            dir.mkdirs()
            writeAtomic(venueFile(v.id)) { out -> json.encodeToStream(CachedVenue.serializer(), CachedVenue(VERSION, now, v), out) }
            val o = v.outline
            val entry = IdxVenue(
                v.id, now,
                o.minOf { it.lat }, o.minOf { it.lng }, o.maxOf { it.lat }, o.maxOf { it.lng },
            )
            val idx = loadIndex()
            val kept = (idx.venues.filter { it.id != v.id } + entry).sortedByDescending { it.fetchedAtMs }
            val dropped = kept.drop(MAX_DISK_VENUES)
            dropped.forEach { venueFile(it.id).delete() }
            saveIndex(idx.copy(venues = kept.take(MAX_DISK_VENUES)))
        } catch (e: Exception) {
            // a full disk only costs the cache, never the answer
        }
    }

    private fun rememberNone(p: LatLng) {
        val now = clock()
        val cell = cellOf(p)
        synchronized(lock) { noneMem[cell] = now }
        try {
            dir.mkdirs()
            val idx = loadIndex()
            val none = (idx.none.filter { it.cell != cell && now - it.atMs < NONE_TTL_MS } + IdxNone(cell, now)).takeLast(MAX_NONE_CELLS)
            saveIndex(idx.copy(none = none))
        } catch (e: Exception) {
        }
    }

    private fun venueFile(id: String) = File(dir, "v_$id.json")
    private fun indexFile() = File(dir, "index.json")

    @OptIn(ExperimentalSerializationApi::class)
    private fun loadIndex(): Index = synchronized(lock) {
        index ?: run {
            val loaded = try {
                indexFile().takeIf { it.isFile }?.inputStream()?.use { json.decodeFromStream(Index.serializer(), it) }
                    ?.takeIf { it.v == VERSION }
            } catch (e: Exception) {
                null
            }
            (loaded ?: Index()).also { index = it }
        }
    }

    private fun saveIndex(idx: Index) {
        synchronized(lock) { index = idx }
        writeAtomic(indexFile()) { out -> json.encodeToStream(Index.serializer(), idx, out) }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun readVenue(id: String): CachedVenue? = try {
        venueFile(id).takeIf { it.isFile }?.inputStream()?.use { json.decodeFromStream(CachedVenue.serializer(), it) }
            ?.takeIf { it.v == VERSION }
    } catch (e: Exception) {
        null
    }

    private fun writeAtomic(target: File, write: (java.io.OutputStream) -> Unit) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.outputStream().use(write)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    companion object {
        const val VERSION = 1
        const val TTL_MS = 30L * 24 * 3600 * 1000
        const val NONE_TTL_MS = 7L * 24 * 3600 * 1000
        const val MIN_GAP_MS = 2_000L
        const val BACKOFF_BASE_MS = 30_000L
        const val BACKOFF_MAX_MS = 15L * 60 * 1000
        const val MEMORY_VENUES = 8
        const val MAX_DISK_VENUES = 40
        const val MAX_NONE_CELLS = 400

        /** A ~100 m grid cell, the key of a "nothing here" answer. */
        internal fun cellOf(p: LatLng): String = "${floor(p.lat * 1000).toLong()},${floor(p.lng * 1000).toLong()}"
    }
}
