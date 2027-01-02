package app.vela.core.source

import app.vela.core.data.transit.StopBoardMerge
import app.vela.core.data.transit.StopBoardPick
import app.vela.core.data.transit.Transitous
import app.vela.core.model.LatLng
import app.vela.core.model.StopDeparture
import app.vela.core.model.StopDepartureLine
import app.vela.core.model.StopDepartures
import app.vela.core.model.distanceTo
import app.vela.core.source.SourceText.at
import app.vela.core.source.SourceText.rows
import app.vela.core.source.SourceText.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Operators' own live boards where the open feed has the timetable only (live rows of the next 50 there: Vienna 0, Stockholm 0,
 * Hong Kong 0, Singapore 0, Zurich 6, Belgian trains 0 of 12, Amtrak 1 of 23; Berlin 44 and Nuremberg 46 need none). `stop` = the operator's id inside the open
 * feed's stop id, plus `add`; `near` = its own list of stops instead. `rows` = the way to the departures, `>` = one list inside the other, `+` = named
 * fields that are departures themselves, `@x` = every object that has x; a field with `^` stands one step further out. `pre` = what stands before the id;
 * `modes` = asked only for a board with one of them; `unique` = 1: the line's name alone tells the row, 2: it does where the board has the line in one
 * direction; `says` = the operator's destination is the one to print (the open feed's is a street name there), `side` = a line's
 * later runs leave from the platform of its live ones.
 */
