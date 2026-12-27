package app.vela.core.airport

import app.vela.core.config.CalibrationStore
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.ceil

/**
 * Adapters for sources that need constant request headers or a POST body. Nine airports' services want the value their own web page sends
 * to every visitor. None is in the code: each is read from that page when needed ([PageValueAdapter]), and [AirportKeys] can carry one
 * in the remote settings.
 */
internal object AirportKeys {
    /** Replaced by a test. */
    @Volatile var read: () -> Map<String, String> = { CalibrationStore.latest.airportWaitKeys }

    /** The key of an airport's service (`airportWaitKeys`, SPEC 11), or null. */
    fun of(iata: String): String? = read()[iata]?.ifBlank { null }
}

/** One request for [KeyedUrlAdapter]: a GET with constant headers, or a POST with a text body. */
internal sealed class KeyedRequest {
    data class Get(val url: String, val headers: Map<String, String> = emptyMap()) : KeyedRequest()
    data class Post(val url: String, val body: String, val contentType: String, val headers: Map<String, String> = emptyMap()) : KeyedRequest()
}

/** Like [UrlAdapter], but the request may carry constant headers or be a POST. Never throws except cancellation. */
internal class KeyedUrlAdapter(
    override val source: String,
    private val fetcher: AirportFetcher,
    private val clock: () -> Long,
    private val requestFor: (String) -> KeyedRequest?,
    private val parse: (body: String) -> List<Checkpoint>,
) : AirportAdapter {
    override suspend fun fetch(iata: String): AirportWait? {
        val code = iata.trim().uppercase()
        val req = requestFor(code) ?: return null
        val body = when (req) {
            is KeyedRequest.Get -> fetcher.get(req.url, req.headers)
            is KeyedRequest.Post -> fetcher.post(req.url, req.body, req.contentType, req.headers)
        } ?: return null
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

private val K_JSON = Json { isLenient = true; ignoreUnknownKeys = true }

private fun kJson(body: String): JsonElement? = try {
    K_JSON.parseToJsonElement(body)
} catch (e: Exception) {
    null
}

private fun JsonElement?.kObj(): JsonObject? = this as? JsonObject
private fun JsonElement?.kArr(): JsonArray? = this as? JsonArray
private fun JsonElement?.kStr(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.doubleOrNull != null }?.contentOrNull
private fun JsonElement?.kNum(): Double? = (this as? JsonPrimitive)?.doubleOrNull ?: kStr()?.trim()?.toDoubleOrNull()
private fun JsonElement?.kBool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

/** Minutes from a minute figure; null when absent, negative, or absurd. */
private fun kMin(v: Double?): Int? = v?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 }?.let { Math.round(it).toInt() }

/** Minutes from a second figure, rounded up; null when absent, negative, or absurd. */
private fun kCeilMin(seconds: Double?): Int? =
    seconds?.takeIf { it.isFinite() && it >= 0 && it < 24 * 3600 }?.let { ceil(it / 60.0).toInt() }

/**
 * The .mobi vendor family (DFW `data.wait_times`, CVG `data.checkpoints`, same shape at CLT/MCO): one row per
 * gate and lane, waits in seconds. Priority lanes keep their name and map to SECURITY; a closed row is CLOSED
 * with no minutes; a row the source marks not displayable is a stale ghost and is skipped.
 */
internal object MobiParser {
    /** An open row whose figure is older than this is a dead sensor, not a wait. */
    private const val STALE_MS = 6 * 60 * 60 * 1000L

    fun parse(body: String, nowMs: Long = 0L): List<Checkpoint> {
        val data = kJson(body).kObj()?.get("data").kObj() ?: return emptyList()
        val rows = data["wait_times"].kArr() ?: data["checkpoints"].kArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            val atSeconds = o["lastUpdatedTimestamp"].kNum()
            val stale = atSeconds != null && nowMs - atSeconds * 1000 > STALE_MS
            if (stale && o["isOpen"].kBool() != false) null else row(o)
        }
    }

    private fun row(o: JsonObject): Checkpoint? {
        if (o["isDisplayable"].kBool() == false) return null
        val gate = o["name"].kStr()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lane = o["lane"].kStr()?.trim().orEmpty()
        val attrs = o["attributes"].kObj()
        val attrList = o["attributes"].kArr()
        val fis = lane.equals("FIS", ignoreCase = true) ||
            attrList?.any { it.kStr()?.trim().equals("fis", ignoreCase = true) == true } == true
        val pre = !fis && (lane.contains("pre", ignoreCase = true) ||
            attrs?.get("preCheck").kBool() == true ||
            gate.contains("precheck", ignoreCase = true) ||
            gate.contains("pre-check", ignoreCase = true) ||
            gate.contains("TSA-Pre", ignoreCase = true))
        val lower = gate.lowercase(java.util.Locale.ROOT)
        val name = when {
            pre && "pre" !in lower -> "$gate PreCheck"
            lane.equals("Priority", ignoreCase = true) && "priority" !in lower -> "$gate Priority"
            else -> gate
        }
        val kind = when {
            fis -> CheckpointKind.PASSPORT
            pre -> CheckpointKind.SECURITY_PRECHECK
            else -> CheckpointKind.SECURITY
        }
        if (o["isOpen"].kBool() == false) return Checkpoint(name, kind = kind, status = CheckpointStatus.CLOSED)
        val a = kCeilMin(o["minWaitSeconds"].kNum())
        val b = kCeilMin(o["maxWaitSeconds"].kNum())
        val mn: Int?
        val mx: Int?
        if (a != null || b != null) {
            mn = if (a != null && b != null) minOf(a, b) else a ?: b
            mx = if (a != null && b != null) maxOf(a, b) else a ?: b
        } else {
            val w = kCeilMin(o["waitSeconds"].kNum())
            mn = w
            mx = w
        }
        val open = o["isOpen"].kBool()
        val status = when {
            mn != null || mx != null -> CheckpointStatus.OPEN
            open == true -> CheckpointStatus.OPEN
            else -> CheckpointStatus.UNKNOWN
        }
        return Checkpoint(name, kind = kind, minMinutes = mn, maxMinutes = mx, status = status)
    }
}

