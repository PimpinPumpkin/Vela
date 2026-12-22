package app.vela.ui.map

/**
 * A search that is still running when the app comes back from the background is asked again at once. Some phones
 * block a background app's network, so the request that went out before the switch made no progress while the app was
 * away. Only a search with no answer yet is repeated, so the usual return costs no request.
 */
internal object SearchResume {
    /** A stay shorter than this is an app switch, not a stall: the connection is still good. */
    const val MIN_AWAY_MS = 1_500L

    fun shouldRestart(s: MapUiState, awayMs: Long): Boolean =
        awayMs >= MIN_AWAY_MS && s.searching && s.query.isNotBlank() && s.results.isEmpty() && s.selected == null &&
            !s.navigating && !s.replaying && !s.directionsOpen && !s.pickingOrigin && !s.pickingDest && !s.pickingStop && s.assigningShortcut == null
}
