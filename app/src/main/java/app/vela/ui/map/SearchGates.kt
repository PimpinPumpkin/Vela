package app.vela.ui.map

/**
 * The search, results and picker presentation gates, in one place (issue #417 refactor 3, step 3a).
 *
 * MapScreen used to compute these inline, nine booleans read from five places, and every one of
 * the traps in docs/dpad.md and the results-sheet notes lived in a different expression: the
 * focused field that must always show its overlay, the results that hide while a place is
 * selected unless the pick is for a stop, Street View clearing `selected` and letting the list
 * reappear over the mini map, the pick-on-map crosshair that must stay while everything else is
 * hidden. They are derived here from [MapUiState] plus the two focus facts only the screen knows,
 * so they can be unit-tested and read as one thing.
 */
internal data class SearchGates(
    /** The search overlay owns the screen: an armed or focused field, or an endpoint/stop pick. */
    val searchOpen: Boolean,
    /** A search SUBMITTED while picking an origin, destination or stop: its results may show even
     *  though the overlay counts as open and a place stays selected (issue #405). */
    val pickingResults: Boolean,
    /** The results sheet is up at peek or expanded. */
    val resultsShown: Boolean,
    /** The results sheet is collapsed to its bottom bar (the chrome lifts above it). */
    val resultsMinimized: Boolean,
    /** A stop search owns the map even after the list is lowered. */
    val canFollow: Boolean,
    /** A panel owns the map, so the D-pad crosshair target unmounts (never while picking on the map). */
    val mapTargetHidden: Boolean,
    /** Nothing is covering the bottom corner: the parking and locate buttons may show. */
    val fabChromeOk: Boolean,
    /** No place selected and no search open: the plain map with its chips. */
    val bareMap: Boolean,
    /** Driving mode's bar and buttons draw (issue #727): the mode is on and nothing else owns the
     *  screen. The locate and parking buttons, the scale bar and the credit yield to them. */
    val drivingChrome: Boolean,
) {
    companion object {
        /** [drivingChrome] as a state: `DrivingChrome` is composed from `MapFloaters`, which has
         *  no way to the screen's focus facts short of a new parameter on `MapScreen`. Written by
         *  [of] on every pass; a same-value write invalidates nothing. */
        val drivingChromeLive = androidx.compose.runtime.mutableStateOf(false)

        /** The search page lists the rows for what is typed (the user's own matches, Google's
         *  places and query rows) only while the box holds text. Starting a drive, picking a stop
         *  and opening the parked car empty the box and keep the lists, which would otherwise
         *  stand in for Home, Work and the recents under an empty box. */
        fun typedRows(s: MapUiState): Boolean = s.query.isNotBlank() &&
            (s.localSuggestions.isNotEmpty() || s.suggestions.isNotEmpty() || s.querySuggestions.isNotEmpty())

        fun of(
            s: MapUiState,
            searchExpanded: Boolean,
            searchFocused: Boolean,
            driving: Boolean = app.vela.ui.DrivingMode.on.value,
        ): SearchGates {
            val picking = s.pickingOrigin || s.pickingDest || s.pickingStop
            // Tied to LIVE focus as well as the armed flag: a focused field always shows its overlay
            // (re-tapping a focused field fires no focus change, so the flag alone could strand it).
            // Not during a drive, which has no search box: one that was focused when a link opened the
            // trip leaves without a blur, and Back went on closing a page that was not there.
            val searchOpen = ((searchExpanded || searchFocused) && !s.navigating) || picking
            val pickingResults = picking && s.results.isNotEmpty() && !searchFocused && s.query.isNotBlank()
            val resultsOwn = s.results.isNotEmpty() && (s.selected == null || pickingResults) && (!searchOpen || pickingResults)
            val streetViewUp = s.streetView != null || s.streetViewLoading
            val bottomFree = !s.navigating && !searchOpen && s.resumeNavLabel == null && !s.areaPicking && s.drawing == null &&
                !s.directionsOpen && !s.showSteps && s.transitNav == null && !streetViewUp
            // The mode's chrome wants the whole bottom edge, so a place, a list, a pick and a replay
            // all put it away; it is back the moment they close.
            val drivingChrome = driving && bottomFree && s.selected == null && s.results.isEmpty() && s.pickOnMap == null &&
                !s.replaying && !s.arrived && s.pendingImport == null
            drivingChromeLive.value = drivingChrome
            return SearchGates(
                searchOpen = searchOpen,
                pickingResults = pickingResults,
                resultsShown = resultsOwn && !s.resultsCollapsed && !streetViewUp,
                resultsMinimized = resultsOwn && s.resultsCollapsed,
                canFollow = !s.navigating && !searchOpen && s.selected == null &&
                    (s.results.isEmpty() || (s.resultsCollapsed && s.alongRouteDest == null)) &&
                    !s.directionsOpen && !s.showSteps && s.pickOnMap == null,
                mapTargetHidden = s.pickOnMap == null && (
                    searchOpen || s.selected != null || s.directionsOpen || s.showSteps || s.arrived ||
                        (s.results.isNotEmpty() && !s.resultsCollapsed)
                    ),
                fabChromeOk = bottomFree && !drivingChrome,
                bareMap = s.selected == null && !searchOpen,
                drivingChrome = drivingChrome,
            )
        }
    }
}