internal object BoardDefaults {
    val ALL = mapOf(
        "boardat" to board("BOARDAT", "Wiener Linien", "www.wienerlinien.at", "48.1,16.15,48.35,16.6", "Europe/Vienna",
            "stop" to "at:49:(\\d{1,5})(?!\\d)", "add" to "60200000", "url" to "https://www.wienerlinien.at/ogd_realtime/monitor?diva={ID}", "mark" to "\"monitors\"",
            "rows" to "data.monitors>lines>departures.departure", "line" to "^name", "dest" to "^towards", "real" to "departureTime.timeReal", "track" to "^platform"), // its planned times are off by up to half an hour at night: not read
        "boardse" to board("BOARDSE", "SL", "transport.integration.sl.se", "58.7,17.2,60.3,19.6", "Europe/Stockholm",
            "near" to "https://transport.integration.sl.se/v1/sites", "markNear" to "\"gid\"", "id" to "id", "name" to "name", "lat" to "lat", "lng" to "lon",
            "url" to "https://transport.integration.sl.se/v1/sites/{ID}/departures?forecast=60", "mark" to "\"departures\"", "rows" to "departures",
            "line" to "line.designation", "dest" to "destination", "real" to "expected", "plan" to "scheduled", "track" to "stop_point.designation", "ok" to "state!=CANCELLED"),
        "boardbe" to board("BOARDBE", "NMBS/SNCB via iRail", "api.irail.be", "49.4,2.5,51.6,6.5", "Europe/Brussels", "agent" to app.vela.core.VelaConfig.VELA_UA, // it asks to be told who asks
            "near" to "https://api.irail.be/stations/?format=json&lang=en", "markNear" to "\"station\"", "id" to "id", "name" to "standardname", "lat" to "locationY", "lng" to "locationX",
            "url" to "https://api.irail.be/v1/liveboard/?id={ID}&format=json&lang=en", "mark" to "\"departures\"", "rows" to "departures.departure", "unique" to "1",
            "line" to "vehicleinfo.shortname", "dest" to "station", "plan" to "time", "late" to "delay", "track" to "platform", "ok" to "canceled=0",
            "crowd" to "occupancy.name", "crowds" to "low=least,medium=medium,high=most"),
        "boardch" to board("BOARDCH", "transport.opendata.ch", "transport.opendata.ch", "45.8,5.9,47.9,10.5", "Europe/Zurich",
            "stop" to "sloid:(\\d{1,5})(?!\\d)", "add" to "8500000", "rows" to "stationboard", "mark" to "\"stationboard\"",
            "url" to "https://transport.opendata.ch/v1/stationboard?id={ID}&limit=40" + listOf("category", "number", "to", "stop/departure", "stop/platform", "stop/prognosis").joinToString("") { "&fields[]=stationboard/$it" },
            "line" to "number,category+number", "dest" to "to", "real" to "stop.prognosis.departure", "plan" to "stop.departure", "track" to "stop.prognosis.platform|stop.platform",
            "crowd" to "stop.prognosis.capacity2nd", "crowds" to "1=least,2=medium,3=most"),
        "boardsg" to board("BOARDSG", "LTA via busrouter.sg", "arrivelah2.busrouter.sg", "1.2,103.6,1.48,104.05", "Asia/Singapore",
            "stop" to "LTA_(\\d{5})(?!\\d)", "url" to "https://arrivelah2.busrouter.sg/?id={ID}", "mark" to "\"services\"", "rows" to "services>+next,next2,next3",
            "line" to "^no", "real" to "time", "ok" to "monitored=1", "crowd" to "load", "crowds" to "SEA=least,SDA=medium,LSD=most"),
        "boardhkbus" to board("BOARDHKBUS", "KMB", "data.etabus.gov.hk", "22.1,113.8,22.6,114.45", "Asia/Hong_Kong",
            "stop" to "KMB-([0-9A-F]{16})", "url" to "https://data.etabus.gov.hk/v1/transport/kmb/stop-eta/{ID}", "mark" to "\"StopETA\"", "rows" to "data",
            "line" to "route", "dest" to "dest_en", "real" to "eta", "ok" to "rmk_en!=Scheduled Bus"),
        "boardmtr" to board("BOARDMTR", "MTR", "rt.data.gov.hk", "22.1,113.8,22.6,114.45", "Asia/Hong_Kong",
            "stop" to "MTR-([A-Z]{3})", "url" to "https://rt.data.gov.hk/v1/transport/mtr/getSchedule.php?line={LINE}&sta={ID}", "mark" to "\"data\"", "rows" to "data.{LINE}-{ID}>+UP,DOWN>.",
            "line" to "{LINE}", "dest" to "dest", "real" to "time", "track" to "plat", "ok" to "valid=Y",
            "lines" to "AEL=HOK KOW TSY AIR AWE,TCL=HOK KOW OLY NAC LAK TSY SUN TUC,TWL=CEN ADM TST JOR YMT MOK PRE SSP CSW LCK MEF LAK KWF KWH TWH TSW,ISL=KET HKU SYP SHW CEN ADM WAC CAB TIH FOH NOP QUB TAK SWH SKW HFC CHW," +
                "KTL=WHA HOM YMT MOK PRE SKM KOT LOF WTS DIH CHH KOB NTK KWT LAT YAT TIK,TKL=NOP QUB YAT TIK TKO LHP HAH POA,SIL=ADM OCP WCH LET SOH,DRL=SUN DIS,EAL=ADM EXC HUM MKK KOT TAW SHT FOT RAC UNI TAP TWO FAN SHS LOW LMC," +
                "TML=WKS MOS HEO TSH SHM CIO STW CKT TAW HIK DIH KAT SUW TKW HOM HUM ETS AUS NAC MEF TWW KSR YUL LOP TIS SIH TUM",
            "names" to "HOK=Hong Kong,AWE=AsiaWorld-Expo,TUC=Tung Chung,CEN=Central,TSW=Tsuen Wan,KET=Kennedy Town,CHW=Chai Wan,WHA=Whampoa,TIK=Tiu Keng Leng,NOP=North Point,POA=Po Lam,LHP=LOHAS Park,ADM=Admiralty,SOH=South Horizons," +
                "SUN=Sunny Bay,DIS=Disneyland Resort,LOW=Lo Wu,LMC=Lok Ma Chau,WKS=Wu Kai Sha,TUM=Tuen Mun"),
        "boardus" to board("BOARDUS", "Amtraker", "api-v3.amtraker.com", "24.5,-125,50,-66.9", "", "keepSec" to "110",
            "stop" to "Amtrak_([A-Z]{3})(?![A-Z])", "url" to "https://api-v3.amtraker.com/v3/trains", "mark" to "\"trainNum\"", "rows" to "@trainNum>stations", "line" to "^trainNum,^routeName", "dest" to "^destName",
            "real" to "dep", "plan" to "schDep", "track" to "platform", "ok" to "code={ID};bus=false;status!=Departed", "early" to "0"),
        // The Tube and DLR by station, buses by stop. No timetable beside the times, so a row reads "Live", like Google's.
        "boardgbtube" to london("SUBWAY,TRAM", "stop" to "9400(ZZ(?:LU|DL)[A-Z]{3})", "pre" to "940G"),
        "boardgbbus" to london("BUS", "stop" to "_(490\\d{6}[A-Z]{1,2}\\d?)$", "unique" to "2", "says" to "1"),
    )