/**
 * Pittsburgh (ACAA): one row per queue at a single checkpoint, waits in minutes. CLEAR is skipped (no existing
 * kind fits it); Priority maps to SECURITY and keeps its name.
 */
internal object PitParser {
    fun parse(body: String): List<Checkpoint> {
        val rows = kJson(body).kArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            if (o["canDisplayData"].kBool() == false) return@mapNotNull null
            val q = o["queueName"].kStr()?.trim().orEmpty()
            val (name, kind) = when (q.lowercase()) {
                "standard" -> "Standard" to CheckpointKind.SECURITY
                "precheck", "pre-check", "tsa pre", "tsa-pre" -> "PreCheck" to CheckpointKind.SECURITY_PRECHECK
                "priority" -> "Priority" to CheckpointKind.SECURITY
                else -> return@mapNotNull null
            }
            if (o["status"].kStr()?.trim().equals("Closed", ignoreCase = true)) {
                Checkpoint(name, kind = kind, status = CheckpointStatus.CLOSED)
            } else {
                val m = kMin(o["waitTime"].kNum())
                val st = o["status"].kStr()?.trim()
                val status = if (m == null && !st.equals("Open", ignoreCase = true)) CheckpointStatus.UNKNOWN else CheckpointStatus.OPEN
                Checkpoint(name, kind = kind, minMinutes = m, maxMinutes = m, status = status)
            }
        }
    }
}

/**
 * Miami (SITA): `current[]` mixes ghost rows from past years into the live batch. A row counts as today's only
 * when its local date is the newest local date in the same reply; only today's Open rows are kept. CLEAR rows
 * are skipped.
 */
internal object MiaParser {
    private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")
    private const val STALE_AFTER_MS = 24L * 60 * 60 * 1000

    fun parse(body: String): List<Checkpoint> = parse(body, Long.MAX_VALUE)

