package app.vela.data

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import app.vela.R
import app.vela.core.data.LowDataMode
import app.vela.core.data.OfflineRank
import app.vela.core.model.LatLng
import app.vela.core.model.Place
import app.vela.core.model.PopularTimes
import app.vela.core.model.Review
import app.vela.core.source.LiveSources
import app.vela.core.source.PlaceSources
import app.vela.core.source.SearchSources
import app.vela.core.source.SourceAsk
import app.vela.core.source.SourceHit
import app.vela.core.source.SourceLog
import app.vela.core.source.SourceMatch
import app.vela.core.source.SourceNeed
import app.vela.core.source.SourcePlace
import app.vela.core.source.closedBy
import app.vela.core.source.week
import app.vela.ui.GoogleFree
import app.vela.ui.LoadPhotos
import app.vela.ui.PhotosOnTap
import app.vela.ui.ShowReviews
import app.vela.ui.map.MapUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** One switch of Settings > Places > "Other sites"; [key] is the site's name in `core/source`. */
class OtherSite(val key: String, val label: Int, val hint: Int)

/** The numbers that are only true now, for the cards that ask for them themselves; set by [OtherSites] (SPEC 5.16). */
object LiveSites {
    @Volatile var live: LiveSources? = null
}

/** The sites' own switches (prefs `source_<key>`), ON by default. "Use less data" turns every site off, whatever they say. */
object OtherSiteSwitches {
    val ALL = listOf(
        OtherSite("wanderlog", R.string.source_wanderlog, R.string.source_wanderlog_hint),
        OtherSite("yandex", R.string.source_yandex, R.string.source_yandex_hint),
        OtherSite("tripadvisor", R.string.source_tripadvisor, R.string.source_tripadvisor_hint),
        OtherSite("kayak", R.string.source_kayak, R.string.source_kayak_hint),
        OtherSite("trip", R.string.source_trip, R.string.source_trip_hint),
        OtherSite("komoot", R.string.source_komoot, R.string.source_komoot_hint),
        OtherSite("fresha", R.string.source_fresha, R.string.source_fresha_hint),
        OtherSite("naver", R.string.source_naver, R.string.source_naver_hint),
        OtherSite("kakao", R.string.source_kakao, R.string.source_kakao_hint),
        OtherSite("arcgis", R.string.source_arcgis, R.string.source_arcgis_hint),
        OtherSite("gelbeseiten", R.string.source_gelbeseiten, R.string.source_gelbeseiten_hint),
        OtherSite("yellowpages", R.string.source_yellowpages, R.string.source_yellowpages_hint),
        OtherSite("localch", R.string.source_localch, R.string.source_localch_hint),
        OtherSite("openingstijden", R.string.source_openingstijden, R.string.source_openingstijden_hint),
        OtherSite("registerus", R.string.source_registerus, R.string.source_registerus_hint),
        OtherSite("registerca", R.string.source_registerca, R.string.source_registerca_hint),
    )

