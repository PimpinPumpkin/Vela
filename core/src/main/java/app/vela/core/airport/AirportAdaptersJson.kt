package app.vela.core.airport

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.round

/**
 * Plain-GET JSON adapters that need several calls per airport. [MultiGetAdapter] fetches each URL in order
 * through the shared [AirportFetcher] (per-host backoff applies) and hands the bodies, null for a failed
 * call, to the parser, so one airport shows what succeeded instead of nothing. Parsers never throw: garbage
 * or an empty body parses to an empty list.
 */
internal class MultiGetAdapter(
    override val source: String,
    private val fetcher: AirportFetcher,
    private val clock: () -> Long,
    private val urlsFor: (String) -> List<String>?,
    private val parse: (List<String?>) -> List<Checkpoint>,
) : AirportAdapter {
    override suspend fun fetch(iata: String): AirportWait? {
        val code = iata.trim().uppercase()
        val urls = urlsFor(code) ?: return null
        val bodies = urls.map { fetcher.get(it) }
        val list = try {
            parse(bodies)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return if (list.isEmpty()) null else AirportWait(code, list, source, clock())
    }
}

private val JsonLenient = Json { isLenient = true; ignoreUnknownKeys = true }

private fun jsonOrNull(body: String?): JsonElement? {
    if (body.isNullOrBlank()) return null
    return try {
        JsonLenient.parseToJsonElement(body)
    } catch (e: Exception) {
        null
    }
}

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.int(key: String): Int? =
    (this[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 }?.let { round(it).toInt() }

private fun openCheckpoint(name: String, kind: CheckpointKind, minutes: Int): Checkpoint =
    Checkpoint(name, null, kind, minutes, minutes, CheckpointStatus.OPEN)

private fun closedCheckpoint(name: String, kind: CheckpointKind): Checkpoint =
    Checkpoint(name, null, kind, status = CheckpointStatus.CLOSED)

/**
 * Incheon (ICN): two calls, one per terminal (`tmnlId` 1 and 2). Rows carry `gateId` like `DG3_E` (departure
 * gate 3, east side), `wtngTm` minutes ("-" when closed) and `gateStts` (`OP` when screening). Sides of one
 * gate merge into a single `Terminal T Gate N` checkpoint whose range spans the open sides; a gate with no
 * open side is CLOSED. Rows whose `ocrTm` observation is not from today (Korea time) are skipped as stale.
 */
internal object IcnParser {
    private val GATE = Regex("""^DG(\d+)_[A-Z]+$""")
    private const val KST_OFFSET_MS = 9 * 60 * 60 * 1000L

    fun urls(): List<String> = listOf(
        "https://www.airport.kr/pgn/ap_ko/passengerNoticeApiData.do?tmnlId=1",
        "https://www.airport.kr/pgn/ap_ko/passengerNoticeApiData.do?tmnlId=2",
    )

    internal fun kstDay(nowMs: Long): String {
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Seoul"))
        cal.timeInMillis = nowMs
        val m = cal.get(java.util.Calendar.MONTH) + 1
        val d = cal.get(java.util.Calendar.DAY_OF_MONTH)
        return "%04d%02d%02d".format(cal.get(java.util.Calendar.YEAR), m, d)
    }

    fun parse(bodies: List<String?>, nowMs: Long = System.currentTimeMillis()): List<Checkpoint> {
        val today = kstDay(nowMs)
        val groups = LinkedHashMap<String, MutableList<JsonObject>>()
        for (body in bodies) {
            val rows = jsonOrNull(body) as? JsonArray ?: continue
            for (el in rows) {
                val r = el as? JsonObject ?: continue
                val gate = GATE.matchEntire(r.str("gateId").orEmpty()) ?: continue
                val tmnl = r.str("tmnlId") ?: continue
                val seen = r.str("ocrTm").orEmpty()
                if (seen.length >= 8 && !seen.startsWith(today)) continue
                groups.getOrPut("$tmnl:${gate.groupValues[1]}") { ArrayList() } += r
            }
        }
        return groups.mapNotNull { (key, rows) ->
            val tmnl = key.substringBefore(':')
            val gate = key.substringAfter(':')
            val name = "Terminal $tmnl Gate $gate"
            var lo: Int? = null
            var hi: Int? = null
            var closedSignal = false
            for (r in rows) {
                val mins = r.str("wtngTm")?.toIntOrNull()?.takeIf { it in 0..24 * 60 }
                val open = r.str("gateStts")?.equals("OP", ignoreCase = true) == true
                if (open && mins != null) {
                    lo = minOf(lo ?: mins, mins)
                    hi = maxOf(hi ?: mins, mins)
                }
                if (mins == null || !open) closedSignal = true
            }
            when {
                hi != null -> Checkpoint(name, null, CheckpointKind.SECURITY, lo, hi, CheckpointStatus.OPEN)
                closedSignal -> closedCheckpoint(name, CheckpointKind.SECURITY)
                else -> null
            }
        }
    }
}

/**
 * Korea Airports Corporation standby averages: one call per airport (GMP, PUS, CJU). `STY_TCT_AVG_A/B/C/D`
 * are the average minutes per gate area, so one `Gate Area X` checkpoint each; a missing average skips its
 * area. `OPR_STS_CD` other than "1" means the airport is not operating: a single CLOSED `Security` row.
 * Other lanes (CLEAR, Priority, PreCheck) do not exist in this feed; every row is SECURITY.
 */
internal object KacParser {
    private val CODES = mapOf(
        "GMP" to "A1101",
        "PUS" to "A1102",
        "CJU" to "A1103",
        "TAE" to "A1104",
        "CJJ" to "A1106",
    )

    fun urlFor(iata: String): String? = CODES[iata.trim().uppercase()]?.let { code ->
        "https://www.airport.co.kr/gimpo/ajaxf/frStandbyTimeSvc/getStandbyTime.do?pAirport_cmn_code=$code&pAirport_line=01"
    }

    fun parse(body: String?): List<Checkpoint> {
        val list = (jsonOrNull(body) as? JsonObject)
            ?.get("data") as? JsonObject
            ?: return emptyList()
        val s = list["standbyAirportList"] as? JsonObject ?: return emptyList()
        if (s.str("OPR_STS_CD")?.let { it != "1" } == true) {
            return listOf(closedCheckpoint("Security", CheckpointKind.SECURITY))
        }
        val out = ArrayList<Checkpoint>()
        for (area in listOf("A", "B", "C", "D")) {
            val mins = s.int("STY_TCT_AVG_$area") ?: continue
            out += openCheckpoint("Gate Area $area", CheckpointKind.SECURITY, mins)
        }
        return out
    }
}

/**
 * Atlanta (ATL): one call per checkpoint, five in total. Each reply wraps an HTML gauge; the figure lives in
 * `aria-label="Main: N Min"`, read with a strict pattern (capital M, closing quote). A reply whose HTML says
 * "closed" yields a CLOSED checkpoint; a reply with no figure is skipped so one broken gauge hides one row,
 * not the airport.
 */
internal object AtlParser {
    val CHECKPOINTS = listOf("main", "south", "north", "lower_north", "intl_main")
    private val MINUTES = Regex("""aria-label\s*=\s*(?:"[^"]*:\s*(?<![\d-])(\d+)\s+Min"|'[^']*:\s*(?<![\d-])(\d+)\s+Min')""")

    fun displayName(id: String): String = when (id) {
        "intl_main" -> "International Main"
        "lower_north" -> "Lower North"
        else -> id.replaceFirstChar { it.uppercase() }
    }

    fun urls(): List<String> =
        CHECKPOINTS.map { "https://www.atl.com/wp-json/atl/v1/security-wait-times/$it" }

    fun parse(bodies: List<String?>): List<Checkpoint> {
        val out = ArrayList<Checkpoint>()
        CHECKPOINTS.forEachIndexed { i, id ->
            val html = ((jsonOrNull(bodies.getOrNull(i)) as? JsonObject)?.get("html") as? JsonPrimitive)
                ?.contentOrNull.orEmpty()
            if (html.isBlank()) return@forEachIndexed
            val minsMatch = MINUTES.find(html)
            val mins = minsMatch?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.toIntOrNull()?.takeIf { it in 0 until 24 * 60 }
            if (mins != null) {
                out += openCheckpoint(displayName(id), CheckpointKind.SECURITY, mins)
            } else if ("closed" in html.lowercase()) {
                out += closedCheckpoint(displayName(id), CheckpointKind.SECURITY)
            }
        }
        return out
    }
}

/**
 * Las Vegas (LAS): an init call listing the 4 journeys, then one update call per journey in [JOURNEY_IDS]
 * order. Each journey reports Standard and TSA PreCheck paths; floats are minutes, rounded as the airport's widget
 * prints them (the nearest, never under 1). A path with
 * `open` false is CLOSED; a path whose `waitTime.timestamp` is older than [STALE_MS] is skipped as stale.
 * CLEAR and other lanes do not appear in this widget; Standard maps to SECURITY, PreCheck to
 * SECURITY_PRECHECK.
 */
internal object LasParser {
    val JOURNEY_IDS = listOf("t2K25H6KA", "tN8G8AV9D", "tGMD2ET8Y", "t0CSXP4SK")
    const val STALE_MS = 6 * 60 * 60 * 1000L
    private const val SLUG = "t1LQGTAPA"
    private const val DOMAIN = "LAS"

    private fun encode(value: String): String = buildString {
        for (c in value) when (c) {
            '{' -> append("%7B")
            '}' -> append("%7D")
            '"' -> append("%22")
            ':' -> append("%3A")
            ',' -> append("%2C")
            ' ' -> append("%20")
            else -> append(c)
        }
    }

    fun initUrl(token: String = AirportKeys.of("LAS").orEmpty()): String {
        val input = """{"0": {"slug": "$SLUG", "domainSlug": "$DOMAIN", "token": "$token"}}"""
        return "https://embed.zensors.live/api/embeddable-widget/trpc/waitTimeExplorer.init?batch=1&input=" + encode(input)
    }

    fun updateUrl(journey: String, token: String = AirportKeys.of("LAS").orEmpty()): String {
        val input = """{"0": {"journey": "$journey", "slug": "$SLUG", "domainSlug": "$DOMAIN", "token": "$token"}}"""
        return "https://embed.zensors.live/api/embeddable-widget/trpc/waitTimeExplorer.update?batch=1&input=" + encode(input)
    }

    fun urls(token: String = AirportKeys.of("LAS").orEmpty()): List<String> =
        listOf(initUrl(token)) + JOURNEY_IDS.map { updateUrl(it, token) }

    private fun dataOf(body: String?): JsonObject? {
        val el = jsonOrNull(body) ?: return null
        val first = if (el is JsonArray) el.firstOrNull() else el
        return ((first as? JsonObject)?.get("result") as? JsonObject)?.get("data") as? JsonObject
    }

    fun parse(bodies: List<String?>, nowMs: Long = System.currentTimeMillis()): List<Checkpoint> {
        val journeys = dataOf(bodies.getOrNull(0))?.get("journeys") as? JsonObject
        val names = HashMap<String, String>()
        journeys?.forEach { (id, el) ->
            (el as? JsonObject)?.str("name")?.let { names[id] = it }
        }
        val out = ArrayList<Checkpoint>()
        JOURNEY_IDS.forEachIndexed { i, id ->
            val paths = dataOf(bodies.getOrNull(i + 1))?.get("paths") as? JsonObject ?: return@forEachIndexed
            val base = names[id] ?: id
            lane(paths, "standard", CheckpointKind.SECURITY, "$base Standard", nowMs)?.let { out += it }
            lane(paths, "precheck", CheckpointKind.SECURITY_PRECHECK, "$base PreCheck", nowMs)?.let { out += it }
        }
        return out
    }

    private fun lane(paths: JsonObject, key: String, kind: CheckpointKind, name: String, nowMs: Long): Checkpoint? {
        val p = paths[key] as? JsonObject ?: return null
        val open = (p["open"] as? JsonPrimitive)?.booleanOrNull ?: return null
        if (!open) return closedCheckpoint(name, kind)
        val wait = p["waitTime"] as? JsonObject ?: return null
        val value = (wait["value"] as? JsonPrimitive)?.doubleOrNull
            ?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 } ?: return null
        val stamp = (wait["timestamp"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: return null
        if (nowMs - stamp > STALE_MS || stamp - nowMs > 60 * 60 * 1000L) return null
        return openCheckpoint(name, kind, zensorsMinutes(value))
    }
}

/** The minutes the Zensors widget prints for [value]: the nearest whole one, and at least 1 for an open lane. */
internal fun zensorsMinutes(value: Double): Int = maxOf(1, Math.round(value).toInt())

/**
 * Charleston (CHS): single Zensors embeddable-widget init call returning Standard and TSA PreCheck paths under
 * `initialJourneyData.paths`, with the same staleness window and rounding as [LasParser].
 */
internal object ChsParser {
    private const val SLUG = "tM2TK1DL1"
    private const val DOMAIN = "CHS"

    private fun encode(value: String): String = buildString {
        for (c in value) when (c) {
            '{' -> append("%7B")
            '}' -> append("%7D")
            '"' -> append("%22")
            ':' -> append("%3A")
            ',' -> append("%2C")
            ' ' -> append("%20")
            else -> append(c)
        }
    }

    fun initUrl(token: String = AirportKeys.of("CHS").orEmpty()): String {
        val input = """{"0": {"slug": "$SLUG", "domainSlug": "$DOMAIN", "token": "$token"}}"""
        return "https://embed.zensors.live/api/embeddable-widget/trpc/waitTimeExplorer.init?batch=1&input=" + encode(input)
    }

    fun parse(body: String?, nowMs: Long = System.currentTimeMillis()): List<Checkpoint> {
        val el = jsonOrNull(body) ?: return emptyList()
        val first = if (el is JsonArray) el.firstOrNull() else el
        val data = ((first as? JsonObject)?.get("result") as? JsonObject)?.get("data") as? JsonObject ?: return emptyList()
        val paths = (data["initialJourneyData"] as? JsonObject)?.get("paths") as? JsonObject ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        lane(paths, "standard", CheckpointKind.SECURITY, "Standard", nowMs)?.let { out += it }
        lane(paths, "precheck", CheckpointKind.SECURITY_PRECHECK, "TSA PreCheck", nowMs)?.let { out += it }
        return out
    }

    private fun lane(paths: JsonObject, key: String, kind: CheckpointKind, name: String, nowMs: Long): Checkpoint? {
        val p = paths[key] as? JsonObject ?: return null
        val open = (p["open"] as? JsonPrimitive)?.booleanOrNull ?: return null
        if (!open) return closedCheckpoint(name, kind)
        val wait = p["waitTime"] as? JsonObject ?: return null
        val value = (wait["value"] as? JsonPrimitive)?.doubleOrNull
            ?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 } ?: return null
        val stamp = (wait["timestamp"] as? JsonPrimitive)?.doubleOrNull?.toLong() ?: return null
        if (nowMs - stamp > LasParser.STALE_MS || stamp - nowMs > 60 * 60 * 1000L) return null
        return openCheckpoint(name, kind, zensorsMinutes(value))
    }
}

/** Registers the group-J adapters: ICN, GMP, PUS, CJU, TAE, CJJ, ATL, LAS and CHS. */
internal fun registerJsonAirports(
    map: MutableMap<String, AirportAdapter>,
    fetcher: AirportFetcher,
    clock: () -> Long,
    pages: PageReader = PageReader(),
) {
    map["ICN"] = MultiGetAdapter("airport.kr", fetcher, clock,
        { code -> if (code == "ICN") IcnParser.urls() else null },
        { bodies -> IcnParser.parse(bodies, clock()) })
    val kac = MultiGetAdapter("airport.co.kr", fetcher, clock,
        { code -> KacParser.urlFor(code)?.let { listOf(it) } },
        { bodies -> KacParser.parse(bodies.firstOrNull()) })
    for (code in listOf("GMP", "PUS", "CJU", "TAE", "CJJ")) {
        map[code] = kac
    }
    map["ATL"] = MultiGetAdapter("atl.com", fetcher, clock,
        { code -> if (code == "ATL") AtlParser.urls() else null },
        AtlParser::parse)
    map["LAS"] = PageValueAdapter("embed.zensors.live", "LAS", PAGE_SOURCES.getValue("LAS"), pages, fetcher, clock,
        { token -> LasParser.urls(token).map { KeyedRequest.Get(it) } },
        { bodies -> LasParser.parse(bodies, clock()) })
    map["CHS"] = PageValueAdapter("embed.zensors.live", "CHS", PAGE_SOURCES.getValue("CHS"), pages, fetcher, clock,
        { token -> listOf(KeyedRequest.Get(ChsParser.initUrl(token))) },
        { bodies -> ChsParser.parse(bodies.firstOrNull(), clock()) })
}
