package app.vela.ui

import app.vela.core.transit.FeedClockSkew
import kotlinx.coroutines.launch

/**
 * Learns whether a schedule feed's clock lags (see [FeedClockSkew]) by asking Transitous about the
 * live vehicles Vela already has, and moves Transitous legs to real time once a lag is known.
 *
 * One probe is up to [MAX_REQUESTS] small requests (a box about 300 m across around one live
 * vehicle, a 7 hour window so a lag of up to 3 hours still shows the vehicle's own leg), made at most
 * once an hour per direct feed while it is in view, and only when the caller allows network use.
 */
internal object TransitSkewProbe {
    /** Same service as [LiveVehicles]'s own fallback request. */
    private val BASE get() = app.vela.core.data.OpenServiceDials.transitousBase() + "/api/v1/map/trips"
    private const val BOX_LAT = 0.0015
    private const val BOX_LNG = 0.0025
    private const val HALF_WINDOW_S = 12_600L
    const val MAX_REQUESTS = 5
    private const val WANT_VEHICLES = 3

    /** The probe request around one live vehicle at [nowS]. */
    fun url(lat: Double, lng: Double, nowS: Long): String =
        "$BASE?zoom=17&min=${lat - BOX_LAT},${lng - BOX_LNG}&max=${lat + BOX_LAT},${lng + BOX_LNG}" +
            "&startTime=${java.time.Instant.ofEpochSecond(nowS - HALF_WINDOW_S)}" +
            "&endTime=${java.time.Instant.ofEpochSecond(nowS + HALF_WINDOW_S)}"

    /** The legs in the shape the estimator reads. */
    fun toLegs(segs: List<LiveVehicles.TransitSeg>): List<FeedClockSkew.Leg> = segs.mapNotNull { s ->
        val id = s.tripId ?: return@mapNotNull null
        FeedClockSkew.Leg(
            id, DoubleArray(s.pts.size) { s.pts[it].lat }, DoubleArray(s.pts.size) { s.pts[it].lng }, s.depS, s.arrS,
        )
    }

    /**
     * Probes feed [feedId] with its [live] vehicles and records the answer; true when the lag this
     * feed's area is known to have changed (the caller then refetches its Transitous legs at once).
     * [fetch] returns a reply body or throws; it runs on the calling thread, so call this off the
     * main thread. [gapMs] spaces the requests.
     */
    fun run(feedId: String, live: List<FeedClockSkew.Live>, nowMs: Long, fetch: (String) -> String, gapMs: Long = 1_000L): Boolean {
        FeedClockSkew.noteTry(feedId, nowMs)
        val picked = live.distinctBy { it.tripId }.take(MAX_REQUESTS)
        val legs = ArrayList<FeedClockSkew.Leg>()
        val used = ArrayList<FeedClockSkew.Live>()
        var failures = 0
        var est: FeedClockSkew.Estimate? = null
        for ((i, v) in picked.withIndex()) {
            if (i > 0 && gapMs > 0L) Thread.sleep(gapMs)
            val text = runCatching { fetch(url(v.lat, v.lng, nowMs / 1000L)) }.getOrNull()
            if (text == null) { if (++failures >= 2) break else continue }
            legs += toLegs(VehicleFeedReader.parseTransitSegments(text))
            used += v
            if (used.size >= WANT_VEHICLES) {
                est = FeedClockSkew.estimate(legs, used)
                if (est != null) break
            }
        }
        if (est == null) est = FeedClockSkew.estimate(legs, used)
        if (est == null) {
            if (used.isNotEmpty()) FeedClockSkew.noteInconclusive(feedId, nowMs) // Transitous knows too few of this feed's trips: do not ask every ten minutes
            return false
        }
        return FeedClockSkew.record(feedId, used.map { it.lat }.average(), used.map { it.lng }.average(), est, nowMs)
    }

    /** [segs] moved by [skewS] seconds to real time; the same list when there is nothing to move. */
    fun shift(segs: List<LiveVehicles.TransitSeg>, skewS: Long): List<LiveVehicles.TransitSeg> =
        if (skewS == 0L) segs else segs.map { it.copy(depS = it.depS + skewS, arrS = it.arrS + skewS, schedDepS = it.schedDepS?.plus(skewS)) }

    /** The start of the Transitous request window that covers real time [nowS] when the feed's times lag by [skewS]. */
    fun windowStartS(nowS: Long, skewS: Long): Long = nowS - skewS
}
