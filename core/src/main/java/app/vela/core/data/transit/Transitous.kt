package app.vela.core.data.transit

import app.vela.core.model.StopDeparture
import app.vela.core.model.distanceTo
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.TransitLine
import app.vela.core.model.TransitMode
import app.vela.core.model.TransitStep
import app.vela.core.model.TransitStopTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import app.vela.core.model.TransitItinerary
import app.vela.core.model.LatLng
import org.json.JSONObject
import java.util.Locale

/**
 * **Transitous** (transitous.org) - the community-run, keyless public-transit API over the world's
 * open GTFS + GTFS-Realtime feeds (MOTIS server). It is to transit what FOSSGIS OSRM is to road
 * routing: canonical agency data, no account, fair-use community hosting.
 *
 * This client covers Vela's DEPARTURE BOARDS (phase 1 of the Transitous adoption): [stopAt] finds the
 * stop(s) at a coordinate via `map/stops` and [boardFor] reads `stoptimes` - which, unlike Google's anonymous
 * place page, returns EVERY route serving the stop, with realtime flags and the agency's own route
 * colors. Querying a stop's PARENT station id aggregates all its child stops/bays (verified live),
 * so a multi-bay transit center gets one complete merged board for free.
 *
 * Google's blob parse stays as the FALLBACK where Transitous has no coverage. Fair use: one fetch
 * per opened stop plus a 30 s refresh while its sheet stays open (the VM's startBoardRefresh, same
 * cadence as the countdown clock, self-canceling on selection change); the User-Agent identifies
 * the app per the Transitous policy.
 */
object Transitous {
    // The community instance. A self-hosted MOTIS is a drop-in swap if Vela ever outgrows fair use:
    // a bundle's `transitousBaseUrl` replaces this compiled one ([base]).
    const val BASE = "https://api.transitous.org"
    private fun base(): String = app.vela.core.data.OpenServiceDials.transitousBase()
    /** `transitousOff` in the remote settings: no request is made and every call answers as a
     *  failed one (null, or empty where a failure is empty). */
    private fun off(): Boolean = app.vela.core.data.OpenServiceDials.transitousOff()
    // Single-sourced: Transitous is community infrastructure under fair use, so its contact string
    // must not drift from the app's real version the way the Overpass/Nominatim copies had.
    private val UA: String get() = app.vela.core.VelaConfig.VELA_UA
    private val json = Json { ignoreUnknownKeys = true }

    // --- wire DTOs (only the fields Vela reads) --------------------------------------------------

    @Serializable
    data class MapStop(
        val name: String = "",
        val stopId: String = "",
        val parentId: String? = null,
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        // What stops here ("BUS", "SUBWAY", "TRAM", "REGIONAL_RAIL", ...), as the service names them.
        val modes: List<String> = emptyList(),
        // The other stops and stations folded into this icon, each by its parent station's id or
        // its own (never on the wire - filled by stopIcons). Their boards merge into this one.
        val siblingIds: List<String> = emptyList(),
        // The letter of the one stand of a larger stop this is, when a place's name says so ([StopBoardPick.stand],
        // never on the wire): its board is that stand's alone.
        val stand: String? = null,
    )

    @Serializable
    private data class StopTimesResp(val stopTimes: List<StopTime> = emptyList())

    @Serializable
    data class StopTime(
        val place: StPlace = StPlace(),
        val mode: String? = null,
        val realTime: Boolean = false,
        val headsign: String? = null,
        val routeShortName: String? = null,
        val routeLongName: String? = null,
        val routeColor: String? = null,
        val routeTextColor: String? = null,
        val agencyName: String? = null,   // picks a line's color when the feed has none (LineColors)
        val tripId: String? = null,       // keys the /trip stop-sequence fetch
        val cancelled: Boolean = false,   // this stop's call is canceled (MOTIS spells the wire field with two Ls - do not Americanize these four)
        val tripCancelled: Boolean = false, // the whole run is canceled
        val routeId: String? = null,       // two lines can share a short name (Keio and Keio New are both "KO")
        val wheelchairAccessible: String? = null, // "ACCESSIBLE" or "NOT_ACCESSIBLE"
        val tripTo: StPlace? = null,       // the run's last stop, see [headsignOf]
    )

    @Serializable
    data class StPlace(
        val departure: String? = null,
        val scheduledDeparture: String? = null,
        val tz: String? = null,
        val cancelled: Boolean = false,
        // The stop this call is at and its parent station: a reply for one stop also carries the
        // stops the service links to it, which a bus stop's board leaves out ([ownTimes]).
        val stopId: String? = null,
        val parentId: String? = null,
        val name: String? = null,
        val track: String? = null, // platform, where the feed names one
    )

    // --- API --------------------------------------------------------------------------------------

    /** All transit stops inside the bbox. Null on FAILURE (network/decode) vs empty on a clean
     *  "no stops here" - callers area-cache success only, like the traffic-controls layer. */
    fun stopsInBox(http: OkHttpClient, south: Double, west: Double, north: Double, east: Double): List<MapStop>? {
        val body = get(http, "${base()}/api/v1/map/stops?min=$south,$west&max=$north,$east") ?: return null
        return runCatching { json.decodeFromString<List<MapStop>>(body) }.getOrNull()
    }

    /** Which of the three kinds the map lets a rider pick a stop or a line belongs to. */
    enum class Kind { BUS, METRO, TRAIN }

    /** The kind a service mode name is: metro covers subway, tram, light rail, funicular and
     *  cable car; train every kind of rail; everything on a road is a bus. Null for boats and air. */
    fun kindOf(mode: String): Kind? = when {
        mode == "SUBWAY" || mode == "METRO" || mode == "TRAM" || mode == "FUNICULAR" || mode == "CABLE_CAR" || mode == "AERIAL_LIFT" -> Kind.METRO
        mode.contains("RAIL") || mode == "SUBURBAN" || mode == "LONG_DISTANCE" || mode == "TRANSIT" -> Kind.TRAIN
        mode == "BUS" || mode == "COACH" || mode == "ODM" || mode == "FLEX" -> Kind.BUS
        else -> null
    }

    /** One line on a stretch: its short name, its color ("#rrggbb", null when the feed has none)
     *  and whether it is a metro line (subway, tram, light rail) or a train. */
    data class LineRef(val name: String, val color: String?, val metro: Boolean) {
        /** Routes with the same key are one line to [pickPieces]. */
        val key: String = (if (metro) "m|" else "t|") + name + "|" + (color ?: "")
    }

    /** One stretch of track with the colors of the lines that run on it. */
    data class MapLine(
        val points: List<LatLng>,
        val colors: List<String>,
        val kind: Kind,
        /** The metro lines on this stretch as (short name, "#rrggbb"), sorted the way a station
         *  sign lists them (numbers, then letters). Empty for trains. */
        val labels: List<Pair<String, String>> = emptyList(),
        /** The lines on this stretch; [colors] and [labels] are made from them. */
        val refs: List<LineRef> = emptyList(),
        /** The stop pairs the piece runs between, "from>to" by parent station (by stop when a stop
         *  has none). Empty when the reply names none. */
        val pairs: List<String> = emptyList(),
        /** Length in meters of the piece this stretch came from, after its repairs. */
        val pieceM: Double = 0.0,
        /** [REPAIR_NONE], [REPAIR_CUT] or [REPAIR_STRAIGHT]. */
        val repair: Int = REPAIR_NONE,
    )

    @Serializable private data class RoutesReply(
        val routes: List<RouteDto> = emptyList(),
        val polylines: List<PolyDto> = emptyList(),
        val stops: List<RouteStopDto> = emptyList(),
    )
    // pathSource: where the route's drawn path came from. "NONE" is a straight line from stop to stop.
    // segments: each pair of consecutive stops in the box, as indexes into stops and polylines.
    @Serializable private data class RouteDto(
        val mode: String = "",
        val transitRoutes: List<RouteNameDto> = emptyList(),
        val pathSource: String? = null,
        val segments: List<SegmentDto> = emptyList(),
    )
    @Serializable private data class RouteNameDto(val color: String? = null, val shortName: String? = null)
    @Serializable private data class SegmentDto(val from: Int = -1, val to: Int = -1, val polyline: Int = -1)
    @Serializable private data class RouteStopDto(val stopId: String = "", val parentId: String? = null)
    @Serializable private data class PolyDto(val polyline: EncodedDto = EncodedDto(), val routeIndexes: List<Int> = emptyList())
    @Serializable private data class EncodedDto(val points: String = "", val precision: Int = 6)

    /**
     * The rail lines in a box, each stretch with its lines' own colors (discussion #648): the
     * service's `map/routes`, which answers every route's shape in the box. Buses, coaches and
     * boats are dropped here (most of the answer); what is left is metro and train track,
     * repaired and picked per line and stop pair (SPEC 8, Lines on the map) and thinned to
     * [LINE_SIMPLIFY_M]. [zoom] is the service's own filter: under about 9 it sends long-distance
     * rail only, which keeps a wide view's answer small. Null on any failure.
     * The endpoint is marked experimental upstream, so a changed shape reads as "no lines" and
     * the map keeps its plain rail highlight.
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun linesInBox(http: OkHttpClient, south: Double, west: Double, north: Double, east: Double, zoom: Int): List<MapLine>? = if (off()) null else runCatching {
        http.newCall(Request.Builder().url("${base()}/api/experimental/map/routes?min=$south,$west&max=$north,$east&zoom=$zoom").header("User-Agent", UA).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            // Read as a stream: a city's answer is tens of megabytes of text once unpacked.
            linesOf(json.decodeFromStream(RoutesReply.serializer(), body.byteStream()), doubleArrayOf(south, west, north, east))
        }
    }.getOrNull()

    /** Public for the parser test. [box] is the request's (south, west, north, east). */
    fun parseLines(text: String, box: DoubleArray? = null): List<MapLine> =
        runCatching { linesOf(json.decodeFromString(RoutesReply.serializer(), text), box) }.getOrDefault(emptyList())

    /** The piece rules' dials, read once per reply (SPEC 8, Lines on the map). */
    internal data class LineRules(
        val onePiece: Boolean,
        val detour: Boolean,
        val detourX: Double,
        val detourM: Double,
        val cutM: Double,
        val turnBack: Boolean,
        val turnBackDeg: Double,
    ) {
        /** Kept with a cell on the phone: a cell parsed under other rules is fetched again. */
        val signature: String get() = "p${if (onePiece) 1 else 0} d${if (detour) 1 else 0}/$detourX/$detourM c$cutM t${if (turnBack) 1 else 0}/$turnBackDeg"

        companion object {
            fun now(c: app.vela.core.config.Calibration = app.vela.core.data.OpenServiceDials.source()) = with(app.vela.core.data.OpenServiceDials) {
                LineRules(
                    transitLinePieces(c), transitLineDetour(c), transitLineDetourX(c), transitLineDetourM(c),
                    transitLineCutM(c), transitLineTurnBack(c), transitLineTurnBackDeg(c),
                )
            }
        }
    }

    /** The signature of the piece rules in force ([LineRules.signature]). */
    fun lineRulesSignature(): String = LineRules.now().signature

    private fun linesOf(reply: RoutesReply, box: DoubleArray?, rules: LineRules = LineRules.now()): List<MapLine> {
        // The stop pairs each polyline runs between, from the rail routes' segments.
        val pairsOf = HashMap<Int, LinkedHashSet<String>>()
        for (r in reply.routes) {
            if (kindOf(r.mode).let { it != Kind.METRO && it != Kind.TRAIN }) continue
            for (s in r.segments) {
                val a = reply.stops.getOrNull(s.from) ?: continue
                val b = reply.stops.getOrNull(s.to) ?: continue
                pairsOf.getOrPut(s.polyline) { LinkedHashSet() } += stationOf(a) + ">" + stationOf(b)
            }
        }
        val out = ArrayList<MapLine>()
        for ((pi, p) in reply.polylines.withIndex()) {
            val routes = p.routeIndexes.mapNotNull { reply.routes.getOrNull(it) }
            val rail = routes.filter { kindOf(it.mode).let { k -> k == Kind.METRO || k == Kind.TRAIN } }
            if (rail.isEmpty()) continue
            val kind = if (rail.any { kindOf(it.mode) == Kind.METRO }) Kind.METRO else Kind.TRAIN
            val refs = rail.map { r ->
                val t = r.transitRoutes.firstOrNull()
                LineRef(t?.shortName?.trim().orEmpty(), hexColor(t?.color), kindOf(r.mode) == Kind.METRO)
            }.distinct()
            val colors = colorsOf(refs)
            val labels = labelsOf(refs)
            var pts = runCatching { app.vela.core.data.google.PolylineCodec.decode(p.polyline.points, p.polyline.precision) }.getOrNull() ?: continue
            if (pts.size < 2) continue
            // A piece far longer than the way between its two stops runs off to the end of the line
            // and back, or to a stray point: it is cut down to the stretch between its stops, or
            // else drawn straight between them (metro) or left out (trains).
            var repair = REPAIR_NONE
            if (rules.detour) {
                val first = pts.first(); val last = pts.last()
                val straight = distM(first.lat, first.lng, last.lat, last.lng)
                val limit = rules.detourX * straight + rules.detourM
                if (lengthM(pts) > limit) {
                    val cut = if (rules.cutM > 0) cutToEnds(pts, minOf(rules.cutM, straight / 4)) else null
                    when {
                        cut != null && lengthM(cut) <= limit -> { pts = cut; repair = REPAIR_CUT }
                        kind == Kind.METRO -> { pts = listOf(first, last); repair = REPAIR_STRAIGHT }
                        else -> continue
                    }
                }
            }
            // A piece that leaves a stop the wrong way and comes back: the spur goes.
            if (rules.turnBack) pts = withoutTurnBacks(pts, rules.turnBackDeg)
            if (pts.size < 2) continue
            // A repaired piece nowhere near the box was in the reply only for its broken part.
            if (repair != REPAIR_NONE && box != null && !touches(pts, box)) continue
            val pieceM = lengthM(pts)
            val pairs = pairsOf[pi]?.toList().orEmpty()
            // A feed with no shapes gives a straight chord from stop to stop. Between two subway
            // stations that is close enough; between two cities it is a ruler line across the
            // map (a first look at Manhattan was a fan of them), so sparse long ones are left out.
            // A shape can also be dense through the city and one ruler jump out to the suburbs,
            // which the average hides (discussion #648: commuter rail drew straight lines out of
            // Manhattan). Cut it at every gap over CHORD_SPLIT_M and judge each run on its own.
            // The spacing test is for trains, and for a metro stretch the service has no path
            // for. The service answers one polyline per pair of stops, so straight metro track
            // between two stations is two points, the same as a chord. Dropping it leaves a hole:
            // the plain highlight is hidden for the whole kind while colored lines are in view.
            val spacingTest = kind == Kind.TRAIN || rail.all { it.pathSource == PATH_NONE }
            var run = ArrayList<LatLng>()
            fun flush() {
                if (run.size >= 2) {
                    if (!spacingTest || lengthM(run) / (run.size - 1) <= CHORD_MAX_M) {
                        out += MapLine(simplify(run, LINE_SIMPLIFY_M), colors, kind, labels, refs, pairs, pieceM, repair)
                    }
                }
                run = ArrayList()
            }
            for (i in pts.indices) {
                if (i > 0 && distM(pts[i - 1].lat, pts[i - 1].lng, pts[i].lat, pts[i].lng) > CHORD_SPLIT_M) flush()
                run.add(pts[i])
            }
            flush()
        }
        return if (rules.onePiece) pickPieces(out) else out
    }

    private fun stationOf(s: RouteStopDto): String = s.parentId?.takeIf { it.isNotBlank() } ?: s.stopId