    fun parse(body: String, nowMs: Long): List<Checkpoint> {
        val rows = kJson(body).kObj()?.get("current").kArr() ?: return emptyList()
        val dated = rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            val date = o["localTime"].kStr()?.trim()?.take(10)?.takeIf { DATE.matches(it) } ?: return@mapNotNull null
            o to date
        }
        val today = dated.maxOfOrNull { it.second } ?: return emptyList()
        return dated.filter { it.second == today }.mapNotNull { (o, _) ->
            if (nowMs != Long.MAX_VALUE) {
                val rowMs = instantMs(o)
                if (rowMs != null && nowMs - rowMs > STALE_AFTER_MS) return@mapNotNull null
            }
            if (!o["status"].kStr()?.trim().equals("Open", ignoreCase = true)) return@mapNotNull null
            val queue = o["queueName"].kStr()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            if (queue.contains("Clear", ignoreCase = true)) return@mapNotNull null
            val kind = if (queue.contains("Pre", ignoreCase = true)) CheckpointKind.SECURITY_PRECHECK else CheckpointKind.SECURITY
            val a = kMin(o["projectedMinWaitMinutes"].kNum())
            val b = kMin(o["projectedMaxWaitMinutes"].kNum())
            val mn = if (a != null && b != null) minOf(a, b) else a ?: b
            val mx = if (a != null && b != null) maxOf(a, b) else a ?: b
            Checkpoint(queue, kind = kind, minMinutes = mn, maxMinutes = mx, status = CheckpointStatus.OPEN)
        }
    }

    private fun instantMs(o: JsonObject): Long? {
        o["time"].kStr()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            try {
                return java.time.Instant.parse(it).toEpochMilli()
            } catch (_: Exception) { }
        }
        o["localTime"].kStr()?.trim()?.takeIf { it.isNotEmpty() }?.let {
            try {
                return java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli()
            } catch (_: Exception) { }
        }
        return null
    }
}

/**
 * Heathrow: one row per terminal (and per North/South area at Terminal 5), minute ranges in
 * `queueMeasurements`, flagged stale rows skipped. A minimum of -1 is the "<5" sentinel and reads as 0.
 */
internal object LhrParser {
    private val FALLBACK_RANGE = Regex("""(?<![\d-])(\d+)\s*[-–\u2014]\s*(\d+)(?!\d)""")
    private val FALLBACK_MAX = Regex("""(?:<|\bup to\b|\bunder\b|\bless than\b|\bmax\.?)\s*(?:of\s*)?(?<![\d-])(\d+)(?!\d)""", RegexOption.IGNORE_CASE)
    private val FALLBACK_ONE = Regex("""(?<![\d-])(\d+)(?!\d)""")

    private fun fallback(text: String): Pair<Int, Int>? {
        val t = text.trim()
        if (t.isEmpty() || "closed" in t.lowercase()) return null
        fun bounded(v: Int?): Int? = v?.takeIf { it in 0..(24 * 60) }
        FALLBACK_RANGE.find(t)?.let { m ->
            val a = bounded(m.groupValues[1].toIntOrNull()) ?: return null
            val b = bounded(m.groupValues[2].toIntOrNull()) ?: return null
            return minOf(a, b) to maxOf(a, b)
        }
        FALLBACK_MAX.find(t)?.let { m ->
            val v = bounded(m.groupValues[1].toIntOrNull()) ?: return null
            return 0 to v
        }
        val v = bounded(FALLBACK_ONE.find(t)?.groupValues?.get(1)?.toIntOrNull()) ?: return null
        return v to v
    }

    fun parse(body: String): List<Checkpoint> {
        val rows = kJson(body).kArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            if (o["isDataStale"].kBool() == true) return@mapNotNull null
            val facility = o["checkpointFacility"].kObj() ?: return@mapNotNull null
            val term = facility["terminalFacility"].kObj()?.get("code").kStr()?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val area = facility["area"].kStr()?.trim().orEmpty()
            val areaLabel = when (area.uppercase()) {
                "N" -> "North"
                "S" -> "South"
                "" -> null
                else -> area
            }
            val type = facility["checkpointFacilityType"].kObj()?.get("code").kStr()?.trim().orEmpty()
            val typeLabel = if (type.equals("securityConnections", ignoreCase = true)) "Connections" else null
            val name = listOfNotNull("Terminal $term", areaLabel, typeLabel).joinToString(" ")
            var mn: Int? = null
            var mx: Int? = null
            o["queueMeasurements"].kArr()?.forEach { mEl ->
                val m = mEl.kObj() ?: return@forEach
                val v = m["value"].kNum()
                when (m["name"].kStr()?.trim()) {
                    "minimumWaitTime" -> mn = when {
                        v == null -> null
                        v == -1.0 -> 0
                        else -> kMin(v)
                    }
                    "maximumWaitTime" -> mx = kMin(v)
                }
            }
            val rangeText = o["waitTimeRangeMinutes"].kStr().orEmpty()
            if (mx == null) {
                fallback(rangeText)?.let { (a, b) ->
                    mn = a
                    mx = b
                }
            }
            if ("closed" in rangeText.lowercase()) {
                return@mapNotNull Checkpoint(name, "Terminal $term", CheckpointKind.SECURITY, status = CheckpointStatus.CLOSED)
            }
            if (mx == null) mn = null
            if (mn != null && mx != null && mn > mx) {
                val t = mn
                mn = mx
                mx = t
            }
            val status = if (mn != null || mx != null) CheckpointStatus.OPEN else CheckpointStatus.UNKNOWN
            Checkpoint(name, "Terminal $term", CheckpointKind.SECURITY, mn, mx, status)
        }
    }
}

