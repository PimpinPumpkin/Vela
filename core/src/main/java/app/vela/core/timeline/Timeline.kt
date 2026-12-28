package app.vela.core.timeline

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * One recorded fix: epoch ms, position, reported accuracy in meters (NaN = unknown). [still] marks a
 * STILL-PROOF ANCHOR (the recorder wrote it on arriving at, or leaving, a stay because the phone was
 * confirmed motionless there): two anchors within [TimelineSegmenter.VISIT_RADIUS_M] bridge any gap
 * between them, so a stay of hours with no fixes in between is still one visit.
 */
data class TimelinePoint(val t: Long, val lat: Double, val lng: Double, val acc: Double = Double.NaN, val still: Boolean = false) {
    val location: LatLng get() = LatLng(lat, lng)
}

/**
 * The union of two fix lists in time order. The same fix twice (within [dupMs] and [dupM]: the GPS and
 * passive feeds, or an import over recorded days) is kept once, with the better accuracy and the
 * still-proof flag if either copy has it.
 */
fun mergePoints(a: List<TimelinePoint>, b: List<TimelinePoint>, dupMs: Long = 2_000L, dupM: Double = 5.0): List<TimelinePoint> {
    val out = ArrayList<TimelinePoint>(a.size + b.size)
    for (p in (a + b).sortedBy { it.t }) {
        val last = out.lastOrNull()
        if (last != null && p.t - last.t <= dupMs && last.location.distanceTo(p.location) <= dupM) {
            val better = if (!p.acc.isNaN() && (last.acc.isNaN() || p.acc < last.acc)) p else last
            out[out.size - 1] = better.copy(still = last.still || p.still)
        } else {
            out += p
        }
    }
    return out
}

/** A stretch of a day: somewhere you stayed, or the way between two such places. */
sealed class TimelineSegment {
    abstract val startMs: Long
    abstract val endMs: Long

    /** Within [TimelineSegmenter.VISIT_RADIUS_M] of [center] from [startMs] to [endMs]. */
    data class Visit(override val startMs: Long, override val endMs: Long, val center: LatLng) : TimelineSegment()

    /** On the move: [distanceM] along [path], [mode] guessed from the speed. */
    data class Move(
        override val startMs: Long,
        override val endMs: Long,
        val distanceM: Double,
        val path: List<LatLng>,
        val mode: Mode,
    ) : TimelineSegment()

    enum class Mode { WALKING, CYCLING, DRIVING, TRANSIT, MOVING }
}

/**
 * Turns a day's fixes into visits and moves (the timeline's day view). A VISIT is a run of fixes all
 * within [VISIT_RADIUS_M] of the run's first fix lasting at least [VISIT_MIN_MS]; a recorder that
 * only writes after the phone has moved (a distance filter) leaves one fix at a place and the next
 * one only on leaving, and that pair still spans the stay, so a quiet stay is still a visit. Fixes
 * between visits are a MOVE; one shorter than [MOVE_MIN_M] is dropped (GPS drift beside a stay).
 *
 * Gaps (no fixes: asleep phone, Doze, tunnel) are bridged, not interpolated: a gap inside a move up
 * to [MOVE_GAP_BRIDGE_MS] stays one trip and a gap at one place up to [VISIT_GAP_BRIDGE_MS] stays one
 * visit, while a longer gap splits the segments around it and stays visible as absence of data.
 * Exception: a still-proof anchor ([TimelinePoint.still]) within [VISIT_RADIUS_M] of an earlier one in
 * the same run bridges a gap of any length, since the recorder only writes them on arriving at and
 * leaving a confirmed stay (the fixes it wrote just after the arrival anchor may sit between them).
 */
