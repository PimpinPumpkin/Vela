package app.vela.core.data.google.parse

import app.vela.core.data.CalibrationNeededException
import app.vela.core.data.google.GoogleResponse
import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.long
import app.vela.core.data.google.str
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

/**
 * Parses a transit stop's live departure board out of the station's own place-details
 * payload — the SAME keyless, anonymous WebView + `APP_INITIALIZATION_STATE` channel
 * Vela uses for transit itineraries and photos. The board is embedded in the place page
 * (no separate RPC fires when you open "See departure board"), and it survives a
 * logged-out session, so it needs no endpoint and no login.
 *
 * Schema calibrated against a live NYC subway-hub capture (2026-07-12):
 *   place        `root[6]`
 *   transit node `place[62]`     = ["<station>", [ <service groups> ], …]
 *   group        `[null,"<Subway services>", [ <lines> ], … "<mode code>" …]`
 *   line         `[null, [ <directions> ], … "<line ftid>" …]`
 *   direction    `["<headsign>", null, null, [ <departures> ], …]`
 *   departure    time tuple `[rtEpoch, "<tz>", "4:35 AM", <utcOffset>, schedEpoch]`
 *   frequency    `[<headwaySec>, "20 min"]`
 *
 * The container path (transit node → groups → lines → directions) is positional, but the
 * leaf details (the time tuples, the frequency pair, the route label) are matched by SHAPE
 * within each direction so a moved leaf index degrades one line, never the board. The
 * `place[62]` anchor is validated and falls back to a shape search of the place node, so a
 * shifted field index still finds it. A non-station place simply has no transit node →
 * [parse] returns null (routine); a transit node that yields 0 lines throws
 * [CalibrationNeededException] (real drift), like the other parsers.
 */
object StopDeparturesParser {

    private const val TRANSIT_NODE_INDEX = 62

    /** Positional anchors, remotely repairable via the signed calibration bundle
     *  (Calibration.stopBoardIndices, adopted at config load). Null = compiled defaults.
     *  The shape searches (findTransitNode's scan, findBadge, collectDepartures) still run
     *  after these anchors, so a push is only needed when both the index AND shape drift. */
    @Volatile var remoteIndices: Map<String, Int>? = null
    private fun idx(key: String, def: Int) = remoteIndices?.get(key) ?: def

    /** Parse a raw `)]}'`-guarded place body (what the WebView reads out of
     *  `APP_INITIALIZATION_STATE`). Returns null for a place that isn't a transit stop. */
    fun parse(body: String): StopDepartures? = parse(GoogleResponse.parse(body))

    fun parse(root: JsonElement): StopDepartures? {
        val place = root.at(6) ?: return null
        val transit = findTransitNode(place) ?: return null
        val groups = transit.at(idx("groups", 1)).arr() ?: return null
        // Two layouts show up: a station/subway groups entries by LINE -> DIRECTION -> departures,
        // while a busy bus stop lists each upcoming departure FLAT, every one tagged with its own
        // route badge (the "14R" pill). Rather than assume one shape, walk each group's entries,
        // read the route badge + headsign + times off each, then GROUP by (route, direction) so the
        // 25 separate "route 14" departures collapse into one "14" row with its next few times.
        val merged = LinkedHashMap<String, MutableLine>()
        for (group in groups) {
            val mode = modeFor(group.at(1).str(), group)
            val entries = group.at(idx("entries", 2)).arr() ?: continue
            for (entry in entries) {
                for ((headsign, node) in directionsOf(entry)) {
                    val deps = collectDepartures(node)
                    if (deps.isEmpty()) continue
                    val badge = entryPill(entry) ?: findBadge(entry) ?: findBadge(node)
                    val label = badge?.first ?: routeLabel(node, headsign)
                    val key = (label ?: "?") + "|" + (headsign ?: "")
                    val line = merged.getOrPut(key) {
                        MutableLine(label, mode, headsign, badge?.second, headwayOf(node), badge?.third)
                    }
                    line.add(deps)
                }
            }
        }
        if (merged.isEmpty()) throw CalibrationNeededException("stop departures: transit node found, 0 lines parsed")
        // Soonest-departing lines first, like Google's board.
        val lines = merged.values
            .map { it.build() }
            .filter { it.upcoming.isNotEmpty() || it.headsign != null }
            .sortedBy { it.upcoming.firstOrNull()?.epochSec ?: Long.MAX_VALUE }
            .take(MAX_LINES)
        if (lines.isEmpty()) throw CalibrationNeededException("stop departures: 0 lines after grouping")
        return StopDepartures(stationName = transit.at(idx("name", 0)).str()?.takeIf { it.isNotBlank() }, lines = lines, zoneId = firstTupleZone(transit))
    }

