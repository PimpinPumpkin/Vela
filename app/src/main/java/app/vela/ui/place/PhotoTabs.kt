package app.vela.ui.place

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vela.core.data.google.PhotoTabRepository
import app.vela.core.data.google.parse.PhotoChip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** One photo tab of a place's browser (Menu, Latest, a dish): its photos so far and whether more are coming. */
data class TabPhotos(val urls: List<String> = emptyList(), val next: String? = null, val loading: Boolean = false, val loaded: Boolean = false)

/** What is known of one place: its photo browser's tabs (null until they answer), whether that failed, and each tab's photos by its token. */
data class PhotoTabsEntry(
    val chips: List<PhotoChip>? = null, val chipsLoading: Boolean = false, val failed: Boolean = false, val tabs: Map<String, TabPhotos> = emptyMap(),
)

/**
 * The photo browser's tabs and their photos, in one place so every screen that shows them shares one request
 * per tab ([PhotoTabRepository]). A screen calls [ensureChips] and [ensureTab] from an effect; each asks only
 * when the answer is missing. Set up by the view model ([attach]); without that every call does nothing.
 */
object PhotoTabs {
    private const val MAX_PLACES = 30

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var repo: PhotoTabRepository? = null
    private var entries by mutableStateOf<Map<String, PhotoTabsEntry>>(emptyMap())

    fun attach(repository: PhotoTabRepository) { repo = repository }

    /** Photo loading is on and Google is not switched off. */
    fun allowed(): Boolean = repo != null && app.vela.ui.LoadPhotos.on.value && !app.vela.ui.PhotosOnTap.on.value && !app.vela.ui.GoogleFree.on.value && !app.vela.core.data.LowDataMode.enabled

    fun entry(featureId: String?): PhotoTabsEntry = featureId?.let { entries[it] } ?: PhotoTabsEntry()

    private fun update(fid: String, f: (PhotoTabsEntry) -> PhotoTabsEntry) {
        synchronized(this) {
            val cur = entries
            val next = LinkedHashMap(cur)
            val e = f(next.remove(fid) ?: PhotoTabsEntry())
            next[fid] = e
            while (next.size > MAX_PLACES) next.remove(next.keys.first())
            entries = next
        }
    }

    /** The place's chips, once. A failed request is asked again only after the repository's wait. */
    fun ensureChips(featureId: String?) {
        val fid = featureId?.takeIf { it.contains(":") } ?: return
        val r = repo ?: return
        val e = entry(fid)
        if (e.chips != null || e.chipsLoading) return
        update(fid) { it.copy(chipsLoading = true) }
        scope.launch {
            val chips = r.chips(fid)
            update(fid) { it.copy(chips = chips, chipsLoading = false, failed = chips == null) }
        }
    }

    /** The first page of the photo tab [token] (Photos tab chips). */
    fun ensureTab(featureId: String?, token: String) {
        val fid = featureId?.takeIf { it.contains(":") } ?: return
        val r = repo ?: return
        val t = entry(fid).tabs[token]
        if (t != null && (t.loaded || t.loading)) return
        startTab(r, fid, token, "")
    }

    /** The next page of [token] when there is one and none is loading. */
    fun moreTab(featureId: String?, token: String) {
        val fid = featureId?.takeIf { it.contains(":") } ?: return
        val r = repo ?: return
        val t = entry(fid).tabs[token] ?: return
        val next = t.next ?: return
        if (t.loading) return
        startTab(r, fid, token, next)
    }

    /** Marks the tab loading BEFORE the coroutine starts, so a second call in the same frame (a scroll, the other screen) asks nothing. */
    private fun startTab(r: PhotoTabRepository, fid: String, token: String, cursor: String) {
        update(fid) { it.copy(tabs = it.tabs + (token to (it.tabs[token] ?: TabPhotos()).copy(loading = true))) }
        scope.launch { loadTab(r, fid, token, cursor) }
    }

    private suspend fun loadTab(r: PhotoTabRepository, fid: String, token: String, cursor: String) {
        update(fid) { it.copy(tabs = it.tabs + (token to (it.tabs[token] ?: TabPhotos()).copy(loading = true))) }
        val page = r.tabPhotos(fid, token, cursor)
        update(fid) { e ->
            val old = e.tabs[token] ?: TabPhotos()
            val urls = if (page == null) old.urls else (old.urls + page.photos.map { it.url }).distinct()
            e.copy(tabs = e.tabs + (token to TabPhotos(urls, page?.nextToken, loading = false, loaded = page != null || old.loaded)))
        }
    }
}
