package app.vela.ui.map

import app.vela.core.model.TransitItinerary

/**
 * Pure state moves of a started transit trip (SPEC 8). Start parks the planner (the destination and the picked trip)
 * and End puts it back, so the trip the user started from is the page they return to; only the guidance state is dropped.
 */
internal fun MapUiState.withTransitStarted(itin: TransitItinerary): MapUiState = copy(
    transitNav = TransitNavState(itin, 0), directionsOpen = false, selected = null,
    transitResumePlace = selected, transitResumeTrip = if (selected != null) itin else null,
)

/** End and the X: guidance off; with a parked planner, the destination and the planner come back and the trip page is queued for the panel. */
internal fun MapUiState.withTransitEnded(): MapUiState {
    val place = transitResumePlace ?: return copy(transitNav = null, transitResumeTrip = null)
    return copy(transitNav = null, selected = place, directionsOpen = true, transitResumePlace = null)
}