object TimelineSegmenter {
    const val VISIT_RADIUS_M = 100.0
    const val VISIT_MIN_MS = 5 * 60_000L
    const val MOVE_MIN_M = 150.0
    /** Fixes worse than this are left out. */
    const val MAX_ACCURACY_M = 150.0
    /** A gap inside one move up to this stays one trip; a longer gap ends the trip at the gap. */
    const val MOVE_GAP_BRIDGE_MS = 15 * 60_000L
    /** A gap at one place up to this stays one visit (a quiet phone proves "still here"). */
    const val VISIT_GAP_BRIDGE_MS = 60 * 60_000L
    /** An interval slower than this counts as a transit-like dwell (a stop served, a signal waited at). */
    const val TRANSIT_STOP_SPEED_M_S = 1.0
    /** Only intervals this short count as dwells; a bridged gap is missing data, not a stop. */
    const val TRANSIT_STOP_MAX_DT_MS = 3 * 60_000L
    /** Vehicle-speed stretches with this many dwells read as TRANSIT (bus-like stop and go). */
    const val TRANSIT_MIN_STOPS = 3
    /** A TRANSIT read needs at least this much road covered. */
    const val TRANSIT_MIN_DISTANCE_M = 1000.0
    /** Dwell-to-stop confirmation radius once on-device stop data exists (see [modeOf]). */
    const val TRANSIT_STOP_RADIUS_M = 80.0

    fun segment(raw: List<TimelinePoint>, transitStops: List<LatLng> = emptyList()): List<TimelineSegment> {
        val pts = raw.filter { it.acc.isNaN() || it.acc <= MAX_ACCURACY_M }.sortedBy { it.t }
        if (pts.isEmpty()) return emptyList()
        val out = ArrayList<TimelineSegment>()
        val moving = ArrayList<TimelinePoint>()
        fun flushMove(nextStart: TimelinePoint?) {
            // The move runs from the last visit's end (its last fix) to the next visit's first fix.
            val path = ArrayList(moving)
            if (nextStart != null) path += nextStart
            val prevVisitEnd = (out.lastOrNull() as? TimelineSegment.Visit)
            if (path.size >= 2 || (path.size == 1 && prevVisitEnd != null)) {
                val full = if (prevVisitEnd != null) listOf(TimelinePoint(prevVisitEnd.endMs, prevVisitEnd.center.lat, prevVisitEnd.center.lng)) + path else path
                val d = full.zipWithNext { a, b -> a.location.distanceTo(b.location) }.sum()
                if (d >= MOVE_MIN_M) {
                    out += TimelineSegment.Move(full.first().t, full.last().t, d, full.map { it.location }, modeOf(full, transitStops))
                }
            }
            moving.clear()
        }
        var i = 0
        while (i < pts.size) {
            val anchor = pts[i]
            var j = i
            // A visit run spans bridged gaps (a quiet phone proves "still here") but ends at a long one.
            // A still-proof anchor reached after another one in the same run bridges any gap: the plain
            // fixes the recorder wrote between the arrival anchor and its stop confirmation sit between them.
            var sawStill = anchor.still
            while (j + 1 < pts.size &&
                pts[j + 1].location.distanceTo(anchor.location) <= VISIT_RADIUS_M &&
                (pts[j + 1].t - pts[j].t <= VISIT_GAP_BRIDGE_MS || (pts[j + 1].still && sawStill))) {
                j++
                if (pts[j].still) sawStill = true
            }
            if (pts[j].t - anchor.t >= VISIT_MIN_MS) {
                // A long gap before this visit closes any open move first: the gap is missing
                // data, not road, so the trip ends at the gap instead of interpolating across it.
                val gapBefore = if (moving.isNotEmpty()) anchor.t - moving.last().t
                    else (out.lastOrNull() as? TimelineSegment.Visit)?.let { anchor.t - it.endMs } ?: 0L
                if (gapBefore > MOVE_GAP_BRIDGE_MS) flushMove(null) else flushMove(anchor)
                val run = pts.subList(i, j + 1)
                val center = LatLng(run.map { it.lat }.average(), run.map { it.lng }.average())
                val last = out.lastOrNull()
                // Two visits to one spot with only drift between them are one visit, unless a long
                // gap separates them: then the gap stays visible instead of silently spanning hours.
                if (last is TimelineSegment.Visit && last.center.distanceTo(center) <= VISIT_RADIUS_M &&
                    anchor.t - last.endMs <= VISIT_GAP_BRIDGE_MS) {
                    out[out.size - 1] = last.copy(endMs = pts[j].t)
                } else {
                    out += TimelineSegment.Visit(anchor.t, pts[j].t, center)
                }
                i = j + 1
            } else {
                // A long gap inside a move ends the trip there; a bridged one stays one trip.
                if (moving.isNotEmpty() && anchor.t - moving.last().t > MOVE_GAP_BRIDGE_MS) flushMove(null)
                moving += anchor
                i++
            }
        }
        flushMove(null)
        return out
    }