/** Istanbul: three minute figures (busiest entrance each) for the gate, passport and domestic queues. */
internal object IstParser {
    fun parse(body: String): List<Checkpoint> {
        val root = kJson(body).kObj() ?: return emptyList()
        if (root["status"].kBool() == false) return emptyList()
        val r = root["result"].kObj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        fun add(valueKey: String, nameKey: String, fallback: String, suffix: String, kind: CheckpointKind) {
            val m = kMin(r[valueKey].kNum()) ?: return
            val label = r[nameKey].kStr()?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it $suffix" } ?: fallback
            out += Checkpoint(label, kind = kind, minMinutes = m, maxMinutes = m, status = CheckpointStatus.OPEN)
        }
        add("gateWaitTime", "gateWaitTimeName", "Security", "Security", CheckpointKind.SECURITY)
        add("passQueueWaitTime", "passQueueWaitTimeName", "Passport control", "Passport", CheckpointKind.PASSPORT)
        add("domQueueWaitTime", "domQueueWaitTimeName", "Domestic departures", "Domestic", CheckpointKind.SECURITY)
        return out
    }
}

/** Taoyuan: one average security wait in minutes per departure terminal. */
internal object TpeParser {
    fun parse(body: String): List<Checkpoint> {
        val rows = kJson(body).kObj()?.get("data").kObj()?.get("dataset").kArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            val direction = o["arrivalOrDeparture"].kStr()?.trim()
            if (direction != null && !direction.equals("D", ignoreCase = true)) return@mapNotNull null
            val term = o["terminal"].kStr()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val name = "Terminal ${term.removePrefix("T").removePrefix("t")}"
            val m = kMin(o["averageSecurityWaitTime"].kNum())
            Checkpoint(name, name, CheckpointKind.SECURITY, m, m, if (m != null) CheckpointStatus.OPEN else CheckpointStatus.UNKNOWN)
        }
    }
}

/** Port Authority (JFK/LGA/EWR): per-checkpoint minutes; a closed row is CLOSED, an open row with no available figure carries no minutes. */
internal object PaParser {
    fun parse(body: String): List<Checkpoint> {
        val rows = kJson(body).kObj()?.get("data").kObj()?.get("securityWaitTimes").kArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            val term = o["terminal"].kStr()?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val gate = o["gate"].kStr()?.trim().orEmpty()
            val name = if (gate.isEmpty() || gate.equals("All Gates", ignoreCase = true)) "Terminal $term" else "Terminal $term Gates $gate"
            val kind = if (o["queueType"].kStr()?.trim().equals("TSAPre", ignoreCase = true)) {
                CheckpointKind.SECURITY_PRECHECK
            } else {
                CheckpointKind.SECURITY
            }
            when {
                o["isOpen"].kBool() == false -> Checkpoint(name, kind = kind, status = CheckpointStatus.CLOSED)
                o["isWaitTimeAvailable"].kBool() == true -> {
                    val m = kMin(o["waitTime"].kNum())
                    Checkpoint(name, kind = kind, minMinutes = m, maxMinutes = m, status = CheckpointStatus.OPEN)
                }
                else -> Checkpoint(name, kind = kind, status = CheckpointStatus.OPEN)
            }
        }
    }
}

