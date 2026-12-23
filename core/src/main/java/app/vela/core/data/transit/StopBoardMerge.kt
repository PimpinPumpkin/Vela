package app.vela.core.data.transit

import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import java.util.IdentityHashMap

/**
 * Stop-board merge: the open feed (Transitous) publishes first and owns row identity;
 * Google's board for the same stop then fills only what the open feed lacks.
 *
 * A matched row keeps the open feed's identity (trip id, so the trip timeline still
 * opens; its clock text and platform) and takes from Google only what it lacks:
 * the realtime flag, the delay, the crowding level and the route colors. Google rows
 * with no match are ADDED (routes the open feed does not know); open rows with no
 * match stay untouched. Nothing from either source is dropped.
 *
 * A run the two sources name differently ("Thruway 3" / "Amtrak Thruway Connecting
 * Service") is one run when the names share a word, and it leaves the same minute for
 * the same destination by the same kind of vehicle. A matched line then prints what Google prints: its route name,
 * its shorter destination ("Oakland" for "Oakland Jack London"), and the code alone
 * where Google shows no line name beside it.
 *
 * Rows live on lines keyed by (route, headsign); [StopDeparture] itself carries no
 * route or headsign, so the merge works board-to-board, not on bare departure lists.
 * Pure; unit-tested.
 */
object StopBoardMerge {

    /** A Google row matches an open row of the same normalized route whose scheduled
     *  time is this close. Two minutes: the feeds round to the minute independently,
     *  so one minute of skew each way must still match, while a 3-minute gap is a
     *  different run. */
    const val MATCH_WINDOW_SEC = 120L

    /** The board of a stop from what its two sources gave: merged, or Google's alone moved to its live
     *  times. Null when neither has a departure. */
    fun boardOf(open: StopDepartures?, google: StopDepartures?): StopDepartures? = when {
        open != null && open.lines.isNotEmpty() -> merge(open, google)
        google != null && google.lines.isNotEmpty() -> shiftBoardToLive(google)
        else -> null
    }

    /** Two rows this close leave at the same printed minute. */
    private const val SAME_MINUTE_SEC = 60L