    /** The sites with live numbers (SPEC 5.16), under "Live numbers". Yandex Maps' busy hours go with its switch above. */
    val LIVE = listOf(
        OtherSite("affluences", R.string.source_affluences, R.string.source_affluences_hint),
        OtherSite("crunch", R.string.source_crunch, R.string.source_crunch_hint),
        OtherSite("magicline", R.string.source_magicline, R.string.source_magicline_hint),
        OtherSite("fitx", R.string.source_fitx, R.string.source_fitx_hint),
        OtherSite("fuelit", R.string.source_fuelit, R.string.source_fuelit_hint),
        OtherSite("fuelfr", R.string.source_fuelfr, R.string.source_fuelfr_hint),
        OtherSite("fuelat", R.string.source_fuelat, R.string.source_fuelat_hint),
        OtherSite("fuelhr", R.string.source_fuelhr, R.string.source_fuelhr_hint),
        OtherSite("fuelsi", R.string.source_fuelsi, R.string.source_fuelsi_hint),
        OtherSite("fuelcl", R.string.source_fuelcl, R.string.source_fuelcl_hint),
        OtherSite("fueldk", R.string.source_fueldk, R.string.source_fueldk_hint),
        OtherSite("fuelwa", R.string.source_fuelwa, R.string.source_fuelwa_hint),
        OtherSite("fuelmx", R.string.source_fuelmx, R.string.source_fuelmx_hint),
        OtherSite("petrolspy", R.string.source_petrolspy, R.string.source_petrolspy_hint),
        OtherSite("parkwhiz", R.string.source_parkwhiz, R.string.source_parkwhiz_hint),
        OtherSite("spothero", R.string.source_spothero, R.string.source_spothero_hint),
        OtherSite("parkparis", R.string.source_parkparis, R.string.source_parkparis_hint),
        OtherSite("parkgent", R.string.source_parkgent, R.string.source_parkgent_hint),
        OtherSite("parkbasel", R.string.source_parkbasel, R.string.source_parkbasel_hint),
        OtherSite("parkbologna", R.string.source_parkbologna, R.string.source_parkbologna_hint),
        OtherSite("parknantes", R.string.source_parknantes, R.string.source_parknantes_hint),
        OtherSite("parkstrasbourg", R.string.source_parkstrasbourg, R.string.source_parkstrasbourg_hint),
    )

    private val off = mutableStateOf<Set<String>>(emptySet())

    fun init(context: Context) {
        val p = prefs(context)
        off.value = (ALL + LIVE).map { it.key }.filterNot { p.getBoolean("source_$it", true) }.toSet()
    }

    fun on(key: String): Boolean = key !in off.value