/** The lz-string `compressToEncodedURIComponent` compressor (the Port Authority body format), ASCII input. */
internal object LzString {
    private const val KEY = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+-$"

    fun compressToEncodedURIComponent(input: String): String {
        if (input.isEmpty()) return ""
        val out = StringBuilder()
        val dict = HashMap<String, Int>()
        val toCreate = HashSet<String>()
        var enlargeIn = 2
        var dictSize = 3
        var numBits = 2
        var dataVal = 0
        var dataPos = 0

        fun emit(valueIn: Int, nbits: Int) {
            var value = valueIn
            repeat(nbits) {
                dataVal = (dataVal shl 1) or (value and 1)
                if (dataPos == 5) {
                    dataPos = 0
                    out.append(KEY[dataVal])
                    dataVal = 0
                } else {
                    dataPos++
                }
                value = value shr 1
            }
        }

        fun emitW(w: String) {
            if (w in toCreate) {
                val cc = w[0].code
                if (cc < 256) {
                    emit(0, numBits)
                    emit(cc, 8)
                } else {
                    emit(1, numBits)
                    emit(cc, 16)
                }
                enlargeIn--
                if (enlargeIn == 0) {
                    enlargeIn = 1 shl numBits
                    numBits++
                }
                toCreate.remove(w)
            } else {
                emit(dict.getValue(w), numBits)
            }
            enlargeIn--
            if (enlargeIn == 0) {
                enlargeIn = 1 shl numBits
                numBits++
            }
        }

        var w = ""
        for (ch in input) {
            val c = ch.toString()
            if (c !in dict) {
                dict[c] = dictSize++
                toCreate.add(c)
            }
            val wc = w + c
            if (wc in dict) {
                w = wc
            } else {
                emitW(w)
                dict[wc] = dictSize++
                w = c
            }
        }
        if (w.isNotEmpty()) emitW(w)
        emit(2, numBits)
        while (true) {
            dataVal = dataVal shl 1
            if (dataPos == 5) {
                out.append(KEY[dataVal])
                break
            }
            dataPos++
        }
        return out.toString()
    }
}

/** The Port Authority GraphQL request: the compressed body varies only by the airport code in `variables`. */
internal object PaGraphql {
    private val QUERY: String =
        "query GetSecurityWaitTimes(\$airportCode: String!, \$terminal: String) {\n" +
            "  securityWaitTimes(airportCode: \$airportCode, terminal: \$terminal) {\n" +
            "    title\n    terminal\n    gate\n    checkPoint\n    queueType\n    isOpen\n" +
            "    waitTime\n    isWaitTimeAvailable\n    status\n    lastUpdated\n  }\n}\n"

    fun payload(airportCode: String): String =
        "{\"operationName\":\"GetSecurityWaitTimes\",\"query\":${jsonString(QUERY)},\"variables\":{\"airportCode\":${jsonString(airportCode)}}}"

    fun body(airportCode: String): String = LzString.compressToEncodedURIComponent(payload(airportCode))

    private fun jsonString(s: String): String {
        val b = StringBuilder(s.length + 2)
        b.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> b.append("\\\"")
                '\\' -> b.append("\\\\")
                '\n' -> b.append("\\n")
                '\r' -> b.append("\\r")
                '\t' -> b.append("\\t")
                else -> if (ch.code < 0x20) b.append("\\u%04x".format(ch.code)) else b.append(ch)
            }
        }
        b.append('"')
        return b.toString()
    }
}

/** Taipei's calendar date (UTC+8, no phone time zone) for instant [nowMs], as `YYYY-MM-DD`. */
internal fun taipeiDate(nowMs: Long): String {
    val days = Math.floorDiv(nowMs + 8L * 3_600_000L, 86_400_000L)
    val z = days + 719_468L
    val era = Math.floorDiv(z, 146_097L)
    val doe = z - era * 146_097L
    val yoe = (doe - doe / 1_460L + doe / 36_524L - doe / 146_096L) / 365L
    val y = yoe + era * 400L
    val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
    val mp = (5L * doy + 2L) / 153L
    val d = doy - (153L * mp + 2L) / 5L + 1L
    val m = if (mp < 10L) mp + 3L else mp - 9L
    val year = if (m <= 2L) y + 1L else y
    fun pad(v: Long, n: Int): String = v.toString().padStart(n, '0')
    return "${pad(year, 4)}-${pad(m, 2)}-${pad(d, 2)}"
}