    /** The IANA zone the first departure time tuple carries (the stop's own zone). */
    private fun firstTupleZone(node: JsonElement?, depth: Int = 0): String? {
        if (node == null || depth > 12) return null
        val a = node as? JsonArray ?: return null
        if (isTimeTuple(a)) return a.at(1).str()
        for (c in a) firstTupleZone(c, depth + 1)?.let { return it }
        return null
    }

    /** Accumulates all departures seen for one (route, direction) across the flat entry list. */
    private class MutableLine(
        val label: String?,
        val mode: TransitMode,
        val headsign: String?,
        val colorHex: String?,
        val headway: String?,
        val textColorHex: String? = null,
    ) {
        private val deps = ArrayList<StopDeparture>()
        private val seen = HashSet<String>()
        fun add(more: List<StopDeparture>) {
            // Keyed on the minute, not the printed clock: the 1:15 of tomorrow is another run than today's.
            for (d in more) if (d.clockText != null && seen.add("${d.clockText}@${(d.epochSec ?: 0L) / 60}")) deps.add(d)
        }
        fun build() = StopDepartureLine(
            label = label,
            mode = mode,
            headsign = headsign,
            colorHex = colorHex,
            headwayText = headway,
            upcoming = deps.sortedBy { it.epochSec ?: Long.MAX_VALUE }.take(MAX_TIMES),
            // The pill's own text color rides with its fill (a white "300B" pill has blue text).
            textColorHex = textColorHex,
        )
    }

    /** The direction sub-nodes of an entry. A station line nests them (each has a headsign [0] and its
     *  own departures); a flat bus departure has none, so the whole entry is one implicit direction. */
    private fun directionsOf(entry: JsonElement): List<Pair<String?, JsonElement>> {
        val d1 = entry.at(1).arr()
        if (d1 != null && d1.isNotEmpty() && d1.all { (it.at(0).str()?.length ?: 0) in 2..80 && hasTimeTuple(it, 0) }) {
            return d1.map { it.at(0).str() to it }
        }
        return listOf(firstHeadsign(entry) to entry)
    }

    /** The entry's own badge list `[5]` holds `[5, ["<label>", 1, "#fill", "#text"?]]` (next to a `[4, ..]` icon). Read at its
     *  place, any name Google prints passes ("Amtrak Thruway Connecting Service", "Chūō-Sōbu Line(Local)"), which
     *  the shape search below turns down for its length or brackets and so left the pill showing the destination. */
    private fun entryPill(entry: JsonElement): Triple<String, String?, String?>? =
        entry.at(5).arr()?.firstNotNullOfOrNull { b ->
            if (b.at(0).long() != 5L) return@firstNotNullOfOrNull null
            val label = b.at(1, 0).str()?.trim()?.takeIf { it.length in 1..60 } ?: return@firstNotNullOfOrNull null
            val fill = b.at(1, 2).str()?.takeIf { it.startsWith("#") } ?: return@firstNotNullOfOrNull null
            Triple(label, fill, b.at(1, 3).str()?.takeIf { it.startsWith("#") })
        }

