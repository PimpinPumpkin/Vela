package app.vela.car.screen

import app.vela.core.data.OfflineAddressStore
import app.vela.core.data.OfflineRank
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import app.vela.core.util.AddressQuery
import app.vela.offline.PlacesArchiveSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A car search that Google refused (`GoogleRefusedException`, then held by `SearchRefusal`) or
 * that failed, answered as the phone answers it (SPEC 5.6, When Google refuses a search): Vela's
 * own places first (the place packs, the places archive, and the downloaded addresses for a typed
 * address), then, unless those answer a kind of place or a name near the car, the open search
 * ([app.vela.core.data.MapDataSource.searchOpen]) after them. The screens say the rows are from
 * open map data, or with none that search is not working.
 */
internal object CarOpenSearch {
    /** Vela's own hits this close to the car answer a name alone (the phone's `GOOGLE_FREE_NEAR_M`). */
    const val NEAR_M = 3_000.0

    /** An open search row this close to one of Vela's own with the same name is that place (the phone's 120 m). */
    const val SAME_PLACE_M = 120.0

    /** The answer for [query] around [near]. [stream] reads the places archive over the network
     *  where none is downloaded, as a submitted search does; typing reads the downloaded files only. */
    suspend fun find(deps: CarDeps, query: String, near: LatLng?, stream: Boolean): List<Place> {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val own = withContext(Dispatchers.IO) { own(deps, query, near, stream) }
        val t1 = android.os.SystemClock.elapsedRealtime()
        if (answersAlone(query, near, own)) {
            android.util.Log.i("VelaSearch", "car open search: own data ${own.size} in ${t1 - t0} ms, open search not asked")
            return own
        }
        val open = runCatching { deps.mapDataSource.searchOpen(query, near, near).places }.getOrDefault(emptyList())
        android.util.Log.i("VelaSearch", "car open search: own data ${own.size} in ${t1 - t0} ms, open search ${open.size} in ${android.os.SystemClock.elapsedRealtime() - t1} ms")
        return merge(own, open)
    }

    /** The place packs with the places archive, and the downloaded addresses for an address. */
    private suspend fun own(deps: CarDeps, query: String, near: LatLng?, stream: Boolean): List<Place> {
        val archive = near?.let {
            runCatching { PlacesArchiveSearch.around(deps.placesStore, deps.archiveHttp, query, it, stream) }.getOrDefault(emptyList())
        }.orEmpty()
        val pois = runCatching { deps.offlinePois.search(query, near, extra = archive) }.getOrDefault(emptyList())
        val addrs = if (OfflineAddressStore.looksLikeAddress(query)) {
            runCatching { deps.offlineAddresses.geocode(query, near, limit = 4) }.getOrDefault(emptyList())
        } else emptyList()
        return (addrs + pois).distinctBy { it.id }
    }

    /** Whether Vela's own places [own] answer [query] without the open search: a kind of place
     *  ("coffee", a category chip) they hold, or a name they find within [NEAR_M] of the car. An
     *  address always asks the open search, which knows addresses better. */
    fun answersAlone(query: String, near: LatLng?, own: List<Place>): Boolean {
        if (own.isEmpty()) return false
        if (OfflineRank.isCategoryQuery(query)) return true
        if (AddressQuery.parse(query) != null) return false
        return near != null && own.any { it.location.distanceTo(near) <= NEAR_M }
    }

    /** [own], then the [open] rows that are not one of them. */
    fun merge(own: List<Place>, open: List<Place>): List<Place> = own + open.filterNot { p ->
        own.any { o -> o.name.equals(p.name, ignoreCase = true) && o.location.distanceTo(p.location) < SAME_PLACE_M }
    }
}
