package app.vela.ui.map

import app.vela.core.area.AreaDescription
import app.vela.core.area.AreaOpenPolicy
import app.vela.core.model.Place
import app.vela.core.model.PlaceDetails
import app.vela.data.AreaSheetRepository
import app.vela.ui.AreaPages
import app.vela.ui.place.AreaSheetHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Loads the page of the open city, region or country into [AreaSheetHolder] (SPEC 5.13). It watches the open place itself, so
 * every way a place can open (a suggestion, a search, a map label, a recent or saved place, a link) ends in the same page, also
 * when the place's type only arrives with its details. One load per open place, canceled when another place opens.
 */
internal class AreaSheetControl(
    private val scope: CoroutineScope,
    private val repo: AreaSheetRepository,
    private val state: StateFlow<MapUiState>,
    /** Gives the open place with this id an area type its reply did not name. */
    private val setType: (id: String, type: String) -> Unit,
    /** Searches for this around the open area. */
    private val searchAround: (query: String) -> Unit,
) {
    private var job: Job? = null
    private var loadedFor: String? = null
    private var asked: String? = null

    fun start() {
        AreaSheetHolder.onSeeAllHotels = { searchAround("hotels") }
        AreaSheetHolder.onSeeAllAttractions = { searchAround("tourist attractions") }
        scope.launch {
            state.map { st -> st.selected?.takeUnless { it.id == st.tapResolvingFor || st.directionsOpen || st.navigating } to st.loadingDetails }
                .distinctUntilChanged()
                .collectLatest { (place, loading) -> onPlace(place, loading) }
        }
    }

    fun stop() {
        clear()
        AreaSheetHolder.onSeeAllHotels = null
        AreaSheetHolder.onSeeAllAttractions = null
    }

    private fun clear() {
        job?.cancel()
        loadedFor = null
        AreaSheetHolder.current.value = null
    }

    private suspend fun onPlace(place: Place?, loading: Boolean) {
        val shown = place?.let { AreaPages.areaOf(it) ?: it }
        if (shown == null || !AreaPages.on.value) { clear(); return }
        when (AreaOpenPolicy.step(shown, loadedFor, loading, asked)) {
            AreaOpenPolicy.Step.LOAD -> load(shown)
            AreaOpenPolicy.Step.TRAVEL_PRECHECK -> {
                if (loadedFor != null) clear()
                delay(SETTLE_MS) // the type may still be on its way
                asked = shown.id
                job = scope.launch { repo.untypedCityType(shown)?.let { setType(shown.id, it) } }
            }
            AreaOpenPolicy.Step.NONE -> if (loadedFor == shown.id) keepDescription(shown) else if (loadedFor != null) clear()
        }
    }

    private fun load(place: Place) {
        job?.cancel()
        loadedFor = place.id
        AreaSheetHolder.current.value = null
        job = scope.launch {
            val data = repo.load(place)
            if (loadedFor != place.id) return@launch
            AreaSheetHolder.current.value = place.id to data
            state.value.selected?.takeIf { it.id == place.id }?.let(::keepDescription)
        }
    }

    /** The details of a place can land after its page: their text goes into the page. */
    private fun keepDescription(place: Place) {
        val (id, data) = AreaSheetHolder.current.value ?: return
        if (id != place.id) return
        val text = mergedAreaDescription(
            data.description,
            PlaceDetails(editorialSummary = place.editorialSummary, descriptionSourceLabel = place.descriptionSourceLabel, descriptionSourceUrl = place.descriptionSourceUrl),
        )
        if (text != null && text != data.description) AreaSheetHolder.current.value = id to data.copy(description = text)
    }

    private companion object {
        const val SETTLE_MS = 600L
    }
}

/** [old] with what the details [d] add: their text when there is none yet, and a missing source. Text already shown is never replaced. */
internal fun mergedAreaDescription(old: AreaDescription?, d: PlaceDetails): AreaDescription? {
    if (d.editorialSummary == null && d.descriptionSourceLabel == null && d.descriptionSourceUrl == null) return old
    if (old == null) return d.editorialSummary?.let { AreaDescription(it, d.descriptionSourceLabel, d.descriptionSourceUrl) }
    return old.copy(sourceLabel = old.sourceLabel ?: d.descriptionSourceLabel, sourceUrl = old.sourceUrl ?: d.descriptionSourceUrl)
}

/** Whether the category chips stay over the map while a city or a neighborhood is open. */
internal fun chipsOverArea(state: MapUiState): Boolean = state.selected?.takeUnless { state.directionsOpen || state.navigating }
    ?.let { AreaPages.areaOf(it) }?.let { app.vela.core.area.AreaText.keepsMapChips(it) } == true
