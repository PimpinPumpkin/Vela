package app.vela.core.transit

/**
 * Whole-hour clock lag of a schedule feed, learned from live GPS (no Android types).
 *
 * A time-zone law that changed (a region that drops its summer time) leaves every schedule producer
 * that still carries the old rules an hour out: Transitous then puts a train an
 * hour from where it really is. The phone's own zone rules are no help (they can be just as old),
 * so the lag is read off the data: a vehicle's live fix against the leg of the SAME trip that
 * passes the same spot. The fix's time minus the time the schedule says that leg is there is the
 * lag, and a real lag is a whole number of hours on every vehicle at once.
 *
 * A learned lag belongs to a zone (the place its feed was probed), is rechecked as it ages, and is
 * never stored for a place that was not probed: unknown means no correction.
 */
object FeedClockSkew {
    /** One schedule leg: a vehicle going from one stop to the next along [lat]/[lng], leaving at [depS] and arriving at [arrS] (epoch seconds). */
    class Leg(val tripId: String, val lat: DoubleArray, val lng: DoubleArray, val depS: Long, val arrS: Long)

    /** A live fix of the trip [tripId] (its id in the live feed), taken at [atS] epoch seconds. */
    class Live(val tripId: String, val lat: Double, val lng: Double, val atS: Long)

    /** A learned lag: [skewS] seconds to ADD to the feed's times to get real time (-3600 = the feed runs an hour late), from [samples] vehicles. */
    class Estimate(val skewS: Long, val samples: Int)

    const val MAX_HOURS = 3
    const val MIN_SAMPLES = 3
    /** A vehicle agrees with the lag when it is within this of a whole hour (buses run late, never an hour late). */
    const val AGREE_S = 900L
    /** The fix must lie this close to the leg's drawn line. */
    const val MAX_OFF_M = 60.0
    /** A zone's lag covers vehicles within this distance of where it was probed. */
    const val ZONE_M = 80_000.0
    const val RETRY_MS = 10L * 60_000L
    const val REPROBE_LAG_MS = 60L * 60_000L
    const val REPROBE_OK_MS = 6L * 3_600_000L

    private val tripRe = Regex("^\\d{8}_\\d{1,2}:\\d{2}_[^_]+_(.+)$")

    /** The live feed's trip id inside a Transitous trip id ("20261128_21:41_us-demo-transit_5001" -> "5001"); null when it is not that shape. */
    fun tripKey(transitousTripId: String?): String? = transitousTripId?.let { tripRe.find(it)?.groupValues?.get(1) }

    private fun invSmoothstep(y: Double): Double {
        var lo = 0.0
        var hi = 1.0
        repeat(40) {
            val m = (lo + hi) / 2
            if (m * m * (3.0 - 2.0 * m) < y) lo = m else hi = m
        }
        return (lo + hi) / 2
    }

