package app.vela.data

import app.vela.core.data.MapDataSource
import app.vela.core.data.transit.StopBoardResolve
import app.vela.core.model.LatLng
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Google listing behind an open-feed stop icon, resolved once and kept.
 *
 * An icon-tapped stop carries an open-feed id, a name and coordinates but no
 * Google listing, and the board enrichment needs a Google feature id. The
 * lookup runs through the app's existing search path (one request: the stop's
 * name over a small window at its coordinates) and [StopBoardResolve] accepts
 * only a transit stop/station kind within 80 m with a name overlap - a wrong
 * stop's board is worse than none. The resolved id is cached by open-feed stop
 * id for the session (memory) and on disk (30 days), so an icon tap costs at
 * most one search more the first time, and nothing where the open feed is good. Never throws.
 */
sealed interface StopRefResult {
    /** Every listing whose board is the stop's, nearest first. */
    val featureIds: List<String> get() = when (this) {
        is Cached -> listOf(featureId) + more
        is Found -> listOf(featureId) + more
        Miss -> emptyList()
    }

    /** [more]: the other stands of a stop Google splits into lettered stands (nearest first,
     *  [featureId] is the nearest), whose boards together make the stop's board. */
    data class Cached(val featureId: String, val more: List<String> = emptyList()) : StopRefResult
    data class Found(val featureId: String, val more: List<String> = emptyList()) : StopRefResult
    data object Miss : StopRefResult
}

/** Session memory plus a small on-disk JSON cache of resolved stop listings. */
class StopGoogleRefs(private val backing: File) {
    private val lock = Any()
    private val mem = HashMap<String, Pair<String, Long>>()
    private val memMore = HashMap<String, List<String>>()

    /** The cached Google feature id for [openStopId], session first, then disk
     *  (30-day entries only), else null. */
    fun get(openStopId: String, nowMs: Long = System.currentTimeMillis()): String? = getAll(openStopId, nowMs).firstOrNull()

    /** Every cached listing for [openStopId]: the primary one first, then its sibling stands. */
    fun getAll(openStopId: String, nowMs: Long = System.currentTimeMillis()): List<String> {
        val key = StopBoardResolve.cacheKey(openStopId)
        if (key.isEmpty()) return emptyList()
        synchronized(lock) {
            mem[key]?.let { (fid, at) ->
                if (StopBoardResolve.refFresh(at, nowMs)) return listOf(fid) + memMore[key].orEmpty()
                mem.remove(key)
                memMore.remove(key)
            }
            val more = HashMap<String, List<String>>()
            val hit = loadLocked(more)[key]?.takeIf { StopBoardResolve.refFresh(it.second, nowMs) }?.first ?: return emptyList()
            mem[key] = hit to nowMs
            memMore[key] = more[key].orEmpty()
            return listOf(hit) + more[key].orEmpty()
        }
    }

    /** Remember [featureId] for [openStopId] (session + disk, capped). */
    fun put(openStopId: String, featureId: String, nowMs: Long = System.currentTimeMillis(), more: List<String> = emptyList()) {
        val key = StopBoardResolve.cacheKey(openStopId)
        val fid = featureId.trim()
        if (key.isEmpty() || !fid.contains(":")) return
        val others = more.map { it.trim() }.filter { it.contains(":") && it != fid }.distinct()
        synchronized(lock) {
            mem[key] = fid to nowMs
            memMore[key] = others
            while (mem.size > StopBoardResolve.REF_MAX_ENTRIES) {
                val oldest = mem.entries.minByOrNull { it.value.second } ?: break
                mem.remove(oldest.key)
                memMore.remove(oldest.key)
            }
            val moreMap = HashMap<String, List<String>>()
            val map = loadLocked(moreMap)
            map[key] = fid to nowMs
            moreMap[key] = others
            while (map.size > StopBoardResolve.REF_MAX_ENTRIES) {
                val oldest = map.entries.minByOrNull { it.value.second } ?: break
                map.remove(oldest.key)
            }
            saveLocked(map, moreMap)
        }
    }

    /**
     * The Google feature id for the open-feed stop ([openStopId], [name] at
     * [lat]/[lng]): the session/disk answer ([StopRefResult.Cached]), else ONE
     * search-path lookup ([StopRefResult.Found]), else [StopRefResult.Miss].
     * Off the main thread; cancelled with the stop's job.
     */
    suspend fun resolve(
        dataSource: MapDataSource,
        openStopId: String,
        name: String,
        lat: Double,
        lng: Double,
        busStop: Boolean? = null,
    ): StopRefResult {
        getAll(openStopId).takeIf { it.isNotEmpty() }?.let { return StopRefResult.Cached(it.first(), it.drop(1)) }
        suspend fun lookup(query: String): List<String> = runCatching {
            val res = dataSource.search(query, LatLng(lat, lng), StopBoardResolve.SEARCH_SPAN_M)
            StopBoardResolve.pickAll(res.places + listOfNotNull(res.focus), name, lat, lng, busStop)
                .mapNotNull { p -> p.featureId?.takeIf { it.contains(":") } }.distinct()
        }.getOrDefault(emptyList())
        // A bus stop asks "<name> bus stop" first (the stands that carry the boards); a miss
        // there falls back to the bare name, the one search every other stop runs.
        val query = StopBoardResolve.searchQuery(name, busStop)
        val fids = lookup(query).ifEmpty { if (query != name.trim()) lookup(name) else emptyList() }
        val fid = fids.firstOrNull() ?: return StopRefResult.Miss
        put(openStopId, fid, more = fids.drop(1))
        return StopRefResult.Found(fid, fids.drop(1))
    }

    internal fun sizeForTests(): Int = synchronized(lock) { loadLocked().size }

    /** Entries are read only at [VERSION]: before it a bus stop could resolve to the group
     *  listing of a stand-split stop, whose page has no departures, and that wrong answer
     *  would otherwise stay cached for 30 days. */
    private fun loadLocked(more: MutableMap<String, List<String>>? = null): LinkedHashMap<String, Pair<String, Long>> {
        val out = LinkedHashMap<String, Pair<String, Long>>()
        runCatching {
            if (!backing.exists()) return@runCatching
            val arr = JSONArray(backing.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id").takeIf { it.isNotEmpty() } ?: continue
                val fid = o.optString("fid").takeIf { it.contains(":") } ?: continue
                if (o.optInt("v", 1) < VERSION) continue
                out[StopBoardResolve.cacheKey(id)] = fid to o.optLong("at")
                val extra = o.optJSONArray("more")
                if (more != null && extra != null) {
                    more[StopBoardResolve.cacheKey(id)] = (0 until extra.length()).map { extra.optString(it) }.filter { it.contains(":") }
                }
            }
        }
        return out
    }

    private fun saveLocked(map: Map<String, Pair<String, Long>>, more: Map<String, List<String>>) {
        runCatching {
            val arr = JSONArray()
            for ((id, v) in map) {
                val o = JSONObject().put("id", id).put("fid", v.first).put("at", v.second).put("v", VERSION)
                more[id]?.takeIf { it.isNotEmpty() }?.let { o.put("more", JSONArray(it)) }
                arr.put(o)
            }
            val tmp = File(backing.path + ".tmp")
            tmp.writeText(arr.toString())
            tmp.renameTo(backing)
        }
    }

    private companion object {
        const val VERSION = 2
    }
}