/**
 * Denver (DEN): array of checkpoints (`title`, `location`, `lanes[]`). Skips hidden lanes and CLEAR rows.
 * `wait_time` is a minute range ("17-21"); `opening_info` is kept as hours.
 */
internal object DenParser {
    fun parse(body: String): List<Checkpoint> {
        val rows = kJson(body).kArr() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        for (el in rows) {
            val cp = el.kObj() ?: continue
            val title = cp["title"].kStr()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val serves = cp["location"].kStr()?.trim()?.takeIf { it.isNotEmpty() }
            val lanes = cp["lanes"].kArr() ?: continue
            for (lEl in lanes) {
                val lane = lEl.kObj() ?: continue
                if (lane["hide_lane"].kBool() == true) continue
                val laneTitle = lane["title"].kStr()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val low = laneTitle.lowercase(java.util.Locale.ROOT)
                if ("clear" in low) continue
                val pre = "pre" in low
                val kind = if (pre) CheckpointKind.SECURITY_PRECHECK else CheckpointKind.SECURITY
                val name = "$title $laneTitle"
                val hours = lane["opening_info"].kStr()?.trim()?.takeIf { it.isNotEmpty() }
                if (lane["closed"].kBool() == true) {
                    out += Checkpoint(name, serves, kind, status = CheckpointStatus.CLOSED, hours = hours)
                    continue
                }
                val w = WaitText.parse(lane["wait_time"].kStr().orEmpty())
                val status = when {
                    w == null -> CheckpointStatus.UNKNOWN
                    w.closed -> CheckpointStatus.CLOSED
                    else -> CheckpointStatus.OPEN
                }
                out += Checkpoint(name, serves, kind, w?.min, w?.max, status, hours = hours)
            }
        }
        return out
    }
}

/**
 * Dusseldorf (DUS): `{"data":[{"name":"Sicherheitskontrolle A","waitingTime":0,"gateTerminal":"A"}]}`.
 * Requires `X-Requested-With: XMLHttpRequest`.
 */
internal object DusParser {
    fun parse(body: String): List<Checkpoint> {
        val root = kJson(body).kObj() ?: return emptyList()
        if (root["hasError"].kBool() == true) return emptyList()
        val rows = root["data"].kArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            val gate = o["gateTerminal"].kStr()?.trim()?.takeIf { it.isNotEmpty() }
            val rawName = o["name"].kStr()?.trim()?.takeIf { it.isNotEmpty() }
            val name = if (gate != null) "Security $gate" else rawName ?: return@mapNotNull null
            val serves = gate?.let { "Concourse $it" }
            val m = kMin(o["waitingTime"].kNum())
            val status = if (m != null) CheckpointStatus.OPEN else CheckpointStatus.UNKNOWN
            Checkpoint(name, serves, CheckpointKind.SECURITY, m, m, status)
        }
    }
}

/**
 * Bengaluru (BLR): `{"data":{"T1DS_Left":{"Queue":{"WaitDisplay":120}},...},"metadata":{"units":{"WaitDisplay":"seconds"}}}`.
 * Security keys start with `T<n>DS` (domestic) or `T<n>IS` (international); `T<n>IM`/`T<n>EM` are passport control.
 * WaitDisplay is in seconds and rounded up to whole minutes.
 */
