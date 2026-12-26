package app.vela.ui.map

import app.vela.core.model.TravelMode
import app.vela.ui.KeptPage

/** Stable keys: asynchronous place details and route updates do not replay the entrance. */
internal enum class BottomOverlay(val slide: Boolean = true) {
    NONE(false), ARRIVAL, NAV_STOPS, STEPS(false), NAV_STOP_OFFER, NAV_CONTROLS,
    TRIP_EDITOR, DIRECTIONS, CLASSIC_DIRECTIONS, PLACE, SHAPES(false), RESULTS;

    companion object {
        // The ETA bar and steps list share their own continuous height animation.
        fun animateChange(from: BottomOverlay, to: BottomOverlay): Boolean =
            !((from == STEPS && to == NAV_CONTROLS) || (from == NAV_CONTROLS && to == STEPS))

        fun of(state: MapUiState, searchOpen: Boolean, pickingResults: Boolean, googleStyle: Boolean): BottomOverlay = when {
            state.arrived && !state.replaying -> ARRIVAL
            state.navigating && state.editingStops && !searchOpen -> NAV_STOPS
            state.showSteps -> STEPS
            state.navigating && state.navTapCandidate != null -> NAV_STOP_OFFER
            state.navigating && state.results.isEmpty() -> NAV_CONTROLS
            // The offline area picker's frame and card own the screen: a place, a route or a
            // results list left open under it stays put and comes back when the picker closes.
            state.areaPicking -> NONE
            // Never the route chooser over a live drive (the rest of the screen already reads
            // directionsOpen with !navigating): a drive that began under leftover search results
            // fell through to it, with a Start button that did nothing.
            state.editingStops && state.directionsOpen && !state.navigating && !searchOpen && state.pickOnMap == null -> TRIP_EDITOR
            state.directionsOpen && !state.navigating && !searchOpen && state.pickOnMap == null && googleStyle && state.travelMode != TravelMode.TRANSIT -> DIRECTIONS
            state.directionsOpen && !state.navigating && !searchOpen && state.pickOnMap == null -> CLASSIC_DIRECTIONS
            state.selected != null && !searchOpen && state.pickOnMap == null && state.streetView == null && !state.streetViewLoading -> PLACE
            state.drawing != null || (state.pendingImport != null && state.results.isEmpty() && !searchOpen) -> SHAPES
            state.results.isNotEmpty() && (!searchOpen || pickingResults) && state.pickOnMap == null && state.streetView == null && !state.streetViewLoading -> RESULTS
            else -> NONE
        }
    }
}

internal data class BottomOverlayFrame(val state: MapUiState, val overlay: BottomOverlay)

/** How long into a drive the kept place page is taken down: not in the frame that starts it. */
private const val PLACE_KEPT_INTO_DRIVE_MS = 6_000L

/** A transit stop's board. It is not kept: up to date is worth more there than quick. */
private fun MapUiState.stopBoard(): Boolean = stopDeparturesFor != null && stopDeparturesFor == selected?.id

/**
 * The place page stays composed under the trip planner for the same place, so that Back has nothing to build. Directions from a result's card never showed a
 * page: it is composed once the route has stood for a moment.
 */
internal val keptPlacePage = KeptPage<BottomOverlayFrame>(
    isPage = { it.overlay == BottomOverlay.PLACE },
    stays = { page, now ->
        now.state.directionsOpen && !now.state.navigating && now.state.selected?.id == page.state.selected?.id && !page.state.stopBoard()
    },
    ahead = { now ->
        val planner = now.overlay == BottomOverlay.DIRECTIONS || now.overlay == BottomOverlay.CLASSIC_DIRECTIONS
        if (planner && now.state.activeRoute != null && now.state.selected != null && !now.state.stopBoard()) {
            BottomOverlayFrame(now.state.copy(directionsOpen = false), BottomOverlay.PLACE)
        } else null
    },
    lingerMs = { if (it.state.navigating) PLACE_KEPT_INTO_DRIVE_MS else 0L },
)
