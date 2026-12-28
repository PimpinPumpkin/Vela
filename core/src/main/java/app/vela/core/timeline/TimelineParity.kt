package app.vela.core.timeline

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Read-only helpers for the Timeline screens that mirror Google's: the stay the
 * phone is in right now, the Trips tab's away-from-home grouping and the "Today / 2 years ago"
 * age line on a city card. Pure JVM over rows the page already holds; nothing is written.
 */

/** The stay the phone is in right now, not yet closed by a departure. */
data class CurrentStay(
    val arrivedMs: Long,
    val lat: Double,
    val lng: Double,
    /** The stored visit this stay continues, null while the fixes are too few for a visit row. */
    val visitId: String?,
)

/** Where the recorder last confirmed the phone still (its armed stay): a position and the time of the confirming fix. */
data class StayHint(val tMs: Long, val lat: Double, val lng: Double)

object OpenStay {
    /** A stay with no new fix for this long and no armed recorder is not shown as current. */
    const val STALE_MS = 30 * 60_000L

    /** A trailing run with no stored visit needs this much dwell, unless the recorder confirmed it still. */
    const val SYNTH_MIN_MS = 3 * 60_000L

    /** A stored visit counts as this stay when it ends no earlier than this before the run starts. */
    private const val OVERLAP_SLACK_MS = 2 * 60_000L

    /**
     * The current stay on today's rows. [points] are today's fixes, [visits] today's stored
     * visits; [recorderStay] is the recorder's armed stay, present while it holds a confirmed stay
     * (it records nothing then, so a long gap since the last fix is expected, and a day with no
     * fix yet still has a stay); [dayStartMs] is the start of the day on show.
     *
     * The stay is the run of trailing fixes within [TimelineSegmenter.VISIT_RADIUS_M] of the newest
     * fix, ended by a gap longer than [TimelineSegmenter.VISIT_GAP_BRIDGE_MS] unless both fixes
     * either side are still-proof anchors. If a stored visit overlaps that run it is the same
     * stay and its id is returned; otherwise a run of at least [SYNTH_MIN_MS] (or any run the
     * recorder confirmed still) is a stay of its own. A recorder stay newer than every fix and
     * elsewhere is where the phone is now.
     */
    fun current(
        points: List<TimelinePoint>,
        visits: List<StoredVisit>,
        nowMs: Long,
        recorderStay: StayHint?,
        dayStartMs: Long,
    ): CurrentStay? {
        val pts = points.sortedBy { it.t }
        val hint = recorderStay
        val last = pts.lastOrNull()
            ?: return hint?.let { CurrentStay(maxOf(it.tMs, dayStartMs), it.lat, it.lng, null) }
        if (hint != null && hint.tMs >= last.t && LatLng(hint.lat, hint.lng).distanceTo(last.location) > TimelineSegmenter.VISIT_RADIUS_M) {
            return CurrentStay(maxOf(hint.tMs, dayStartMs), hint.lat, hint.lng, null)
        }
        val still = hint != null
        if (!still && nowMs - last.t > STALE_MS) return null
        var first = pts.size - 1
        while (first > 0) {
            val prev = pts[first - 1]
            val cur = pts[first]
            if (prev.location.distanceTo(last.location) > TimelineSegmenter.VISIT_RADIUS_M) break
            if (cur.t - prev.t > TimelineSegmenter.VISIT_GAP_BRIDGE_MS && !(cur.still && prev.still)) break
            first--
        }
        val runStart = pts[first].t
        val at = last.location
        val same = visits.filter { v ->
            LatLng(v.lat, v.lng).distanceTo(at) <= TimelineSegmenter.VISIT_RADIUS_M &&
                v.effectiveEndMs() >= runStart - OVERLAP_SLACK_MS && v.effectiveStartMs() <= last.t
        }.maxByOrNull { it.effectiveEndMs() }
        if (same != null) {
            // A visit that ended before the newest fix, with fixes after it, has been left already.
            if (same.effectiveEndMs() < last.t - 2 * 60_000L && !still) return null
            return CurrentStay(minOf(same.effectiveStartMs(), runStart), same.lat, same.lng, same.id)
        }
        if (!still && last.t - runStart < SYNTH_MIN_MS) return null
        return CurrentStay(runStart, last.lat, last.lng, null)
    }
}

/** One stretch of days away from home, for a Trips region card. */
data class TripGroup(
    val firstDay: LocalDate,
    val lastDay: LocalDate,
    /** Calendar days the trip spans, first to last inclusive. */
    val days: Int,
    /** Where the most time was spent: names the card. */
    val anchor: LatLng,
    /** Every visit position of the trip, for the card's map tile. */
    val points: List<LatLng>,
    val visits: Int,
)

