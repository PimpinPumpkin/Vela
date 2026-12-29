package app.vela.core.airport

import app.vela.core.util.scan
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** One source of live security waits. Nothing here is specific to a city: the registry maps IATA codes to adapters. */
interface AirportAdapter {
    /** Short source id shown as attribution ("catsa-acsta.gc.ca"). */
    val source: String

    /** The airport's wait, or null when the source failed, was blocked, or had nothing parseable. Never throws except [CancellationException]. */
    suspend fun fetch(iata: String): AirportWait?

    /** Whether it can be asked at all: false while a key it needs is not in the remote settings. */
    fun ready(iata: String): Boolean = true
}

/** A request, a parser, and the catch-all that keeps a malformed reply from escaping. */
internal class UrlAdapter(
    override val source: String,
    private val fetcher: AirportFetcher,
    private val clock: () -> Long,
    private val urlFor: (String) -> String?,
    private val parse: (body: String) -> List<Checkpoint>,
) : AirportAdapter {
    override suspend fun fetch(iata: String): AirportWait? {
        val code = iata.trim().uppercase()
        val url = urlFor(code) ?: return null
        val body = fetcher.get(url) ?: return null
        val list = try {
            parse(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return if (list.isEmpty()) null else AirportWait(code, list, source, clock())
    }
}

/** IATA code to the CATSA airport page slug (`catsa-acsta.gc.ca/en/airport/<slug>`): the 17 screened Canadian airports. */
internal val CATSA_SLUGS: Map<String, String> = mapOf(
    "YXX" to "abbotsford-international-airport",
    "YYC" to "calgary-international-airport",
    "YEG" to "edmonton-international-airport",
    "YHZ" to "halifax-stanfield-international-airport",
    "YHM" to "john-c-munro-hamilton-international-airport",
    "YLW" to "kelowna-international-airport",
    "YUL" to "montreal-trudeau-international-airport",
    "YOW" to "ottawa-international-airport",
    "YQB" to "quebec-city-jean-lesage-international-airport",
    "YQR" to "regina-international-airport",
    "YXE" to "saskatoon-international-airport",
    "YYT" to "st-john-s-international-airport",
    "YYZ" to "toronto-pearson-international-airport",
    "YTZ" to "billy-bishop-toronto-city-airport",
    "YVR" to "vancouver-international-airport",
    "YYJ" to "victoria-international-airport",
    "YWG" to "winnipeg-james-armstrong-richardson-international-airport",
)

/** CATSA's server-rendered table: one `<tr>` per checkpoint, two `<td>` (name, wait). Empty when there is no table. */
internal object CatsaParser {
    private val ROW = Regex("""<tr\b[^>]*>(.*?)</tr>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CELL = Regex("""<td\b[^>]*>(.*?)</td>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val TAG = Regex("""<[^>]*>""")
    private val ENTITY = Regex("""&(#x[0-9a-fA-F]+|#\d+|[a-zA-Z]+);""")
    private val DASH = Regex("""\s[-–\u2014�]\s""")
    private val SPACES = Regex("""\s+""")

    fun parse(html: String): List<Checkpoint> = ROW.scan(html).mapNotNull { row ->
        val cells = CELL.findAll(row.groupValues[1]).map { text(it.groupValues[1]) }.toList()
        if (cells.size < 2 || cells[0].isEmpty()) return@mapNotNull null
        val name = cells[0]
        val serves = DASH.find(name)?.let { name.substring(it.range.last + 1).trim() }?.takeIf { it.isNotEmpty() }
        val w = WaitText.parse(cells[1])
        val status = when {
            w == null -> CheckpointStatus.UNKNOWN
            w.closed -> CheckpointStatus.CLOSED
            else -> CheckpointStatus.OPEN
        }
        Checkpoint(name = name, serves = serves, kind = CheckpointKind.SECURITY, minMinutes = w?.min, maxMinutes = w?.max, status = status)
    }.toList()

    private fun text(cell: String): String = SPACES.replace(decode(TAG.replace(cell, " ")).replace(' ', ' '), " ").trim()

    private fun decode(s: String): String = ENTITY.replace(s) { m ->
        val e = m.groupValues[1]
        val out: String? = when {
            e.startsWith("#x") -> e.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
            e.startsWith("#") -> e.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) }
            else -> when (e) {
                "nbsp" -> " "
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "ndash" -> "–"
                "mdash" -> "\u2014"
                else -> null
            }
        }
        out ?: m.value
    }
}

private val JSON = Json { isLenient = true; ignoreUnknownKeys = true }

private fun parseJson(body: String): JsonElement = JSON.parseToJsonElement(body)
private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
private fun JsonElement?.arr(): JsonArray? = this as? JsonArray
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.doubleOrNull != null }?.contentOrNull
private fun JsonElement?.num(): Double? = (this as? JsonPrimitive)?.doubleOrNull ?: str()?.trim()?.toDoubleOrNull()
private fun JsonElement?.bool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