    private fun london(modes: String, vararg more: Pair<String, String>) = board("BOARDGB", "Transport for London", "api.tfl.gov.uk", "51.28,-0.62,51.72,0.34", "Europe/London",
        "switch" to "boardgb", "modes" to modes, "url" to "https://api.tfl.gov.uk/StopPoint/{ID}/Arrivals", "mark" to "^[", "rows" to ".", "line" to "lineName",
        "dest" to "destinationName|towards", "real" to "expectedArrival", "track" to "platformName", "side" to "1", *more)

    private fun board(breaker: String, label: String, hosts: String, boxes: String, zone: String, vararg more: Pair<String, String>) =
        mapOf("breaker" to breaker, "label" to label, "hosts" to hosts, "boxes" to boxes, "zone" to zone, *more)
}

/** One departure as an operator lists it; [lines] = the names its line goes by. */
internal class LiveDeparture(val lines: List<String>, val dest: String?, val at: Long, val plan: Long?, val platform: String?, val crowding: String?)

/** Whether an operator's own board exists around [at], switched on. */
fun LiveSources.hasBoard(at: LatLng, enabled: (String) -> Boolean): Boolean = BoardDefaults.ALL.keys.any { serves(it, at, enabled) }

/**
 * [open] with the operator's live times on the lines it names, or null when nothing was added. [stops] = the open feed's stop ids of the place, nearest
 * first. A line keeps its timetable after the last live run, and a line the operator does not name is left as it is.
 */
suspend fun LiveSources.liveBoard(open: StopDepartures, name: String?, at: LatLng, stops: List<String>, enabled: (String) -> Boolean): StopDepartures? = withContext(Dispatchers.IO) {
    BoardDefaults.ALL.keys.filter { serves(it, at, enabled) }.fold(open) { board, key ->
        if (rules(key).list("modes").let { m -> m.isNotEmpty() && board.lines.none { it.mode.name in m } }) board
        else ask(key) { BoardReaders.departures(this, name ?: open.stationName, at, stops) }?.let { BoardReaders.onto(board, it, now() / 1000, rules(key)) } ?: board
    }.takeIf { it !== open }
}

internal object BoardReaders {
    private const val MONTH_MS = 30 * 86_400_000L
    private val SIDE = Regex("\\s+-\\s+Platform\\s+", RegexOption.IGNORE_CASE) // "Southbound - Platform 8"

    suspend fun departures(ask: LiveAsk, name: String?, at: LatLng, stops: List<String>): List<LiveDeparture>? {
        val r = ask.rules
        val ids = if (r.text("near").isNotEmpty()) listOfNotNull(nearest(ask, name, at)) else {
            val pattern = Regex(r.text("stop")); val add = r.number("add", 0L)
            val stand = StopBoardPick.standOf(name)
            stops.filter { stand == null || StopBoardPick.standOfId(it).let { s -> s == null || s == stand } }
                .mapNotNull { s -> pattern.find(s)?.groupValues?.get(1)?.let { if (add > 0) "${it.toLong() + add}" else r.text("pre") + it } }.distinct()
                .let { if (stand == null) it else it.take(1) }
        }
        val asks = ids.flatMap { id -> if (r.text("lines").isEmpty()) listOf(id to "") else r.list("lines").filter { id in it.substringAfter('=').split(' ') }.map { id to it.substringBefore('=') } }
        return asks.take(SourceNet.MAX_REQUESTS - 1).flatMap { (id, line) ->
            fun fill(s: String) = s.replace("{ID}", id).replace("{LINE}", line)
            ask.reply(fill(r.text("url")), r.number("keepSec", 25L) * 1000) { body, _ ->
                val all = walk(listOf(null to SourceText.json(body)), fill(r.text("rows")).split('>')) ?: return@reply null
                all.mapNotNull { (out, row) -> departure(row, out, r, ::fill) }
            }.orEmpty()
        }.ifEmpty { null }
    }