    /** The route badge Google draws as a colored pill: `["<label>", <int>, "#fill", "#text"]` — the
     *  same shape as the itinerary line pills. First one found in the entry wins (its route). */
    private fun findBadge(node: JsonElement?, depth: Int = 0): Triple<String, String?, String?>? {
        if (node == null || depth > 10) return null
        val a = node as? JsonArray ?: return null
        val label = a.at(0).str()?.trim()
        val fill = a.at(2).str()
        // A route short name is short and alphanumeric-ish ("14", "14R", "38AX", "N", "M15-SBS"),
        // paired with a "#" fill; that combination is the pill and can't collide with a time/id node.
        // NAMED lines (BRT-style "<Brand> Green" / "<Brand> Orange" branding) run longer than 7 chars -
        // admit up to 24 when BOTH colors are hex: the [label, x, "#fill", "#text"] double-hex shape is
        // unambiguous (verified against a live device blob, 2026-07-13).
        val text = a.at(3).str()?.takeIf { it.startsWith("#") }
        if (label != null && label.any { it.isLetterOrDigit() } &&
            label.all { it.isLetterOrDigit() || it in "-/ " } && fill != null && fill.startsWith("#") &&
            (label.length in 1..7 || (label.length in 8..24 && text != null))
        ) {
            return Triple(label, fill, text)
        }
        for (c in a) findBadge(c, depth + 1)?.let { return it }
        return null
    }

    /** Best-effort destination string for a flat bus departure (letters, not a tz/label/time). */
    private fun firstHeadsign(entry: JsonElement): String? {
        var found: String? = null
        fun walk(n: JsonElement?, depth: Int) {
            if (n == null || found != null || depth > 6) return
            val a = n as? JsonArray ?: return
            for (el in a) {
                (el as? JsonArray)?.let { walk(it, depth + 1) }
                val s = el.str()?.trim() ?: continue
                // A real destination reads like words ("Daly City", "Ferry Plaza") - require a space and
                // rule out ids/tokens/timezones/colors so a feature id can't masquerade as a headsign.
                if (found == null && s.length in 3..60 && ' ' in s && "/" !in s && ":" !in s &&
                    !s.startsWith("#") && !s.startsWith("0x") && s.any { it.isLetter() } && !TIME.matches(s)
                ) found = s
            }
        }
        walk(entry, 0)
        return found
    }

    /** The transit-services node hangs off the place at [TRANSIT_NODE_INDEX]; if that field
     *  has shifted, fall back to the first place child whose subtree holds a departure tuple. */
    private fun findTransitNode(place: JsonElement): JsonElement? {
        place.at(idx("node", TRANSIT_NODE_INDEX))?.let { if (hasTimeTuple(it, 0)) return it }
        return place.arr()?.firstOrNull { hasTimeTuple(it, 0) }
    }

    private fun hasTimeTuple(node: JsonElement?, depth: Int): Boolean {
        if (node == null || depth > 12) return false
        val a = node as? JsonArray ?: return false
        if (isTimeTuple(a)) return true
        return a.any { hasTimeTuple(it, depth + 1) }
    }

    /** A departure time tuple: `[epoch, "<Area/City tz>", "4:35 AM", <offset>, epoch]`.
     *  Keyed off the timezone string (contains "/") + a clock time so it can't collide
     *  with the attribute/id arrays around it. */
    private fun isTimeTuple(a: JsonArray): Boolean {
        val tz = a.at(1).str() ?: return false
        val clock = a.at(2).str() ?: return false
        return "/" in tz && TIME.matches(clock)
    }

    // NB the clock strings arrive with a NARROW NO-BREAK SPACE (U+202F) before AM/PM in some agency
    // payloads ("12:48\u202FPM"). Android's ICU regex counts U+202F as \s but the JVM does NOT - match
    // the Unicode space variants explicitly so the parser behaves identically in unit tests and on device.
    private val TIME = Regex("""^\d{1,2}:\d{2}[\s\u00A0\u202F]?[AP]M$""", RegexOption.IGNORE_CASE)