    /** Walking under 2.2 m/s on average, cycling under 6.5, driving above; MOVING when unknown. */
    fun modeOf(distanceM: Double, seconds: Double): TimelineSegment.Mode {
        if (seconds <= 0) return TimelineSegment.Mode.MOVING
        val v = distanceM / seconds
        return when {
            v < 2.2 -> TimelineSegment.Mode.WALKING
            v < 6.5 -> TimelineSegment.Mode.CYCLING
            else -> TimelineSegment.Mode.DRIVING
        }
    }

    /**
     * Speed profile plus dwells for one move's fixes (with times). A stretch at vehicle speed with
     * regular dwells reads as TRANSIT (bus-like stop and go); anything else falls back to the
     * mean-speed bands. A TRANSIT read below walking mean speed never happens: a slow stroll with
     * pauses is still a walk.
     *
     * Dwell-to-stop confirmation needs on-device stop data: [transitStops] stays empty because
     * nothing is cached on-device yet (Transitous map/stops is network-only), so the read is
     * pattern-only for now. Once stop data arrives, a TRANSIT read requires dwells near stops;
     * passed stops far from every dwell fall back to the mean-speed band.
     */
    fun modeOf(points: List<TimelinePoint>, transitStops: List<LatLng> = emptyList()): TimelineSegment.Mode {
        if (points.size < 2) return TimelineSegment.Mode.MOVING
        val sorted = points.sortedBy { it.t }
        val totalM = sorted.zipWithNext { a, b -> a.location.distanceTo(b.location) }.sum()
        val secs = (sorted.last().t - sorted.first().t) / 1000.0
        if (secs <= 0) return TimelineSegment.Mode.MOVING
        val dwells = sorted.zipWithNext { a, b ->
            val dt = b.t - a.t
            dt in 1..TRANSIT_STOP_MAX_DT_MS &&
                a.location.distanceTo(b.location) / (dt / 1000.0) < TRANSIT_STOP_SPEED_M_S
        }.count { it }
        if (totalM >= TRANSIT_MIN_DISTANCE_M && dwells >= TRANSIT_MIN_STOPS && totalM / secs >= 2.2) {
            if (transitStops.isEmpty()) return TimelineSegment.Mode.TRANSIT
            val near = sorted.count { p -> transitStops.any { s -> p.location.distanceTo(s) <= TRANSIT_STOP_RADIUS_M } }
            if (near >= TRANSIT_MIN_STOPS) return TimelineSegment.Mode.TRANSIT
        }
        return modeOf(totalM, secs)
    }
}