private fun minutes(v: Double?): Int? = v?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 }?.let { Math.round(it).toInt() }

private fun figure(name: String, serves: String?, kind: CheckpointKind, v: Double?): Checkpoint {
    val m = minutes(v)
    return Checkpoint(name, serves, kind, m, m, if (m != null) CheckpointStatus.OPEN else CheckpointStatus.UNKNOWN)
}

/** Dublin: `{"T1":"19","T2":"10"}`, one minute figure per terminal. */
internal object DublinParser {
    private val KEY = Regex("""T(\d+)""")

    fun parse(body: String): List<Checkpoint> = (parseJson(body).obj() ?: return emptyList()).entries.mapNotNull { (k, v) ->
        val t = KEY.matchEntire(k.trim()) ?: return@mapNotNull null
        val name = "Terminal ${t.groupValues[1]}"
        figure(name, name, CheckpointKind.SECURITY, v.num())
    }
}

/**
 * Frankfurt: `{"data":[{"ps","h","st","kat","status"}...]}`. Keeps the security checkpoints (`kat` "Security
 * checkpoint") and the passport controls, drops transfer-control and other categories. `status` is a phrase
 * ("max. 5 minutes", "10-20 minutes", "min. of 30 minutes", "closed").
 */
internal object FrankfurtParser {
    fun parse(body: String): List<Checkpoint> {
        val data = parseJson(body).obj()?.get("data").arr() ?: return emptyList()
        return data.mapNotNull { el ->
            val o = el.obj() ?: return@mapNotNull null
            val kat = o["kat"].str()?.trim()?.lowercase().orEmpty()
            val kind = when {
                kat.startsWith("security") -> CheckpointKind.SECURITY
                kat.startsWith("passport") -> CheckpointKind.PASSPORT
                else -> return@mapNotNull null
            }
            val concourse = o["h"].str()?.trim()?.takeIf { it.isNotEmpty() }?.let { "Concourse $it" }
            val first = o["ps"].str().orEmpty().lines().firstOrNull()?.trim().orEmpty()
            val name = first.ifEmpty { concourse ?: o["id"].str().orEmpty() }.ifEmpty { return@mapNotNull null }
            val ok = o["st"].str()?.trim()?.equals("ok", ignoreCase = true) ?: true
            val w = if (ok) WaitText.parse(o["status"].str().orEmpty()) else null
            val status = when {
                w == null -> CheckpointStatus.UNKNOWN
                w.closed -> CheckpointStatus.CLOSED
                else -> CheckpointStatus.OPEN
            }
            Checkpoint(name, concourse, kind, w?.min, w?.max, status)
        }
    }
}

/**
 * Salt Lake City: `rightnow` is the live minutes for the main screening; `precheck_checkpoints` maps terminal to
 * checkpoint to "Closed" or open text (no minutes, so those rows carry a status only).
 */
internal object SaltLakeParser {
    fun parse(body: String): List<Checkpoint> {
        val o = parseJson(body).obj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        minutes(o["rightnow"].num())?.let { out += figure("Security", "All terminals", CheckpointKind.SECURITY, it.toDouble()) }
        o["precheck_checkpoints"].obj()?.forEach { (terminal, cps) ->
            cps.obj()?.forEach { (cp, state) ->
                val s = state.str()?.trim()?.lowercase()
                val status = when {
                    s == null -> CheckpointStatus.UNKNOWN
                    "closed" in s -> CheckpointStatus.CLOSED
                    "open" in s -> CheckpointStatus.OPEN
                    else -> CheckpointStatus.UNKNOWN
                }
                out += Checkpoint("$terminal $cp PreCheck", terminal, CheckpointKind.SECURITY_PRECHECK, status = status)
            }
        }
        return out
    }
}