    /** The operator's stop that is the place ([StopBoardPick.best]), within 400 m: "Slussen T-bana" is "Slussen", not the nearer "Slussen/Södermalmstorg". */
    private suspend fun nearest(ask: LiveAsk, name: String?, at: LatLng): String? = ask.rules.let { r ->
        ask.reply(r.text("near"), MONTH_MS, r.text("markNear")) { body, _ ->
            val all = objects(SourceText.json(body), "name").mapNotNull { s -> LiveText.point(s, r)?.let { s to it.distanceTo(at) } }
            if (all.isEmpty()) null else {
                fun called(s: JsonObject) = s.text(r.text("name"))
                listOf(StopBoardPick.best(name, all.filter { it.second <= 400 }, { called(it.first) }, { StopBoardPick.standOf(called(it.first)) }, { it.second })?.let { LiveText.plain(it.first, r.text("id")) })
            }
        }?.first()
    }

    private fun objects(e: JsonElement?, key: String): List<JsonObject> = when (e) {
        is JsonObject -> if (key in e) listOf(e) else e.values.flatMap { objects(it, key) }
        is JsonArray -> e.flatMap { objects(it, key) }
        else -> emptyList()
    }

    /** The rows at the end of [steps], each with what it stands in; null when the first list is not there at all. */
    private fun walk(from: List<Pair<JsonElement?, JsonElement?>>, steps: List<String>): List<Pair<JsonElement?, JsonElement?>>? = steps.foldIndexed(from) { i, rows, step ->
        rows.flatMap { (out, e) ->
            when {
                step.startsWith("@") -> objects(e, step.drop(1)).map { e to it }
                step.startsWith("+") -> step.drop(1).split(',').mapNotNull { k -> e.at(k)?.let { e to it } }
                step == "." -> (e as? JsonArray).orEmpty().map { out to it }
                else -> { if (i == 0 && e.at(step) !is JsonArray && e.at(step) !is JsonObject) return null; (e.at(step) as? JsonArray)?.map { e to it } ?: listOfNotNull(e.at(step)?.let { e to it }) }
            }
        }
    }

    private fun departure(e: JsonElement?, out: JsonElement?, r: SourceRules, fill: (String) -> String): LiveDeparture? {
        fun field(path: String): String? = if (path.startsWith("^")) LiveText.plain(out, path.drop(1)) else LiveText.joined(e, path)
        fun time(path: String) = r.text(path).takeIf { it.isNotEmpty() }?.let { LiveText.time(e.at(it), r.text("zone"), local = false) ?: LiveText.plain(e, it)?.toLongOrNull()?.times(1000) ?: offset(LiveText.plain(e, it)) }?.div(1000)
        if (!LiveText.holds(e, fill(r.text("ok")))) return null
        val plan = time("plan")
        val at = time("real") ?: r.text("late").takeIf { it.isNotEmpty() }?.let { p -> LiveText.plain(e, p)?.toLongOrNull()?.let { late -> plan?.plus(late) } } ?: return null
        // Amtraker's estimate can lie before the timetable at a stop with slack; no train leaves early.
        val leaves = if (r.text("early") == "0" && plan != null) maxOf(at, plan) else at
        val lines = if (r.text("line").startsWith("{")) listOf(fill(r.text("line"))) else r.list("line").mapNotNull { field(it)?.trim() }.flatMap { listOf(it, it.replace(" ", "")) }.distinct()
        val dest = r.text("dest").takeIf { it.isNotEmpty() }?.let { field(it) }
        val crowd = LiveText.plain(e, r.text("crowd"))
        return LiveDeparture(lines, r.list("names").firstOrNull { it.substringBefore('=') == dest }?.substringAfter('=') ?: dest, leaves, plan?.takeIf { abs(leaves - it) <= 3 * 3_600 },
            r.text("track").takeIf { it.isNotEmpty() }?.let { SourceCheck.text(field(it)) }?.replace(SIDE, " platform ")?.takeIf { it != "null" }, r.list("crowds").firstOrNull { it.substringBefore('=') == crowd }?.substringAfter('='))
    }