    /**
     * Merge [google] into [open]. Null/empty [google] returns [open] with its own
     * colors applied per route (a no-op when every route already has one).
     */
    fun merge(open: StopDepartures, google: StopDepartures?): StopDepartures {
        if (google == null || google.lines.all { it.upcoming.isEmpty() }) {
            return withResolvedColors(open, emptyList())
        }
        data class OpenRow(val line: StopDepartureLine, val dep: StopDeparture, val sched: Long?)
        val openRows = open.lines.flatMap { line -> line.upcoming.map { OpenRow(line, it, openSched(it)) } }
        val used = BooleanArray(openRows.size)

        data class GoogleRow(val line: StopDepartureLine, val dep: StopDeparture)
        val googleRows = google.lines.flatMap { line -> line.upcoming.map { GoogleRow(line, it) } }

        // Enriched open departures by identity: two open rows may carry equal field
        // values (same minute on two lines with no trip ids), and a value-keyed map
        // would alias them onto one enrichment.
        val enriched = IdentityHashMap<StopDeparture, StopDeparture>()
        // What Google's matched rows print for each open line.
        val said = IdentityHashMap<StopDepartureLine, MutableList<Said>>()
        // Google rows that matched nothing: grouped into added lines below.
        val unmatched = ArrayList<GoogleRow>()

        // One-to-one assignment, best similarity first: an earlier-listed poor
        // candidate must not steal the open row a later-listed good one matches
        // (Route 14 "Airport" 10:01 listed before Route 14 "Downtown" 10:00).
        val gKeys = googleRows.map { routeKeys(it.line) to it.dep.epochSec }
        data class Cand(val g: Int, val o: Int, val sim: Double, val dt: Long)
        val cands = ArrayList<Cand>()
        val gUsed = BooleanArray(googleRows.size)
        for (gi in googleRows.indices) {
            val (gRoute, gSched) = gKeys[gi]
            // A row with no time matches nothing; unmatched rows are added as lines of their own below.
            if (gSched == null) continue
            for (i in openRows.indices) {
                val o = openRows[i]
                if (routeKeys(o.line).none { it in gRoute }) continue
                val oSched = o.sched ?: continue
                val dt = Math.abs(oSched - gSched)
                if (dt > MATCH_WINDOW_SEC) continue
                cands.add(Cand(gi, i, headSim(o.line.headsign, googleRows[gi].line.headsign), dt))
            }
        }
        fun take(list: List<Cand>, renamed: Boolean) {
            for (c in list.sortedWith(compareByDescending<Cand> { it.sim }.thenBy { it.dt }.thenBy { it.g }.thenBy { it.o })) {
                if (gUsed[c.g] || used[c.o]) continue
                gUsed[c.g] = true
                used[c.o] = true
                val o = openRows[c.o]
                enriched[o.dep] = enrich(o.dep, googleRows[c.g].dep)
                said.getOrPut(o.line) { ArrayList() }.add(Said(googleRows[c.g].line, renamed))
            }
        }
        take(cands, renamed = false)
        // Second pass, the same run under another route name ([sameService]): same minute, destination and kind of vehicle.
        val byRun = ArrayList<Cand>()
        for (gi in googleRows.indices) {
            val gSched = gKeys[gi].second ?: continue
            if (gUsed[gi]) continue
            val g = googleRows[gi].line
            for (i in openRows.indices) {
                val o = openRows[i]
                val dt = Math.abs((o.sched ?: continue) - gSched)
                if (used[i] || dt >= SAME_MINUTE_SEC || (o.line.mode == TransitMode.BUS) != (g.mode == TransitMode.BUS)) continue
                if (sameService(o.line, g) && sameDestination(o.line.headsign, g.headsign)) byRun.add(Cand(gi, i, headSim(o.line.headsign, g.headsign), dt))
            }
        }
        take(byRun, renamed = true)
        for (gi in googleRows.indices) {
            if (!gUsed[gi]) unmatched.add(googleRows[gi])
        }

        // Routes Google prints by the open feed's code alone, board-wide: a direction it lists no run of reads alike.
        val codeOnly = said.entries.mapNotNull { (line, rows) ->
            normRoute(line.label)?.takeIf { code -> rows.any { normRoute(it.line.label) == code } }
        }.toSet()

        val googleLines = google.lines.filter { it.upcoming.isNotEmpty() }
        val mergedLines = ArrayList<StopDepartureLine>()
        for (line in open.lines) {
            if (line.upcoming.isEmpty()) continue
            val deps = line.upcoming.map { enriched[it] ?: it }
                .sortedBy { it.epochSec ?: Long.MAX_VALUE }
            val shown = asGooglePrints(line, said[line].orEmpty())
            val bare = normRoute(shown.label) in codeOnly
            mergedLines.add(shown.copy(upcoming = deps, lineName = if (bare) null else shown.lineName))
        }
        // Google-only rows regroup by (route, headsign) on Google's own line attributes.
        // The added line keeps Google's own colors directly: withResolvedColors skips
        // unlabeled routes, so without this copy they would lose their fills.
        data class GKey(val label: String?, val headsign: String?)
        val added = unmatched.groupBy { GKey(it.line.label, it.line.headsign) }
        for ((_, rows) in added) {
            val first = rows.first()
            val deps = rows.map { (_, dep) -> shiftToLive(dep) }
                .sortedBy { it.epochSec ?: Long.MAX_VALUE }
            mergedLines.add(
                StopDepartureLine(
                    label = first.line.label,
                    mode = first.line.mode,
                    headsign = first.line.headsign,
                    colorHex = first.line.colorHex,
                    headwayText = first.line.headwayText,
                    upcoming = deps,
                    textColorHex = first.line.textColorHex,
                ),
            )
        }
        val merged = StopDepartures(
            stationName = open.stationName ?: google.stationName,
            lines = mergedLines.sortedBy { it.upcoming.firstOrNull()?.epochSec ?: Long.MAX_VALUE },
            zoneId = open.zoneId ?: google.zoneId,
        )
        return withResolvedColors(merged, googleLines)
    }

    private class Said(val line: StopDepartureLine, val renamed: Boolean)

    /** [line] under the names Google's matched rows agree on; unchanged where they disagree or none matched. */
    private fun asGooglePrints(line: StopDepartureLine, said: List<Said>): StopDepartureLine {
        var out = line
        val label = said.map { it.line.label }.distinct().singleOrNull()?.takeIf { it.isNotBlank() }
        if (label != null && said.all { it.renamed }) out = out.copy(label = label, lineName = null)
        val head = said.map { it.line.headsign }.distinct().singleOrNull() ?: return out
        val theirs = words(head)
        val ours = words(line.headsign)
        return if (theirs.isNotEmpty() && theirs.size < ours.size && ours.containsAll(theirs)) out.copy(headsign = head, destination = head) else out
    }

    /** Two route names for one service: they share a telling word, and neither is the other with words added (an
     *  "Express" beside the plain route is another bus). */
    private fun sameService(open: StopDepartureLine, google: StopDepartureLine): Boolean {
        val theirs = words(google.label)
        return listOfNotNull(open.label, open.lineName).any { name ->
            val ours = words(name)
            ours.any { it in theirs && it.length >= 3 && it !in GENERIC_WORDS && it.any(Char::isLetter) } &&
                !theirs.containsAll(ours) && !ours.containsAll(theirs)
        }
    }