    /** All upcoming departures in a direction, in document order, de-duplicated by clock text and minute.
     *  Real-time when Google's live epoch [0] differs from the timetable epoch [4]. A departure
     *  record may also carry per-departure attribute pairs (`[[["accessibility"],1]]`,
     *  `[["crowdedness"],4,null,[[[["least"]]]]]`, live-seen 2026-07-12 fixture) - read off the
     *  record holding the time tuple, but ONLY when that record holds exactly one tuple, so one
     *  run's wheelchair/crowding flags can never leak onto a sibling departure. */
    private fun collectDepartures(dir: JsonElement): List<StopDeparture> {
        val out = ArrayList<StopDeparture>()
        val seen = HashSet<String>()
        fun walk(n: JsonElement?, parent: JsonElement?, depth: Int) {
            if (n == null || depth > 9 || out.size >= MAX_TIMES * 2) return
            val a = n as? JsonArray ?: return
            // A departure RECORD starts with its live tuple: `[[live, tz, "3:58 PM", off, x], null, null, null,
            // <state>, null, [timetable tuple] | null, "<token>", "<platform>", ...]`. <state> 1 = Google has a
            // live fix (the tuple stays equal to the timetable when the run is exactly on time, which the old
            // rt != sched rule read as scheduled-only); 0 / null = timetable only. The timetable tuple is the SAME
            // run, so it must not become a second row (it did: Brighton at 9 and 10 min).
            val head = a.at(0) as? JsonArray
            if (head != null && isTimeTuple(head)) {
                val clock = head.at(2).str()
                if (clock != null && seen.add("$clock@${(head.at(0).long() ?: 0L) / 60}")) {
                    val rt = head.at(0).long()
                    val timetable = (a.at(6) as? JsonArray)?.takeIf { isTimeTuple(it) }?.at(0)?.long()
                        ?: head.at(4).long() ?: rt
                    val state = a.at(4).long()
                    val live = state == 1L || (rt != null && timetable != null && rt != timetable)
                    val attrs = findDepartureAttrs(a, 0)
                    out.add(StopDeparture(
                        clockText = app.vela.core.data.ClockFormat.show(clock) ?: clock,
                        epochSec = timetable ?: rt,
                        realtime = live,
                        delayMin = if (live && rt != null && timetable != null) Math.round((rt - timetable) / 60.0).toInt() else null,
                        wheelchairAccessible = attrs?.first,
                        crowding = attrs?.second,
                    ))
                }
                return
            }
            if (isTimeTuple(a)) {
                val clock = a.at(2).str()
                if (clock != null && seen.add("$clock@${(a.at(0).long() ?: 0L) / 60}")) {
                    val rt = a.at(0).long()
                    val sched = a.at(4).long()
                    val attrs = singleDepartureAttrs(parent)
                    out.add(StopDeparture(
                        clockText = app.vela.core.data.ClockFormat.show(clock) ?: clock,
                        epochSec = sched ?: rt,
                        realtime = rt != null && sched != null && rt != sched,
                        delayMin = if (rt != null && sched != null && rt != sched) Math.round((rt - sched) / 60.0).toInt() else null,
                        wheelchairAccessible = attrs?.first,
                        crowding = attrs?.second,
                    ))
                }
                return // don't descend into a matched tuple
            }
            a.forEach { walk(it, a, depth + 1) }
        }
        walk(dir, null, 0)
        return out
    }

    /** The (accessible, crowding) pair for the departure record holding one time tuple, or null
     *  when the record holds anything but exactly one tuple (shared container - unattributable). */
    private fun singleDepartureAttrs(record: JsonElement?): Pair<Boolean?, String?>? {
        if (record == null || countTimeTuples(record, 0) != 1) return null
        return findDepartureAttrs(record, 0)
    }

    private fun countTimeTuples(node: JsonElement?, depth: Int): Int {
        if (node == null || depth > 6) return 0
        val a = node as? JsonArray ?: return 0
        if (isTimeTuple(a)) return 1
        var n = 0
        for (c in a) { n += countTimeTuples(c, depth + 1); if (n > 1) return n }
        return n
    }

    /** Scans a single-tuple departure record for `[<key>, <value>, ...]` attribute pairs whose key
     *  is `["accessibility"]` (value 1 = step-free, 0 = not) or `["crowdedness"]` ( qualifier word
     *  like "least" nested after the numeric value). First pair of each kind wins. */
    private fun findDepartureAttrs(node: JsonElement?, depth: Int): Pair<Boolean?, String?>? {
        if (node == null || depth > 6) return null
        val a = node as? JsonArray ?: return null
        var access: Boolean? = null
        var crowd: String? = null
        fun scan(n: JsonElement?, d: Int) {
            if (n == null || d > 6) return
            val arr = n as? JsonArray ?: return
            val key = arr.at(0).let { it as? JsonArray }?.at(0)?.str()
            if ((key == "accessibility" || key == "crowdedness") && arr.size >= 2) {
                if (key == "accessibility" && access == null) {
                    access = when (arr.at(1).long()) { 1L -> true; 0L -> false; else -> null }
                } else if (key == "crowdedness" && crowd == null) {
                    crowd = firstShortWord(arr, 1)
                }
            }
            arr.forEach { scan(it, d + 1) }
        }
        scan(a, depth)
        return if (access == null && crowd == null) null else Pair(access, crowd)
    }