/** Detroit: `[{"Name":"Evans","WaitTime":0},...]`, minutes per checkpoint. */
internal object DetroitParser {
    fun parse(body: String): List<Checkpoint> = (parseJson(body).arr() ?: return emptyList()).mapNotNull { el ->
        val o = el.obj() ?: return@mapNotNull null
        val name = o["Name"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        figure(name, null, CheckpointKind.SECURITY, o["WaitTime"].num())
    }
}

/**
 * Cleveland: `[{"field_json":{"a":"low","b":"low","c":"low","apre":false,...}}]`, a word per checkpoint and no
 * minutes. The `*pre` flags are not read: their meaning is not documented.
 */
internal object ClevelandParser {
    private val KEY = Regex("""[a-z]""")

    fun parse(body: String): List<Checkpoint> {
        val f = parseJson(body).arr()?.firstOrNull().obj()?.get("field_json").obj() ?: return emptyList()
        return f.entries.filter { KEY.matches(it.key) }.sortedBy { it.key }.mapNotNull { (k, v) ->
            val word = v.str()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            Checkpoint("Checkpoint ${k.uppercase()}", null, CheckpointKind.SECURITY, status = CheckpointStatus.OPEN, note = word)
        }
    }
}

/**
 * Portland: `WaitTimes` rows (`CounterName` "NorthGeneral" or "SouthPrecheck", `EstimatedDwell` in minutes) and a
 * `<North|South>CheckpointClosed` flag with open and close times. `PredictedDwell` and `DisplayText` are not
 * read: their units are not documented.
 */
internal object PortlandParser {
    private val NAME = Regex("""(North|South|East|West|Central)?(.*)""")
    private val CLOCK = Regex("""T(\d{2}:\d{2})""")
    private val CAMEL = Regex("""(?<=[a-z])(?=[A-Z])""")

    fun parse(body: String): List<Checkpoint> {
        val o = parseJson(body).obj() ?: return emptyList()
        val rows = o["WaitTimes"].arr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val r = el.obj() ?: return@mapNotNull null
            val raw = r["CounterName"].str()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val m = NAME.matchEntire(raw)!!
            val side = m.groupValues[1]
            val lane = m.groupValues[2].trim()
            val pre = lane.contains("precheck", ignoreCase = true)
            val laneLabel = if (pre) "PreCheck" else CAMEL.replace(lane, " ").ifEmpty { "Security" }
            val name = if (side.isEmpty()) laneLabel else "$side $laneLabel"
            val closed = side.isNotEmpty() && o["${side}CheckpointClosed"].bool() == true
            val hours = if (side.isEmpty()) null else {
                val a = CLOCK.find(o["${side}CheckpointOpenTime"].str().orEmpty())?.groupValues?.get(1)
                val b = CLOCK.find(o["${side}CheckpointCloseTime"].str().orEmpty())?.groupValues?.get(1)
                if (a != null && b != null) "$a–$b" else null
            }
            val kind = if (pre) CheckpointKind.SECURITY_PRECHECK else CheckpointKind.SECURITY
            val c = figure(name, side.ifEmpty { null }, kind, r["EstimatedDwell"].num())
            if (closed) c.copy(minMinutes = null, maxMinutes = null, status = CheckpointStatus.CLOSED, hours = hours) else c.copy(hours = hours)
        }
    }
}

/** Tries [primary] first; if it returns null or all checkpoints have no data (e.g. CATSA "Not available"), falls back to [secondary]. */
internal class FallbackAdapter(
    private val primary: AirportAdapter,
    private val secondary: AirportAdapter,
) : AirportAdapter {
    override val source: String get() = primary.source
    override fun needsPage(iata: String): Boolean = primary.needsPage(iata) && secondary.needsPage(iata)
    override suspend fun fetch(iata: String): AirportWait? {
        val first = primary.fetch(iata)
        if (first != null && !first.noData) return first
        return secondary.fetch(iata) ?: first
    }
}