    private val GENERIC_WORDS = setOf("line", "route", "bus", "train", "rail", "service", "express", "local")

    internal fun sameDestination(a: String?, b: String?): Boolean {
        val wa = words(a)
        val wb = words(b)
        return wa.isNotEmpty() && wb.isNotEmpty() && (wa.containsAll(wb) || wb.containsAll(wa))
    }

    /** The open row enriched with what Google knows and it lacks. Identity
     *  (trip id, clock text, platform) is never touched. */
    private fun enrich(open: StopDeparture, g: StopDeparture): StopDeparture {
        if (!g.realtime && g.delayMin == null && g.crowding == null && g.wheelchairAccessible == null) return open
        val liveEpoch = if (!open.realtime && g.realtime && g.delayMin != null && g.epochSec != null) {
            g.epochSec + g.delayMin * 60L
        } else open.epochSec
        return open.copy(
            realtime = open.realtime || g.realtime,
            delayMin = open.delayMin ?: g.delayMin,
            crowding = open.crowding ?: g.crowding,
            wheelchairAccessible = open.wheelchairAccessible ?: g.wheelchairAccessible,
            epochSec = liveEpoch,
        )
    }

    /** A Google-only departure moved from its scheduled epoch to the live estimate,
     *  so countdowns and sorting read the predicted time. Without a delay the
     *  scheduled epoch is already the best estimate. */
    private fun shiftToLive(dep: StopDeparture): StopDeparture {
        if (!dep.realtime || dep.delayMin == null || dep.epochSec == null) return dep
        return dep.copy(epochSec = dep.epochSec + dep.delayMin * 60L)
    }

    /** The open row's scheduled epoch: Transitous already stores the live time in
     *  [StopDeparture.epochSec], so back the delay out. Rows with no delay carry
     *  the scheduled time as-is. */
    private fun openSched(dep: StopDeparture): Long? {
        val epoch = dep.epochSec ?: return null
        val delay = dep.delayMin ?: return epoch
        return epoch - delay * 60L
    }

    /** Route color for every route from any row of that route in either source,
     *  applied to all its lines (which is also what the filter chips read). The
     *  feed's own color wins over Google's when both paint the same route; the
     *  text color always rides with the fill it was shipped with. */
    private fun withResolvedColors(board: StopDepartures, googleLines: List<StopDepartureLine>): StopDepartures {
        if (board.lines.isEmpty()) return board
        val fills = LinkedHashMap<String, Pair<String?, String?>>()
        for (line in board.lines + googleLines) {
            if (line.colorHex.isNullOrBlank()) continue
            for (key in labelKeys(line.label)) if (!fills.containsKey(key)) fills[key] = line.colorHex to line.textColorHex
        }
        if (fills.isEmpty()) return board
        return board.copy(
            lines = board.lines.map { line ->
                val (fill, text) = labelKeys(line.label).firstNotNullOfOrNull { fills[it] } ?: return@map line
                if (line.colorHex == fill && line.textColorHex == text) line
                else line.copy(colorHex = fill, textColorHex = text)
            },
        )
    }

    /** The names a line answers to: its short label and, where the feed gives one, its own name. A feed
     *  that carries a train number as the short label ("TL371000") and the operator in the line name
     *  ("Thameslink") still meets Google's board, which labels the same run "Thameslink". */
    internal fun routeKeys(line: StopDepartureLine): Set<String> =
        (labelKeys(line.label) + listOfNotNull(normRoute(line.lineName))).toSet()

    /** A label and its leading route code: Google writes "653 Tigermoth" and "S5 Circle Line" where
     *  the open feed has "653" and "S5". The code counts only when it holds a digit, so "Route 14"
     *  or "Circle Line" never lose their meaning. */
    internal fun labelKeys(label: String?): List<String> {
        val full = normRoute(label) ?: return emptyList()
        val lead = full.substringBefore(' ')
        return if (lead != full && lead.any { it.isDigit() }) listOf(full, lead) else listOf(full)
    }

    /** [board] with route colors taken from [colorLines] (any earlier board of the same stop); colors are only ever added. */
    fun paintFrom(board: StopDepartures, colorLines: List<StopDepartureLine>): StopDepartures = withResolvedColors(board, colorLines)

    /** Route names match case-, space- and accent-insensitively ("14R" stays distinct from "14"; Google writes
     *  "Chūō Line" where the feed has "Chuo Line"). */
    internal fun normRoute(label: String?): String? =
        label?.trim()?.let(::unaccented)?.lowercase()?.replace(WS, " ")?.takeIf { it.isNotEmpty() }

