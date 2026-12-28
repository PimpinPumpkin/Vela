package app.vela.data

import app.vela.core.data.MapDataSource
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.source.SearchSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The open search ([MapDataSource.searchOpen], Photon) standing in for a search Google refused or
 * failed, on the phone and the car, bounded by the dial `openSearchWaitMs` (SPEC 11.5). Through the
 * shared client it waited out the client's whole 12 s call timeout before the screen said nothing
 * was found. The request runs on a scope of its own, so the deadline leaves its blocking reads
 * behind; what it brings after the deadline is dropped.
 */
object OpenSearchWait {
    /** The default wait. */
    const val WAIT_MS = 6_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** How long a search waits for the open search, from the dial, 1 to 12 s. */
    fun waitMs(): Long = app.vela.ui.AppTune.value("openSearchWaitMs", WAIT_MS.toDouble()).toLong().coerceIn(1_000L, 12_000L)

    /** A second geocoder (ArcGIS, SPEC 5.17), asked beside Photon: its rows go below Photon's, and it
     *  is waited for only when Photon has nothing. Set by [OtherSites]; never throws. */
    @Volatile var backup: (suspend (String, LatLng?) -> List<Place>)? = null

    /** The open search's places for [query] near [near], ranked from [rankFrom]; empty when it
     *  failed or did not answer within [waitMs]. [withBackup] = [backup] may be asked too. */
    suspend fun places(source: MapDataSource, query: String, near: LatLng?, rankFrom: LatLng?, withBackup: Boolean = true): List<Place> {
        val ms = waitMs()
        val asked = scope.async {
            val more = if (withBackup) backup?.let { ask -> async { ask(query, near) } } else null
            val open = source.searchOpen(query, near, rankFrom).places
            val extra = if (more == null) emptyList() else if (open.isEmpty() || more.isCompleted) more.await() else { more.cancel(); emptyList() }
            open + SearchSources.new(extra, open)
        }
        return try {
            withTimeoutOrNull(ms) { asked.await() }
                ?: emptyList<Place>().also { android.util.Log.i("VelaSearch", "open search: no answer within $ms ms") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        } finally {
            asked.cancel()
        }
    }
}