/** GPX 1.1 for a list of fixes: one track, one segment, a time per point. */
object TimelineGpx {
    fun of(points: List<TimelinePoint>, name: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Vela Maps\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        append("  <trk><name>").append(escape(name)).append("</name><trkseg>\n")
        for (p in points.sortedBy { it.t }) {
            append("    <trkpt lat=\"").append(String.format(java.util.Locale.US, "%.6f", p.lat))
                .append("\" lon=\"").append(String.format(java.util.Locale.US, "%.6f", p.lng)).append("\"><time>")
                .append(Instant.ofEpochMilli(p.t).toString()).append("</time></trkpt>\n")
        }
        append("  </trkseg></trk>\n</gpx>\n")
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}

/**
 * The timeline's storage: one CSV per local day in [dir] (`YYYY-MM-DD.csv`, lines `t,lat,lng,acc[,s]`),
 * on the phone only. Appends are a line at a time, so a killed process loses at most one fix.
 */
class TimelineStore(private val dir: File, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) {
    fun append(p: TimelinePoint) {
        dir.mkdirs()
        val day = Instant.ofEpochMilli(p.t).atZone(zone()).toLocalDate()
        // The 5th column `s` (1 = still-proof anchor) exists only on anchors, so ordinary lines stay 4 columns.
        File(dir, "$day.csv").appendText(
            String.format(java.util.Locale.US, "%d,%.6f,%.6f,%.1f%s\n", p.t, p.lat, p.lng, if (p.acc.isNaN()) -1.0 else p.acc, if (p.still) ",1" else ""),
        )
    }

    /** Days with any fixes, newest first. */
    fun days(): List<LocalDate> = dir.listFiles().orEmpty()
        .mapNotNull { f -> if (f.name.endsWith(".csv")) runCatching { LocalDate.parse(f.name.removeSuffix(".csv")) }.getOrNull() else null }
        .sortedDescending()

    fun points(day: LocalDate): List<TimelinePoint> {
        val f = File(dir, "$day.csv")
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { line ->
            val c = line.split(',')
            if (c.size < 3) return@mapNotNull null
            val t = c[0].toLongOrNull() ?: return@mapNotNull null
            val lat = c[1].toDoubleOrNull() ?: return@mapNotNull null
            val lng = c[2].toDoubleOrNull() ?: return@mapNotNull null
            val acc = c.getOrNull(3)?.toDoubleOrNull()?.takeIf { it >= 0 } ?: Double.NaN
            TimelinePoint(t, lat, lng, acc, still = c.getOrNull(4)?.trim() == "1")
        }
    }

    fun delete(day: LocalDate) { File(dir, "$day.csv").delete() }

    fun deleteAll() { dir.listFiles().orEmpty().filter { it.name.endsWith(".csv") }.forEach { it.delete() } }

    /**
     * The one rewrite of a day's file: drops the fixes of [day] in [startMs]..[endMs] (a deleted
     * visit or trip: deleted means gone, not hidden). Atomic: writes a temp file, then replaces the
     * day file; a day left with no fixes is deleted. Returns the fixes kept.
     */
    fun removePoints(day: LocalDate, startMs: Long, endMs: Long): Int {
        val f = File(dir, "$day.csv")
        if (!f.exists()) return 0
        val kept = f.readLines().filter { line ->
            line.split(',').firstOrNull()?.toLongOrNull()?.let { it < startMs || it > endMs } ?: true
        }
        if (kept.isEmpty()) {
            f.delete()
            return 0
        }
        val tmp = File(dir, "$day.csv.tmp")
        tmp.writeText(kept.joinToString("\n", postfix = "\n"))
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
        return kept.size
    }

    /** Deletes whole day files from [start] to [end] inclusive (a date-range delete). */
    fun deleteRange(start: LocalDate, end: LocalDate): List<LocalDate> {
        var d = start
        val out = ArrayList<LocalDate>()
        while (!d.isAfter(end)) {
            if (File(dir, "$d.csv").exists()) {
                File(dir, "$d.csv").delete()
                out += d
            }
            d = d.plusDays(1)
        }
        return out
    }

    /** Deletes whole day files older than [cutoff] (the auto-delete prune). Returns pruned days. */
    fun pruneBefore(cutoff: LocalDate): List<LocalDate> {
        val out = ArrayList<LocalDate>()
        for (d in days()) {
            if (d.isBefore(cutoff) && File(dir, "$d.csv").delete()) out += d
        }
        return out
    }
}
