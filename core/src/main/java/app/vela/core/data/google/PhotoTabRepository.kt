package app.vela.core.data.google

import app.vela.core.data.MapDataSource
import app.vela.core.data.google.parse.PhotoChip
import app.vela.core.data.google.parse.PhotoPage
import app.vela.core.model.MenuSection
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The tabs of a place's photo browser ([PhotoChip]: All, Latest, Menu, a dish) and one page of photos per
 * tab, with the fewest requests: one for the tabs of a place and one per page. Answers are kept by feature
 * id for the newest [MAX_PLACES] places, later pages are not. A failure is not asked again for
 * [RETRY_AFTER_MS]. One request at a time.
 */
class PhotoTabRepository(
    private val source: MapDataSource,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private val chipsCache = lru<String, List<PhotoChip>>()
    private val pageCache = lru<String, PhotoPage>()
    private val menuCache = lru<String, List<MenuSection>>()
    private val failedAt = HashMap<String, Long>()

    /** Number of requests made so far (for tests and the diagnostics line). */
    @Volatile var requests = 0
        private set

    /** The place's chips; null when the request failed (or failed less than [RETRY_AFTER_MS] ago). */
    suspend fun chips(featureId: String): List<PhotoChip>? = lock.withLock {
        chipsCache[featureId]?.let { return it }
        if (recentlyFailed("c:$featureId")) return null
        requests++
        val r = runCatching { source.photoChips(featureId) }.getOrNull()
        if (r == null) markFailed("c:$featureId") else chipsCache[featureId] = r
        r
    }

    /** The place's menu as text, one request per place (no menu is an answer and is kept); null on failure. */
    suspend fun textMenu(featureId: String): List<MenuSection>? = lock.withLock {
        menuCache[featureId]?.let { return it }
        if (recentlyFailed("m:$featureId")) return null
        requests++
        val r = runCatching { source.placeMenu(featureId) }.getOrNull()
        if (r == null) markFailed("m:$featureId") else menuCache[featureId] = r
        r
    }

    /** One page of the tab [filter]; the first page is kept for the session. Null on failure. */
    suspend fun tabPhotos(featureId: String, filter: String, token: String = ""): PhotoPage? = lock.withLock {
        val key = "$featureId|$filter"
        if (token.isEmpty()) pageCache[key]?.let { return it }
        if (recentlyFailed("p:$key|$token")) return null
        requests++
        val r = runCatching { source.searchPhotoPage(featureId, token, filter) }.getOrNull()
        if (r == null) markFailed("p:$key|$token")
        else if (token.isEmpty()) pageCache[key] = r
        r
    }

    private fun markFailed(key: String) {
        if (failedAt.size > 200) failedAt.clear()
        failedAt[key] = now()
    }

    private fun recentlyFailed(key: String): Boolean = failedAt[key]?.let { now() - it < RETRY_AFTER_MS } == true

    companion object {
        const val MAX_PLACES = 24
        const val RETRY_AFTER_MS = 60_000L

        private fun <K, V> lru() = object : LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > MAX_PLACES * 4
        }
    }
}
