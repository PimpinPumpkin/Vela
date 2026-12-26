package app.vela.ui.place

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.vela.core.data.google.PhotoTabRepository
import app.vela.core.data.google.parse.PhotoChip
import app.vela.core.data.google.parse.SearchPhotosParser
import app.vela.core.model.MenuSection
import app.vela.core.model.Place
import app.vela.core.placedata.ExtraMenu
import app.vela.core.placedata.MenuSources
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** One photo tab of a place's browser (Menu, Latest, a dish): its photos so far and whether more are coming. */
data class TabPhotos(val urls: List<String> = emptyList(), val next: String? = null, val loading: Boolean = false, val loaded: Boolean = false)

/** What is known of one place: its photo browser's tabs (null until they answer), whether that failed, and each tab's photos by its token. */
data class PhotoTabsEntry(
    val chips: List<PhotoChip>? = null, val chipsLoading: Boolean = false, val failed: Boolean = false, val tabs: Map<String, TabPhotos> = emptyMap(),
    /** The menu as text, asked when the Menu tab opens: null until it answers or after a failure. */
    val text: List<MenuSection>? = null, val textLoading: Boolean = false,
) {
    /** Google lists a Menu tab for the place. */
    val hasMenuTab: Boolean get() = chips?.any { it.token == SearchPhotosParser.FILTER_MENU } == true
    /** Google's Menu or Food and drink tab is there: the place serves food, so its dish tiles are dishes. */
    val hasFoodTab: Boolean get() = hasMenuTab || chips?.any { it.token == FOOD_TAB_TOKEN } == true
    val dishes: List<PhotoChip> get() = chips?.filter { it.dish && it.thumbUrl != null }.orEmpty()
    val menu: TabPhotos get() = tabs[SearchPhotosParser.FILTER_MENU] ?: TabPhotos()
}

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

    fun attach(repository: PhotoTabRepository, menus: MenuSources) { repo = repository; sources = menus }

    // Menus from outside Google, only with "Use Vela without Google" on.

    /** What [MenuSources] found for one place, and whether it is still looking. */
    data class ExtraEntry(val menu: ExtraMenu? = null, val loading: Boolean = false)
    private var extras by mutableStateOf<Map<String, ExtraEntry>>(emptyMap())
    /** Whether the area's Wolt feed holds the place, by place id. */
    private var areaWolt by mutableStateOf<Map<String, Boolean>>(emptyMap())
    @Volatile private var sources: MenuSources? = null

    /** Under "Use Vela without Google" and not under Low data: Wolt's menu and the restaurant's own menu link may be asked for. */
    fun extraAllowed(): Boolean = app.vela.ui.GoogleFree.on.value && !app.vela.core.data.LowDataMode.enabled

    /** The menu the non-Google sources found for [place] (null until found, or when there is none). */
    fun extra(place: Place): ExtraMenu? = extras[place.id]?.menu?.takeIf { it.hasMenu }

    /**
     * For a list row: asks the area's Wolt feed (one request per ~2 km cell, shared by every row) whether the place is a Wolt venue. Never a menu, never a website.
     * Not on a low-RAM phone (a city feed is up to 4 MB of JSON) and not for a place that is no food place.
     */
    fun ensureArea(place: Place) {
        if (!extraAllowed() || app.vela.ui.MemoryPressure.lowRam || place.id.startsWith("pin:") || !menuPlaceServesFood(place.category, place.placeType, null)) return
        if (areaWolt.containsKey(place.id)) return
        val src = sources ?: return
        scope.launch {
            val v = runCatching { src.areaVenue(place.name, place.location) }.getOrNull()
            synchronized(this@PhotoTabs) { areaWolt = LinkedHashMap(areaWolt).also { m -> m[place.id] = v != null; while (m.size > 200) m.remove(m.keys.first()) } }
        }
    }

    /** What a list row already knows of a menu: a Wolt restaurant matched from the area feed, or a menu the place page found. No request. */
    fun rowKnowsMenu(place: Place): Boolean =
        areaWolt[place.id] == true || extra(place) != null

    fun extraLoading(place: Place): Boolean = extras[place.id]?.loading == true

    /** The lookup is running or about to start (not asked yet): a Menu tab opened from the results row's pill waits for it. */
    fun extraPending(place: Place): Boolean =
        extraAllowed() && !place.id.startsWith("pin:") && menuPlaceServesFood(place.category, place.placeType, null) && (extras[place.id]?.loading ?: true)

    /**
     * Looks for [place]'s menu outside Google, once per place: Wolt's whole menu, else a menu link on its own website. A place that
     * is not a food place, a dropped pin or one already asked is skipped; with external links hidden no page is fetched or offered.
     */
    fun ensureExtra(place: Place) {
        if (!extraAllowed() || place.id.startsWith("pin:") || !menuPlaceServesFood(place.category, place.placeType, null)) return
        if (extras[place.id] != null) return
        val src = sources ?: return
        val hide = app.vela.ui.HideExternalLinks.on.value
        updateExtra(place.id) { ExtraEntry(loading = true) }
        scope.launch {
            val found = runCatching { src.lookup(place.name, place.location, place.website.takeUnless { hide }, !app.vela.ui.MemoryPressure.lowRam) }.getOrNull()
            updateExtra(place.id) { ExtraEntry(menu = found ?: ExtraMenu()) }
        }
    }

    private fun updateExtra(id: String, f: (ExtraEntry?) -> ExtraEntry) {
        synchronized(this) {
            val next = LinkedHashMap(extras)
            next[id] = f(next.remove(id))
            while (next.size > MAX_PLACES) next.remove(next.keys.first())
            extras = next
        }
    }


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

    /** Google is on and Low data is off: the menu may be asked for (it is not a photo, so Load photos does not gate it). */
    fun textAllowed(): Boolean = repo != null && !app.vela.ui.GoogleFree.on.value && !app.vela.core.data.LowDataMode.enabled

    /** The menu as text, once per place; called only when the Menu tab is open. A failed request is asked again only after the repository's wait. */
    fun ensureText(featureId: String?) {
        val fid = featureId?.takeIf { it.contains(":") } ?: return
        val r = repo ?: return
        if (!textAllowed()) return
        val e = entry(fid)
        if (e.text != null || e.textLoading) return
        update(fid) { it.copy(textLoading = true) }
        scope.launch {
            val menu = r.textMenu(fid)
            update(fid) { it.copy(text = menu, textLoading = false) }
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

    /** The Overview's and the Menu tab's needs: the chips, then the menu photos when Google has a Menu tab for the place. */
    fun ensureMenu(featureId: String?) {
        val fid = featureId?.takeIf { it.contains(":") } ?: return
        val r = repo ?: return
        val e = entry(fid)
        if (e.chips == null) {
            if (e.chipsLoading) return
            update(fid) { it.copy(chipsLoading = true) }
            scope.launch {
                val chips = r.chips(fid)
                update(fid) { it.copy(chips = chips, chipsLoading = false, failed = chips == null) }
                if (chips != null && chips.any { it.token == SearchPhotosParser.FILTER_MENU }) loadTab(r, fid, SearchPhotosParser.FILTER_MENU, "")
            }
        } else if (e.hasMenuTab && !e.menu.loaded && !e.menu.loading) {
            startTab(r, fid, SearchPhotosParser.FILTER_MENU, "")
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