    private fun hexColor(raw: String?): String? =
        raw?.trim()?.lowercase()?.takeIf { c -> c.length == 6 && c.all { it in '0'..'9' || it in 'a'..'f' } }?.let { "#$it" }

    private fun colorsOf(refs: List<LineRef>): List<String> = refs.mapNotNull { it.color }.distinct().take(MAX_LINE_COLORS)

    // Line letters for the metro stretches (#648: same-color lines like the M and F could not be
    // told apart; shared colors are one strand, so only a name tells them apart).
    private fun labelsOf(refs: List<LineRef>): List<Pair<String, String>> =
        refs.filter { it.metro && it.name.isNotEmpty() && it.name.length <= MAX_LABEL_CHARS }
            .map { it.name to (it.color ?: "#9AA0A6") }
            .distinctBy { it.first }
            // An express variant ("6X", "FX") is the same line as its base: list the base once.
            .let { all -> val names = all.map { it.first }.toSet(); all.filterNot { it.first.length > 1 && it.first.endsWith("X") && it.first.dropLast(1) in names } }
            .sortedWith(compareBy<Pair<String, String>>({ it.first.toIntOrNull() == null }, { it.first.toIntOrNull() ?: 0 }, { it.first }))
            .take(MAX_LABELS)

    /**
     * One piece per line and stop pair. The reply holds a polyline per pair of consecutive stops
     * for every run pattern of a line, and the patterns' pieces differ by meters, or run off to the
     * end of the line and back; each one drawn is one more strand. For each line and pair the best
     * piece wins: one as sent before a cut one before a straight one, then the shortest. A stretch
     * keeps the lines it is the best piece of, with its colors and labels made again from them,
     * and is left out when it is the best of none. A stretch with no pair or no line stays as it
     * is. Runs per cell and across a view's cells (a cell may hold only a pair's broken piece).
     */
    fun pickPieces(lines: List<MapLine>): List<MapLine> {
        fun better(a: MapLine, b: MapLine) = a.repair < b.repair || (a.repair == b.repair && a.pieceM < b.pieceM)
        // Keyed by (line, pair): the strings keep their hashes, so no long key is built per lookup.
        val best = HashMap<Pair<String, String>, MapLine>()
        for (l in lines) for (r in l.refs) {
            for (p in l.pairs) {
                val g = r.key to p
                val cur = best[g]
                if (cur == null || better(l, cur)) best[g] = l
            }
        }
        val out = ArrayList<MapLine>(lines.size)
        for (l in lines) {
            if (l.pairs.isEmpty() || l.refs.isEmpty()) { out += l; continue }
            val kept = l.refs.filter { r -> l.pairs.any { p -> best[r.key to p]?.let { b -> !better(b, l) } == true } }
            when (kept.size) {
                0 -> Unit
                l.refs.size -> out += l
                else -> out += l.copy(refs = kept, colors = colorsOf(kept), labels = labelsOf(kept))
            }
        }
        return out
    }

    /**
     * The shortest stretch of [pts] from a pass within [nearM] of its first point to a later pass
     * within [nearM] of its last point: a piece that runs on past its stop, or jumps from its stop
     * to the end of the line, still passes both stops on the track between them. A pass is a run of
     * segments within [nearM]; its point is the closest one. Null when there is none.
     */
    internal fun cutToEnds(pts: List<LatLng>, nearM: Double): List<LatLng>? {
        if (pts.size < 3 || nearM <= 0) return null
        val arc = DoubleArray(pts.size)
        for (i in 1 until pts.size) arc[i] = arc[i - 1] + distM(pts[i - 1].lat, pts[i - 1].lng, pts[i].lat, pts[i].lng)
        class Pass(val seg: Int, val t: Double, val at: Double)
        fun passes(target: LatLng): List<Pass> {
            val found = ArrayList<Pass>()
            var best: Pass? = null; var bestD = Double.MAX_VALUE
            for (i in 0 until pts.size - 1) {
                val (t, d) = onSegment(target, pts[i], pts[i + 1])
                if (d <= nearM) {
                    if (d < bestD) { bestD = d; best = Pass(i, t, arc[i] + t * (arc[i + 1] - arc[i])) }
                } else if (best != null) {
                    found += best; best = null; bestD = Double.MAX_VALUE
                }
            }
            if (best != null) found += best
            return found
        }
        val starts = passes(pts.first())
        val ends = passes(pts.last())
        var from: Pass? = null; var to: Pass? = null; var span = Double.MAX_VALUE
        var k = -1
        for (e in ends) {
            // The latest start before this end makes the shortest stretch to it.
            while (k + 1 < starts.size && starts[k + 1].at < e.at) k++
            if (k < 0) continue
            if (e.at - starts[k].at < span) { span = e.at - starts[k].at; from = starts[k]; to = e }
        }
        if (from == null || to == null) return null
        fun at(p: Pass) = pts[p.seg].let { a -> val b = pts[p.seg + 1]; LatLng(a.lat + (b.lat - a.lat) * p.t, a.lng + (b.lng - a.lng) * p.t) }
        val cut = ArrayList<LatLng>()
        cut += at(from)
        for (i in from.seg + 1..to.seg) if (cut.last() != pts[i]) cut += pts[i]
        at(to).let { if (cut.last() != it) cut += it }
        return cut.takeIf { it.size >= 2 }
    }

    /** Drops every point where the line turns back by more than [maxTurnDeg], and repeats point
     *  by point, so a spur that runs out and back along the same track goes whole. */
    internal fun withoutTurnBacks(pts: List<LatLng>, maxTurnDeg: Double): List<LatLng> {
        val out = ArrayList<LatLng>(pts.size)
        for (p in pts) {
            if (out.isNotEmpty() && out.last() == p) continue
            out += p
            while (out.size >= 3 && turnDeg(out[out.size - 3], out[out.size - 2], out[out.size - 1]) > maxTurnDeg) {
                out.removeAt(out.size - 2)
                if (out.size >= 2 && out[out.size - 1] == out[out.size - 2]) out.removeAt(out.size - 1)
            }
        }
        return out
    }

    /** How far the line a, b, c turns at b, in degrees: 0 straight on, 180 straight back. */
    private fun turnDeg(a: LatLng, b: LatLng, c: LatLng): Double {
        val k = Math.cos(Math.toRadians(b.lat))
        val ix = (b.lng - a.lng) * k; val iy = b.lat - a.lat
        val ox = (c.lng - b.lng) * k; val oy = c.lat - b.lat
        val n = Math.hypot(ix, iy) * Math.hypot(ox, oy)
        if (n == 0.0) return 0.0
        return Math.toDegrees(Math.acos(((ix * ox + iy * oy) / n).coerceIn(-1.0, 1.0)))
    }

    /** Where on the segment a-b the point nearest [p] is (0 to 1), and how far it is in meters. */
    private fun onSegment(p: LatLng, a: LatLng, b: LatLng): Pair<Double, Double> {
        val k = Math.cos(Math.toRadians(p.lat)) * 111_320.0
        val ax = (a.lng - p.lng) * k; val ay = (a.lat - p.lat) * 111_320.0
        val bx = (b.lng - p.lng) * k; val by = (b.lat - p.lat) * 111_320.0
        val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
        val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
        return t to Math.hypot(ax + t * dx, ay + t * dy)
    }

    private fun lengthM(pts: List<LatLng>): Double {
        var len = 0.0
        for (i in 1 until pts.size) len += distM(pts[i - 1].lat, pts[i - 1].lng, pts[i].lat, pts[i].lng)
        return len
    }

    /** Whether the bounds of [pts] meet the (south, west, north, east) [box]. */
    private fun touches(pts: List<LatLng>, box: DoubleArray): Boolean {
        val s = pts.minOf { it.lat }; val n = pts.maxOf { it.lat }
        val w = pts.minOf { it.lng }; val e = pts.maxOf { it.lng }
        return s <= box[2] && n >= box[0] && w <= box[3] && e >= box[1]
    }

    const val MAX_LINE_COLORS = 4
    /** Line letters shown per stretch, and the longest short name that counts as a letter. */
    const val MAX_LABELS = 6
    private const val MAX_LABEL_CHARS = 3
    private const val LINE_SIMPLIFY_M = 4.0
    /** Average spacing of a shape's points above which it is a chord, not a drawn track. Applied
     *  to trains, and to a metro stretch whose routes all report [PATH_NONE]. */
    private const val CHORD_MAX_M = 700.0
    /** The service's `pathSource` for a route with no path: straight lines from stop to stop. */
    private const val PATH_NONE = "NONE"
    /** A single gap this long between two points of a shape is a chord: the shape is cut there.
     *  Above a long bridge's one straight hop (2 to 2.5 km over the East River: at 2 km the subway
     *  lines stopped at the water, #648), far below a ruler line between towns (15 km and more). */
    private const val CHORD_SPLIT_M = 4000.0

    /** A piece as the service sent it (turn-backs aside). */
    const val REPAIR_NONE = 0
    /** A piece cut down to the stretch between its two stops ([cutToEnds]). */
    const val REPAIR_CUT = 1
    /** A metro piece drawn as a straight line between its two stops. */
    const val REPAIR_STRAIGHT = 2
    /** A piece longer than DETOUR_X times the straight line between its ends plus DETOUR_M is
     *  repaired (dials `transitLineDetourX`, `transitLineDetourM`). */
    const val DETOUR_X = 2.0
    const val DETOUR_M = 500.0
    /** How near a cut piece must pass its stops (dial `transitLineCutM`); a quarter of the stops'
     *  distance at most, so the two passes stay apart. */
    const val CUT_M = 50.0
    /** A point where a piece turns back by more than this is dropped (dial `transitLineTurnBackDeg`). */
    const val TURN_BACK_DEG = 160.0

    /** Douglas-Peucker: drops points that sit within [tolM] of the line through their neighbors. */
    internal fun simplify(pts: List<LatLng>, tolM: Double): List<LatLng> {
        if (pts.size <= 2) return pts
        val keep = BooleanArray(pts.size); keep[0] = true; keep[pts.lastIndex] = true
        val stack = ArrayDeque<Pair<Int, Int>>(); stack.addLast(0 to pts.lastIndex)
        val k = Math.cos(Math.toRadians(pts[0].lat))
        fun off(p: LatLng, a: LatLng, b: LatLng): Double {
            val ax = (a.lng - p.lng) * k * 111_320.0; val ay = (a.lat - p.lat) * 111_320.0
            val bx = (b.lng - p.lng) * k * 111_320.0; val by = (b.lat - p.lat) * 111_320.0
            val dx = bx - ax; val dy = by - ay; val l2 = dx * dx + dy * dy
            val t = if (l2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0)
            return Math.hypot(ax + t * dx, ay + t * dy)
        }
        while (stack.isNotEmpty()) {
            val (i, j) = stack.removeLast()
            var worst = -1; var worstD = tolM
            for (m in i + 1 until j) { val d = off(pts[m], pts[i], pts[j]); if (d > worstD) { worstD = d; worst = m } }
            if (worst >= 0) { keep[worst] = true; stack.addLast(i to worst); stack.addLast(worst to j) }
        }
        return pts.filterIndexed { idx, _ -> keep[idx] }
    }

    // --- bike share ----------------------------------------------------------------------------

    /** A docked bike-share station as the service last reported it (GBFS through MOTIS).
     *  [key] is `<providerId>/<station id>`, unique across systems. [docks] is the number of free
     *  docks, null when the feed gives none. A station that is not [renting] has no bike to take,
     *  whatever [bikes] says; one that is not [returning] takes none back. */
    data class BikeStation(
        val key: String,
        val name: String,
        val lat: Double,
        val lon: Double,
        val address: String?,
        val bikes: Int,
        val docks: Int?,
        val renting: Boolean,
        val returning: Boolean,
    )

    // `stations` has no default: a reply without it (an error, a changed shape) fails to decode
    // and reads as a failure, never as "no stations here".
    @Serializable private data class RentalsReply(val stations: List<RentalStationDto>)
    @Serializable private data class RentalStationDto(
        val id: String = "",
        val providerId: String = "",
        val providerGroupId: String = "",
        val name: String = "",
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        val address: String? = null,
        val isRenting: Boolean = true,
        val isReturning: Boolean = true,
        val numVehiclesAvailable: Int = 0,
        val formFactors: List<String> = emptyList(),
        val vehicleDocksAvailable: Map<String, Int> = emptyMap(),
        val numDocksAvailable: Int? = null,
    )
    @Serializable private data class ProvidersReply(val providers: List<RentalProviderDto>)
    @Serializable private data class RentalProviderDto(val id: String = "", val vehicleTypes: List<VehicleTypeDto> = emptyList())
    @Serializable private data class VehicleTypeDto(val formFactor: String = "", val returnConstraint: String = "")

    /** The form factors a station must offer to count as bike share. */
    private val BIKE_FORM_FACTORS = setOf("BICYCLE", "CARGO_BICYCLE")
    /** More bikes than any station holds: a whole service area published as one point. */
    private const val MAX_BIKES_AT_STATION = 300
    /** An operator whose stations sit closer than this to one another, most of them, publishes
     *  parking spots for free-floating bikes, not stations (SPEC 8, Bike-share stations). */
    const val SPOT_SPACING_M = 80.0
    /** Fewer of an operator's stations in a reply than this cannot tell spots from stations. */
    const val SPACING_MIN_STATIONS = 10

    /** Provider ids or group names never drawn as stations, from the remote settings
     *  (`bikeShareSkip`, SPEC 11). Empty unless a free-floating operator gets past the rules. */
    @Volatile var bikeShareSkip: Set<String> = emptySet()

    /** What this session has learned about each operator, by provider id: true when its feed says
     *  its bikes may be left anywhere (every bike type's return rule is `NONE`). */
    private val leftAnywhere = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** Operators judged by their spacing, by provider id: true for parking spots. Kept for the
     *  session, so a view too small to judge in keeps the verdict of a wider one. */
    private val spotsBySpacing = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** The provider group each operator seen in a station reply belongs to. */
    private val groupOf = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Groups whose stations have been asked for this session ([bikeShareGroupsInBox]). */
    private val groupsSeen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Forget what was learned about operators (tests). */
    fun clearBikeShareOperators() { leftAnywhere.clear(); spotsBySpacing.clear(); groupOf.clear(); groupsSeen.clear() }

    /** Whether a provider group publishes parking spots, from what this session has learned about
     *  its operators ([bikeStationsOf]). A group never seen in a station reply is not. */
    internal fun isSpotsGroup(group: String): Boolean = groupOf.any { (provider, g) ->
        g == group && (leftAnywhere[provider] == true || spotsBySpacing[provider] == true)
    }