    fun set(context: Context, key: String, value: Boolean) {
        off.value = if (value) off.value - key else off.value + key
        prefs(context).edit().putBoolean("source_$key", value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}

/**
 * What other sites added to the open place (SPEC 5.15). Kept apart from the place itself, which is written to caches and to the offline
 * places, where these values would pass for Google's. The sheet draws [filled], and a value Google gives later wins by itself.
 */
object OtherSiteInfo {
    data class Shown(val placeId: String, val details: List<SourcePlace> = emptyList(), val reviews: List<SourcePlace> = emptyList(), val week: PopularTimes? = null, val closedBy: String? = null)

    /** What the sheet shows that is not the place's own, and from whom: "rating" to "KAYAK". */
    class Filled(val place: Place, val credits: Map<String, String>)

    val current = mutableStateOf<Shown?>(null)

    /** Set by the sheet: true while its body is scrolled. An answer waits for that to end, so no line moves under the reader's eyes. */
    @Volatile var reading: () -> Boolean = { false }

    internal val reviewsOpen = MutableStateFlow<String?>(null)

    internal val room = mutableStateOf<Pair<String, Set<SourceNeed>>?>(null)

    /** The page of [placeId] keeps the line (or the photo strip) of [need] free: a site that can fill it is being asked. Given back once, when all have answered. */
    fun holds(placeId: String, need: SourceNeed): Boolean = room.value?.let { it.first == placeId && need in it.second } == true

    /** The reviews of [placeId] are on the screen: only now are other sites asked for theirs. */
    fun reviewsReached(placeId: String) { reviewsOpen.value = placeId }

    fun of(placeId: String?): Shown? = current.value?.takeIf { it.placeId == placeId }

    @Composable
    fun filled(place: Place): Filled {
        val shown = of(place.id)
        val gone = stringResource(R.string.place_maybe_closed)
        return remember(place, shown) {
            if (shown == null) return@remember Filled(place, emptyMap())
            val f = fill(place, shown)
            // Only a hint, and only where nothing at all says when or whether the place is open.
            if (shown.closedBy == null || !unknownOpen(f.place)) f else Filled(f.place.copy(statusText = gone.format(shown.closedBy)), f.credits)
        }
    }

    internal fun unknownOpen(p: Place): Boolean = p.hours.isEmpty() && p.statusText.isNullOrBlank() && p.openNow == null && !p.permanentlyClosed && !p.temporarilyClosed

    /** [p] with what it lacks out of [shown]. Nothing [p] has is touched. */
    internal fun fill(p: Place, shown: Shown): Filled {
        var out = p
        val by = LinkedHashMap<String, String>()
        for (s in shown.details) {
            val credit = creditOf(s)
            s.rating?.takeIf { out.rating == null }?.let {
                // A score out of ten is shown on the five stars every rating here has.
                out = out.copy(rating = (it.value / it.best * 50).roundToInt() / 10.0, reviewCount = it.count); by["rating"] = credit
            }
            if (out.hours.size < 2 && s.hours.size >= 2) { out = out.copy(hours = s.hours); by["hours"] = credit }
            s.phone?.takeIf { out.phone.isNullOrBlank() }?.let { out = out.copy(phone = it); by["phone"] = credit }
            if (out.photoUrls.isEmpty() && s.photos.isNotEmpty()) {
                out = out.copy(photoUrls = s.photos, photoDates = emptyList(), photoCategories = emptyList()); by["photos"] = credit
            }
        }
        // Google's own busy hours win; a chart of another site's says so.
        shown.week?.takeIf { out.popularTimes?.days.isNullOrEmpty() }?.let { out = out.copy(popularTimes = it); by["busy"] = "Yandex Maps" }
        return Filled(out, by)
    }

    /** Whether the rating of [shownPlace], as the sheet draws it, is another site's. */
    fun rates(shownPlace: Place): Boolean = shownPlace.rating != null &&
        of(shownPlace.id)?.details.orEmpty().any { s -> s.rating?.let { it.count == shownPlace.reviewCount && (it.value / it.best * 50).roundToInt() / 10.0 == shownPlace.rating } == true }

    /** The site, and whose data it hands out when that is not its own. */
    fun creditOf(s: SourcePlace): String = s.origin?.let { "$it, ${s.label}" } ?: s.label

    /** A site's reviews in the form the reviews tab draws. One without stars has 0. */
    fun reviewsOf(s: SourcePlace): List<Review> = s.reviews.map { r ->
        Review(r.author?.ifBlank { null } ?: s.label, null, r.rating?.roundToInt()?.coerceIn(1, 5) ?: 0, r.date, r.translation ?: r.text, r.photos)
    }
}

/**
 * Asks other sites for what the open place still lacks once Google has had its turn. One coroutine follows the open place and is canceled
 * with it. Nothing waits for it: an answer that never comes leaves no trace on the page.
 */
@Singleton
class OtherSites @Inject constructor(private val places: PlaceSources, private val live: LiveSources, private val search: SearchSources) {
    private var ownMap: suspend (Place) -> List<Place> = { emptyList() }

    init {
        LiveSites.live = live
        search.enabled = OtherSiteSwitches::on
        SearchSources.spareReverse = { at -> quietly { search.reverse(at, Locale.getDefault().language) } }
        OpenSearchWait.backup = ::found
    }

    /** ArcGIS's rows for a text while it is typed: a backup beside Photon and the phone's own data. */
    suspend fun typed(text: String, near: LatLng?): List<Place> = quietly { search.suggest(text, near) }.orEmpty()

    /** ArcGIS's answer to a finished text. It is asked for names and addresses; a kind of place is Vela's own data's to answer. */
    suspend fun found(text: String, near: LatLng?): List<Place> = if (OfflineRank.isCategoryQuery(text)) emptyList() else quietly { search.search(text, near) }.orEmpty()

    private suspend fun <T> quietly(block: suspend () -> T?): T? = try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /** [ownMap] = the rows around a place in the archive the map is drawn from. */
    fun follow(scope: CoroutineScope, state: StateFlow<MapUiState>, ownMap: suspend (Place) -> List<Place> = { emptyList() }) {
        this.ownMap = ownMap
        scope.launch {
            state.map { st -> st.selected?.id?.takeIf { !st.navigating } }.distinctUntilChanged().collectLatest { id ->
                OtherSiteInfo.reviewsOpen.value = null
                OtherSiteInfo.room.value = null
                if (id == null) return@collectLatest // what is shown stays for the sheet that is sliding out
                OtherSiteInfo.current.value = OtherSiteInfo.of(id)
                state.value.selected?.takeIf { it.id == id && !LowDataMode.enabled && suits(it) }?.let { p ->
                    val open = question(p, missing(p, photos = wantsPhotos()), every = false)
                    OtherSiteInfo.room.value = id to withContext(Dispatchers.Default) { places.likely(open) }
                }
                ask(id, state)
            }
        }
    }

    /** "Clear history" in Settings. */
    fun clear() { places.clear(); live.clear(); OtherSiteInfo.current.value = null }

    private suspend fun ask(id: String, state: StateFlow<MapUiState>): Unit = coroutineScope<Unit> {
        fun place() = state.value.selected?.takeIf { it.id == id }
        launch { delay(ROOM_MS); untilTop(); OtherSiteInfo.room.value = null }
        delay(SETTLE_MS)
        withTimeoutOrNull(GOOGLE_MS) { state.first { !it.loadingDetails && !it.photosLoading && it.tapResolvingFor != id } }
        if (LowDataMode.enabled || place()?.let { suits(it) } != true) {
            OtherSiteInfo.room.value = null
            return@coroutineScope
        }
        launch {
            val p = place() ?: return@launch
            var need = missing(p, photos = wantsPhotos() && !state.value.photosLoading)
            if (need.isEmpty()) SourceLog.skipped("details", p.category, listOf("all=nothing is missing"))
            if (SourceNeed.HOURS in need) ownHours(p)?.let { s ->
                untilTop(); put(id) { it.copy(details = it.details.plusNew(s)) }
                need = need - SourceNeed.HOURS
            }
            if ((need - SourceNeed.PHONE).isNotEmpty()) places.details(question(p, need, every = false)).collect { s -> untilTop(); put(id) { it.copy(details = it.details.plusNew(s)) } }
            untilTop()
            OtherSiteInfo.room.value = null
            // Nobody knows its hours: a city's register may know that it has closed.
            val now = place()?.takeIf { x -> OtherSiteInfo.unknownOpen(x) && OtherSiteInfo.of(id)?.details.orEmpty().none { it.hours.isNotEmpty() } } ?: return@launch
            live.closedBy(now, OtherSiteSwitches::on)?.let { by -> untilTop(); put(id) { it.copy(closedBy = by) } }
        }
        launch {
            val p = place()?.takeIf { it.popularTimes?.days.isNullOrEmpty() } ?: return@launch
            live.week(p, OtherSiteSwitches::on)?.let { w -> put(id) { it.copy(week = w) } }
        }
        launch {
            OtherSiteInfo.reviewsOpen.first { it == id }
            val p = place()?.takeIf { ShowReviews.on.value } ?: return@launch
            places.details(question(p, setOf(SourceNeed.REVIEWS), every = true)).collect { s -> if (s.reviews.isNotEmpty()) put(id) { it.copy(reviews = it.reviews.plusNew(s)) } }
        }
    }

    /** The hours in Vela's own places archive (the chains' own sites through AllThePlaces, and OpenStreetMap, baked once a week): no other site is asked. */
    private suspend fun ownHours(p: Place): SourcePlace? {
        val rows = quietly { withTimeoutOrNull(MAP_MS) { ownMap(p) } }.orEmpty().filter { it.hours.size >= 7 }
        val hit = SourceMatch.best(p, rows) { SourceHit(it.name, it.location, it.address, listOfNotNull(it.phone)) } ?: return null
        return SourcePlace("AllThePlaces, OpenStreetMap", hours = hit.hours, readAt = System.currentTimeMillis())
    }

    private fun List<SourcePlace>.plusNew(s: SourcePlace) = if (any { it.label == s.label }) map { if (it.label == s.label) s else it } else this + s

    private fun put(id: String, change: (OtherSiteInfo.Shown) -> OtherSiteInfo.Shown) {
        OtherSiteInfo.current.value = change(OtherSiteInfo.of(id) ?: OtherSiteInfo.Shown(id))
    }

    private suspend fun untilTop() { while (OtherSiteInfo.reading()) delay(300) }

    private fun wantsPhotos() = LoadPhotos.on.value && !PhotosOnTap.on.value

    private fun question(p: Place, need: Set<SourceNeed>, every: Boolean): SourceAsk {
        val why = { key: String -> if (OtherSiteSwitches.on(key)) "Google has it" else "switch" }
        return SourceAsk(p, need, GoogleFree.on.value, false, Locale.getDefault().language, listOfNotNull(p.website, p.actionUrl), if (SourceNeed.HOURS in need) MOST_SITES + 1 else MOST_SITES, every, why) { key ->
            // Wanderlog hands out Google's own data: beside a full answer of Google's it can add nothing.
            OtherSiteSwitches.on(key) && (key != "wanderlog" || p.reviewCount == null)
        }
    }

    companion object {
        /** Sites one card may ask: two for the details (three when the hours are missing: the last may be a country's directory), two for the
         *  reviews, each at most three requests. */
        const val MOST_SITES = 2
        private const val ROOM_MS = 8_000L // the longest a line or the photo strip is kept free
        private const val SETTLE_MS = 600L // the details load of a fresh pick has begun by then
        private const val GOOGLE_MS = 8_000L
        private const val MAP_MS = 4_000L

        private val NO_SITE = listOf("pin:", "shape:", "parking:", "addr:", "gtfs:", "bikeshare:")
        private val STOP = Regex("\\bstop\\b|transit|subway|train station|tram|light rail|bus station|ferry terminal", RegexOption.IGNORE_CASE)
        private val OPEN_AIR = Regex("mountain|peak|\\blake\\b|\\briver\\b|trail|viewpoint|scenic|waterfall|island|historical landmark", RegexOption.IGNORE_CASE)
        private val HOTEL = Regex("hotel|motel|hostel|resort|lodging|guest house|bed (&|and) breakfast|inn\\b", RegexOption.IGNORE_CASE)

        /** What a bare address is called: by the open geocoders, the phone and Google. */
        private val ADDRESS = setOf("address", "building", "postal code", "street", "road", "house", "premise")

        /** A business or a sight on its own page: never a pin, an address, a stop, an area, or a place that is gone. */
        internal fun suits(p: Place): Boolean = p.category != null && p.category?.trim()?.lowercase() !in ADDRESS && !p.permanentlyClosed && !p.locationHidden &&
            NO_SITE.none { p.id.startsWith(it) } && !STOP.containsMatchIn(p.category.orEmpty())

        /** What is worth a request: a hotel has no opening hours, a peak or a lake none either, and a phone number alone is not. No hotel's price: no site has it for the night you want. */
        internal fun missing(p: Place, photos: Boolean): Set<SourceNeed> {
            val hotel = HOTEL.containsMatchIn(p.category.orEmpty())
            val need = buildSet {
                if (p.rating == null) add(SourceNeed.RATING)
                if (p.hours.size < 2 && !hotel && !p.temporarilyClosed && !OPEN_AIR.containsMatchIn(p.category.orEmpty())) add(SourceNeed.HOURS)
                if (photos && p.photoUrls.isEmpty()) add(SourceNeed.PHOTOS)
            }
            return if (need.isEmpty() || !p.phone.isNullOrBlank()) need else need + SourceNeed.PHONE
        }
    }
}
