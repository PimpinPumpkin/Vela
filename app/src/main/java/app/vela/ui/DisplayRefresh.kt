package app.vela.ui

/**
 * Pure display-mode selection for [app.vela.MainActivity]'s refresh-rate vote (SPEC 13).
 *
 * Without an explicit window vote, a 120 Hz display often stays at 60 Hz because SurfaceFlinger
 * paces a SurfaceView from the cadence it already receives. Voting for the fastest mode at the
 * current physical resolution lets MapLibre (already uncapped in [app.vela.ui.map.HeatCap]) drive
 * the panel at its native refresh rate without triggering a resolution-change flash. The vote is
 * released (mode 0, rate 0) when `highRefreshRate` is off or while a hot drive is capped at 30 fps.
 */
internal object DisplayRefresh {
    data class Mode(val id: Int, val width: Int, val height: Int, val refreshRate: Float)
    data class Vote(val modeId: Int, val refreshRate: Float)

    val SYSTEM_DEFAULT = Vote(modeId = 0, refreshRate = 0f)

    /** Fastest supported mode with the same physical width and height as [current]. */
    fun pickFastestSameRes(current: Mode, supported: List<Mode>): Mode =
        supported
            .filter { it.width == current.width && it.height == current.height }
            .maxByOrNull { it.refreshRate }
            ?: current

    /** Window vote: fastest same-resolution mode when [high] is true, else [SYSTEM_DEFAULT]. */
    fun voteFor(high: Boolean, current: Mode, supported: List<Mode>): Vote =
        if (!high) SYSTEM_DEFAULT
        else pickFastestSameRes(current, supported).let { Vote(it.id, it.refreshRate) }

    /** Whether to ask for high refresh: on unless disabled by dial or capped during a hot drive. */
    fun wantHigh(enabled: Boolean, driving: Boolean, hot: Boolean): Boolean =
        enabled && !(driving && hot)
}
