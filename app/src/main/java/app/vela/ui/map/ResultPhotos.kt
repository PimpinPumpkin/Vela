package app.vela.ui.map

import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The photos of a card of the Directory tab, asked for when the card has been on screen a moment: one `hspqX` request, the same one a tap on
 * that place makes, through the view model's per-place cache, so opening the place afterwards costs nothing. Two run at a time, and nothing is
 * asked with photos off, with "Load photos only when I tap", with "Use less data" or without Google.
 */
internal object ResultPhotos {
    /** Feature id -> the place's photo URLs from its photo page. */
    val urls = mutableStateMapOf<String, List<String>>()
    /** The places whose photo page came back empty; asked again when their card is seen again. */
    val none = mutableStateMapOf<String, Boolean>()

    /** Set by the view model: one place's first photo page (cached), empty on failure. */
    @Volatile var fetch: (suspend (String) -> List<String>)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = Semaphore(2)
    private val inFlight = HashSet<String>()

    /** Whether a card may ask at all. */
    fun allowed(): Boolean = app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value &&
        !app.vela.core.data.LowDataMode.enabled && !app.vela.core.data.NoGoogle.enabled

    fun want(featureId: String?) {
        val fid = featureId?.takeIf { it.contains(':') } ?: return
        if (fid in urls || fid in inFlight) return
        if (!allowed()) return
        val f = fetch ?: return
        inFlight += fid
        scope.launch {
            // A fresh Google session answers its first seconds with no photos (the place page's
            // photo load retries for the same reason): up to three tries, the wait outside the gate.
            var got = emptyList<String>()
            for (attempt in 0 until TRIES) {
                if (attempt > 0) delay(app.vela.core.util.Jitter.around(RETRY_MS + (attempt - 1) * 1000L))
                got = runCatching { gate.withPermit { f(fid) } }.getOrDefault(emptyList())
                if (got.isNotEmpty()) break
            }
            inFlight -= fid
            // An empty answer is not stored, so a tile seen again later asks again.
            if (got.isEmpty()) none[fid] = true else {
                none.remove(fid)
                if (urls.size >= MAX_PLACES) urls.keys.firstOrNull()?.let { urls.remove(it) }
                urls[fid] = got
            }
        }
    }

    private const val MAX_PLACES = 120
    private const val TRIES = 3
    private const val RETRY_MS = 2500L
}