    /** First short lettered word in the pair past the numeric value (the level qualifier). */
    private fun firstShortWord(pair: JsonArray, from: Int): String? {
        var found: String? = null
        fun walk(n: JsonElement?, depth: Int) {
            if (n == null || found != null || depth > 4) return
            when (n) {
                is JsonArray -> n.forEach { walk(it, depth + 1) }
                else -> n.str()?.trim()?.lowercase()?.let {
                    if (found == null && it.length in 3..16 && it.all { c -> c.isLetter() }) found = it
                }
            }
        }
        for (i in from + 1 until pair.size) walk(pair[i], 0)
        return found
    }

    /** The running frequency pair `[<headwaySec>, "20 min"]`. Language-robust: the label's
     *  leading number must equal headwaySec/60, which rules out the id/attribute pairs. */
    private fun headwayOf(dir: JsonElement): String? {
        var found: String? = null
        fun walk(n: JsonElement?, depth: Int) {
            if (n == null || found != null || depth > 9) return
            val a = n as? JsonArray ?: return
            if (a.size == 2) {
                val sec = a.at(0).long()
                val label = a.at(1).str()
                if (sec != null && sec in 30..14_400 && label != null && label.length in 2..14) {
                    val lead = label.trim().takeWhile { it.isDigit() }
                    if (lead.isNotEmpty() && lead.toLongOrNull() == sec / 60) { found = label.trim(); return }
                }
            }
            a.forEach { walk(it, depth + 1) }
        }
        walk(dir, 0)
        return found
    }

    private val LABEL = Regex("""^[A-Za-z0-9]{1,4}$""")

    /** Best-effort route short name ("7"). Google appends it to a combined "headsign + label"
     *  string; take the trailing token of the longest direction string that starts with the
     *  headsign's leading word. Null when nothing clean matches (the board still reads fine). */
    private fun routeLabel(dir: JsonElement, headsign: String?): String? {
        val firstWord = headsign?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() } ?: return null
        var best: String? = null
        fun walk(n: JsonElement?, depth: Int) {
            if (n == null || depth > 9) return
            val a = n as? JsonArray ?: return
            for (el in a) {
                (el as? JsonArray)?.let { walk(it, depth + 1) }
                val s = el.str()?.trim() ?: continue
                if (s != headsign && s.startsWith(firstWord) && ' ' in s) {
                    val tail = s.substringAfterLast(' ')
                    if (LABEL.matches(tail) && (best == null || s.length > (best!!.length))) best = s
                }
            }
        }
        walk(dir, 0)
        return best?.substringAfterLast(' ')
    }

    private fun modeFor(groupName: String?, group: JsonElement): TransitMode {
        val hay = StringBuilder()
        groupName?.let { hay.append(it).append(' ') }
        fun walk(n: JsonElement?, depth: Int) {
            if (n == null || depth > 4) return
            when (n) {
                is JsonArray -> n.forEach { walk(it, depth + 1) }
                else -> n.str()?.let { if (it.length < 30) hay.append(it).append(' ') }
            }
        }
        walk(group.at(1), 0)
        val s = hay.toString().lowercase()
        return when {
            "bus" in s -> TransitMode.BUS
            "tram" in s || "light rail" in s || "streetcar" in s || "lightrail" in s -> TransitMode.TRAM
            "subway" in s || "metro" in s || "underground" in s -> TransitMode.SUBWAY
            "train" in s || "rail" in s -> TransitMode.TRAIN
            "ferry" in s || "boat" in s -> TransitMode.FERRY
            else -> TransitMode.GENERIC
        }
    }

    // Keep every upcoming departure the board embeds per line (rendered as a vertical list). The board
    // blob only carries the next several, not the whole day, so 30 is a safety ceiling, not a real limit.
    private const val MAX_TIMES = 30
    private const val MAX_LINES = 24
}