    /** Seconds the fix [atS] is ahead of the time [leg]'s schedule has a vehicle at the fix's spot, or null when the fix is not on the leg. */
    internal fun sampleOf(leg: Leg, lat: Double, lng: Double, atS: Long): Double? {
        val n = leg.lat.size
        if (n < 2 || leg.arrS <= leg.depS) return null
        val k = Math.cos(Math.toRadians(lat))
        val cum = DoubleArray(n)
        var bestOff = Double.MAX_VALUE
        var bestAlong = 0.0
        for (i in 1 until n) {
            val ax = (leg.lng[i - 1] - lng) * k * 111_320.0
            val ay = (leg.lat[i - 1] - lat) * 111_320.0
            val dx = (leg.lng[i] - leg.lng[i - 1]) * k * 111_320.0
            val dy = (leg.lat[i] - leg.lat[i - 1]) * 111_320.0
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 0.0) (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0) else 0.0
            val off = Math.hypot(ax + t * dx, ay + t * dy)
            if (off < bestOff) { bestOff = off; bestAlong = cum[i - 1] + t * Math.sqrt(len2) }
            cum[i] = cum[i - 1] + Math.sqrt(len2)
        }
        val total = cum[n - 1]
        if (bestOff > MAX_OFF_M || total <= 0.0) return null
        val frac = invSmoothstep((bestAlong / total).coerceIn(0.0, 1.0))
        return atS - (leg.depS + frac * (leg.arrS - leg.depS))
    }

    /**
     * The lag of the feed [legs] came from, read off [live] vehicles, or null when the evidence is
     * thin or disagrees: fewer than [MIN_SAMPLES] vehicles found on a leg of their own trip, no whole
     * hour (up to [MAX_HOURS]) that most of them sit within [AGREE_S] of, or a lag of zero hours
     * (returned as an Estimate of 0 so a healthy feed is remembered as healthy).
     */
    fun estimate(legs: List<Leg>, live: List<Live>): Estimate? {
        val byTrip = HashMap<String, MutableList<Leg>>()
        for (l in legs) tripKey(l.tripId)?.let { byTrip.getOrPut(it) { ArrayList() } += l }
        val samples = ArrayList<Double>()
        val seen = HashSet<String>()
        for (v in live) {
            if (!seen.add(v.tripId)) continue
            var bestOff = Double.MAX_VALUE
            var best: Double? = null
            for (l in byTrip[v.tripId].orEmpty()) {
                val s = sampleOf(l, v.lat, v.lng, v.atS) ?: continue
                // The same street can be on two legs of one trip: prefer the one that lands on a whole hour.
                val miss = Math.abs(s - Math.round(s / 3600.0) * 3600.0)
                if (best == null || miss < bestOff) { best = s; bestOff = miss }
            }
            if (best != null) samples += best
        }
        return decide(samples)
    }

    private fun decide(samples: ArrayList<Double>): Estimate? {
        if (samples.size < MIN_SAMPLES) return null
        samples.sort()
        val hours = Math.round(samples[samples.size / 2] / 3600.0).toInt()
        if (Math.abs(hours) > MAX_HOURS) return null
        val agree = samples.count { Math.abs(it - hours * 3600.0) <= AGREE_S }
        if (agree < MIN_SAMPLES || agree * 5 < samples.size * 3) return null
        return Estimate(hours * 3600L, samples.size)
    }

    // ---- What was learned, by place ----

    private class Zone(var lat: Double, var lng: Double, var skewS: Long, var okMs: Long, var tryMs: Long)
    private val zones = HashMap<String, Zone>()

    /** True when feed [feedId] has never been probed, or its answer has aged and the last try was not just now. */
    @Synchronized fun needsProbe(feedId: String, nowMs: Long): Boolean {
        val z = zones[feedId] ?: return true
        if (nowMs - z.tryMs < RETRY_MS) return false
        if (z.okMs == 0L) return true
        return nowMs - z.okMs >= (if (z.skewS == 0L) REPROBE_OK_MS else REPROBE_LAG_MS)
    }

    /** The lag in seconds the last answered probe of [feedId] found, or null when it has none. */
    @Synchronized fun lagOf(feedId: String): Long? = zones[feedId]?.takeIf { it.okMs != 0L }?.skewS

    /** Marks a probe of [feedId] as started at [nowMs], so a failed one is not repeated before [RETRY_MS]. */
    @Synchronized fun noteTry(feedId: String, nowMs: Long) {
        val z = zones.getOrPut(feedId) { Zone(0.0, 0.0, 0L, 0L, nowMs) }
        z.tryMs = nowMs
    }

    /** A probe of [feedId] reached the network but found no answer (too few vehicles on the feed's own trips): wait as long as for a known lag before asking again. */
    @Synchronized fun noteInconclusive(feedId: String, nowMs: Long) {
        zones.getOrPut(feedId) { Zone(0.0, 0.0, 0L, 0L, nowMs) }.tryMs = nowMs + REPROBE_LAG_MS - RETRY_MS
    }

    /** Keeps [est] for [feedId] around ([lat], [lng]); true when the lag it stands for changed. */
    @Synchronized fun record(feedId: String, lat: Double, lng: Double, est: Estimate, nowMs: Long): Boolean {
        val z = zones.getOrPut(feedId) { Zone(lat, lng, 0L, 0L, nowMs) }
        val changed = z.skewS != est.skewS
        z.lat = lat; z.lng = lng; z.skewS = est.skewS; z.okMs = nowMs; z.tryMs = nowMs
        return changed
    }

    /** The lag to ADD to schedule times near ([lat], [lng]): that of the nearest probed zone within [ZONE_M], else 0. */
    @Synchronized fun skewAt(lat: Double, lng: Double): Long {
        var best = 0L
        var bestM = ZONE_M
        for (z in zones.values) {
            if (z.okMs == 0L) continue
            val k = Math.cos(Math.toRadians(lat))
            val m = Math.hypot((z.lng - lng) * k * 111_320.0, (z.lat - lat) * 111_320.0)
            if (m <= bestM) { bestM = m; best = z.skewS }
        }
        return best
    }

    /** Forgets every zone (tests; nothing in the app calls it). */
    @Synchronized fun clear() = zones.clear()
}