    /**
     * The bike-share stations in a box: the service's `rentals`, stations only. Car-share and
     * scooter stations come in the same reply and are dropped here, and so are free-floating
     * operators' parking spots ([bikeStationsOf]). An operator not seen before this session is
     * looked up once for its return rule. Null on any failure, an empty list where the service
     * has no station.
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun bikeStationsInBox(
        http: OkHttpClient, south: Double, west: Double, north: Double, east: Double,
        /** Only these provider groups' stations, when given: central Paris with `Paris` alone is
         *  176 stations in 9.2 KB, against 4,251 in 241 KB with every operator's (2026-11-04). */
        groups: Collection<String>? = null,
    ): List<BikeStation>? = if (off()) null else runCatching {
        val box = "min=${coord(south)},${coord(west)}&max=${coord(north)},${coord(east)}"
        val only = groups?.takeIf { it.isNotEmpty() }
            ?.joinToString(",", prefix = "&providerGroups=") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            .orEmpty()
        val url = withLanguage("${base()}/api/v1/rentals?$box$only&withProviders=false&withVehicles=false&withZones=false")
        val reply = http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            json.decodeFromStream(RentalsReply.serializer(), body.byteStream())
        }
        val unknown = reply.stations.filter { s -> s.formFactors.any { it in BIKE_FORM_FACTORS } }
            .map { it.providerId }.filter { it.isNotBlank() && !leftAnywhere.containsKey(it) }.distinct()
        if (unknown.isNotEmpty()) learnReturnRules(http, box, unknown)
        bikeStationsOf(reply)
    }.getOrNull()

    /** One small `rentals` lookup for [providers]' vehicle types, no stations: an operator whose
     *  every bike type returns `NONE` lets its bikes be left anywhere. A failure learns nothing and
     *  the next reply asks again. Car-share operators are never asked: in Oslo their model lists
     *  made the providers part of a reply 900 KB. */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private fun learnReturnRules(http: OkHttpClient, box: String, providers: List<String>) = runCatching {
        val ids = providers.joinToString(",") { URLEncoder.encode(it, "UTF-8") }
        val url = "${base()}/api/v1/rentals?$box&providers=$ids&withStations=false&withProviders=true&withVehicles=false&withZones=false"
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { resp ->
            if (!resp.isSuccessful) return@runCatching
            val body = resp.body ?: return@runCatching
            for (p in json.decodeFromStream(ProvidersReply.serializer(), body.byteStream()).providers) {
                val bikes = p.vehicleTypes.filter { it.formFactor in BIKE_FORM_FACTORS }
                if (p.id.isNotBlank()) leftAnywhere[p.id] = bikes.isNotEmpty() && bikes.all { it.returnConstraint == "NONE" }
            }
        }
    }

    /** Public for the parser test. Null when the reply does not parse. Uses what this session has
     *  learned about the operators and asks nothing. */
    fun parseBikeStations(text: String): List<BikeStation>? =
        runCatching { bikeStationsOf(json.decodeFromString(RentalsReply.serializer(), text)) }.getOrNull()

    /** For the parser test: what a providers lookup would have taught. */
    internal fun learnLeftAnywhere(providerId: String, anywhere: Boolean) { leftAnywhere[providerId] = anywhere }

    /**
     * The docked or station-based bike stations in [reply]. An operator's "stations" are left out
     * when they are parking spots for free-floating bikes: its feed says the bikes may be left
     * anywhere, or more than half of them have another of its stations within [SPOT_SPACING_M]
     * (judged from [SPACING_MIN_STATIONS] stations and kept for the session). In the centers of
     * ten cities on 2026-12-02 the free-floating operators had 64 to 98% of their spots that close
     * and the station systems 0 to 40%. A point with more than [MAX_BIKES_AT_STATION] bikes is a
     * whole service area.
     */
    private fun bikeStationsOf(reply: RentalsReply): List<BikeStation> {
        val bikes = reply.stations.filter { s ->
            s.id.isNotBlank() && (s.lat != 0.0 || s.lon != 0.0) && s.formFactors.any { it in BIKE_FORM_FACTORS }
        }
        val skip = bikeShareSkip.map { it.lowercase(Locale.ROOT) }.toSet()
        for (s in bikes) if (s.providerId.isNotBlank() && s.providerGroupId.isNotBlank()) groupOf[s.providerId] = s.providerGroupId
        for ((provider, own) in bikes.groupBy { it.providerId }) {
            if (own.size >= SPACING_MIN_STATIONS) spotsBySpacing[provider] = mostlyWithin(own, SPOT_SPACING_M)
        }
        return bikes
            .filter { s ->
                leftAnywhere[s.providerId] != true && spotsBySpacing[s.providerId] != true &&
                    s.numVehiclesAvailable <= MAX_BIKES_AT_STATION &&
                    s.providerId.lowercase(Locale.ROOT) !in skip && s.providerGroupId.trim().lowercase(Locale.ROOT) !in skip
            }
            .map { s ->
                BikeStation(
                    key = "${s.providerId}/${s.id}",
                    name = s.name.trim(),
                    lat = s.lat,
                    lon = s.lon,
                    address = s.address?.trim()?.takeIf { it.isNotEmpty() },
                    bikes = s.numVehiclesAvailable.coerceAtLeast(0),
                    // A feed that gives one free-dock count for several vehicle types has it repeated
                    // under each type: the largest value is the station's count, the sum would be
                    // several times too many.
                    docks = (s.numDocksAvailable ?: s.vehicleDocksAvailable.values.maxOrNull())?.coerceAtLeast(0),
                    renting = s.isRenting,
                    returning = s.isReturning,
                )
            }
            .distinctBy { it.key }
    }

    /** Whether more than half of [stations] have another of them within [meters]. A grid of
     *  [meters] cells, so a reply of thousands of spots costs one pass. */
    private fun mostlyWithin(stations: List<RentalStationDto>, meters: Double): Boolean {
        val mPerLng = 111_320.0 * kotlin.math.cos(Math.toRadians(stations[0].lat))
        val xs = DoubleArray(stations.size) { stations[it].lon * mPerLng }
        val ys = DoubleArray(stations.size) { stations[it].lat * 111_320.0 }
        fun cell(v: Double) = kotlin.math.floor(v / meters).toLong()
        val grid = HashMap<Long, MutableList<Int>>()
        fun key(cx: Long, cy: Long) = (cx shl 32) xor (cy and 0xffffffffL)
        for (i in stations.indices) grid.getOrPut(key(cell(xs[i]), cell(ys[i]))) { ArrayList() } += i
        val r2 = meters * meters
        var near = 0
        for (i in stations.indices) {
            val cx = cell(xs[i])
            val cy = cell(ys[i])
            var found = false
            for (dx in -1L..1L) {
                for (dy in -1L..1L) {
                    for (j in grid[key(cx + dx, cy + dy)] ?: continue) {
                        if (j == i) continue
                        val ex = xs[i] - xs[j]
                        val ey = ys[i] - ys[j]
                        if (ex * ex + ey * ey <= r2) { found = true; break }
                    }
                    if (found) break
                }
                if (found) break
            }
            if (found) near++
        }
        return near * 2 > stations.size
    }

    /** A coordinate for a query string: plain decimals, never `1.0E-5` near the zero meridian. */
    private fun coord(v: Double): String = String.format(Locale.ROOT, "%.6f", v)

    /**
     * The station a bike-share leg's end stands for, among [stations] from `rentals`. The plan's
     * end has a name and a position and no station id: the same provider's station of the same
     * name, else that provider's nearest within [STATION_MATCH_M]. Null when there is none.
     */
    fun stationFor(stations: List<BikeStation>, providerId: String, name: String, at: LatLng?): BikeStation? {
        val own = stations.filter { it.key.startsWith("$providerId/") }
        val wanted = name.trim()
        own.firstOrNull { it.name.equals(wanted, ignoreCase = true) }?.let { return it }
        if (at == null) return null
        return own.map { it to distM(at.lat, at.lng, it.lat, it.lon) }
            .filter { it.second <= STATION_MATCH_M }
            .minByOrNull { it.second }?.first
    }

    /** A plan's station and a `rentals` station this close, of the same provider, are one. */
    private const val STATION_MATCH_M = 30.0

    /** Transit stops within roughly [radiusM] of the point, nearest first. Empty on any failure. */
    fun stopsNear(http: OkHttpClient, lat: Double, lng: Double, radiusM: Double = 200.0): List<MapStop> {
        val dLat = radiusM / 111_320.0
        val dLng = radiusM / (111_320.0 * Math.cos(Math.toRadians(lat)))
        return StopBoardPick.stopsNear("$lat,$lng,$radiusM") {
            stopsInBox(http, lat - dLat, lng - dLng, lat + dLat, lng + dLng).orEmpty()
                .sortedBy { distM(lat, lng, it.lat, it.lon) }
        }
    }

    /** The board for a KNOWN stop or station: a tapped map icon, or the icon [stopAt] picked. It
     *  asks for every id the icon stands for ([boardIds]) in parallel. A station's board is all the
     *  service answers for them, the stops it links to them included. A stop with no metro or train
     *  mode shows its own departures only ([ownTimes]). Where only rail stops, only rail is asked for, and a
     *  lettered stand ([MapStop.stand]) is asked alone: the service answers for every stop of a name. */
    fun boardFor(http: OkHttpClient, stop: MapStop, timeEpochSec: Long? = null): StopDepartures? {
        val ids = boardIds(stop)
        val rail = stop.modes.isNotEmpty() && stop.modes.all { kindOf(it) == Kind.METRO || kindOf(it) == Kind.TRAIN }
        val only = StopBoardPick.query(rail, exact = stop.stand != null)
        fun own(all: List<StopTime>) = if (isStation(stop)) all else ownTimes(all, ids)
        // Nothing under the narrower question: the wide one, as before, so a service that drops it costs no board.
        val times = own(timesFor(http, ids, timeEpochSec, only)).ifEmpty { if (only.isEmpty()) emptyList() else own(timesFor(http, ids, timeEpochSec)) }.ifEmpty { return null }
        return buildBoard(times, stationName = stop.name)?.let { StopBoardPick.lettered(it, stop.stand) }
    }

    /**
     * [times] with each run that two feeds list kept once (dial `departureTwins`, on by default). A
     * station whose icon holds several feeds' stops gets each train from each feed that carries it:
     * Prague's main station listed "S9 (Os 9129)" and "S9", both 12:01 to Říčany, Vienna's "EC 203"
     * and "IC 203 Danubius". Two calls are one run when they come from different feeds ([feedOf] of
     * the stop or trip id), leave in the same scheduled minute, and their lines match ([sameLine]:
     * one line's words inside the other's, or one train number of three digits or more) and, unless
     * they share such a train number, their destinations share a word ([sameDestination]). The copy
     * with a live time is kept, then the shorter line name.
     */
    internal fun withoutTwins(times: List<StopTime>): List<StopTime> {
        if (times.size < 2) return times
        val minute = times.map { t -> (t.place.scheduledDeparture ?: t.place.departure)?.let { parseIso(it) }?.div(60) }
        val feed = times.map { t -> (t.place.stopId ?: t.tripId)?.let { feedOf(it) } }
        val drop = BooleanArray(times.size)
        val byMinute = times.indices.filter { minute[it] != null }.groupBy { minute[it]!! }
        for (same in byMinute.values) {
            if (same.size < 2) continue
            for (a in same.indices) for (b in a + 1 until same.size) {
                val i = same[a]; val j = same[b]
                if (drop[i] || drop[j]) continue
                if (feed[i] == null || feed[j] == null || feed[i] == feed[j]) continue
                val ti = times[i]; val tj = times[j]
                val number = trainNumbers(ti.routeShortName).any { it in trainNumbers(tj.routeShortName) }
                if (!sameLine(ti.routeShortName, tj.routeShortName)) continue
                if (!number && !sameDestination(ti.headsign, tj.headsign)) continue
                drop[if (keepFirst(ti, tj)) j else i] = true
            }
        }
        return times.filterIndexed { k, _ -> !drop[k] }
    }

    /** Which of two copies of one run a board keeps: the live one, then the shorter line name. */
    private fun keepFirst(a: StopTime, b: StopTime): Boolean = when {
        a.realTime != b.realTime -> a.realTime
        else -> (a.routeShortName?.length ?: 99) <= (b.routeShortName?.length ?: 99)
    }

    /** Two feeds' names for one line: the same words, one's words in a row inside the other's ("S9"
     *  in "S9 (Os 9129)", "EC 143" in "Ex1 (EC 143)"), or one train number ("EC 203", "IC 203
     *  Danubius"). Two missing names match. */
    internal fun sameLine(a: String?, b: String?): Boolean {
        val wa = lineWords(a); val wb = lineWords(b)
        if (wa.isEmpty() || wb.isEmpty()) return wa.isEmpty() && wb.isEmpty()
        if (wa == wb) return true
        val (short, long) = if (wa.size <= wb.size) wa to wb else wb to wa
        if ((0..long.size - short.size).any { long.subList(it, it + short.size) == short }) return true
        return trainNumbers(a).any { it in trainNumbers(b) }
    }

    /** Two feeds' destinations for one run share a word of three letters or more that is not a
     *  generic one ("Brno hlavní nádraží" and "Brno hl.n."), or one has none. */
    internal fun sameDestination(a: String?, b: String?): Boolean {
        val wa = looseWords(a.orEmpty()).filter { it.length >= 3 && telling(it) }
        val wb = looseWords(b.orEmpty()).filter { it.length >= 3 && telling(it) }
        return wa.isEmpty() || wb.isEmpty() || wa.any { it in wb }
    }

    private fun lineWords(name: String?): List<String> = name.orEmpty().lowercase().split(WORD_SPLIT).filter { it.isNotEmpty() }

    /** The numbers of three digits or more in a line's name: a train's number. */
    private fun trainNumbers(name: String?): Set<String> =
        lineWords(name).filter { w -> w.length >= 3 && w.all { it in '0'..'9' } }.toSet()

    /** The ids a stop's board asks for: its parent station's id or its own, then its siblings', at
     *  most [BOARD_MAX_IDS]. */
    fun boardIds(stop: MapStop): List<String> =
        (listOf(stop.parentId?.takeIf { stop.stand == null } ?: stop.stopId) + stop.siblingIds).distinct().take(BOARD_MAX_IDS)

    /** The calls in [times] at the stops [ids] name, by stop or by parent station. The service links
     *  stops it takes for one place, and a reply for one carries the others' departures: London's
     *  bus stops "Highbury & Islington Station" answer with the Victoria line. A call with no stop id
     *  is kept. */
    internal fun ownTimes(times: List<StopTime>, ids: Collection<String>): List<StopTime> {
        val own = ids.toSet()
        return times.filter { t -> t.place.stopId == null || t.place.stopId in own || t.place.parentId?.let { it in own } == true }
    }

    private val pool = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r, "transitous").apply { isDaemon = true } }

    /** Departures for every id, fetched in parallel, in id order. */
    private fun timesFor(http: OkHttpClient, ids: List<String>, timeEpochSec: Long? = null, only: String = ""): List<StopTime> =
        if (ids.size <= 1) ids.flatMap { stopTimes(http, it, timeEpochSec = timeEpochSec, only = only) }
        else ids.map { id -> pool.submit<List<StopTime>> { stopTimes(http, id, timeEpochSec = timeEpochSec, only = only) } }
            .flatMap { runCatching { it.get() }.getOrDefault(emptyList()) }

    /** The next [n] departures at [stopId] (a parent-station id aggregates all its child stops),
     *  from now or from [timeEpochSec]. */
    fun stopTimes(http: OkHttpClient, stopId: String, n: Int = 50, timeEpochSec: Long? = null, only: String = ""): List<StopTime> {
        val url = "${base()}/api/v1/stoptimes?stopId=${URLEncoder.encode(stopId, "UTF-8")}&n=$n" +
            (timeEpochSec?.let { "&time=" + java.time.Instant.ofEpochSecond(it) } ?: "") + only
        val body = get(http, url) ?: return emptyList()
        return runCatching { json.decodeFromString<StopTimesResp>(body).stopTimes }.getOrDefault(emptyList())
    }

    /**
     * The stop or station a place at ([lat], [lng]) stands for, as the map draws it: the stops
     * within ~200 m grouped by [stopIcons], and the group of the nearest station stop when
     * [station] (a basemap station, a listing that is not a bus stop), else of the nearest other
     * stop. With none of that kind, the nearest stop's group. Its board is [boardFor], and the open
     * sheet's refresh asks the same icon again. Null when Transitous has no stop here or failed.
     * A place whose [name] says which stand it is ("Euston Station (Stop E)") is that stand alone.
     */
    fun stopAt(http: OkHttpClient, lat: Double, lng: Double, station: Boolean, name: String? = null): MapStop? {
        val stops = stopsNear(http, lat, lng)
        return (if (station) null else standAt(stops, lat, lng, name)) ?: pickStop(stops, lat, lng, station)
    }

    internal fun standAt(stops: List<MapStop>, lat: Double, lng: Double, name: String?): MapStop? {
        val road = stops.filter { !isStation(it) }
        val stand = StopBoardPick.stand(road, lat, lng, name) ?: return null
        return road.first { it.stopId == stand.ids.first() }.copy(siblingIds = stand.ids.drop(1), stand = stand.code)
    }

    /** Pure half of [stopAt]. */
    internal fun pickStop(stops: List<MapStop>, lat: Double, lng: Double, station: Boolean): MapStop? {
        val groups = grouped(stops)
        val near = groups.flatMap { it.first }.sortedBy { distM(lat, lng, it.lat, it.lon) }
        val target = near.firstOrNull { isStation(it) == station } ?: near.firstOrNull() ?: return null
        val (group, complex) = groups.first { g -> g.first.any { it === target } }
        return iconOf(group, complex)
    }

    /** A metro, subway or train stop: the kind of station a same-name bus stop stays apart from. */
    internal fun railStation(stop: MapStop): Boolean = stop.modes.any { it == "SUBWAY" || it == "METRO" || kindOf(it) == Kind.TRAIN }

    /** Whether a metro or a train calls at [stop]. */
    fun isStation(stop: MapStop): Boolean = stop.modes.any { kindOf(it).let { k -> k == Kind.METRO || k == Kind.TRAIN } }

    /**
     * One map icon per stop or station, from the stops of a `map/stops` reply (SPEC 8, Stops and
     * boards). Two stops are in one group when any of these holds, and groups chain:
     * - they are children of one parent station;
     * - they are within [COLOCATED_M], whatever their names: one corner in several feeds;
     * - their [stopKey] is the same, both or neither are metro or rail stops, and they are within
     *   [radiusM]: the two curbs of a directional pair, which US feeds name alike with no direction
     *   field, or a tram stop and the bus stop beside it;
     * - both are stations ([isStation]) with the same [stationKey] within [STATION_MERGE_M]: one
     *   station in several feeds that share no ids (London's national rail and Underground);
     * - both are stations of different feeds within [CODE_MERGE_M] that carry one station code
     *   ([stationCodes]: a UIC number, a DHID). Codes are read before any name test;
     * - [nameMatch] (dial `stationNameMatch`): both are stations of different feeds within
     *   [STATION_MERGE_M] whose names nest ([namesNest]), and no feed has a station stop in both
     *   groups. Pairs are taken nearest first, so each group takes its nearest such station in each
     *   other feed and a loose match never puts two stations of one feed in one icon. A name that
     *   joins two places ([cornerName]: "Flinders Street Station/Swanston St #13", a tram stop at the
     *   station's corner) takes no such link;
     * - [nameMatch]: a group of intercity stops only ([intercityOnly]) whose names share no word
     *   with any station of another feed within [ACROSS_FEEDS_M] (Amtrak's "Boston", VIA's
     *   "Toronto", SNCF's "Munich") joins the station of another feed nearest to it there, unless
     *   that one has a corner name or is such a group itself.
     * A bus stop never takes the station links, so a bus stop named for a station keeps its own
     * icon. A stop with no modes has nothing calling at it (an entrance or a generic node, should
     * the service list one): it is left out and links nothing, unless no stop in the list has modes.
     *
     * With [osm] (dial `osmStations` and a station table loaded, [OsmStations.around]), each station
     * stop first joins its OSM station ([OsmStations.assign]): the stops of one OSM station complex
     * are one icon, and no link above puts two complexes in one icon but one feed's own: a parent
     * station, or the equal station key within one feed (the MTA lists Times Sq-42 St's line groups
     * as four parents of one name, Berlin's feed U Stadtmitte's two lines under one parent, and OSM
     * maps each as several stations). A stop no station takes links by the rules above. The
     * icon takes the name and point of the complex most of its stops joined. A tram stop
     * ([OsmStations.tramStop]) that joined no station complex, a tram stop row's or none, and a
     * group that holds a station complex are linked only by a parent or by standing within
     * [COLOCATED_M]: Berlin's tram stop at Alexanderplatz keeps its own icon, and the trams VBB
     * lists under Berlin Hauptbahnhof's parent stay in the station's.
     */
    fun stopIcons(
        stops: List<MapStop>,
        radiusM: Double = PAIR_MERGE_M,
        nameMatch: Boolean = app.vela.core.data.OpenServiceDials.stationNameMatch(),
        osm: OsmStations.View? = OsmStations.around(stops),
    ): List<MapStop> = grouped(stops, radiusM, nameMatch, osm).map { (g, complex) -> iconOf(g, complex) }

    /** The groups behind [stopIcons], each in input order. */
    internal fun groupStops(
        stops: List<MapStop>,
        radiusM: Double = PAIR_MERGE_M,
        nameMatch: Boolean = app.vela.core.data.OpenServiceDials.stationNameMatch(),
        osm: OsmStations.View? = OsmStations.around(stops),
    ): List<List<MapStop>> = grouped(stops, radiusM, nameMatch, osm).map { it.first }

    /** The groups behind [stopIcons] with the OSM station complex each stands for, if any. */
    internal fun grouped(
        stops: List<MapStop>,
        radiusM: Double = PAIR_MERGE_M,
        nameMatch: Boolean = app.vela.core.data.OpenServiceDials.stationNameMatch(),
        osm: OsmStations.View? = OsmStations.around(stops),
    ): List<Pair<List<MapStop>, OsmStations.Complex?>> {
        val use = if (stops.any { it.modes.isNotEmpty() }) stops.filter { it.modes.isNotEmpty() } else stops
        val n = use.size
        if (n == 0) return emptyList()
        val assigned = osm?.let { OsmStations.assign(use, it) }
        val up = IntArray(n) { it }
        // The OSM complexes each group holds, by its root. Only one feed's own links join two:
        // children of one parent, and two stations under one key.
        val complexOf = Array<Set<String>>(n) { i -> assigned?.keys?.get(i)?.let { setOf(it) } ?: emptySet() }
        // Which groups hold a tram stop kept apart from stations, and which a station complex.
        val tramIn = BooleanArray(n) { i ->
            assigned != null && OsmStations.tramStop(use[i]) && assigned.keys[i].let { k -> k == null || assigned.complexes[k]?.tram == true }
        }
        val stationIn = BooleanArray(n) { i -> assigned?.keys?.get(i)?.let { k -> assigned.complexes[k]?.tram == false } ?: false }
        fun find(i: Int): Int {
            var r = i
            while (up[r] != r) r = up[r]
            var j = i
            while (up[j] != r) { val next = up[j]; up[j] = r; j = next }
            return r
        }
        fun join(a: Int, b: Int, crossing: Boolean = false, parent: Boolean = false, sameSpot: Boolean = false): Boolean {
            val ra = find(a); val rb = find(b)
            if (ra == rb) return true
            if (!parent && !sameSpot && ((tramIn[ra] && stationIn[rb]) || (stationIn[ra] && tramIn[rb]))) return false
            val ka = complexOf[ra]; val kb = complexOf[rb]
            if (!crossing && !parent && ka.isNotEmpty() && kb.isNotEmpty() && ka.none { it in kb }) return false
            val lo = minOf(ra, rb)
            up[maxOf(ra, rb)] = lo
            complexOf[lo] = if (kb.isEmpty()) ka else if (ka.isEmpty()) kb else ka + kb
            tramIn[lo] = tramIn[ra] || tramIn[rb]
            stationIn[lo] = stationIn[ra] || stationIn[rb]
            return true
        }
        if (assigned != null) {
            val firstOf = HashMap<String, Int>()
            for (i in 0 until n) {
                val k = assigned.keys[i] ?: continue
                val first = firstOf.getOrPut(k) { i }
                if (first != i) join(first, i)
            }
        }
        // Meters on a plane through the first stop: a reply spans a few kilometers.
        val mPerLng = 111_320.0 * Math.cos(Math.toRadians(use[0].lat))
        val xs = DoubleArray(n) { use[it].lon * mPerLng }
        val ys = DoubleArray(n) { use[it].lat * 111_320.0 }
        val feeds = Array(n) { feedOf(use[it].stopId) }
        fun d2(i: Int, j: Int): Double { val dx = xs[i] - xs[j]; val dy = ys[i] - ys[j]; return dx * dx + dy * dy }
        fun acrossFeeds(i: Int, j: Int) = feeds[i] != null && feeds[j] != null && feeds[i] != feeds[j]
        fun joinWithin(members: List<Int>, meters: Double, across: Boolean = false, oneFeedCrosses: Boolean = false, sameSpot: Boolean = false) {
            for (a in members.indices) for (b in a + 1 until members.size) {
                val i = members[a]; val j = members[b]
                if ((!across || acrossFeeds(i, j)) && d2(i, j) < meters * meters) join(i, j, oneFeedCrosses && feeds[i] != null && feeds[i] == feeds[j], sameSpot = sameSpot)
            }
        }
        val firstOfParent = HashMap<String, Int>()
        for (i in 0 until n) {
            val parent = use[i].parentId ?: continue
            val first = firstOfParent.getOrPut(parent) { i }
            if (first != i) join(first, i, parent = true)
        }
        joinWithin((0 until n).toList(), COLOCATED_M, sameSpot = true)
        // A metro or rail station and a bus stop under one name stay apart (#999); a tram stop
        // still pairs with the bus stop of the same name.
        for ((key, members) in (0 until n).groupBy { stopKey(use[it].name) to railStation(use[it]) }) if (key.first.isNotEmpty()) joinWithin(members, radiusM)
        val allStations = (0 until n).filter { isStation(use[it]) }
        for ((key, members) in allStations.groupBy { stationKey(use[it].name) }) {
            if (key.isEmpty()) continue
            joinWithin(members, STATION_MERGE_M, oneFeedCrosses = true)
        }
        val coded = HashMap<String, MutableList<Int>>()
        for (i in allStations) if (feeds[i] != null) for (c in stationCodes(use[i])) coded.getOrPut(c) { ArrayList() } += i
        for (members in coded.values) if (members.size > 1) joinWithin(members, CODE_MERGE_M, across = true)
        if (nameMatch) {
            val stations = allStations.filter { feeds[it] != null && !cornerName(use[it].name) }
            val words = allStations.associateWith { looseWords(use[it].name) }
            // Candidate pairs, nearest first: (squared distance, a, b).
            val pairs = ArrayList<Triple<Double, Int, Int>>()
            for (a in stations.indices) for (b in a + 1 until stations.size) {
                val i = stations[a]; val j = stations[b]
                if (feeds[i] == feeds[j]) continue
                val d2 = d2(i, j)
                if (d2 < STATION_MERGE_M * STATION_MERGE_M && namesNest(words.getValue(i), words.getValue(j))) pairs += Triple(d2, i, j)
            }
            if (pairs.isNotEmpty()) {
                // The feeds each group has a station stop from, by root.
                val feedsOf = HashMap<Int, MutableSet<String>>()
                for (i in stations) feedsOf.getOrPut(find(i)) { HashSet() } += feeds[i]!!
                for ((_, i, j) in pairs.sortedBy { it.first }) {
                    val ri = find(i); val rj = find(j)
                    if (ri == rj) continue
                    val fi = feedsOf.getValue(ri); val fj = feedsOf.getValue(rj)
                    if (fi.any { it in fj }) continue
                    if (!join(ri, rj)) continue
                    feedsOf[find(ri)] = HashSet(fi).apply { addAll(fj) }
                }
            }
            // Intercity stops named for their city: each such group joins the nearest station of
            // another feed, unless a station around it shares a word of its name (King's Cross).
            val byRoot = allStations.groupBy { find(it) }
            val cityRoots = byRoot.filterValues { m -> m.all { feeds[it] != null && intercityOnly(use[it]) } }.keys
            val links = ArrayList<Pair<Int, Int>>()
            for (root in cityRoots) {
                val members = byRoot.getValue(root)
                val mine = members.mapTo(HashSet()) { feeds[it] }
                val named = members.flatMapTo(HashSet()) { m -> words.getValue(m).filter { telling(it) } }
                if (named.isEmpty()) continue
                var best = -1
                var bestD2 = ACROSS_FEEDS_M * ACROSS_FEEDS_M
                var clash = false
                for (j in allStations) {
                    if (feeds[j] == null || feeds[j] in mine || find(j) == root) continue
                    val dj = members.minOf { d2(it, j) }
                    if (dj >= ACROSS_FEEDS_M * ACROSS_FEEDS_M) continue
                    if (words.getValue(j).any { it in named }) { clash = true; break }
                    if (cornerName(use[j].name) || find(j) in cityRoots) continue
                    if (dj < bestD2) { bestD2 = dj; best = j }
                }
                if (!clash && best >= 0) links += root to best
            }
            for ((a, b) in links) join(a, b)
        }
        // A group that holds several complexes shows the one most of its stops joined.
        return (0 until n).groupBy { find(it) }.values.map { g ->
            val key = assigned?.let { a -> g.mapNotNull { a.keys[it] }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key }
            g.map { use[it] } to key?.let { assigned.complexes[it] }
        }
    }

    /** A stop where only long-distance, high-speed or night trains call, and perhaps coaches or
     *  buses: Amtrak, VIA Rail, SNCF's international stops. */
    internal fun intercityOnly(stop: MapStop): Boolean =
        stop.modes.any { it in INTERCITY_MODES } && stop.modes.all { it in INTERCITY_MODES || kindOf(it) == Kind.BUS }

    private val INTERCITY_MODES = setOf("LONG_DISTANCE", "HIGHSPEED_RAIL", "NIGHT_RAIL")

    /**
     * The station codes in a stop's id and its parent's id, after the feed tag. One station code
     * shared by two feeds is one station, whatever each calls it ([stopIcons]):
     * - a UIC station number, seven digits (two for the country, five for the station), alone or
     *   inside a longer id and with any leading zeros: "8101003", "Parent8101003", "S8814001",
     *   "INTL-8503000", "1:008020347", "000008600626", "007171801". It is "uic:8101003";
     * - the nine-digit form Trenitalia and Sweden's Trafiklab use, the country, "00", then the
     *   station: "800020347" is "uic:8020347", "860000626" is "uic:8600626";
     * - SNCF's eight digits after "OCE", the UIC number and a check digit: "StopArea:OCE87271007"
     *   is "uic:8727100";
     * - a DHID stop place, the German and Austrian stop id several feeds copy, with a "P" before a
     *   parent's: "de:09162:100:5:7" and "Pat:49:1349" are "dhid:de:09162:100" and "dhid:at:49:1349".
     * Amtrak's three-letter codes, Renfe's and Trenitalia's five-digit station numbers, CZPTT's
     * "CZ:57076" and Swiss SLOIDs appear in no other feed's ids and are not read. A code never keeps
     * two stops apart: one station can carry several (München Hbf is 8000261 and 8020347).
     */
    internal fun stationCodes(stop: MapStop): Set<String> {
        val out = HashSet<String>(4)
        for (id in listOfNotNull(stop.stopId, stop.parentId)) {
            val local = id.substringAfter('_', "")
            if (local.isEmpty()) continue
            DHID.find(local)?.let { out += "dhid:" + it.groupValues[1] }
            OCE.find(local)?.let { out += "uic:" + it.groupValues[1].take(7) }
            if (local.length == 9 && local.all { it in '0'..'9' } && local[0] != '0' && local.startsWith("00", 2)) {
                out += "uic:" + local.take(2) + local.substring(4)
            }
            for (m in DIGIT_RUN.findAll(local)) {
                val run = m.value.trimStart('0')
                if (run.length == 7) out += "uic:$run"
            }
        }
        return out
    }

    private val DHID = Regex("^P?([a-z]{2}:\\d+:\\d+)(?=$|[:_])")
    private val OCE = Regex("OCE\\D*(\\d{8})(?!\\d)")
    private val DIGIT_RUN = Regex("\\d+")

    /** The feed a stop comes from: MOTIS prefixes every stop id with its dataset's tag and an
     *  underscore ("gb-national-rail_9100LIVST1", "gb-dft-bods_9400ZZLULVT1"), and a parent id
     *  carries its stop's tag. Null for an id with no tag. */
    internal fun feedOf(stopId: String): String? = stopId.substringBefore('_', "").ifEmpty { null }

    /** A name that joins two places with "/", "&", "@" or "at", outside any parenthesis: a street
     *  stop at a corner ("Flinders Street Station/Swanston St #13", "Zürich, Bahnhofplatz/HB",
     *  "Powell St & Market St"), which the looser station test leaves alone. "Hammersmith (H&C
     *  Line)" is not one. */
    internal fun cornerName(name: String): Boolean = CORNER.containsMatchIn(name.replace(PARENS, " "))

    /**
     * The words the looser station test compares ([namesNest]): [stopKey]'s folding with the
     * spellings [spelledOut] evens out, apostrophes dropped, a platform suffix ([PLATFORM_SUFFIX])
     * dropped, a leading "Gare du" ("Gare du Midi" is {midi}), a French "l'" or "d'" ("Paris Gare de
     * l'Est" is {paris, gare, de, est}), the station and direction words
     * dropped (also "estació", "estación", "estação"), then any parenthesis or bracket that ends
     * the name, then the street-type, "Hbf", "nádr." and "Centralstation" abbreviations, a last
     * "C" after another word read as "central" ("Stockholm C"), and the German and Danish vowels
     * read alike however they are written ("MUENCHEN", "München"; "Koebenhavn", "København").
     * "Liverpool Street Underground Station" is {liverpool, st}, "Shepherd's Bush (Central)
     * Underground Station" is {shepherds, bush}, "Bond Street (Elizabeth line)" is {bond, st}.
     */
    internal fun looseWords(name: String): Set<String> {
        val s = java.text.Normalizer.normalize(spelledOut(name), java.text.Normalizer.Form.NFKD).replace(MARKS, "").lowercase()
            .replace(GARE_OF, "").replace(ELISION, "").replace(APOSTROPHES, "").replace(PLATFORM_SUFFIX, "").replace(ORDINAL, "$1")
        val tokens = LOOSE_TOKEN.findAll(s).map { it.value }.filter { it !in LOOSE_DROP }.toMutableList()
        while (tokens.isNotEmpty() && tokens.last()[0].let { it == '(' || it == '[' }) tokens.removeAt(tokens.size - 1)
        val words = tokens.flatMap { t -> if (t[0] == '(' || t[0] == '[') WORD.findAll(t).map { it.value }.toList() else listOf(t) }
            .map { STOP_ABBREV[it] ?: LOOSE_ABBREV[it] ?: it }
            .filter { it !in LOOSE_DROP }
            .toMutableList()
        if (words.size >= 2 && words.last() == "c") words[words.size - 1] = "central"
        return words.map { SPELLED_UMLAUT.replace(it.replace('ø', 'o').replace('æ', 'a'), "$1") }.toSet()
    }

    /** A station's name as its icon shows it: "King Station - Northbound Platform" is "King
     *  Station", "Union Square/Market St Station Southbound" is "Union Square/Market St Station". */
    internal fun stationLabel(name: String): String =
        name.replace(PLATFORM_SUFFIX, "").replace(TRAILING_DIRECTION, "").trim().ifEmpty { name }

    /** Two spellings of one name made one before any key: Taiwan's two forms of the first
     *  character of 臺北 / 台北 (the railway and the high speed rail at Taipei Main Station), and
     *  the Czech "hl. n." for "hlavní nádraží" ("Praha hl.n."). */
    private fun spelledOut(name: String): String = name.replace('臺', '台').replace(HL_N, "hlavní nádraží")

    /** Two station names nest when the shorter one's [looseWords] are all among the other's, one
     *  of them is not a [GENERIC_WORDS] word, and the longer one adds a word that is not a street
     *  type ([STREET_TYPES]): "Liverpool Street" and "London Liverpool Street", never "Hauptbahnhof"
     *  and "Wien Hauptbahnhof Ost", nor Chicago's "LaSalle" (the CTA's Blue Line) and "LaSalle
     *  Street" (Metra's terminal), two stations named for one street. */
    internal fun namesNest(a: Set<String>, b: Set<String>): Boolean {
        val (short, long) = if (a.size <= b.size) a to b else b to a
        if (short.none { telling(it) } || !long.containsAll(short)) return false
        val added = long - short
        return added.isEmpty() || added.any { it !in STREET_TYPES }
    }

    /** A word that tells one station from another: not a [GENERIC_WORDS] word or a single letter. */
    private fun telling(word: String): Boolean = word !in GENERIC_WORDS && !(word.length == 1 && word[0] in 'a'..'z')

    /** A name that ends in a parenthesis naming a line: "Paddington (Circle and Hammersmith & City
     *  lines)", "Bond Street (Elizabeth line)". One that names modes ("(Bus/Tram)", "(U, Tram)") is
     *  not one. */
    internal fun namesLine(name: String): Boolean =
        TRAILING_PAREN.find(name.trim())?.let { m -> m.groupValues[1].lowercase().split(WORD_SPLIT).any { it == "line" || it == "lines" } } ?: false

    /** One icon for a group: at the members' mean position, with every mode of every member. Its
     *  board ids are the members' parent or own ids, the most used first, so a station with many
     *  platforms leads; the rest are [MapStop.siblingIds]. A station shows the name most of its
     *  station stops carry, the shortest on a tie ("Stratford (London)" over "Stratford
     *  Underground Station"), without a platform's suffix or direction ([stationLabel]). An
     *  intercity stop ([intercityOnly]) whose name shares no word with the icon's local and
     *  regional station stops does not count: Amtrak's "Philadelphia" with SEPTA's stop shows "Gray
     *  30th St Station". An all-caps name reads in title case ([displayName]). A group that stands
     *  for an OSM station complex takes the complex's name and point. */
    internal fun iconOf(group: List<MapStop>, complex: OsmStations.Complex? = null): MapStop {
        if (complex != null) return iconOf(group).copy(name = complex.name, lat = complex.lat, lon = complex.lon)
        if (group.size == 1) {
            val only = group[0]
            val shown = if (isStation(only)) stationLabel(only.name) else only.name
            return when {
                shown == shown.uppercase() && shown.any(Char::isLetter) -> only.copy(name = displayName(listOf(shown)))
                shown != only.name -> only.copy(name = shown)
                else -> only
            }
        }
        val ids = group.groupingBy { it.parentId ?: it.stopId }.eachCount().entries.sortedByDescending { it.value }.map { it.key }
        val head = group.first { (it.parentId ?: it.stopId) == ids[0] }
        val stations = group.filter { isStation(it) }.let { st ->
            // An intercity stop named for its city ("Philadelphia") does not name the station.
            val local = st.filter { !intercityOnly(it) }.map { s -> looseWords(s.name) }
            st.filter { s -> !intercityOnly(s) || looseWords(s.name).any { w -> telling(w) && local.any { w in it } } }.ifEmpty { st }
        }
        val names = if (stations.isEmpty()) group.map { it.name }.distinct()
        else stations.groupingBy { stationLabel(it.name) }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length }).map { it.key }
        return head.copy(
            name = displayName(names),
            lat = group.sumOf { it.lat } / group.size,
            lon = group.sumOf { it.lon } / group.size,
            siblingIds = (ids.drop(1) + group.flatMap { it.siblingIds }).distinct().filter { it != ids[0] },
            modes = group.flatMap { it.modes }.distinct(),
        )
    }

    /**
     * The key two stations must share to be one icon ([stopIcons]): [stopKey] without the words that
     * only say it is a station ("Underground Station", "DLR", "line") or a platform's direction
     * ("Northbound", "Outbound"), with "Hbf" read as "Hauptbahnhof", "nádr." as "nádraží", the
     * spellings [spelledOut] evens out, and apostrophes dropped ("Shepherd's Bush", "Shepherds
     * Bush"). A platform suffix goes ([PLATFORM_SUFFIX]: "King Station - Northbound Platform" is
     * "king", "München Hbf Gl.5-10" is "munchen hauptbahnhof"). A parenthesis that ends the name
     * goes when no line or mode word is in it: "Stratford (London)" is "stratford", while "Bond
     * Street (Elizabeth line)" keeps "elizabeth". Keys match whole, never by prefix: "Shepherd's
     * Bush" and "Shepherd's Bush Market" are two stations.
     */
    fun stationKey(name: String): String {
        var s = spelledOut(name.replace(APOSTROPHES, "")).replace(PLATFORM_SUFFIX, "").trim()
        TRAILING_PAREN.find(s)?.let { m ->
            val inner = m.groupValues[1].lowercase().split(WORD_SPLIT).filter { it.isNotEmpty() }
            if (inner.none { it in LINE_WORDS }) s = s.substring(0, m.range.first)
        }
        return stopKey(s).split('|').map { part ->
            part.split(' ').map { STATION_ABBREV[it] ?: it }
                .filter { it.isNotEmpty() && it !in STATION_WORDS && it !in DIRECTION_WORDS }.joinToString(" ")
        }.filter { it.isNotEmpty() }.sorted().joinToString("|")
    }

    private val STATION_WORDS = setOf("station", "stn", "underground", "tube", "metro", "subway", "railway", "rail", "train", "dlr", "line")
    /** Which way a platform's trains go: Toronto's subway and San Francisco's Central Subway name
     *  each platform of a station by it. */
    private val DIRECTION_WORDS = setOf("northbound", "southbound", "eastbound", "westbound", "inbound", "outbound")
    /** The words [looseWords] drops: the station and direction words, and "station" in Catalan,
     *  Spanish and Portuguese ("Sants Estació"). */
    private val LOOSE_DROP = STATION_WORDS + DIRECTION_WORDS + setOf("estacio", "estacion", "estacao")
    /** Words that keep a parenthesis in a station's key: it names a line or a mode. */
    private val LINE_WORDS = STATION_WORDS - setOf("station", "stn") + setOf("lines", "overground", "tram", "tramlink", "bus", "coach", "ferry")
    private val STATION_ABBREV = mapOf("hbf" to "hauptbahnhof", "bhf" to "bahnhof", "nadr" to "nadrazi")
    private val LOOSE_ABBREV = STATION_ABBREV + mapOf("int" to "international", "intl" to "international", "centralstation" to "central")
    /** Words that say what kind of place a name is, not which: a name of only these (and single
     *  letters) never nests in another ([namesNest]). */
    private val GENERIC_WORDS = setOf(
        "central", "centre", "center", "centrale", "city", "main", "international", "airport", "terminal", "terminus",
        "hauptbahnhof", "bahnhof", "hlavni", "nadrazi", "gare", "stazione", "st", "av", "rd", "blvd", "pl", "dr", "pkwy", "sq",
        "the", "of", "and", "at", "de", "du", "des", "la", "le", "les", "der", "die", "das", "am", "an",
    )
    /** The street types as [stopKey] abbreviates them. */
    private val STREET_TYPES = setOf("st", "av", "rd", "blvd", "pl", "dr", "pkwy", "sq")
    /** A platform named after its station: " - Northbound Platform [Towards Finch]" (Toronto's
     *  subway), " Gl.5-10" or " Gleis 3" (German tracks). */
    private val PLATFORM_SUFFIX = Regex("\\s+-\\s+[^-]*\\bplatform\\b.*$|\\s+(?:gl\\.|gleis\\s)\\s*\\d[\\w ,.\\-\u2013]*$", RegexOption.IGNORE_CASE)
    /** "Gare du", "Gare de la", "Gare d'" at the front of a folded name: French for "the station of". */
    private val GARE_OF = Regex("^gare\\s+(?:de\\s+la\\s+|de\\s+l['’]|du\\s+|des\\s+|de\\s+|d['’])")
    /** French "l'" or "d'" before a word: "Paris Gare de l'Est" reads "est", as "Gare de l'Est" does. */
    private val ELISION = Regex("\\b[ld]['’](?=\\p{L})")
    private val HL_N = Regex("\\bhl\\.\\s?n\\b\\.?", RegexOption.IGNORE_CASE)
    /** "ae", "oe", "ue", the transliterations of "ä", "ö" and "ü", read as the bare vowel. */
    private val SPELLED_UMLAUT = Regex("([aou])e")
    private val TRAILING_DIRECTION = Regex("[\\s/]+(?:north|south|east|west|in|out)bound$", RegexOption.IGNORE_CASE)
    /** "/", "&", "@" or "at" between two places ([cornerName]). */
    private val CORNER = Regex("[/&@]|\\sat\\s", RegexOption.IGNORE_CASE)
    private val PARENS = Regex("\\([^()]*\\)")
    private val APOSTROPHES = Regex("['’ʼ`]")
    private val TRAILING_PAREN = Regex("\\(([^()]*)\\)\\s*$")
    private val WORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val WORD = Regex("[\\p{L}\\p{N}]+")
    /** A word, or a whole parenthesis or bracket. */
    private val LOOSE_TOKEN = Regex("\\([^()]*\\)|\\[[^\\[\\]]*\\]|[\\p{L}\\p{N}]+")

    /** The comparison key for a stop name: case, "42nd" / "42", "&" / "/" / "at", street-type and
     *  compass abbreviations, and the ORDER of the two cross streets all stop mattering, so
     *  "E 42nd St & Madison Ave" and "MADISON AV/E 42 ST" are one corner. Direction suffixes
     *  ("NB", "SB") are kept, so a directional pair with distinct names stays two stops. */
    fun stopKey(name: String): String {
        var s = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD).replace(MARKS, "").lowercase()
        s = s.replace(JOINERS, "/")
        s = s.replace(ORDINAL, "$1")
        return s.split('/').map { part ->
            part.replace(NON_WORD, " ").split(SPACES).filter { it.isNotEmpty() }
                .joinToString(" ") { STOP_ABBREV[it] ?: it }
        }.filter { it.isNotEmpty() }.sorted().joinToString("|")
    }

    private val MARKS = Regex("\\p{M}+")
    private val JOINERS = Regex("\\s*(&|@|/|\\+)\\s*|\\s+(and|at)\\s+")
    private val ORDINAL = Regex("\\b(\\d+)(st|nd|rd|th)\\b")
    private val NON_WORD = Regex("[^\\p{L}\\p{N} ]")
    private val SPACES = Regex("\\s+")
    private val AFTER_SLASH = Regex("/(\\p{Ll})")
    private val STOP_ABBREV = mapOf(
        "street" to "st", "avenue" to "av", "ave" to "av", "boulevard" to "blvd", "road" to "rd", "place" to "pl",
        "drive" to "dr", "parkway" to "pkwy", "square" to "sq", "east" to "e", "west" to "w", "north" to "n", "south" to "s",
    )

    /** The name to show for a merged stop: a mixed-case name when any feed has one (the MTA's bus
     *  feeds are ALL CAPS), else the first name in title case ("W 42 ST/5 AV" -> "W 42 St/5 Av"). */
    fun displayName(names: List<String>): String {
        val mixed = names.firstOrNull { n -> n != n.uppercase() && n.any(Char::isLetter) }
        if (mixed != null) return mixed
        val n = names.first()
        return n.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.titlecase() } }
            .replace(AFTER_SLASH) { "/" + it.groupValues[1].uppercase() }
    }

    /**
     * A live time more than [EARLY_DOUBT_S] before its timetable time is not shown (#946). A
     * vehicle waiting to start its run already reports its position, and the feed then predicts it
     * as on its way: a stop two minutes from the start read "2 min" for a bus leaving in twelve.
     * Running that early is rare, so the timetable time is shown instead, without the live mark.
     * Returns the live time when it is trusted, else null.
     */
    internal fun trustLive(liveSec: Long?, schedSec: Long?): Long? = when {
        liveSec == null -> null
        schedSec != null && schedSec - liveSec > EARLY_DOUBT_S -> null
        else -> liveSec
    }
    const val EARLY_DOUBT_S = 180L

    private const val PAIR_MERGE_M = 160.0
    /** Two stations with one [stationKey] this close are one icon. It reaches Stratford's DLR
     *  platforms, 145 m from the national rail stop, and stays under the 168 m between
     *  Hammersmith's two stations, which also differ by line name (London, 2026-12-08). */
    private const val STATION_MERGE_M = 160.0
    /** An intercity stop named for its city joins the nearest station of another feed this close
     *  ([stopIcons]): Los Angeles' Metro platform at Union Station is 187 m from Amtrak's stop
     *  (2026-12-09). Equal names keep [STATION_MERGE_M]: New York's PATH and subway "World Trade
     *  Center", 182 m apart, are two pins on Google Maps. */
    private const val ACROSS_FEEDS_M = 200.0
    /** Two stations of different feeds with one [stationCodes] code this close are one icon. UIC
     *  numbers shared in 83 boxes around big stations were at most 281 m apart (Prague's main
     *  station in the Hungarian feed, 2026-12-09). A DHID covers a whole station, up to 476 m at
     *  Vienna's main station, whose farther stops join through nearer ones. */
    private const val CODE_MERGE_M = 300.0
    /** The most ids one board asks for, each a request of up to 50 departures. A London
     *  interchange is two or three; Vienna's main station in every feed that lists it is more than
     *  this, and the service already answers each of them with the others' departures. */
    const val BOARD_MAX_IDS = 8
    private const val LAP_SAME_STOP_M = 30.0
    /** Stops this close are one stop whatever their names: one corner in several feeds (MTA's
     *  per-borough bus feeds, NY Waterway's own spelling; 132 stops around Bryant Park, 107 pairs
     *  within 30 m), or a station complex's several parents. A BRT's NB and SB platforms 11 m
     *  apart stay two. */
    private const val COLOCATED_M = 3.0

    /** Pure grouping of raw stop times into the board model (unit-tested; no network). */
    internal fun buildBoard(
        times: List<StopTime>,
        stationName: String?,
        nowMs: Long = System.currentTimeMillis(),
        twins: Boolean = app.vela.core.data.OpenServiceDials.departureTwins(),
    ): StopDepartures? {
        // The route id is part of the key: two lines can share a code and a destination.
        data class Key(val label: String?, val headsign: String?, val routeId: String?)
        val groups = LinkedHashMap<Key, MutableList<StopTime>>()
        val running = times.filter { t -> !(t.place.cancelled || t.cancelled || t.tripCancelled) }
        for (t in if (twins) withoutTwins(running) else running) {
            groups.getOrPut(Key(t.routeShortName, headsignOf(t), t.routeId)) { mutableListOf() }.add(t)
        }
        if (groups.isEmpty()) return null
        val lines = groups.map { (k, ts) ->
            val deps = ts.mapNotNull { t ->
                val sched = t.place.scheduledDeparture?.let { parseIso(it) }
                val live = trustLive(t.place.departure?.let { parseIso(it) }, sched)
                val epoch = live ?: sched ?: return@mapNotNull null
                StopDeparture(
                    clockText = clockText(epoch, t.place.tz),
                    epochSec = epoch,
                    // realTime = the feed is live-tracking this run; that's the green-dot signal.
                    // Not when its live time was too early to trust (trustLive).
                    realtime = t.realTime && live != null,
                    tripId = t.tripId,
                    wheelchairAccessible = when (t.wheelchairAccessible?.uppercase()) {
                        "ACCESSIBLE" -> true
                        "NOT_ACCESSIBLE" -> false
                        else -> null
                    },
                    platform = t.place.track?.trim()?.takeIf { it.isNotEmpty() },
                    delayMin = if (t.realTime && live != null && sched != null) Math.round((epoch - sched) / 60.0).toInt() else null,
                )
            }.sortedBy { it.epochSec ?: Long.MAX_VALUE }
                // Two agencies (or a parent + its curb twin) can both publish the same physical
                // stop, and the sibling merge then feeds the same run in twice - every departure
                // showed doubled (7:25, 7:25, 8:23, 8:23; device-seen 2026-07-13). Same line +
                // same departure minute is the same bus regardless of which feed copy it rode in
                // on, so collapse on the epoch (tripIds differ across agency copies - can't key
                // on those).
                .distinctBy { it.epochSec }
            val first = ts.firstOrNull()
            val (fill, text) = LineColors.pick(first?.routeColor, first?.routeTextColor, first?.agencyName, listOf(first?.routeShortName, first?.routeLongName))
            val head = splitHeadsign(k.headsign)
            // A line named for a color wears it when neither the feed nor the table has one.
            val named = if (fill == null) namedLineColor(first?.routeLongName) else null
            StopDepartureLine(
                label = pillLabel(first, k.label),
                mode = modeOf(first?.mode),
                headsign = k.headsign,
                colorHex = fill ?: named?.first,
                textColorHex = if (named != null) named.second else text,
                headwayText = null,
                upcoming = deps,
                lineName = lineNameOf(k.label, first?.routeLongName, first?.agencyName, first?.mode),
                destination = head.destination,
                serviceType = head.serviceType,
            )
        }
            .filter { it.upcoming.isNotEmpty() }
            .let { dropShadowLines(it) }
            .sortedBy { it.upcoming.firstOrNull()?.epochSec ?: Long.MAX_VALUE }
        if (lines.isEmpty()) return null
        return StopDepartures(stationName = stationName?.takeIf { it.isNotBlank() }, lines = lines, zoneId = StopBoardResolve.boardZoneId(times))
    }

    /** The destination a run prints. Some feeds give every run the STOP'S OWN name as its headsign (Davis: every Capitol
     *  Corridor train read "Davis"), which names no direction: the trip's last stop is it then. */
    private fun headsignOf(t: StopTime): String? {
        val own = t.headsign?.trim()
        if (!own.isNullOrEmpty() && !own.equals(t.place.name?.trim(), ignoreCase = true)) return t.headsign
        return t.tripTo?.name?.trim()?.takeIf { it.isNotEmpty() } ?: t.headsign
    }

    /** A long-distance train is printed by its name as Google does ("Coast Starlight"), not by its number ("11"). A long
     *  name that only lists the ends of the run ("A - B") is no train name, so the number stays. */
    private fun pillLabel(t: StopTime?, code: String?): String? {
        if (t?.mode != "LONG_DISTANCE" || code.isNullOrBlank() || !code.all { it.isDigit() }) return code
        val name = t?.routeLongName?.trim().orEmpty()
        val isName = name.length in 3..40 && name.any { it.isLetter() } && name.none { it in "-\u2013>/" }
        return if (isName) name else code
    }

    private fun plainName(s: String?): String =
        java.text.Normalizer.normalize(s.orEmpty(), java.text.Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }.lowercase(Locale.ROOT).trim()

    /**
     * A second feed can publish the same trains again under a junk route name: Toei's Oedo Line shows up
     * once as "E" and again as "Oedo Line" (the line's name where its code belongs) and as "13774114" (a
     * numeric id). Such a copy is dropped when its label is a long number, or its name reads the same as
     * a named line's once accents are stripped, AND every one of its departures is already on that line.
     */
    internal fun dropShadowLines(lines: List<StopDepartureLine>): List<StopDepartureLine> {
        val named = lines.filter { it.lineName != null }
        return lines.filterNot { l ->
            val junk = l.label?.let { it.length >= 6 && it.all(Char::isDigit) } == true
            named.any { m ->
                m !== l && m.label != l.label &&
                    (junk || (l.label != null && plainName(l.label) == plainName(m.lineName))) &&
                    l.upcoming.all { d -> m.upcoming.any { it.epochSec == d.epochSec } }
            }
        }
    }

    // --- line names and headsigns (Tokyo-style rail boards) -----------------------------------------

    // The prolonged sound mark, the middle dot and the full-width closing brackets are script COMMON, but
    // they end a Japanese name ("Tama Center" after a name ending in the long-vowel mark kept the mark).
    private fun isCjk(c: Char): Boolean = c == '\u30FC' || c == '\u30FB' || c in "\uFF09\u3011\u300D\u300F\u3015\u3009\u300B\u3001\u3002" ||
        when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
        else -> false
    }

    /** Some Japanese feeds join the local and the English name in one string ("JR山手線 JR Yamanote
     *  Line") for a language the service has no translation for. The English half is what follows the
     *  last CJK character; a string with no CJK, or nothing Latin after it, is returned unchanged. */
    internal fun latinTail(text: String): String {
        val t = text.trim()
        val last = t.indexOfLast { isCjk(it) }
        if (last < 0 || last == t.lastIndex) return t
        // Only a SEPARATE English name: an airport name glued to its terminal code ("...T3") is one name .
        if (!t[last + 1].isWhitespace()) return t
        val rest = t.substring(last + 1).trim()
        return if (rest.any { it in 'A'..'Z' || it in 'a'..'z' }) rest else t
    }

    /** Operator words a line name drops on a sign ("JR Yamanote Line" reads "Yamanote Line"). Kept to
     *  the three the Tokyo feeds put in front of every line; "Odakyu Odawara Line" stays whole. */
    private val OPERATOR_PREFIX = Regex("""^(JR|Toei|Tokyo Metro)\s+""")

    /**
     * The name a rail line goes by ("Yamanote Line") when the feed gives one beside a short CODE
     * ("JY"). Only for metro and train routes whose short name is not a plain number: a numbered route
     * ("201") is already its name and its long name ("Downtown/Airport Station") is a destination
     * list, which no sign prints beside it. Null when there is nothing to show.
     */
    internal fun lineNameOf(code: String?, longName: String?, agencyName: String?, mode: String?): String? {
        if (code.isNullOrBlank() || code.all { it.isDigit() }) return null
        val kind = mode?.let { kindOf(it) }
        if (kind != Kind.METRO && kind != Kind.TRAIN) return null
        var name = latinTail(longName ?: return null).trim().takeIf { it.isNotEmpty() } ?: return null
        // Drop the operator only when it is the feed's own operator, and never leave one word.
        val agency = agencyName?.let { latinTail(it) }.orEmpty()
        OPERATOR_PREFIX.find(name)?.let { m ->
            val prefix = m.groupValues[1]
            val rest = name.substring(m.value.length).trim()
            if (agency.startsWith(prefix) && rest.contains(' ')) name = rest
        }
        // A name that only repeats the code ("Victoria" / "Victoria") would print the same pill twice .
        if (plainName(name) == plainName(code)) return null
        return name
    }

    private val LINE_COLOR_WORD = Regex("""^(?:[A-Za-z]{2,5}\s+)?(Red|Blue|Green|Orange|Yellow|Purple)\s+Line\b""", RegexOption.IGNORE_CASE)
    private val LINE_COLORS = mapOf(
        "red" to ("#F20000" to "#FFFFFF"), "blue" to ("#236191" to "#FFFFFF"), "green" to ("#1E8E3E" to "#FFFFFF"),
        "orange" to ("#E8710A" to "#FFFFFF"), "yellow" to ("#F9AB00" to "#202124"), "purple" to ("#7B1FA2" to "#FFFFFF"),
    )

    /**
     * A feed that publishes no route color (some light-rail lines) still names its lines by one ("Blue Line -
     * Downtown - Airport Light Rail"), and its badge is painted in that color. (fill, text) for
     * a long name that opens with a color word and "Line" (an operator word may precede: "MAX Red Line"),
     * null otherwise.
     */
    internal fun namedLineColor(longName: String?): Pair<String, String>? {
        val word = LINE_COLOR_WORD.find(longName.orEmpty().trim())?.groupValues?.get(1) ?: return null
        return LINE_COLORS[word.lowercase(Locale.ROOT)]
    }

    data class Headsign(val destination: String?, val serviceType: String?)

    private val HEADSIGN_PAREN = Regex("""^\s*[(（【]([^)）】]*)[)）】]\s*(.*)$""")
    private val DIRECTION_WORD = Regex("""loop|clockwise|inner|outer""", RegexOption.IGNORE_CASE)

    /**
     * "(Local) Tsudanuma" -> destination "Tsudanuma", service type "Local"; "(Outer Loop) Ikebukuro"
     * -> destination "Ikebukuro (Outer Loop)" (a loop's direction is part of where it goes);
     * "Inner Loop" -> destination "Inner Loop". The bilingual form ("(普通 Local) 津田沼 Tsudanuma")
     * keeps its English halves. A plain headsign ("Fairground") is its own destination.
     */
    internal fun splitHeadsign(headsign: String?): Headsign {
        val h = headsign?.trim().orEmpty()
        if (h.isEmpty()) return Headsign(null, null)
        val m = HEADSIGN_PAREN.matchEntire(h) ?: return Headsign(latinTail(h).takeIf { it.isNotEmpty() }, null)
        val type = latinTail(m.groupValues[1]).takeIf { it.isNotEmpty() }
        val dest = latinTail(m.groupValues[2]).takeIf { it.isNotEmpty() }
        return when {
            type != null && DIRECTION_WORD.containsMatchIn(type) -> Headsign(if (dest != null) "$dest ($type)" else type, null)
            else -> Headsign(dest ?: type, if (dest != null) type else null)
        }
    }

    // --- trip stop sequence (the "Stops" timeline) -------------------------------------------------

    @Serializable
    private data class TripResp(val legs: List<TripLeg> = emptyList())

    @Serializable
    data class TripLeg(
        val from: TripStop = TripStop(),
        val to: TripStop = TripStop(),
        val intermediateStops: List<TripStop> = emptyList(),
        val mode: String? = null,
        val headsign: String? = null,
        val routeShortName: String? = null,
        val displayName: String? = null,
        val routeColor: String? = null,
        val routeTextColor: String? = null,
        val agencyName: String? = null,
        val realTime: Boolean = false,
        val cancelled: Boolean = false,
    )

    @Serializable
    data class TripStop(
        val name: String = "",
        val stopId: String = "",
        val lat: Double = 0.0,
        val lon: Double = 0.0,
        val arrival: String? = null,
        val departure: String? = null,
        val scheduledArrival: String? = null,
        val scheduledDeparture: String? = null,
        val cancelled: Boolean = false,
        val tz: String? = null,
        val stopCode: String? = null,
    )

    /**
     * The FULL stop sequence of one GTFS run - the "Stops" timeline behind a departure-board line.
     * `/api/v1/trip` returns the actual trip the tapped departure belongs to: every stop it calls at,
     * with per-stop realtime vs timetable times AND per-stop/-run CANCELED flags straight from the
     * agency feed - none of which the Google itinerary reuse could provide. The result is trimmed to
     * start at the stop nearest ([atLat],[atLng]) (the stop whose board was tapped), mapped into the
     * SAME [TransitStep] the timeline UI already renders. Null on any failure - the caller falls back
     * to the itinerary-reuse path.
     */
    fun tripStops(http: OkHttpClient, tripId: String, atLat: Double, atLng: Double, atEpochSec: Long? = null): TransitStep? {
        val body = get(http, "${base()}/api/v1/trip?tripId=${URLEncoder.encode(tripId, "UTF-8")}") ?: return null
        val leg = runCatching { json.decodeFromString<TripResp>(body).legs.firstOrNull() }.getOrNull() ?: return null
        return buildTripStep(leg, atLat, atLng, atEpochSec)
    }

    /** Pure mapping of a trip leg into the timeline's [TransitStep] (unit-tested; no network).
     *  [atEpochSec] is the tapped departure's time: on a LOOPING trip (one GTFS trip for a whole
     *  day of laps, which some agencies publish) the tapped stop recurs every lap, and the time
     *  picks the lap. */
    internal fun buildTripStep(leg: TripLeg, atLat: Double, atLng: Double, atEpochSec: Long? = null): TransitStep? {
        val all = buildList {
            add(leg.from)
            addAll(leg.intermediateStops)
            add(leg.to)
        }.filter { it.name.isNotBlank() }
        if (all.size < 2) return null
        // The timeline BOARDS at the tapped stop (nearest-by-distance, so it works from a canonical
        // GTFS stop AND from a Google-resolved listing on a different corner); the stops the run
        // already called at go into priorStops so the view can show them grayed above, Google-style.
        // A terminus tap boards at the origin instead (an arrivals-only view has no ride left).
        val dist = all.map { distM(atLat, atLng, it.lat, it.lon) }
        val nearest = dist.minOrNull() ?: 0.0
        // Every pass the trip makes at the tapped stop (a loop calls there once per lap).
        val passes = all.indices.filter { dist[it] <= nearest + LAP_SAME_STOP_M }
        val epochOf = { st: TripStop -> (st.departure ?: st.arrival ?: st.scheduledDeparture ?: st.scheduledArrival)?.let { parseIso(it) } }
        val pick = if (atEpochSec != null && passes.size > 1)
            passes.minByOrNull { i -> epochOf(all[i])?.let { kotlin.math.abs(it - atEpochSec) } ?: Long.MAX_VALUE } ?: passes.first()
        else passes.firstOrNull() ?: 0
        val idx = if (pick >= all.size - 1) 0 else pick
        // One lap: from the previous pass (where this lap began) to the next one (where it ends).
        val lapStart = passes.lastOrNull { it < idx } ?: 0
        val lapEnd = passes.firstOrNull { it > idx }?.let { it + 1 } ?: all.size
        val prior = all.subList(lapStart, idx).map { st -> stopTime(st, legCanceled = leg.cancelled) }
        val mapped = all.subList(idx, lapEnd).map { st -> stopTime(st, legCanceled = leg.cancelled) }
        val (fill, text) = LineColors.pick(leg.routeColor, leg.routeTextColor, leg.agencyName, listOf(leg.routeShortName, leg.displayName))
        return TransitStep(
            mode = modeOf(leg.mode),
            line = TransitLine(
                name = leg.routeShortName ?: leg.displayName ?: "",
                mode = modeOf(leg.mode),
                colorHex = fill,
                textColorHex = text,
            ),
            headsign = leg.headsign,
            boardStop = mapped.first(),
            alightStop = mapped.last(),
            intermediateStops = mapped.drop(1).dropLast(1),
            numStops = mapped.size - 1,
            departText = mapped.first().timeText,
            arriveText = mapped.last().timeText,
            priorStops = prior,
        )
    }

    private fun stopTime(st: TripStop, legCanceled: Boolean): TransitStopTime {
        val sched = st.scheduledDeparture ?: st.scheduledArrival
        val schedEpoch = sched?.let { parseIso(it) }
        val shownEpoch = trustLive((st.departure ?: st.arrival)?.let { parseIso(it) }, schedEpoch) ?: schedEpoch
        val moved = schedEpoch != null && shownEpoch != null && schedEpoch != shownEpoch
        return TransitStopTime(
            name = st.name,
            code = st.stopCode,
            timeText = shownEpoch?.let { clockText(it, st.tz) },
            // The timetable time, kept ONLY when realtime moved the shown time - the row UI reads
            // "scheduled differs" as the live signal, same contract as the itinerary parser.
            scheduledText = if (moved) clockText(schedEpoch!!, st.tz) else null,
            location = app.vela.core.model.LatLng(st.lat, st.lon),
            canceled = st.cancelled || legCanceled,
            // Signed minutes off the timetable (negative = early) so the row can color a late
            // call differently from an early one - the feed carries both (verified live).
            delayMin = if (moved) (((shownEpoch!! - schedEpoch!!) / 60).toInt()) else null,
        )
    }

    // --- directions (fallback) ---------------------------------------------------------------------

    /** The planner request. [timeMode] is the chooser's own numbering, the one every caller
     *  passes: 0 leave now, 1 depart at, 2 arrive by, 3 last available. Only the last two are
     *  "arrive by" to the planner. (It read 1 and 2 as arrive by, so "Depart at 08:30" listed the
     *  buses that ARRIVE before 08:30 whenever Google's answer was empty and this one was shown:
     *  issue #649.) */
    internal fun planUrl(origin: LatLng, destination: LatLng, timeMode: Int, timeEpochSec: Long?, prefer: Set<Int>, max: Int = PLAN_MAX): String = buildString {
        append(base()).append("/api/v1/plan?fromPlace=").append(origin.lat).append(',').append(origin.lng)
        append("&toPlace=").append(destination.lat).append(',').append(destination.lng)
        append("&numItineraries=").append(max)
        if (timeEpochSec != null && timeMode != 0) {
            append("&time=").append(java.time.Instant.ofEpochSecond(timeEpochSec))
            if (timeMode == 2 || timeMode == 3) append("&arriveBy=true")
        }
        val modes = prefer.mapNotNull { PLAN_MODES[it] }
        if (modes.isNotEmpty()) append("&transitModes=").append(modes.joinToString(","))
    }

    /**
     * Transit itineraries from Transitous' own planner (`/api/v1/plan`), 2026-09-28. The FALLBACK,
     * not the primary: Google's transit directions carry traffic-aware and history-aware times where
     * a GTFS planner knows only the timetable and current lateness, so this runs when Google is off
     * ("Use Vela without Google") or answered nothing. [timeMode] is the chooser's: 0 leave now, 1 depart
     * at, 2 arrive by, 3 last available (treated as arrive by). [prefer] is the chooser's vehicle numbering
     * (0 bus, 1 subway, 2 train, 3 tram); empty = every mode. Same [TransitItinerary] shape the
     * Google parser feeds, so the chooser, the map drawing and step-by-step guidance render it unchanged.
     */
    fun plan(
        http: OkHttpClient, origin: LatLng, destination: LatLng,
        timeMode: Int = 0, timeEpochSec: Long? = null, prefer: Set<Int> = emptySet(), max: Int = PLAN_MAX,
    ): List<TransitItinerary> {
        val url = planUrl(origin, destination, timeMode, timeEpochSec, prefer, max)
        val body = get(http, url) ?: return emptyList()
        return runCatching { parsePlan(body, origin, destination) }.getOrDefault(emptyList())
    }

    /** A leg's drawn path from the planner's `legGeometry` (an encoded polyline with its own
     *  precision, 7 on the public instance). Null when absent or shorter than two points. */
    internal fun legPath(leg: org.json.JSONObject): List<LatLng>? {
        val g = leg.optJSONObject("legGeometry") ?: return null
        val pts = g.optString("points", "").takeIf { it.isNotBlank() } ?: return null
        val precision = g.optInt("precision", 6).coerceIn(5, 7)
        return runCatching { app.vela.core.data.google.PolylineCodec.decode(pts, precision) }.getOrNull()
            ?.filter { it.lat in -90.0..90.0 && it.lng in -180.0..180.0 }?.takeIf { it.size >= 2 }
    }

    /**
     * The real path of ONE ride between two stops, for an itinerary that has none of its own
     * (Google's): the planner is asked for a direct ride from [board] to [alight] around
     * [departEpochSec], and the path of a ride leg that starts and ends at those stops is
     * returned. Null when no such leg comes back or its path is only the stops again, so the
     * caller keeps its straight lines. One request; issue #677.
     */
    fun legShape(http: OkHttpClient, board: LatLng, alight: LatLng, departEpochSec: Long?): List<LatLng>? {
        val url = buildString {
            append(base()).append("/api/v1/plan?fromPlace=").append(board.lat).append(',').append(board.lng)
            append("&toPlace=").append(alight.lat).append(',').append(alight.lng)
            // No maxTransfers: the public instance answers nothing at all with maxTransfers=0
            // (seen 2026-10-07); a leg is matched by its two stops instead.
            append("&numItineraries=5")
            // A little before the departure, so the run itself is among the answers.
            if (departEpochSec != null) append("&time=").append(java.time.Instant.ofEpochSecond(departEpochSec - 120))
        }
        val body = get(http, url) ?: return null
        return runCatching { pickLegShape(body, board, alight) }.getOrNull()
    }

    /** Pure half of [legShape]: the best matching ride leg's path in a plan reply. */
    internal fun pickLegShape(json: String, board: LatLng, alight: LatLng): List<LatLng>? {
        val its = org.json.JSONObject(json).optJSONArray("itineraries") ?: return null
        val chord = board.distanceTo(alight)
        var best: List<LatLng>? = null
        for (i in 0 until its.length()) {
            val legs = its.getJSONObject(i).optJSONArray("legs") ?: continue
            for (k in 0 until legs.length()) {
                val leg = legs.getJSONObject(k)
                if (leg.optString("mode", "") in setOf("WALK", "BIKE", "CAR", "RENTAL")) continue
                val from = leg.optJSONObject("from")?.let { point(it) } ?: continue
                val to = leg.optJSONObject("to")?.let { point(it) } ?: continue
                if (from.distanceTo(board) > LEG_SHAPE_STOP_M || to.distanceTo(alight) > LEG_SHAPE_STOP_M) continue
                val path = legPath(leg) ?: continue
                // A path that is only the stops again adds nothing over the chords already drawn,
                // and one far longer than the ride is some other way round.
                val stops = (leg.optJSONArray("intermediateStops")?.length() ?: 0) + 2
                var len = 0.0
                for (p in 1 until path.size) len += path[p - 1].distanceTo(path[p])
                if (path.size <= stops + 1 || len > chord * LEG_SHAPE_MAX_RATIO + 500) continue
                if (best == null || path.size > best.size) best = path
            }
        }
        return best
    }

    /** A planner leg counts as "this ride" when both its ends are within this of the stops. */
    private const val LEG_SHAPE_STOP_M = 300.0
    private const val LEG_SHAPE_MAX_RATIO = 4.0

    /** The plan reply's itineraries, in the planner's order. Pure; fixture-tested. */
    internal fun parsePlan(json: String, origin: LatLng, destination: LatLng): List<TransitItinerary> {
        val root = JSONObject(json)
        val its = root.optJSONArray("itineraries") ?: return emptyList()
        return (0 until its.length()).mapNotNull { i -> runCatching { parseItinerary(its.getJSONObject(i), origin, destination) }.getOrNull() }
    }

    // --- bike share in directions ----------------------------------------------------------------

    @Serializable private data class GroupsReply(val providerGroups: List<ProviderGroupDto>)
    @Serializable private data class ProviderGroupDto(val id: String = "", val formFactors: List<String> = emptyList())

    /**
     * The bike-share systems with stations around a trip (SPEC 8, Bike share in directions), over
     * the box around both ends padded by [GROUPS_PAD_M] ([bikeShareGroupsInBox]). Null on any
     * failure, empty where there is no such system.
     */
    fun bikeShareGroups(http: OkHttpClient, a: LatLng, b: LatLng): List<String>? {
        val box = paddedBox(a, b, GROUPS_PAD_M)
        return bikeShareGroupsInBox(http, box[0], box[1], box[2], box[3])
    }

    /**
     * The provider groups in a box that rent bicycles from stations: every group with bicycles,
     * from one `rentals` request without providers or stations (256 bytes in central Oslo; with
     * providers, a car-share operator's model list made it 912 KB), less the groups whose
     * operators publish parking spots ([isSpotsGroup]). A group not seen before this session has
     * its stations in the box asked for once, which teaches the station rules about it
     * ([bikeStationsOf]). Null on any failure, empty where there is no such system.
     */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    fun bikeShareGroupsInBox(
        http: OkHttpClient, south: Double, west: Double, north: Double, east: Double,
    ): List<String>? = if (off()) null else runCatching {
        val url = withLanguage(
            "${base()}/api/v1/rentals?min=${coord(south)},${coord(west)}&max=${coord(north)},${coord(east)}" +
                "&withProviders=false&withStations=false&withVehicles=false&withZones=false",
        )
        val groups = http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            bikeGroupsOf(json.decodeFromStream(GroupsReply.serializer(), body.byteStream()))
        }
        val unknown = groups.filter { it !in groupsSeen }
        if (unknown.isNotEmpty()) {
            bikeStationsInBox(http, south, west, north, east, unknown) ?: return null
            groupsSeen += unknown
        }
        stationGroups(groups)
    }.getOrNull()

    /** Public for the parser test: the groups in a reply that rent bicycles from stations, by what
     *  this session has learned. Null when the reply does not parse. */
    fun parseBikeShareGroups(text: String): List<String>? =
        runCatching { stationGroups(bikeGroupsOf(json.decodeFromString(GroupsReply.serializer(), text))) }.getOrNull()

    // A comma in an id would split the planner's list, so such a group is left out.
    private fun bikeGroupsOf(reply: GroupsReply): List<String> = reply.providerGroups
        .filter { g -> g.id.isNotBlank() && ',' !in g.id && "BICYCLE" in g.formFactors }
        .map { it.id }
        .distinct()

    private fun stationGroups(groups: List<String>): List<String> {
        val skip = bikeShareSkip.map { it.lowercase(Locale.ROOT) }.toSet()
        return groups.filter { g -> !isSpotsGroup(g) && g.trim().lowercase(Locale.ROOT) !in skip }
    }

    /** The box around two points padded by [padM] meters, `[south, west, north, east]`. */
    fun paddedBox(a: LatLng, b: LatLng, padM: Double): DoubleArray {
        val dLat = padM / 111_320.0
        val dLng = padM / (111_320.0 * Math.cos(Math.toRadians((a.lat + b.lat) / 2)))
        return doubleArrayOf(
            minOf(a.lat, b.lat) - dLat, minOf(a.lng, b.lng) - dLng,
            maxOf(a.lat, b.lat) + dLat, maxOf(a.lng, b.lng) + dLng,
        )
    }

    /** The planner request for bike-share trips: a bicycle of one of [groups] from one station to
     *  another, alone (`direct`) or before or after a transit ride, leaving now. It is a request
     *  of its own: with `RENTAL` among the direct modes the planner drops every transit trip
     *  slower than the fastest direct one. Its time limits are raised past the planner's
     *  defaults: a bike alone up to [BIKE_MAX_DIRECT_S], a bike before or after transit up to
     *  [BIKE_MAX_PREPOST_S]. At the default 30 min, a trip a bike of your own rides in 27 had
     *  no bike-share trip alone, since the walks to and from the stations are counted too. */
    internal fun bikeSharePlanUrl(origin: LatLng, destination: LatLng, groups: Collection<String>): String = buildString {
        val g = groups.joinToString(",") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        append(base()).append("/api/v1/plan?fromPlace=").append(coord(origin.lat)).append(',').append(coord(origin.lng))
        append("&toPlace=").append(coord(destination.lat)).append(',').append(coord(destination.lng))
        append("&numItineraries=").append(BIKE_PLAN_MAX)
        append("&directModes=RENTAL&preTransitModes=WALK,RENTAL&postTransitModes=WALK,RENTAL")
        append("&directRentalFormFactors=BICYCLE&preTransitRentalFormFactors=BICYCLE&postTransitRentalFormFactors=BICYCLE")
        append("&maxDirectTime=").append(BIKE_MAX_DIRECT_S)
        append("&maxPreTransitTime=").append(BIKE_MAX_PREPOST_S)
        append("&maxPostTransitTime=").append(BIKE_MAX_PREPOST_S)
        append("&directRentalProviderGroups=").append(g)
        append("&preTransitRentalProviderGroups=").append(g)
        append("&postTransitRentalProviderGroups=").append(g)
    }

    /** Bike-share trips from [origin] to [destination] on the docked systems [groups], leaving now
     *  ([parseBikeSharePlan]). Empty on any failure or with no group. */
    fun planBikeShare(http: OkHttpClient, origin: LatLng, destination: LatLng, groups: Collection<String>): List<TransitItinerary> {
        if (groups.isEmpty()) return emptyList()
        val body = get(http, bikeSharePlanUrl(origin, destination, groups)) ?: return emptyList()
        val now = System.currentTimeMillis() / 1000
        return runCatching { parseBikeSharePlan(body, origin, destination, groups.toSet(), now) }.getOrDefault(emptyList())
    }

    /** The bike-share trips in a plan reply, pure and fixture-tested: the `direct` answers and the
     *  transit ones that hold a bike leg, every rented vehicle a bicycle of [groups] taken from one
     *  station and returned to another. A later run of the same trip is the same choice here, so
     *  only its earliest arrival stays. With [nowSec], a trip that leaves more than
     *  [BIKE_LATE_START_S] after it is dropped: the bikes and docks it was planned on are the
     *  stations' now, and a night's search otherwise came back with the first bus of the morning.
     *  At most [BIKE_PLAN_MAX], earliest arrival first, then the shortest. */
    internal fun parseBikeSharePlan(json: String, origin: LatLng, destination: LatLng, groups: Set<String>, nowSec: Long? = null): List<TransitItinerary> {
        val root = JSONObject(json)
        val trips = ArrayList<TransitItinerary>()
        // The planner gives a bike-only trip's places no time zone, and the transit trips in the
        // same reply theirs: without it a bike-only card read the phone's clock beside the others'
        // local one.
        val zone = replyZone(root)
        for (key in listOf("direct", "itineraries")) {
            val arr = root.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                runCatching { parseItinerary(arr.getJSONObject(i), origin, destination, groups, zone) }.getOrNull()
                    ?.takeIf { t -> t.steps.any { it.mode == TransitMode.BIKE_SHARE } }
                    ?.takeIf { t -> nowSec == null || (t.departureEpochSec ?: nowSec) <= nowSec + BIKE_LATE_START_S }
                    ?.let { trips += it }
            }
        }
        return trips
            .sortedWith(compareBy({ it.arrivalEpochSec ?: Long.MAX_VALUE }, { (it.arrivalEpochSec ?: 0L) - (it.departureEpochSec ?: 0L) }))
            .distinctBy { t -> t.steps.joinToString("|") { s -> "${s.mode}:${s.line?.name}:${s.boardStop?.name}:${s.alightStop?.name}" } }
            .take(BIKE_PLAN_MAX)
    }

    /** One itinerary. With [bikeGroups] (a bike-share plan), every `RENTAL` leg must be a docked
     *  bike of one of those systems ([bikeShareStep]), or the itinerary is not one Vela shows. */
    /** The first time zone any place in a plan reply carries, or null. */
    private fun replyZone(root: JSONObject): String? {
        for (key in listOf("itineraries", "direct")) {
            val arr = root.optJSONArray(key) ?: continue
            for (i in 0 until arr.length()) {
                val legs = arr.optJSONObject(i)?.optJSONArray("legs") ?: continue
                for (j in 0 until legs.length()) {
                    val leg = legs.optJSONObject(j) ?: continue
                    for (end in listOf("from", "to")) leg.optJSONObject(end)?.optString("tz", "")?.takeIf { it.isNotBlank() }?.let { return it }
                }
            }
        }
        return null
    }

    private fun parseItinerary(it: JSONObject, origin: LatLng, destination: LatLng, bikeGroups: Set<String>? = null, zone: String? = null): TransitItinerary? {
        val legs = it.optJSONArray("legs") ?: return null
        val steps = ArrayList<TransitStep>()
        for (i in 0 until legs.length()) {
            val leg = legs.getJSONObject(i)
            val mode = leg.optString("mode", "")
            val from = leg.optJSONObject("from"); val to = leg.optJSONObject("to")
            val start = parseIso(leg.optString("startTime", "")); val end = parseIso(leg.optString("endTime", ""))
            val secs = leg.optLong("duration", if (start != null && end != null) end - start else 0L)
            if (mode == "RENTAL" && bikeGroups != null) {
                steps += bikeShareStep(leg, secs, start, end, zone)?.takeIf { s -> s.rental?.groupId in bikeGroups } ?: return null
                continue
            }
            if (mode == "WALK" || mode == "BIKE" || mode == "CAR" || mode == "RENTAL") {
                // A transfer walk between two stops, or the first/last mile: the app fetches the
                // turn-by-turn steps for it on demand from the walk router, like the Google legs.
                steps += TransitStep(
                    mode = TransitMode.WALK, durationText = durationText(secs),
                    walkFrom = from?.let { point(it) } ?: origin, walkTo = to?.let { point(it) } ?: destination,
                    path = legPath(leg),
                )
                continue
            }
            val tz = from?.optString("tz", null) ?: zone
            val (fill, text) = LineColors.pick(
                leg.optString("routeColor", ""), leg.optString("routeTextColor", ""), leg.optString("agencyName", ""),
                listOf(leg.optString("routeShortName", ""), leg.optString("displayName", ""), leg.optString("routeLongName", "")),
            )
            val line = TransitLine(
                name = leg.optString("routeShortName", "").ifBlank { leg.optString("displayName", "") }.ifBlank { leg.optString("routeLongName", "") },
                mode = modeOf(mode),
                colorHex = fill,
                textColorHex = text,
            )
            val board = from?.let { stopTime(it, "departure", "scheduledDeparture", tz) }
            val alight = to?.let { stopTime(it, "arrival", "scheduledArrival", to.optString("tz", null) ?: tz) }
            val mids = leg.optJSONArray("intermediateStops")?.let { a ->
                (0 until a.length()).mapNotNull { k -> a.optJSONObject(k)?.let { stopTime(it, "arrival", "scheduledArrival", it.optString("tz", null) ?: tz) } }
            }.orEmpty()
            val startSched = parseIso(leg.optString("scheduledStartTime", ""))
            val delayMin = if (start != null && startSched != null && leg.optBoolean("realTime", false)) ((start - startSched) / 60).toInt() else null
            steps += TransitStep(
                mode = line.mode, durationText = durationText(secs), line = line,
                departText = start?.let { clockText(it, tz) }, arriveText = end?.let { clockText(it, to?.optString("tz", null) ?: tz) },
                headsign = leg.optString("headsign", "").takeIf { it.isNotBlank() },
                boardStop = board, alightStop = alight, numStops = mids.size + 1,
                delayText = delayMin?.let { delayText(it) }, intermediateStops = mids,
                path = legPath(leg),
            )
        }
        if (steps.none { it.line != null }) return null // a walk-only answer is not a transit trip
        val startEp = parseIso(it.optString("startTime", "")); val endEp = parseIso(it.optString("endTime", ""))
        val firstTz = legs.getJSONObject(0).optJSONObject("from")?.optString("tz", null) ?: zone
        val lastTz = legs.getJSONObject(legs.length() - 1).optJSONObject("to")?.optString("tz", null) ?: firstTz
        var agency: String? = null
        for (i in 0 until legs.length()) legs.getJSONObject(i).optString("agencyName", "").takeIf { it.isNotBlank() }?.let { if (agency == null) agency = it }
        return TransitItinerary(
            departureEpochSec = startEp, arrivalEpochSec = endEp,
            departureText = startEp?.let { clockText(it, firstTz) }, arrivalText = endEp?.let { clockText(it, lastTz) },
            durationText = durationText(it.optLong("duration", if (startEp != null && endEp != null) endEp - startEp else 0L)),
            agency = agency, lines = steps.mapNotNull { s -> s.line }, steps = steps,
        )
    }

    /** A `RENTAL` leg as a bike-share ride: a bicycle taken from one station and returned to
     *  another. Null for a vehicle that is not a bicycle, or one picked up or left anywhere but a
     *  station (a free-floating bike's ends are not both `BIKESHARE`). */
    private fun bikeShareStep(leg: JSONObject, secs: Long, start: Long?, end: Long?, zone: String? = null): TransitStep? {
        val r = leg.optJSONObject("rental") ?: return null
        if (r.optString("formFactor", "") !in BIKE_FORM_FACTORS) return null
        val from = leg.optJSONObject("from") ?: return null
        val to = leg.optJSONObject("to") ?: return null
        if (from.optString("vertexType", "") != "BIKESHARE" || to.optString("vertexType", "") != "BIKESHARE") return null
        val group = r.optString("providerGroupId", "")
        val system = r.optString("systemName", "").trim().ifBlank { group.trim() }
        val fromTz = from.optString("tz", null) ?: zone
        val toTz = to.optString("tz", null) ?: fromTz
        val pickup = TransitStopTime(
            name = r.optString("fromStationName", "").trim().ifBlank { from.optString("name", "").trim() },
            timeText = start?.let { clockText(it, fromTz) },
            location = point(from),
        )
        val dropoff = TransitStopTime(
            name = r.optString("toStationName", "").trim().ifBlank { to.optString("name", "").trim() },
            timeText = end?.let { clockText(it, toTz) },
            location = point(to),
        )
        return TransitStep(
            mode = TransitMode.BIKE_SHARE, durationText = durationText(secs),
            line = TransitLine(
                name = system, mode = TransitMode.BIKE_SHARE,
                colorHex = r.optString("color", "").trim().takeIf { it.isNotBlank() }?.let { "#" + it.removePrefix("#") },
            ),
            departText = pickup.timeText, arriveText = dropoff.timeText,
            boardStop = pickup, alightStop = dropoff,
            path = legPath(leg),
            rental = app.vela.core.model.TransitRental(
                providerId = r.optString("providerId", ""), groupId = group, system = system,
                electric = r.optString("propulsionType", "") in ELECTRIC_PROPULSION,
            ),
        )
    }

    private fun point(o: JSONObject): LatLng? {
        val lat = o.optDouble("lat", Double.NaN); val lng = o.optDouble("lon", Double.NaN)
        return if (lat.isNaN() || lng.isNaN()) null else LatLng(lat, lng)
    }

    private fun stopTime(o: JSONObject, liveKey: String, schedKey: String, tz: String?): TransitStopTime {
        val sched = parseIso(o.optString(schedKey, ""))
        val live = trustLive(parseIso(o.optString(liveKey, "")), sched)
        val shown = live ?: sched
        return TransitStopTime(
            name = o.optString("name", ""), code = o.optString("stopCode", "").takeIf { it.isNotBlank() },
            timeText = shown?.let { clockText(it, tz) },
            scheduledText = if (live != null && sched != null && live != sched) clockText(sched, tz) else null,
            location = point(o), canceled = o.optBoolean("cancelled", false),
            delayMin = if (live != null && sched != null && live != sched) ((live - sched) / 60).toInt() else null,
        )
    }

    /** Set by the app to its own duration formatter, so a planned trip's times read in the app's
     *  language like every other duration on screen. Null (unit tests) = the English form below. */
    @Volatile var durationFormatter: ((Long) -> String)? = null

    /** "45 min" / "1 h 5 min", the shape the chooser's chips already fold. */
    internal fun durationText(secs: Long): String {
        durationFormatter?.let { f -> runCatching { return f(secs.coerceAtLeast(60)) } }
        val m = ((secs + 30) / 60).coerceAtLeast(1)
        return if (m < 60) "$m min" else if (m % 60 == 0L) "${m / 60} h" else "${m / 60} h ${m % 60} min"
    }

    private fun delayText(min: Int): String? = app.vela.core.i18n.DelayText.of(min)

    private const val PLAN_MAX = 5
    /** The chooser's vehicle numbers (Google's, issue #431) as the planner's mode names. */
    private val PLAN_MODES = mapOf(0 to "BUS", 1 to "SUBWAY", 2 to "RAIL", 3 to "TRAM")
    /** Bike-share trips asked for, and the most kept. */
    private const val BIKE_PLAN_MAX = 3
    /** The longest bike-share trip alone, walks included (the planner's default is 1800). */
    private const val BIKE_MAX_DIRECT_S = 3600
    /** The longest walk and ride before or after a transit ride (the planner's default is 900). */
    private const val BIKE_MAX_PREPOST_S = 1800
    /** A bike-share trip leaving later than this after the search is not shown. */
    internal const val BIKE_LATE_START_S = 1800L
    /** How far past a trip's ends the systems are looked for: a station a short walk outside the
     *  box between them still belongs to a system the trip can use. */
    private const val GROUPS_PAD_M = 1000.0
    private val ELECTRIC_PROPULSION = setOf("ELECTRIC", "ELECTRIC_ASSIST")

    // --- helpers ----------------------------------------------------------------------------------

    /** Names in the app's language where the feed has them (issue #674): the service takes a bare
     *  language code and falls back to the feed's own names for one it does not have. Without it
     *  a Tokyo rail stop reads "新宿 Shinjuku" in every language. */
    internal fun withLanguage(url: String, locale: Locale = Locale.getDefault()): String {
        val lang = when (val l = locale.language.lowercase(Locale.ROOT)) { "iw" -> "he"; "in" -> "id"; "ji" -> "yi"; else -> l }
        if (lang.length !in 2..3 || "language=" in url) return url
        return url + (if ('?' in url) "&" else "?") + "language=" + lang
    }

    private fun get(http: OkHttpClient, url: String): String? = if (off()) null else runCatching {
        http.newCall(Request.Builder().url(withLanguage(url)).header("User-Agent", UA).build()).execute().use { resp ->
            if (!resp.isSuccessful) null else resp.body?.string()
        }
    }.getOrNull()

    /** ISO-8601 UTC ("2026-07-13T20:26:00Z") to epoch seconds. */
    internal fun parseIso(iso: String): Long? = runCatching { java.time.Instant.parse(iso).epochSecond }.getOrNull()

    /** Clock text in the STOP's timezone (falls back to the device zone), on the clock and in the
     *  language the app uses ([ClockFormat], issue #357). */
    internal fun clockText(epochSec: Long, tz: String?): String =
        app.vela.core.data.ClockFormat.at(epochSec, tz?.let { runCatching { java.time.ZoneId.of(it) }.getOrNull() } ?: java.time.ZoneId.systemDefault())

    private fun modeOf(mode: String?): TransitMode = when (mode?.uppercase()) {
        "BUS", "COACH" -> TransitMode.BUS
        "TRAM" -> TransitMode.TRAM
        "SUBWAY", "METRO" -> TransitMode.SUBWAY
        "RAIL", "HIGHSPEED_RAIL", "LONG_DISTANCE", "NIGHT_RAIL", "REGIONAL_RAIL", "REGIONAL_FAST_RAIL" -> TransitMode.TRAIN
        "FERRY" -> TransitMode.FERRY
        else -> TransitMode.GENERIC
    }

    private fun distM(aLat: Double, aLng: Double, bLat: Double, bLng: Double): Double {
        val mPerLng = 111_320.0 * Math.cos(Math.toRadians(aLat))
        val dx = (aLng - bLng) * mPerLng
        val dy = (aLat - bLat) * 111_320.0
        return Math.sqrt(dx * dx + dy * dy)
    }
}