object TimelineTrips {
    /** A visit this far from home is "away". */
    const val AWAY_M = 50_000.0

    /** Away days this many days apart or fewer are one trip (2 allows one empty day between), unless a day at home lies between. */
    const val MAX_GAP_DAYS = 2L

    /** Home is the place with the most time spent in it, over the visits given. */
    fun home(visits: List<StoredVisit>): LatLng? {
        if (visits.isEmpty()) return null
        val buckets = ArrayList<Pair<LatLng, Long>>()
        for (v in visits) {
            val at = LatLng(v.lat, v.lng)
            val dwell = (v.effectiveEndMs() - v.effectiveStartMs()).coerceAtLeast(0)
            val i = buckets.indexOfFirst { it.first.distanceTo(at) <= TimelineSegmenter.VISIT_RADIUS_M * 2 }
            if (i >= 0) buckets[i] = buckets[i].first to (buckets[i].second + dwell) else buckets += at to dwell
        }
        return buckets.maxByOrNull { it.second }?.first
    }

    /** Trips newest first: runs of away days (gap at most [MAX_GAP_DAYS], and no day spent only near home between them). */
    fun group(visits: List<StoredVisit>, home: LatLng? = home(visits)): List<TripGroup> {
        home ?: return emptyList()
        val dated = visits.mapNotNull { v -> runCatching { LocalDate.parse(v.day) }.getOrNull()?.let { it to v } }
        val away = dated.filter { LatLng(it.second.lat, it.second.lng).distanceTo(home) > AWAY_M }.sortedBy { it.first }
        if (away.isEmpty()) return emptyList()
        val awayDays = away.map { it.first }.toSet()
        val homeOnlyDays = dated.map { it.first }.toSet() - awayDays
        val runs = ArrayList<MutableList<Pair<LocalDate, StoredVisit>>>()
        for (p in away) {
            val cur = runs.lastOrNull()
            val gap = cur?.let { ChronoUnit.DAYS.between(it.last().first, p.first) } ?: Long.MAX_VALUE
            val homeBetween = cur != null && gap > 1 && (1 until gap).any { cur.last().first.plusDays(it) in homeOnlyDays }
            if (cur != null && gap <= MAX_GAP_DAYS && !homeBetween) cur += p else runs += mutableListOf(p)
        }
        return runs.map { run ->
            val vs = run.map { it.second }
            fun dwell(v: StoredVisit) = (v.effectiveEndMs() - v.effectiveStartMs()).coerceAtLeast(0)
            // The anchor is the longest visit of the place (a 1 km bucket) where the most time went.
            val top = vs.groupBy { Math.round(it.lat * 100) to Math.round(it.lng * 100) }.values
                .maxByOrNull { g -> g.sumOf(::dwell) }!!.maxByOrNull(::dwell)!!
            TripGroup(
                firstDay = run.first().first,
                lastDay = run.last().first,
                days = ChronoUnit.DAYS.between(run.first().first, run.last().first).toInt() + 1,
                anchor = LatLng(top.lat, top.lng),
                points = vs.map { LatLng(it.lat, it.lng) },
                visits = vs.size,
            )
        }.sortedByDescending { it.lastDay }
    }
}

/** What a city card's age line says: the UI turns [unit] and [n] into a localized string. */
data class TimelineAge(val unit: Unit, val n: Int) {
    enum class Unit { TODAY, YESTERDAY, DAYS, WEEKS, MONTHS, LAST_YEAR, YEARS }

    companion object {
        /** "Today", "Yesterday", "3 days ago", "2 weeks ago", "5 months ago", "Last year", "2 years ago". */
        fun of(last: LocalDate, today: LocalDate): TimelineAge {
            val days = ChronoUnit.DAYS.between(last, today)
            return when {
                days <= 0 -> TimelineAge(Unit.TODAY, 0)
                days == 1L -> TimelineAge(Unit.YESTERDAY, 1)
                days < 7 -> TimelineAge(Unit.DAYS, days.toInt())
                days < 30 -> TimelineAge(Unit.WEEKS, (days / 7).toInt())
                else -> {
                    val years = ChronoUnit.YEARS.between(last, today).toInt()
                    when {
                        years >= 2 -> TimelineAge(Unit.YEARS, years)
                        years == 1 -> TimelineAge(Unit.LAST_YEAR, 1)
                        else -> TimelineAge(Unit.MONTHS, ChronoUnit.MONTHS.between(last, today).toInt().coerceAtLeast(1))
                    }
                }
            }
        }
    }
}
