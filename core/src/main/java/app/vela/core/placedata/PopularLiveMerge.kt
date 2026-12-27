package app.vela.core.placedata

import app.vela.core.model.PopularTimes

/**
 * When Google's live bar is asked for, and how it joins a week that is already on the sheet.
 * The week a place sheet shows (from the results list or the details reply) never changes; only
 * `live` is taken from the Search page's week, and only when that one carries a fresh value.
 */
object PopularLiveMerge {
    /** A place is asked for its live bar at most once per this long. */
    const val ASK_EVERY_MS = 15L * 60_000L

    /** True when the place is open now and the last ask (null = never) is old enough. */
    fun due(openNow: Boolean?, nowMs: Long, lastAskMs: Long?): Boolean =
        openNow == true && (lastAskMs == null || nowMs - lastAskMs >= ASK_EVERY_MS)

    /** True when [shown] has a week but no fresh live value and [due]. */
    fun wanted(shown: PopularTimes?, openNow: Boolean?, nowMs: Long, lastAskMs: Long?): Boolean =
        shown != null && shown.days.isNotEmpty() && shown.live?.isFresh(nowMs) != true && due(openNow, nowMs, lastAskMs)

    /** [shown] with the live value of [other] when [shown] has none (or a stale one) and [other]'s is fresh; never changes the hourly week. A missing [shown] takes [other] whole. */
    fun merge(shown: PopularTimes?, other: PopularTimes?, nowMs: Long): PopularTimes? {
        if (shown == null) return other
        val live = other?.live?.takeIf { it.isFresh(nowMs) } ?: return shown
        return if (shown.live?.isFresh(nowMs) == true) shown else shown.copy(live = live)
    }
}
