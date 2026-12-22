package app.vela.core.data.transit

import app.vela.core.model.TransitCrowding

/**
 * How full a vehicle is, from a GTFS-Realtime VehiclePositions feed (`occupancy_status`, field 9 of
 * VehiclePosition). Decoded by hand, like the live-vehicle layer does: three small messages, no library.
 * 11 of 50 keyless feeds sampled carry it (SEPTA, MBTA, King County
 * Metro, Adelaide, Halifax, Cleveland ...); other feeds do not. A vehicle is matched to a ride by
 * its TRIP id only: a route-only match could show another bus's load, and no data beats wrong data.
 */
object GtfsRtOccupancy {
    /** One vehicle: its trip id, the `occupancy_status` enum (null = the field is absent) and its fix time. */
    data class Vehicle(val tripId: String?, val status: Int?, val ts: Long)

    private const val STALE_S = 300L

    internal class Pb(val b: ByteArray, var i: Int, val end: Int) {
        fun more() = i < end
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) {
                if (i >= end) error("truncated")
                val c = b[i++].toInt() and 0xFF
                r = r or ((c and 0x7F).toLong() shl s)
                if (c < 0x80) return r
                s += 7
                if (s > 63) error("varint")
            }
        }
        private fun len(): Int {
            val n = varint()
            if (n < 0 || n > end - i) error("bad length")
            return n.toInt()
        }
        fun skip(wt: Int) {
            when (wt) {
                0 -> varint()
                1 -> { if (8 > end - i) error("truncated"); i += 8 }
                2 -> { val n = len(); i += n } // len() moves i past its own varint: read it first
                5 -> { if (4 > end - i) error("truncated"); i += 4 }
                else -> error("wire type $wt")
            }
        }
        fun sub(): Pb { val n = len(); val p = Pb(b, i, i + n); i += n; return p }
        fun str(): String { val n = len(); val s = String(b, i, n, Charsets.UTF_8); i += n; return s }
    }

    /** Every vehicle of a FeedMessage; an unreadable feed is an empty list. */
    fun parse(bytes: ByteArray): List<Vehicle> = runCatching {
        val top = Pb(bytes, 0, bytes.size)
        val out = ArrayList<Vehicle>()
        while (top.more()) {
            val k = top.varint().toInt()
            if (k ushr 3 == 2 && k and 7 == 2) {
                val e = top.sub()
                while (e.more()) {
                    val ek = e.varint().toInt()
                    if (ek ushr 3 == 4 && ek and 7 == 2) out += vehicle(e.sub()) else e.skip(ek and 7)
                }
            } else top.skip(k and 7)
        }
        out
    }.getOrDefault(emptyList())

    private fun vehicle(p: Pb): Vehicle {
        var trip: String? = null
        var status: Int? = null
        var ts = 0L
        while (p.more()) {
            val k = p.varint().toInt(); val f = k ushr 3; val wt = k and 7
            when {
                f == 1 && wt == 2 -> { // TripDescriptor
                    val t = p.sub()
                    while (t.more()) { val tk = t.varint().toInt(); if (tk ushr 3 == 1 && tk and 7 == 2) trip = t.str() else t.skip(tk and 7) }
                }
                f == 5 && wt == 0 -> ts = p.varint()
                f == 9 && wt == 0 -> status = p.varint().toInt()
                else -> p.skip(wt)
            }
        }
        return Vehicle(trip?.takeIf { it.isNotBlank() }, status, ts)
    }

    /** Google's three words for the feed's enum; null for "no data", "not accepting passengers", "not boardable". */
    fun crowdingOf(status: Int?): TransitCrowding? = when (status) {
        0, 1 -> TransitCrowding.NOT_CROWDED // EMPTY, MANY_SEATS_AVAILABLE
        2 -> TransitCrowding.SOME           // FEW_SEATS_AVAILABLE
        3, 4, 5 -> TransitCrowding.CROWDED  // STANDING_ROOM_ONLY, CRUSHED_STANDING_ROOM_ONLY, FULL
        else -> null
    }

    /** A feed's trip id is the plan's (feed-prefixed, "20261127_26:35_tag_12134911") id's tail. */
    internal fun sameTrip(planTripId: String, feedTripId: String): Boolean =
        feedTripId.length >= 3 && (planTripId == feedTripId || planTripId.endsWith("_$feedTripId"))

    /** The load of the ride [planTripId] right now: its vehicle's reported occupancy, the fullest when
     *  two vehicles share the id (a loop), or null when none matches or the fix is older than 5 minutes. */
    fun crowdingFor(vehicles: List<Vehicle>, planTripId: String, nowSec: Long): TransitCrowding? =
        vehicles.filter { v -> v.tripId != null && sameTrip(planTripId, v.tripId) && (v.ts == 0L || nowSec - v.ts <= STALE_S) }
            .mapNotNull { crowdingOf(it.status) }.maxOrNull()
}