/** Calgary International Airport (`yyc.com/en-us/flights/security-screening`) HTML table fallback when CATSA reports "Not available". */
internal object YycParser {
    private val ROW = Regex("""<tr\b[^>]*>(.*?)</tr>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CELL = Regex("""<td\b[^>]*>(.*?)</td>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val TAG = Regex("""<[^>]*>""")
    private val SPACES = Regex("""\s+""")

    fun parse(html: String): List<Checkpoint> = ROW.findAll(html).mapNotNull { row ->
        val cells = CELL.findAll(row.groupValues[1]).map {
            SPACES.replace(TAG.replace(it.groupValues[1], " ").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace('\u00A0', ' '), " ").trim()
        }.toList()
        if (cells.size < 3 || cells[1].isEmpty()) return@mapNotNull null
        val serves = cells[0].takeIf { it.isNotEmpty() }
        val name = cells[1]
        val w = WaitText.parse(cells[2])
        val statusWord = cells.getOrNull(3)?.uppercase().orEmpty()
        val hours = cells.getOrNull(4)?.takeIf { it.isNotEmpty() }
        val status = when {
            w?.closed == true || "CLOSED" in statusWord -> CheckpointStatus.CLOSED
            w != null || "NORMAL" in statusWord || "BUSY" in statusWord -> CheckpointStatus.OPEN
            else -> CheckpointStatus.UNKNOWN
        }
        Checkpoint(name = name, serves = serves, kind = CheckpointKind.SECURITY, minMinutes = w?.min, maxMinutes = w?.max, status = status, hours = hours)
    }.toList()
}

/** The registry: IATA code to adapter. Add a source by adding a row; nothing is keyed to one city. */
object AirportAdapters {
    fun default(
        fetcher: AirportFetcher = AirportFetcher(),
        clock: () -> Long = System::currentTimeMillis,
    ): Map<String, AirportAdapter> {
        val map = LinkedHashMap<String, AirportAdapter>()
        val catsa = UrlAdapter(
            "catsa-acsta.gc.ca", fetcher, clock,
            { c -> CATSA_SLUGS[c]?.let { "https://www.catsa-acsta.gc.ca/en/airport/$it" } },
            CatsaParser::parse,
        )
        CATSA_SLUGS.keys.forEach { map[it] = catsa }
        val yycDirect = KeyedUrlAdapter(
            "yyc.com", fetcher, clock,
            { if (it == "YYC") KeyedRequest.Get("https://www.yyc.com/en-us/flights/security-screening", mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36", "Accept-Language" to "en-US,en;q=0.9")) else null },
            YycParser::parse,
        )
        map["YYC"] = FallbackAdapter(catsa, yycDirect)
        fun single(iata: String, source: String, url: String, parse: (String) -> List<Checkpoint>) {
            map[iata] = UrlAdapter(source, fetcher, clock, { if (it == iata) url else null }, parse)
        }
        single("DUB", "api.dublinairport.com", "https://api.dublinairport.com/dap/get-security-times", DublinParser::parse)
        single("FRA", "frankfurt-airport.com", "https://www.frankfurt-airport.com/wartezeiten/appres/rest/waz?lang=en", FrankfurtParser::parse)
        single("SLC", "slcairport.com", "https://slcairport.com/ajaxtsa/waittimes", SaltLakeParser::parse)
        single("DTW", "metroairport.com", "https://proxy.metroairport.com/SkyFiiTSAProxy.ashx", DetroitParser::parse)
        single("PDX", "pdx.com", "https://www.pdx.com/TSAWaitTimesRefresh", PortlandParser::parse)
        single("CLE", "clevelandairport.com", "https://www.clevelandairport.com/tsa-wait-times-api", ClevelandParser::parse)
        registerKeyedAirports(map, fetcher, clock)
        registerJsonAirports(map, fetcher, clock)
        registerGlobalAirports(map, fetcher, clock)
        registerHtmlAirports(map, fetcher, clock)
        registerSecondaryAirports(map, fetcher, clock)
        return map
    }
}