internal object BlrParser {
    private val KEY = Regex("""^T(\d+)(DS|IS|IM|EM)(.*)$""", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Checkpoint> {
        val data = kJson(body).kObj()?.get("data").kObj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        for ((key, el) in data.entries) {
            val match = KEY.matchEntire(key.trim()) ?: continue
            val term = match.groupValues[1]
            val kindCode = match.groupValues[2].uppercase(java.util.Locale.ROOT)
            val tail = match.groupValues[3].replace('_', ' ').trim()
            val side = when {
                tail.contains("left", ignoreCase = true) -> " Left"
                tail.contains("right", ignoreCase = true) -> " Right"
                else -> ""
            }
            val (label, serves, kind) = when (kindCode) {
                "DS" -> Triple("Terminal $term Domestic$side", "Terminal $term Domestic", CheckpointKind.SECURITY)
                "IS" -> Triple("Terminal $term International$side", "Terminal $term International", CheckpointKind.SECURITY)
                "IM" -> Triple("Terminal $term Immigration$side", "Terminal $term", CheckpointKind.PASSPORT)
                "EM" -> Triple("Terminal $term Emigration$side", "Terminal $term", CheckpointKind.PASSPORT)
                else -> continue
            }
            val queue = el.kObj()?.get("Queue").kObj() ?: continue
            val waitSec = queue["WaitDisplay"].kNum() ?: continue
            val mins = kCeilMin(waitSec) ?: continue
            out += Checkpoint(label, serves, kind, mins, mins, CheckpointStatus.OPEN)
        }
        return out
    }
}

/**
 * Tokyo Haneda (HND) Terminal 2 domestic security checkpoints via ANA's public VACAN feed.
 * Maps the four gate hashes to Terminal 2 Gate A through D; closed rows mark CLOSED, numeric text reads minutes,
 * and qualitative VACAN states map to low/medium/high.
 */
internal object HndVacanParser {
    private val GATES = linkedMapOf(
        "arZaoa93" to "Terminal 2 Gate A",
        "vrEkLdXV" to "Terminal 2 Gate B",
        "pnyyADnP" to "Terminal 2 Gate C",
        "jX5BmL9N" to "Terminal 2 Gate D",
    )

    val URL: String =
        "https://vshield.vacan.com/pages.adapter.api/v1/places/${GATES.keys.joinToString(",")}/vacancies?language=en"

    fun parse(body: String): List<Checkpoint> {
        val rows = kJson(body).kArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.kObj() ?: return@mapNotNull null
            val hash = o["placeIdHash"].kStr()?.trim() ?: return@mapNotNull null
            val name = GATES[hash] ?: return@mapNotNull null
            val st = o["status"].kObj() ?: return@mapNotNull null
            val state = st["state"].kStr()?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
            val text = st["text"].kStr()?.trim().orEmpty()
            if (state == "closed" || "closed" in text.lowercase(java.util.Locale.ROOT)) {
                return@mapNotNull Checkpoint(name, "Terminal 2 Domestic", CheckpointKind.SECURITY, status = CheckpointStatus.CLOSED)
            }
            val parsed = WaitText.parse(text)
            if (parsed != null && !parsed.closed) {
                return@mapNotNull Checkpoint(name, "Terminal 2 Domestic", CheckpointKind.SECURITY, parsed.min, parsed.max, CheckpointStatus.OPEN)
            }
            val note = when (state) {
                "vacant", "empty", "available", "low" -> "low"
                "busy", "crowded", "slightly_crowded", "medium", "moderate" -> "medium"
                "full", "very_crowded", "high", "heavy" -> "high"
                else -> null
            }
            val status = if (note != null) CheckpointStatus.OPEN else CheckpointStatus.UNKNOWN
            Checkpoint(name, "Terminal 2 Domestic", CheckpointKind.SECURITY, status = status, note = note)
        }
    }
}