    /** "2026-12-23T00:19:00+0100": an offset without its colon. */
    private fun offset(s: String?): Long? = s?.let { Regex("""(.*[+-]\d\d)(\d\d)$""").find(it) }?.destructured?.let { (a, b) -> runCatching { java.time.OffsetDateTime.parse("$a:$b").toInstant().toEpochMilli() }.getOrNull() }

    fun onto(open: StopDepartures, live: List<LiveDeparture>, nowSec: Long, r: SourceRules): StopDepartures {
        val soon = live.filter { it.at >= nowSec - 60 && it.at <= nowSec + 3 * 3_600 }
        fun keys(l: StopDepartureLine) = StopBoardMerge.routeKeys(l).flatMap { listOf(it, it.replace(" ", "")) }.toSet()
        fun same(l: StopDepartureLine, d: LiveDeparture) = d.lines.any { StopBoardMerge.normRoute(it) in keys(l) }
        fun toward(l: StopDepartureLine, d: LiveDeparture) = maxOf(StopBoardMerge.headSim(l.destination, d.dest), StopBoardMerge.headSim(l.headsign, d.dest))
        // Each live run goes to the one line of that name it fits: by destination, or without a choice when the board has the line in one direction only.
        val byLine = soon.groupBy { d ->
            val named = open.lines.filter { same(it, d) }
            if (d.dest == null || r.text("unique") == "1") named.singleOrNull()
            else (named.filter { l -> StopBoardMerge.sameDestination(l.destination, d.dest) || StopBoardMerge.sameDestination(l.headsign, d.dest) }.maxByOrNull { toward(it, d) })
                ?: named.singleOrNull()?.takeIf { r.text("unique") == "2" }
        }
        if (byLine.keys.all { it == null }) return open
        val zone = open.zoneId ?: r.text("zone").ifEmpty { null }
        return open.copy(lines = open.lines.map { l ->
            val runs = byLine[l]?.sortedBy { it.at }?.distinctBy { it.at / 30 } ?: return@map l
            val left = l.upcoming.toMutableList()
            val fresh = runs.map { d ->
                // The timetable's own run beside it keeps its trip (the list of stops) and whatever else it says.
                val planned = left.filter { o -> o.epochSec != null && abs(o.epochSec - (o.delayMin ?: 0) * 60 - (d.plan ?: d.at)) <= if (d.plan != null) 90 else 600 }.minByOrNull { abs(it.epochSec!! - (d.plan ?: d.at)) }
                planned?.let { left.remove(it) }
                (planned ?: StopDeparture()).copy(
                    clockText = Transitous.clockText(d.at, zone), epochSec = d.at, realtime = true, platform = d.platform ?: planned?.platform,
                    crowding = d.crowding ?: planned?.crowding, delayMin = d.plan?.let { ((d.at - it) / 60.0).roundToInt() },
                )
            }
            val last = runs.last().at
            val side = runs.map { it.platform }.distinct().singleOrNull()?.takeIf { r.text("side") == "1" }
            val head = runs.mapNotNull { it.dest }.distinct().singleOrNull()?.takeIf { r.text("says") == "1" }
            l.copy(
                headsign = head ?: l.headsign, destination = head ?: l.destination,
                upcoming = (fresh + left.filter { (it.epochSec ?: 0L) > last + 60 }.map { it.copy(platform = it.platform ?: side) }).sortedBy { it.epochSec ?: Long.MAX_VALUE },
            )
        })
    }
}