    /** Latin accents off; other scripts' marks (a kana's voicing mark) stay. */
    private fun unaccented(s: String): String =
        java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(ACCENTS, "")
            .let { java.text.Normalizer.normalize(it, java.text.Normalizer.Form.NFC) }

    private val ACCENTS = Regex("[\\u0300-\\u036f]")

    private val WS = Regex("\\s+")

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    /** Headsign similarity for the tie-break: word overlap over the longer set.
     *  Two blank headsigns count as identical; one blank scores zero. */
    internal fun headSim(a: String?, b: String?): Double {
        val wa = words(a)
        val wb = words(b)
        if (wa.isEmpty() && wb.isEmpty()) return 1.0
        if (wa.isEmpty() || wb.isEmpty()) return 0.0
        return (wa intersect wb).size.toDouble() / maxOf(wa.size, wb.size)
    }

    private fun words(s: String?): Set<String> =
        s?.let(::unaccented)?.lowercase()?.split(NON_WORD)?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    /** One Google board out of the boards of a stop's stands ("Stop A" .. "Stop D", see
     *  [StopBoardResolve.pickAll]): every stand's lines, soonest first. A run departs from one
     *  stand, so no row is a duplicate of another stand's. Null when no stand has a row. */
    fun combineStands(boards: List<StopDepartures?>): StopDepartures? {
        val present = boards.filterNotNull().filter { b -> b.lines.any { it.upcoming.isNotEmpty() } }
        if (present.isEmpty()) return null
        if (present.size == 1) return present[0]
        return StopDepartures(
            stationName = present.first().stationName,
            lines = present.flatMap { it.lines }.sortedBy { it.upcoming.firstOrNull()?.epochSec ?: Long.MAX_VALUE },
            zoneId = present.firstNotNullOfOrNull { it.zoneId },
        )
    }

    /** A Google-fallback board stores the timetable epoch with the delay beside it;
     *  shift every realtime departure to its live epoch so countdowns, sorting and the
     *  struck scheduled time read the prediction. Idempotent (a live epoch shifts nowhere). */
    fun shiftBoardToLive(board: StopDepartures): StopDepartures {
        var changed = false
        val lines = board.lines.map { line ->
            line.copy(upcoming = line.upcoming.map { dep ->
                val shifted = shiftToLive(dep)
                if (shifted != dep) changed = true
                shifted
            })
        }
        if (!changed) return board
        return board.copy(lines = lines.sortedBy { it.upcoming.firstOrNull()?.epochSec ?: Long.MAX_VALUE })
    }
}

/**
 * The joined Google board of a stop, kept in memory: a reopen inside [ttlMs] makes no stand request
 * (live minutes stay honest at 60 s); an older entry still lends its route colors for the session.
 */
class StopGoogleBoardCache(private val ttlMs: Long = 60_000L, private val maxEntries: Int = 16) {
    private val map = LinkedHashMap<String, Pair<StopDepartures, Long>>()

    @Synchronized fun put(key: String, board: StopDepartures, nowMs: Long) {
        map.remove(key)
        map[key] = board to nowMs
        while (map.size > maxEntries) map.remove(map.keys.first())
    }

    @Synchronized fun fresh(key: String, nowMs: Long): StopDepartures? =
        map[key]?.takeIf { nowMs - it.second in 0..ttlMs }?.first

    /** Any age: for colors only, never for rows. */
    @Synchronized fun any(key: String): StopDepartures? = map[key]?.first
}

/**
 * When the open board is good enough, Google is not asked (one WebView load saved
 * per stop open). Google IS asked when the open board is empty, or fewer than 30
 * percent of its next-60-minute rows carry realtime, or any of its routes has no
 * color. Pure; unit-tested.
 */
object StopBoardPolicy {

    /** Minimum realtime share of the next hour's rows for the open feed to stand alone. */
    const val REALTIME_FRACTION = 0.30

    /** The "next" window rows are judged on, in seconds. */
    const val WINDOW_SEC = 3600L

    fun needsGoogle(open: StopDepartures?, nowSec: Long = System.currentTimeMillis() / 1000L): Boolean {
        if (open == null || open.lines.all { it.upcoming.isEmpty() }) return true
        if (open.lines.any { it.upcoming.isNotEmpty() && it.colorHex.isNullOrBlank() }) return true
        val rows = open.lines.flatMap { it.upcoming }
        val windowed = rows.filter { (it.epochSec ?: Long.MAX_VALUE) in (nowSec - 60L)..(nowSec + WINDOW_SEC) }
        val consider = windowed.ifEmpty { rows }
        if (consider.isEmpty()) return true
        val live = consider.count { it.realtime }
        return live.toDouble() / consider.size < REALTIME_FRACTION
    }
}