/** Registers every keyed/POST source into [map]. Called once from `AirportAdapters.default()`. */
internal fun registerKeyedAirports(
    map: MutableMap<String, AirportAdapter>,
    fetcher: AirportFetcher,
    clock: () -> Long,
    pages: PageReader = PageReader(),
) {
    fun get(iata: String, source: String, url: String, headers: Map<String, String>, parse: (String) -> List<Checkpoint>) {
        map[iata] = KeyedUrlAdapter(source, fetcher, clock, { KeyedRequest.Get(url, headers) }, parse)
    }
    /** An airport whose service wants the value from its own page in the header [keyHeader]. */
    fun keyed(iata: String, source: String, url: String, keyHeader: String, headers: Map<String, String>, parse: (String) -> List<Checkpoint>) {
        map[iata] = PageValueAdapter(
            source, iata, PAGE_SOURCES.getValue(iata), pages, fetcher, clock,
            { listOf(KeyedRequest.Get(url, headers + (keyHeader to it))) },
            { bodies -> bodies.firstOrNull()?.let(parse).orEmpty() },
        )
    }
    val mobi: (String) -> List<Checkpoint> = { body -> MobiParser.parse(body, clock()) }
    keyed(
        "DFW", "api.dfwairport.mobi", "https://api.dfwairport.mobi/wait-times/checkpoint/DFW",
        "Api-Key", mapOf("Api-Version" to "180"), mobi,
    )
    keyed(
        "CLT", "api.cltairport.mobi", "https://api.cltairport.mobi/wait-times/checkpoint/CLT",
        "Api-Key", mapOf("Api-Version" to "130", "Referer" to "https://www.cltairport.com/"), mobi,
    )
    keyed(
        "MCO", "api.goaa.aero", "https://api.goaa.aero/wait-times/checkpoint/MCO",
        "Api-Key", mapOf("Api-Version" to "140", "Referer" to "https://flymco.com/"), mobi,
    )
    keyed(
        "IAH", "api.houstonairports.mobi", "https://api.houstonairports.mobi/wait-times/checkpoint/iah",
        "Api-Key", mapOf("Api-Version" to "120", "Referer" to "https://www.fly2houston.com/iah/security/"), mobi,
    )
    keyed(
        "HOU", "api.houstonairports.mobi", "https://api.houstonairports.mobi/wait-times/checkpoint/hou",
        "Api-Key", mapOf("Api-Version" to "120", "Referer" to "https://www.fly2houston.com/hou/security/"), mobi,
    )
    keyed(
        "DEN", "flydenver.com", "https://app.flyfruition.com/api/public/tsa",
        "x-api-key", mapOf("Referer" to "https://www.flydenver.com/security/"), DenParser::parse,
    )
    keyed(
        "CVG", "api.cvgairport.mobi", "https://api.cvgairport.mobi/checkpoints/CVG",
        "Api-Key", mapOf("Api-Version" to "100"), mobi,
    )
    keyed(
        "PIT", "acaa-dna-api-prod.azure-api.net", "https://acaa-dna-api-prod.azure-api.net/tsa/wait-times",
        "Ocp-Apim-Subscription-Key", emptyMap(), PitParser::parse,
    )
    keyed(
        "MIA", "waittime.api.aero", "https://waittime.api.aero/waittime/v2/current/MIA",
        "x-apikey", emptyMap(), { body -> MiaParser.parse(body, clock()) },
    )
    get(
        "LHR", "api-dp-prod.dp.heathrow.com", "https://api-dp-prod.dp.heathrow.com/pihub/securitywaittime",
        mapOf("Origin" to "https://www.heathrow.com"), LhrParser::parse,
    )
    get(
        "DUS", "dus.com", "https://www.dus.com/api/sitecore/flightapi/WaitingTimes",
        mapOf("X-Requested-With" to "XMLHttpRequest"), DusParser::parse,
    )
    get(
        "IST", "istairport.com", "https://www.istairport.com/umbraco/api/Checkpoint/GetWaitingTimes?culture=en-US",
        mapOf("Referer" to "https://www.istairport.com/en"), IstParser::parse,
    )
    get(
        "BLR", "bengaluruairport.com", "https://gateway.bengaluruairport.com/fis/v2/api/qms/status?selection=summary",
        mapOf("Origin" to "https://www.bengaluruairport.com", "Referer" to "https://www.bengaluruairport.com/"), BlrParser::parse,
    )
    get(
        "HND", "vacan.com", HndVacanParser.URL,
        mapOf("Origin" to "https://pages.vacan.com", "Referer" to "https://pages.vacan.com/"), HndVacanParser::parse,
    )
    map["TPE"] = KeyedUrlAdapter(
        "taoyuanairport.com.tw", fetcher, clock,
        { KeyedRequest.Post("https://www.taoyuanairport.com.tw/backend/adip/getPssCrowdednessWS", "{\"date\":\"${taipeiDate(clock())}\"}", "application/json") },
        TpeParser::parse,
    )
    for ((iata, host) in listOf("JFK" to "www.jfkairport.com", "LGA" to "www.laguardiaairport.com", "EWR" to "www.newarkairport.com")) {
        map[iata] = KeyedUrlAdapter(
            host, fetcher, clock,
            { KeyedRequest.Post("https://$host/api/graphql", PaGraphql.body(iata), "text/plain", mapOf("Referer" to "https://$host/")) },
            PaParser::parse,
        )
    }
}
