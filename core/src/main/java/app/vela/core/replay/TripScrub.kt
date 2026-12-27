package app.vela.core.replay

import app.vela.core.data.google.PolylineCodec
import app.vela.core.model.LatLng
import app.vela.core.model.ManeuverType
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Make a recorded trip safe to publish, by removing its ends rather than blurring them.
 *
 * A trip CSV is raw GPS, and its first and last fixes are almost always the two places their
 * owner would least like online — home, work, a friend's house. The MIDDLE of the drive is where
 * a nav bug lives, and that part is just roads.
 *
 * So this **trims**: every fix within [radiusM] of the start, the end, the recorded destination,
 * each route block's arrival step and any [extraZones] is deleted outright, and everything between is left at FULL precision.
 * Rounding coordinates instead would protect the endpoints only weakly (a 1 km round still names
 * a block) while destroying the geometry the trip was recorded to diagnose. Trimming gives up
 * nothing that matters and gives away nothing that does.
 *
 * The other lines leak the same fact in other clothes, and all of them are handled:
 * - the `META` **destination** is on a drive home exactly the address being protected, and can sit
 *   outside the radius around the last FIX (recording stops at the curb, or early);
 * - the `META` **label** is the destination's own name — trips are named after where they went,
 *   so it is frequently a street address in plain text;
 * - the route polyline starts at the driveway;
 * - maneuvers carry a position AND an instruction that names the street it is on;
 * - `S` lines are what the voice actually SPOKE, which includes "Arrive at …" and the turns onto
 *   the home street.
 *
 * Timestamps are rebased so the first surviving fix is at zero. Replay only ever uses the
 * *differences* between them, so this costs nothing and stops a published file from saying
 * exactly when its author drives.
 *
 * What says nothing about a place is kept for the whole drive, the trimmed ends included: the
 * `K` notes (nav decisions, how a route got its names, the build and settings, frame rate, the
 * network), `J` and `B`. The start of a drive is where a route is planned and named, and a trim
 * that took those notes with the driveway left a naming bug with nothing to read. A note from
 * before the first surviving fix has a negative time. What it gives away is how long the drive
 * spent inside a trimmed end, never where.
 *
 * `N` lines (what the nav engine or the walking dot was handed) and `W` lines (a walk's steps:
 * interval, compass heading, step length) are kept only right after a kept fix: the fix line
 * before them survived, so an `N` line's time since its fix still counts from a fix in the file.
 * An `N` line also needs its own position outside every zone, and a `W` line, which has no
 * position but retraces the walk's shape when strung together, needs a kept fix within
 * [EVENT_NEAR_MS]. `RC` lines are dropped: a router's answer runs to the destination. `I` lines
 * (the car's acceleration and rate of turn each second) are dropped: strung together they
 * retrace the drive, the trimmed ends included.
 *
 * A `C` line (what a turn card showed) holds no position but names streets, as the spoken lines
 * and the steps do, so it needs both rules: a kept fix within [EVENT_NEAR_MS], as an `S` line, and
 * the step it shows kept, with the step its "Then" row shows. An `MU` line (a step brought up to
 * date) is a step, kept with the step it updates. Both carry a step's index in its block, which is
 * rewritten to count the kept steps only, so it still names the same step in the shared copy.
 *
 * Unknown line kinds are DROPPED, not passed through. The format is deliberately append-only, so
 * a tag added later would otherwise be published by a scrubber written before it existed. If you
 * add a line kind to [TripLog], decide here whether it is safe to share.
 */
object TripScrub {

    /** Meters trimmed around each private place by default. */
    const val DEFAULT_RADIUS_M = 400.0

    /** The trim distances the share dialogs offer, smallest first. */
    val RADIUS_OPTIONS_M = listOf(200.0, DEFAULT_RADIUS_M, 800.0)

    /** The share dialogs' "0 m", offered before [RADIUS_OPTIONS_M]: nothing is trimmed and the
     *  full trace goes as recorded, without passing through [scrub]. A dialog never opens on it. */
    const val NO_TRIM_M = 0.0

    /**
     * The radius a share dialog starts on. With Settings > Diagnostics > "Redact places in
     * exports" on, that is the LARGEST option: the user has said they mean to post what they
     * export, so the ends are cut widest. The geometry in the middle is still never rounded.
     */
    fun defaultRadius(redact: Boolean): Double = if (redact) RADIUS_OPTIONS_M.max() else DEFAULT_RADIUS_M

    /** A spoken line survives only if a fix this close in time survived (fixes arrive at about 1 Hz). */
    const val EVENT_NEAR_MS = 3_000L

    /** The first and last GPS fix this accurate, meters, mark the trip's ends beside its first and
     *  last fix line. */
    const val GOOD_FIX_M = 50f

    /** What a scrub did, so it can be shown before anything leaves the device. */
    data class Report(
        val csv: String,
        val fixesBefore: Int,
        val fixesAfter: Int,
        val trimmedStartM: Double,
        val trimmedEndM: Double,
        /** The first fix that SURVIVED — the thing to eyeball before publishing. */
        val firstRemaining: LatLng?,
        val maneuversDropped: Int,
        val spokenDropped: Int,
        val routeTrimmed: Boolean,
        val otherLinesDropped: Int,
        /** The kept fixes' times on the phone's clock, sorted, before the rebase, for trimming
         *  the trip's nav trace ([TripNavTrace.trim]). Never written into the shared file. */
        val keptFixTimes: LongArray = LongArray(0),
    ) {
        val fixesRemoved: Int get() = fixesBefore - fixesAfter
    }

    /**
     * Scrub [csv]. Returns null when the trip has no fixes at all, or when *every* fix falls
     * inside a trim zone — a drive shorter than the radius has no shareable middle, and quietly
     * emitting an empty file would be the wrong answer to that.
     */
    fun scrub(
        csv: String,
        radiusM: Double = DEFAULT_RADIUS_M,
        extraZones: List<LatLng> = emptyList(),
        label: String = "Shared trip",
    ): Report? {
        val lines = csv.split('\n').filter { it.isNotBlank() }
        val fixes = lines.mapNotNull { line -> parseFix(line)?.let { line to it } }
        if (fixes.isEmpty()) return null

        val parsed = TripLog.parse(csv)
        // A first or last line can be a coarse Wi-Fi or cell fix far from where the trip began or
        // ended (a location test records every fix as it came, a drive starts in a garage), so the
        // first and last GPS fix of [GOOD_FIX_M] or better mark the ends too.
        val good = fixes.filter { (_, p) -> (p.provider == null || p.provider == "gps") && (p.accuracyM ?: 0f) <= GOOD_FIX_M }
        val zones = buildList {
            add(fixes.first().second.latLng)
            add(fixes.last().second.latLng)
            good.firstOrNull()?.let { add(it.second.latLng) }
            good.lastOrNull()?.let { add(it.second.latLng) }
            parsed.dest?.let { add(it) }
            // Each route block's arrival: where the drive was going, also when the header has no
            // destination or the drive ended far short of it.
            for (seg in parsed.segments) for (m in seg.route.maneuvers) if (m.type == ManeuverType.ARRIVE) add(m.location)
            addAll(extraZones)
        }
        fun private(p: LatLng) = zones.any { haversine(p, it) <= radiusM }

        val kept = fixes.filterNot { private(it.second.latLng) }
        if (kept.isEmpty()) return null

        // Everything is expressed against the first SURVIVING fix, so the published file carries
        // no absolute wall-clock at all. A fix line's own time is the satellites' clock for a GPS
        // fix; every event line is written on the phone's, which the fix line carries beside it
        // (TripLog.Point.wallMs; an older file has only its own). Events are judged and rebased on
        // the phone's clock, so a phone clock seconds off the satellites' keeps no line from inside
        // a trimmed end.
        fun clock(p: TripLog.Point) = p.wallMs ?: p.t
        val tZero = kept.first().second.t
        val eZero = clock(kept.first().second)
        val keptFrom = clock(kept.first().second)
        val keptTo = clock(kept.last().second)
        // A spoken line survives only if a fix within EVENT_NEAR_MS of it survived: the trimmed
        // windows are not just the two ends. A Home or Work zone passed mid-trip deletes its
        // fixes, and the spoken "turn onto <its street>" must go with them. Sorted for the search:
        // an older file's fix times mix two clocks.
        val keptTimes = LongArray(kept.size) { clock(kept[it].second) }.apply { sort() }
        fun nearKeptFix(t: Long): Boolean {
            var lo = 0
            var hi = keptTimes.size - 1
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (keptTimes[mid] < t) lo = mid + 1 else hi = mid
            }
            val a = keptTimes[lo]
            val b = if (lo > 0) keptTimes[lo - 1] else a
            return kotlin.math.abs(a - t) <= EVENT_NEAR_MS || kotlin.math.abs(b - t) <= EVENT_NEAR_MS
        }
        // When a route block's polyline is dropped whole, its totals and maneuvers must go too,
        // or the parser folds them into the PREVIOUS block.
        var blockDropped = false
        // The open block's steps: whether each was kept, and its type (a card's "Then" row skips a
        // roundabout's exit step). C and MU lines name a step by its index here.
        val stepKept = ArrayList<Boolean>()
        val stepType = ArrayList<String>()
        fun keptIndex(i: Int): Int = (0 until i).count { stepKept[it] }

        var maneuversDropped = 0
        var spokenDropped = 0
        var routeTrimmed = false
        var otherDropped = 0
        val out = StringBuilder()
        // Whether the last fix line read was kept: N and W lines ride on the fix before them.
        var lastFixKept = false

        for (line in lines) {
            val fix = parseFix(line)
            if (fix != null) {
                lastFixKept = !private(fix.latLng)
                if (!lastFixKept) continue
                out.append(rebaseFix(line, tZero, eZero)).append('\n')
                continue
            }
            when (line.substringBefore(',')) {
                "META" -> {
                    // Keep the start time slot (rebased to 0) and the version code — which build
                    // recorded a trip is the single most useful thing about it for diagnosis —
                    // and drop the label and the destination, which are both the address.
                    val f = line.split(',')
                    val version = f.getOrNull(5).orEmpty()
                    val safeLabel = label.replace(',', ' ').replace('\n', ' ').take(80).ifBlank { "Shared trip" }
                    out.append("META,$safeLabel,0,,,$version\n")
                }
                "RP" -> {
                    // The route line starts at the driveway. Keep ONE run of vertices that is
                    // entirely outside every zone, so what is left is contiguous rather than a
                    // line that teleports across a removed section: the run the surviving fixes
                    // are on. The longest run is the wrong one for a drive ended early, where the
                    // zone around its last fix cuts the route in two and the longer piece is the
                    // part never driven; the shared file then held a route its car was never on.
                    val poly = runCatching { PolylineCodec.decode(line.substring(3)) }.getOrDefault(emptyList())
                    val run = drivenPublicRun(poly, ::private, kept.map { it.second.latLng })
                    if (run.size != poly.size) routeTrimmed = true
                    blockDropped = run.size < 2
                    stepKept.clear(); stepType.clear()
                    if (!blockDropped) out.append("RP,").append(PolylineCodec.encode(run)).append('\n')
                }
                // Distance and duration totals identify nothing on their own and are needed to
                // make sense of the trace, but they belong to their route block.
                "RD" -> if (!blockDropped) out.append(line).append('\n') else otherDropped++
                "M" -> {
                    val f = line.split(',', limit = 6)
                    val lat = f.getOrNull(2)?.toDoubleOrNull()
                    val lng = f.getOrNull(3)?.toDoubleOrNull()
                    val keep = !(blockDropped || lat == null || lng == null || private(LatLng(lat, lng)))
                    stepKept += keep; stepType += f.getOrNull(1).orEmpty()
                    if (!keep) maneuversDropped++
                    else out.append(line).append('\n')
                }
                // A step brought up to date: kept with the step it updates, under its new index.
                "MU" -> {
                    val f = line.split(',', limit = 4)
                    val t = f.getOrNull(1)?.toLongOrNull()
                    val i = f.getOrNull(2)?.toIntOrNull()
                    val m = f.getOrNull(3)?.split(',', limit = 5)
                    val lat = m?.getOrNull(1)?.toDoubleOrNull()
                    val lng = m?.getOrNull(2)?.toDoubleOrNull()
                    if (t == null || i == null || i !in stepKept.indices || !stepKept[i] || lat == null || lng == null || private(LatLng(lat, lng))) maneuversDropped++
                    else out.append("MU,").append(t - eZero).append(',').append(keptIndex(i)).append(',').append(f[3]).append('\n')
                }
                // What a turn card showed: the street names of the step it shows and of its "Then"
                // row's step, at a moment of the drive.
                "C" -> {
                    val f = line.split(',', limit = 5)
                    val t = f.getOrNull(1)?.toLongOrNull()
                    val i = f.getOrNull(3)?.toIntOrNull()
                    val then = f.getOrNull(4)?.split(',', limit = 4)?.getOrNull(3)?.split('\t')?.getOrNull(3).orEmpty()
                    // The phone's "Then" row skips a roundabout's own exit step; the car's does not.
                    val j = when {
                        i == null -> null
                        f[2] != "car" && stepType.getOrNull(i) == "ROUNDABOUT" && stepType.getOrNull(i + 1) == "EXIT_ROUNDABOUT" -> i + 2
                        else -> i + 1
                    }
                    val stepsKept = i != null && i in stepKept.indices && stepKept[i] &&
                        (then.isEmpty() || j == null || j !in stepKept.indices || stepKept[j])
                    if (f.size < 5 || t == null || t < keptFrom || t > keptTo || !nearKeptFix(t) || !stepsKept) otherDropped++
                    else out.append("C,").append(t - eZero).append(',').append(f[2]).append(',').append(keptIndex(i!!)).append(',').append(f[4]).append('\n')
                }
                "S" -> {
                    // Spoken lines outside the surviving window are the ones that name the
                    // destination and the streets at either end.
                    val t = line.split(',').getOrNull(1)?.toLongOrNull()
                    if (t == null || t < keptFrom || t > keptTo || !nearKeptFix(t)) spokenDropped++
                    else out.append(rebaseEvent(line, eZero)).append('\n')
                }
                // Frame pacing, battery and nav decisions carry no position, name or spoken text
                // (the contract on TripNote and NavSession.onNote), so they are kept from the
                // trimmed stretches too.
                "J", "B", "K" -> {
                    val t = line.split(',').getOrNull(1)?.toLongOrNull()
                    if (t == null) otherDropped++ else out.append(rebaseEvent(line, eZero)).append('\n')
                }
                "N" -> {
                    val f = line.split(',')
                    val t = f.getOrNull(1)?.toLongOrNull()
                    val lat = f.getOrNull(4)?.toDoubleOrNull()
                    val lng = f.getOrNull(5)?.toDoubleOrNull()
                    if (t == null || lat == null || lng == null || !lastFixKept || private(LatLng(lat, lng))) otherDropped++
                    else out.append(rebaseEvent(line, eZero)).append('\n')
                }
                "W" -> {
                    val t = line.split(',').getOrNull(1)?.toLongOrNull()
                    if (t == null || !lastFixKept || !nearKeptFix(t)) otherDropped++
                    else out.append(rebaseEvent(line, eZero)).append('\n')
                }
                else -> otherDropped++
            }
        }

        return Report(
            csv = out.toString(),
            fixesBefore = fixes.size,
            fixesAfter = kept.size,
            trimmedStartM = haversine(fixes.first().second.latLng, kept.first().second.latLng),
            trimmedEndM = haversine(fixes.last().second.latLng, kept.last().second.latLng),
            firstRemaining = kept.first().second.latLng,
            maneuversDropped = maneuversDropped,
            spokenDropped = spokenDropped,
            routeTrimmed = routeTrimmed,
            otherLinesDropped = otherDropped,
            keptFixTimes = keptTimes,
        )
    }

    /** The contiguous public run of [poly] that the kept fixes lie on (most of a sample of them
     *  within [ON_RUN_M]); the longest when none is driven. */
    private fun drivenPublicRun(poly: List<LatLng>, private: (LatLng) -> Boolean, kept: List<LatLng>): List<LatLng> {
        val runs = ArrayList<IntRange>()
        var start = -1
        for (i in poly.indices) {
            if (private(poly[i])) { if (start >= 0) runs += start until i; start = -1 } else if (start < 0) start = i
        }
        if (start >= 0) runs += start until poly.size
        if (runs.isEmpty()) return emptyList()
        if (runs.size == 1 || kept.isEmpty()) return longestPublicRun(poly, private)
        val every = maxOf(1, kept.size / 60)
        val sample = kept.filterIndexed { i, _ -> i % every == 0 }
        fun near(p: LatLng, r: IntRange): Boolean {
            val k = 111_320.0 * kotlin.math.cos(Math.toRadians(p.lat))
            for (i in r.first until r.last) {
                val ax = (poly[i].lng - p.lng) * k; val ay = (poly[i].lat - p.lat) * 111_320.0
                // A cheap reject before the exact test: routes run to thousands of vertices.
                if (kotlin.math.abs(ax) > 5_000 && kotlin.math.abs(ay) > 5_000) continue
                val bx = (poly[i + 1].lng - p.lng) * k; val by = (poly[i + 1].lat - p.lat) * 111_320.0
                val dx = bx - ax; val dy = by - ay
                val len = dx * dx + dy * dy
                val t = if (len == 0.0) 0.0 else (-(ax * dx + ay * dy) / len).coerceIn(0.0, 1.0)
                if (kotlin.math.hypot(ax + t * dx, ay + t * dy) <= ON_RUN_M) return true
            }
            return false
        }
        val best = runs.maxWithOrNull(compareBy<IntRange>({ r -> sample.count { near(it, r) } }, { it.last - it.first }))!!
        return poly.subList(best.first, best.last + 1)
    }

    private const val ON_RUN_M = 80.0

    /** The longest contiguous run of vertices with no private one in it. */
    private fun longestPublicRun(poly: List<LatLng>, private: (LatLng) -> Boolean): List<LatLng> {
        var bestStart = 0
        var bestLen = 0
        var start = 0
        var len = 0
        for (i in poly.indices) {
            if (private(poly[i])) {
                start = i + 1
                len = 0
            } else {
                len++
                if (len > bestLen) { bestLen = len; bestStart = start }
            }
        }
        return if (bestLen <= 0) emptyList() else poly.subList(bestStart, bestStart + bestLen)
    }

    private fun parseFix(line: String): TripLog.Point? {
        val p = line.split(',')
        if (p.size < 5) return null
        val lat = p[0].toDoubleOrNull() ?: return null
        val lng = p[1].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return TripLog.Point(
            lat, lng, p[2].toLongOrNull() ?: 0L, p[3].toFloatOrNull() ?: 0f, p[4].toFloatOrNull() ?: 0f,
            offRoute = p.getOrNull(5) == "1",
            accuracyM = p.getOrNull(6)?.toFloatOrNull(),
            provider = p.getOrNull(7)?.takeIf { it.isNotBlank() },
            wallMs = p.getOrNull(TripLog.WALL_FIELD)?.toLongOrNull(),
        )
    }

    /** A fix line with field 2 (its own time) rebased on [tZero] and its phone's-clock time, when it
     *  has one, on [eZero]; every other field is untouched. */
    private fun rebaseFix(line: String, tZero: Long, eZero: Long): String {
        val f = line.split(',').toMutableList()
        f[2] = ((f[2].toLongOrNull() ?: 0L) - tZero).toString()
        f.getOrNull(TripLog.WALL_FIELD)?.toLongOrNull()?.let { f[TripLog.WALL_FIELD] = (it - eZero).toString() }
        return f.joinToString(",")
    }

    /** An event line (`S`/`J`/`B`/`K`/`N`/`W`) with field 1 (its timestamp) rebased. The text may hold
     *  commas, so only the first two fields are touched. */
    private fun rebaseEvent(line: String, tZero: Long): String {
        val f = line.split(',', limit = 3)
        if (f.size < 2) return line
        val t = ((f[1].toLongOrNull() ?: 0L) - tZero).toString()
        return if (f.size == 2) "${f[0]},$t" else "${f[0]},$t,${f[2]}"
    }

    private fun haversine(a: LatLng, b: LatLng): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dp = p2 - p1
        val dl = Math.toRadians(b.lng - a.lng)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * asin(min(1.0, sqrt(h)))
    }
}
