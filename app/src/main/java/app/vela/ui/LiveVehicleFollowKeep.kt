package app.vela.ui

/**
 * The pure rules that keep a picked (and possibly followed) vehicle across what a live feed does to it: a poll that omits
 * it, a late feed, a new id for the same vehicle, a feed switch. Nothing here touches the map or Android, so JVM tests drive it.
 *
 * Follow ends only when the user ends it or the vehicle has been gone for [GRACE_MS]; in between the pick holds the last
 * place it was seen and Follow keeps its camera there (see LiveVehicles.draw).
 */
internal object FollowKeep {
    /**
     * How long a picked vehicle may be missing from the feed before the pick is dropped (ms). Feeds poll every 15 to 60 s
     * ([LiveVehicles] feedIntervals), and a late or failed poll costs one or two cycles, so 120 s spans two missed polls of the
     * slowest feed; a vehicle silent longer has left service (the feed's own stale limit is 300 s).
     */
    const val GRACE_MS = 120_000L

    /** A vehicle that comes back under another id is the same one when it runs the same line within this many meters of where the pick was last seen. */
    const val REBIND_M = 400.0

    /** A pick and its Follow survive a restart of the vehicle loop (a style reload, a lifecycle stop and start) that completes within this long (ms). */
    const val CARRY_MS = 15_000L

    /** True while a pick missing since [lostAtMs] is still inside the grace window. */
    fun withinGrace(lostAtMs: Long, nowMs: Long): Boolean = nowMs - lostAtMs < GRACE_MS

    /** Seconds left of the grace window, for the log. */
    fun graceLeftS(lostAtMs: Long, nowMs: Long): Long = ((GRACE_MS - (nowMs - lostAtMs)) / 1000L).coerceAtLeast(0L)

    /** A pick restored after a loop restart: only when it was dropped by that restart (not by the user) and recently. */
    fun carryValid(carriedAtMs: Long, nowMs: Long): Boolean = carriedAtMs > 0L && nowMs - carriedAtMs in 0..CARRY_MS

    /** The vehicle window cap (60) and any other eviction never removes the picked vehicle. */
    fun evictable(vid: String, pickedId: String?): Boolean = pickedId == null || vid != pickedId

    /**
     * Whether a camera move counts as the user's pan: a gesture only. The camera's own moves (Follow's moveCamera, an ease,
     * a developer animation) are never a pan, so they cannot pause or end Follow.
     */
    fun isUserPan(reason: Int, gestureReason: Int): Boolean = reason == gestureReason

    /**
     * The candidate that is the picked vehicle under a new id: among the [n] candidates, the nearest one within [REBIND_M]
     * of where the pick was last seen that runs the same line (as [sameLine] says) and has an id other than [pickedId].
     * Returns its index, or -1. [lat] and [lng] read candidate i's position; [haversine] is meters between two points.
     */
    fun rebind(
        n: Int, pickedId: String, lastLat: Double, lastLng: Double,
        id: (Int) -> String, sameLine: (Int) -> Boolean, lat: (Int) -> Double, lng: (Int) -> Double,
        haversine: (Double, Double, Double, Double) -> Double,
    ): Int {
        var best = -1
        var bestD = REBIND_M
        for (i in 0 until n) {
            if (id(i) == pickedId || !sameLine(i)) continue
            val d = haversine(lastLat, lastLng, lat(i), lng(i))
            if (d <= bestD) { bestD = d; best = i }
        }
        return best
    }

    /** What the draw pass does with a picked vehicle that is not in this pass. */
    enum class Lost { FOUND, HOLD, DROP }

    /** [found]: the pick is in this pass. [lostAtMs]: when it first went missing (0 = not missing). */
    fun lostAction(found: Boolean, lostAtMs: Long, nowMs: Long): Lost = when {
        found -> Lost.FOUND
        lostAtMs == 0L || withinGrace(lostAtMs, nowMs) -> Lost.HOLD
        else -> Lost.DROP
    }
}
