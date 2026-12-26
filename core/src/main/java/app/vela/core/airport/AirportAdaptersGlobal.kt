package app.vela.core.airport

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

/**
 * Plain-GET keyless JSON adapters across North America, Europe, Asia, Oceania and South America.
 * Registration is one call from `AirportAdapters.default()`.
 */

private val G_JSON = Json { isLenient = true; ignoreUnknownKeys = true }

private fun gJson(body: String): JsonElement? = try {
    if (body.isBlank()) null else G_JSON.parseToJsonElement(body)
} catch (_: Exception) {
    null
}

private fun JsonElement?.gObj(): JsonObject? = this as? JsonObject
private fun JsonElement?.gArr(): JsonArray? = this as? JsonArray
private fun JsonElement?.gStr(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString || it.doubleOrNull != null }?.contentOrNull?.trim()
private fun JsonElement?.gNum(): Double? =
    (this as? JsonPrimitive)?.doubleOrNull ?: gStr()?.toDoubleOrNull()
private fun JsonElement?.gBool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

private fun gMin(v: Double?): Int? =
    v?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 }?.let { round(it).toInt() }

private fun gCeilMinFromSec(seconds: Double?): Int? =
    seconds?.takeIf { it.isFinite() && it >= 0 && it < 24 * 3600 }?.let { ceil(it / 60.0).toInt() }

/**
 * Metropolitan Washington Airports Authority (DCA, IAD): `{"response":{"res":{"A":{"location":"Terminal 1",
 * "gates":"( A Gates)","waittime":"< 5 mins","isDisabled":0,"pre":"< 5 mins","pre_disabled":0}}}}`.
 * An entry saying "Opens 4am" is treated as CLOSED with no minutes.
 */
internal object MwaaParser {
    fun parse(body: String): List<Checkpoint> {
        val res = gJson(body).gObj()?.get("response").gObj()?.get("res").gObj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        for ((_, el) in res.entries) {
            val o = el.gObj() ?: continue
            val loc = o["location"].gStr()?.takeIf { it.isNotEmpty() && it != "( )" }
            val gates = o["gates"].gStr()?.trim('(', ')', ' ')?.takeIf { it.isNotEmpty() }
            val baseName = loc ?: "Main Security"
            val wt = o["waittime"].gStr().orEmpty()
            val disabled = o["isDisabled"].gNum()?.toInt() == 1
            out += parseLane(baseName, gates, CheckpointKind.SECURITY, wt, disabled)
            val preText = o["pre"].gStr()
            val preDisabled = o["pre_disabled"].gNum()?.toInt()
            if (preText != null || preDisabled == 0) {
                out += parseLane("$baseName PreCheck", gates, CheckpointKind.SECURITY_PRECHECK, preText.orEmpty(), preDisabled == 1)
            }
        }
        return out
    }

    private fun parseLane(name: String, serves: String?, kind: CheckpointKind, raw: String, disabled: Boolean): Checkpoint {
        val low = raw.lowercase(Locale.ROOT)
        if (disabled || low.startsWith("opens ") || "closed" in low) {
            return Checkpoint(name, serves, kind, status = CheckpointStatus.CLOSED)
        }
        val w = WaitText.parse(raw)
        return when {
            w == null -> Checkpoint(name, serves, kind, status = CheckpointStatus.UNKNOWN)
            w.closed -> Checkpoint(name, serves, kind, status = CheckpointStatus.CLOSED)
            else -> Checkpoint(name, serves, kind, w.min, w.max, CheckpointStatus.OPEN)
        }
    }
}

/**
 * Philadelphia (PHL): `{"content":{"rows":[[zoneId, waitMinutes, {"lower_bound":1,"upper_bound":6}], ...]}}`.
 * Zone IDs match `phl.org/modules/custom/phl_wait_api/js/wait-api.js`.
 */
internal object PhlParser {
    private data class Zone(val id: String, val name: String, val serves: String, val kind: CheckpointKind)

    private val ZONES = listOf(
        Zone("4377", "Terminal A-West", "Terminal A-West", CheckpointKind.SECURITY),
        Zone("4368", "Terminal A-East", "Terminal A-East", CheckpointKind.SECURITY),
        Zone("4386", "Terminal A-East PreCheck", "Terminal A-East", CheckpointKind.SECURITY_PRECHECK),
        Zone("5047", "Terminal B", "Terminal B", CheckpointKind.SECURITY),
        Zone("5052", "Terminal C", "Terminal C", CheckpointKind.SECURITY),
        Zone("3971", "Terminal D/E", "Terminal D/E", CheckpointKind.SECURITY),
        Zone("4126", "Terminal D/E PreCheck", "Terminal D/E", CheckpointKind.SECURITY_PRECHECK),
        Zone("5068", "Terminal F", "Terminal F", CheckpointKind.SECURITY),
    )

    fun parse(body: String): List<Checkpoint> {
        val rows = gJson(body).gObj()?.get("content").gObj()?.get("rows").gArr() ?: return emptyList()
        val byId = HashMap<String, JsonArray>()
        for (el in rows) {
            val arr = el.gArr() ?: continue
            val id = arr.getOrNull(0).gStr()?.substringBefore('.') ?: continue
            byId[id] = arr
        }
        return ZONES.mapNotNull { z ->
            val row = byId[z.id] ?: return@mapNotNull null
            val rangeObj = row.getOrNull(2).gObj()
            val lo = gMin(rangeObj?.get("lower_bound").gNum())
            val hi = gMin(rangeObj?.get("upper_bound").gNum())
            val (mn, mx) = if (lo != null && hi != null) {
                minOf(lo, hi) to maxOf(lo, hi)
            } else {
                val raw = row.getOrNull(1).gNum()?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 } ?: return@mapNotNull null
                val m = ceil(raw).toInt()
                m to m
            }
            Checkpoint(z.name, z.serves, z.kind, mn, mx, CheckpointStatus.OPEN)
        }
    }
}

/** Greenville-Spartanburg (GSP): `{"status":"Less than 10 MIN","aria_label":"..."}`. */
internal object GspParser {
    fun parse(body: String): List<Checkpoint> {
        val o = gJson(body).gObj() ?: return emptyList()
        val raw = o["status"].gStr()?.takeIf { it.isNotEmpty() }
            ?: o["aria_label"].gStr()?.takeIf { it.isNotEmpty() }
            ?: return emptyList()
        val w = WaitText.parse(raw) ?: return emptyList()
        val status = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
        return listOf(Checkpoint("Security", null, CheckpointKind.SECURITY, w.min, w.max, status))
    }
}

/**
 * Berlin Brandenburg (BER): `{"success":true,"data":{"apls-data":[{"terminal":"T1","security_control":"1",
 * "workload":"O","time_label":"1-6","workload_label":"minutes","low_minutes":1,"high_minutes":6}]}}`.
 * `workload` "C" is CLOSED (ignoring leftover numbers); "P" rows with no `time_label` are skipped.
 */
internal object BerParser {
    fun parse(body: String): List<Checkpoint> {
        val root = gJson(body).gObj() ?: return emptyList()
        if (root["success"].gBool() == false) return emptyList()
        val rows = root["data"].gObj()?.get("apls-data").gArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.gObj() ?: return@mapNotNull null
            val termRaw = o["terminal"].gStr()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val termNum = termRaw.removePrefix("T").removePrefix("t")
            val termLabel = if (termNum.isNotEmpty()) "Terminal $termNum" else termRaw
            val ctrl = o["security_control"].gStr().orEmpty()
            val workload = o["workload"].gStr()?.uppercase(Locale.ROOT).orEmpty()
            val timeLabel = o["time_label"].gStr().orEmpty()
            val workloadLabel = o["workload_label"].gStr().orEmpty()
            if (workload == "P" && timeLabel.isEmpty()) return@mapNotNull null
            val baseName = if (ctrl.isEmpty() || ctrl == "0") termLabel else "$termLabel Checkpoint $ctrl"
            val name = if (workload == "P") "$baseName Priority" else baseName
            if (workload == "C" || "closed" in workloadLabel.lowercase(Locale.ROOT)) {
                return@mapNotNull Checkpoint(name, termLabel, CheckpointKind.SECURITY, status = CheckpointStatus.CLOSED)
            }
            val parsed = WaitText.parse(timeLabel)
            val lo = parsed?.min ?: gMin(o["low_minutes"].gNum())
            val hi = parsed?.max ?: gMin(o["high_minutes"].gNum())
            if (lo == null && hi == null) return@mapNotNull null
            val mn = if (lo != null && hi != null) minOf(lo, hi) else lo ?: hi
            val mx = if (lo != null && hi != null) maxOf(lo, hi) else lo ?: hi
            Checkpoint(name, termLabel, CheckpointKind.SECURITY, mn, mx, CheckpointStatus.OPEN)
        }
    }
}

/**
 * Munich (MUC): `{"queueTimes":{"current":[{"queueId":"T1-D_Abflug_SIKO","queueName":"...",
 * "projectedWaitTime":2,"projectedMinWaitTime":1,"projectedMaxWaitTime":3}]}}`.
 * Negative figures (-1000) indicate closed or unavailable checkpoints; SIKO maps to SECURITY and PAKO to PASSPORT.
 */
internal object MucParser {
    private val PREFIX = Regex("""^(?:Security Control|Passport Control)\s+""", RegexOption.IGNORE_CASE)

    fun parse(body: String): List<Checkpoint> {
        val rows = gJson(body).gObj()?.get("queueTimes").gObj()?.get("current").gArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.gObj() ?: return@mapNotNull null
            val id = o["queueId"].gStr()?.uppercase(Locale.ROOT).orEmpty()
            val kind = when {
                "SIKO" in id -> CheckpointKind.SECURITY
                "PAKO" in id -> CheckpointKind.PASSPORT
                else -> return@mapNotNull null
            }
            val rawName = o["queueName"].gStr()?.takeIf { it.isNotEmpty() } ?: id
            val name = PREFIX.replace(rawName, "").replace(Regex("""\s+"""), " ").trim()
            val proj = o["projectedWaitTime"].gNum()
            val rawLo = o["projectedMinWaitTime"].gNum()
            val rawHi = o["projectedMaxWaitTime"].gNum()
            if ((proj != null && proj < 0) || (rawLo != null && rawLo < 0 && (proj == null || proj < 0))) {
                return@mapNotNull Checkpoint(name, null, kind, status = CheckpointStatus.CLOSED)
            }
            val lo = gMin(rawLo)
            val hi = gMin(rawHi)
            val single = gMin(proj)
            val mn = if (lo != null && hi != null) minOf(lo, hi) else single ?: lo ?: hi
            val mx = if (lo != null && hi != null) maxOf(lo, hi) else single ?: hi ?: lo
            val status = if (mn != null || mx != null) CheckpointStatus.OPEN else CheckpointStatus.UNKNOWN
            Checkpoint(name, null, kind, mn, mx, status)
        }
    }
}

/**
 * Swedavia (ARN, GOT): `{"queueTimesDisabled":false,"queueTimesList":[{"locationName":"Terminal 5",
 * "name":"Security Check F","shortName":"F","interval":"5-10 min","currentProjectedQueueTime":60,
 * "isFastTrack":false,"isDisabled":false,"isStationClosed":false}]}`.
 */
internal object SwedaviaParser {
    fun parse(body: String): List<Checkpoint> {
        val root = gJson(body).gObj() ?: return emptyList()
        if (root["queueTimesDisabled"].gBool() == true) return emptyList()
        val rows = root["queueTimesList"].gArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.gObj() ?: return@mapNotNull null
            if (o["isDisabled"].gBool() == true) return@mapNotNull null
            val loc = o["locationName"].gStr().orEmpty()
            val shortName = o["shortName"].gStr().orEmpty()
            val rawName = o["name"].gStr().orEmpty()
            val base = when {
                loc.isNotEmpty() && shortName.isNotEmpty() && shortName !in loc -> "$loc $shortName"
                loc.isNotEmpty() -> loc
                rawName.isNotEmpty() -> rawName
                else -> return@mapNotNull null
            }
            val name = if (o["isFastTrack"].gBool() == true && "fast" !in base.lowercase(Locale.ROOT)) "$base Fast Track" else base
            if (o["isStationClosed"].gBool() == true) {
                return@mapNotNull Checkpoint(name, loc.ifEmpty { null }, CheckpointKind.SECURITY, status = CheckpointStatus.CLOSED)
            }
            val w = WaitText.parse(o["interval"].gStr().orEmpty())
            if (w != null) {
                val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
                return@mapNotNull Checkpoint(name, loc.ifEmpty { null }, CheckpointKind.SECURITY, w.min, w.max, st)
            }
            val sec = gCeilMinFromSec(o["currentProjectedQueueTime"].gNum()) ?: return@mapNotNull null
            Checkpoint(name, loc.ifEmpty { null }, CheckpointKind.SECURITY, sec, sec, CheckpointStatus.OPEN)
        }
    }
}

/**
 * Avinor Norway (OSL, BGO, SVG): array of `{"area":"csc"|"fst"|"emi","location":"sbv","timeSecond":119,
 * "timeText":"Less than 15 min","isAvailable":true}`. Drops duplicate unlocated area summary rows when
 * per-location rows exist for the same area.
 */
internal object AvinorParser {
    fun parse(body: String): List<Checkpoint> {
        val rows = gJson(body).gArr()?.mapNotNull { it.gObj() } ?: return emptyList()
        val areasWithLocation = rows.mapNotNull { o ->
            val loc = o["location"].gStr()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            o["area"].gStr()?.lowercase(Locale.ROOT)?.takeIf { loc.isNotEmpty() }
        }.toSet()
        return rows.mapNotNull { o ->
            val area = o["area"].gStr()?.lowercase(Locale.ROOT) ?: return@mapNotNull null
            val kind = when (area) {
                "csc", "fst" -> CheckpointKind.SECURITY
                "emi" -> CheckpointKind.PASSPORT
                else -> return@mapNotNull null
            }
            val loc = o["location"].gStr().orEmpty()
            if (loc.isEmpty() && area in areasWithLocation) return@mapNotNull null
            val name = formatName(area, loc)
            if (o["isAvailable"].gBool() == false) {
                return@mapNotNull Checkpoint(name, null, kind, status = CheckpointStatus.CLOSED)
            }
            val sec = o["timeSecond"].gNum()
            val mins = gCeilMinFromSec(sec)
            if (mins != null) {
                Checkpoint(name, null, kind, mins, mins, CheckpointStatus.OPEN)
            } else {
                val w = WaitText.parse(o["timeText"].gStr().orEmpty()) ?: return@mapNotNull null
                val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
                Checkpoint(name, null, kind, w.min, w.max, st)
            }
        }
    }

    private fun formatName(area: String, loc: String): String {
        val l = loc.lowercase(Locale.ROOT)
        val locLabel = when (l) {
            "" -> ""
            "sbv" -> "West"
            "sb\u00F8", "sbo" -> "East"
            "eu" -> "EU"
            "noneu" -> "Non-EU"
            else -> if (l.startsWith("t") && l.drop(1).all { it.isDigit() }) "Terminal ${l.drop(1)}" else loc.uppercase(Locale.ROOT)
        }
        val prefix = when (area) {
            "fst" -> "Fast Track"
            "emi" -> "Passport"
            else -> "Security"
        }
        return if (locLabel.isEmpty()) prefix else "$prefix $locLabel"
    }
}

/** Copenhagen (CPH): `{"t2WaitingTimeInterval":"12-15 min","t3WaitingTimeInterval":"12-15 min"}`. */
internal object CphParser {
    fun parse(body: String): List<Checkpoint> {
        val o = gJson(body).gObj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        fun add(key: String, name: String) {
            val raw = o[key].gStr()?.takeIf { it.isNotEmpty() } ?: return
            val w = WaitText.parse(raw) ?: return
            val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
            out += Checkpoint(name, name, CheckpointKind.SECURITY, w.min, w.max, st)
        }
        add("t2WaitingTimeInterval", "Terminal 2")
        add("t3WaitingTimeInterval", "Terminal 3")
        return out
    }
}

/**
 * Helsinki (HEL, Finavia): `{"SecDepartureHall":[{"messageDate":"07.12.2026","messageTime":"18:30",
 * "averageWaitingTime":0.0259,"securityLaneOpen":true}]}`. Picks the current 30-minute slot in Helsinki time
 * (within 60 minutes of `nowMs`) and rounds up decimal minutes with a 1-minute floor, matching Finavia's web app.
 */
internal object HelParser {
    private val DATE = Regex("""^(\d{2})\.(\d{2})\.(\d{4})$""")
    private val TIME = Regex("""^(\d{2}):(\d{2})$""")
    private const val MAX_DELTA_MS = 60 * 60_000L

    fun parse(body: String, nowMs: Long = System.currentTimeMillis()): List<Checkpoint> {
        val slots = gJson(body).gObj()?.get("SecDepartureHall").gArr() ?: return emptyList()
        val tz = TimeZone.getTimeZone("Europe/Helsinki")
        var best: JsonObject? = null
        var bestDelta = Long.MAX_VALUE
        for (el in slots) {
            val o = el.gObj() ?: continue
            val slotMs = slotStartMs(o["messageDate"].gStr().orEmpty(), o["messageTime"].gStr().orEmpty(), tz) ?: continue
            val delta = when {
                nowMs in slotMs until (slotMs + 30 * 60_000L) -> 0L
                else -> abs(nowMs - slotMs)
            }
            if (delta < bestDelta) {
                bestDelta = delta
                best = o
            }
        }
        val chosen = best?.takeIf { bestDelta <= MAX_DELTA_MS } ?: return emptyList()
        if (chosen["securityLaneOpen"].gBool() == false) {
            return listOf(Checkpoint("Security", null, CheckpointKind.SECURITY, status = CheckpointStatus.CLOSED))
        }
        val raw = chosen["averageWaitingTime"].gNum()?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 } ?: return emptyList()
        val mins = maxOf(1, ceil(raw).toInt())
        return listOf(Checkpoint("Security", null, CheckpointKind.SECURITY, mins, mins, CheckpointStatus.OPEN, note = "Predicted"))
    }

    private fun slotStartMs(dateStr: String, timeStr: String, tz: TimeZone): Long? {
        val dm = DATE.matchEntire(dateStr) ?: return null
        val tm = TIME.matchEntire(timeStr) ?: return null
        val cal = Calendar.getInstance(tz)
        cal.clear()
        cal.set(
            dm.groupValues[3].toInt(),
            dm.groupValues[2].toInt() - 1,
            dm.groupValues[1].toInt(),
            tm.groupValues[1].toInt(),
            tm.groupValues[2].toInt(),
            0,
        )
        return cal.timeInMillis
    }
}

/**
 * Luxembourg (LUX): `{"checkpoints":[{"checkpointId":"E56","waitingTimeCategoryValue":1},...]}`.
 * Category buckets 0..9 match `lux-airport.lu/wp-content/themes/arhs-cube-for-lux-airport/js/security-waiting-time.js`.
 */
internal object LuxParser {
    fun parse(body: String): List<Checkpoint> {
        val rows = gJson(body).gObj()?.get("checkpoints").gArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.gObj() ?: return@mapNotNull null
            val id = o["checkpointId"].gStr()?.uppercase(Locale.ROOT) ?: return@mapNotNull null
            val name = when (id) {
                "E56" -> "Left Security"
                "E57" -> "Right Security"
                else -> "Security $id"
            }
            val cat = (o["waitingTimeCategoryValue"] as? JsonPrimitive)?.intOrNull
                ?: o["waitingTimeCategoryValue"].gNum()?.toInt()
                ?: return@mapNotNull null
            when (cat) {
                1 -> Checkpoint(name, null, CheckpointKind.SECURITY, 0, 5, CheckpointStatus.OPEN)
                2 -> Checkpoint(name, null, CheckpointKind.SECURITY, 5, 10, CheckpointStatus.OPEN)
                3 -> Checkpoint(name, null, CheckpointKind.SECURITY, 10, 15, CheckpointStatus.OPEN)
                4 -> Checkpoint(name, null, CheckpointKind.SECURITY, 15, 20, CheckpointStatus.OPEN)
                5 -> Checkpoint(name, null, CheckpointKind.SECURITY, 20, 25, CheckpointStatus.OPEN)
                6 -> Checkpoint(name, null, CheckpointKind.SECURITY, 25, 35, CheckpointStatus.OPEN)
                7 -> Checkpoint(name, null, CheckpointKind.SECURITY, 35, 45, CheckpointStatus.OPEN)
                8 -> Checkpoint(name, null, CheckpointKind.SECURITY, 45, null, CheckpointStatus.OPEN)
                9 -> Checkpoint(name, null, CheckpointKind.SECURITY, status = CheckpointStatus.CLOSED)
                else -> Checkpoint(name, null, CheckpointKind.SECURITY, status = CheckpointStatus.UNKNOWN)
            }
        }
    }
}

/**
 * Hyderabad (HYD): `{"success":true,"data":{"domesticSecurity":[{"zone":"1","time":"0-5 Minutes"}],
 * "internationalSecurity":[{"type":"4","time":"0-5 Minutes"}],"emigration":[...],"immigration":[...]}}`.
 */
internal object HydParser {
    fun parse(body: String): List<Checkpoint> {
        val root = gJson(body).gObj() ?: return emptyList()
        if (root["success"].gBool() == false) return emptyList()
        val data = root["data"].gObj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        val seen = HashSet<String>()
        fun addGroup(key: String, idField: String, prefix: String, serves: String, kind: CheckpointKind) {
            val arr = data[key].gArr() ?: return
            for (el in arr) {
                val o = el.gObj() ?: continue
                val id = o[idField].gStr()?.takeIf { it.isNotEmpty() } ?: continue
                val name = if (id.all { it.isDigit() }) "$prefix Zone $id" else "$prefix $id"
                if (!seen.add("$kind:$name")) continue
                val w = WaitText.parse(o["time"].gStr().orEmpty()) ?: continue
                val st = if (w.closed) CheckpointStatus.CLOSED else CheckpointStatus.OPEN
                out += Checkpoint(name, serves, kind, w.min, w.max, st)
            }
        }
        addGroup("domesticSecurity", "zone", "Domestic", "Domestic", CheckpointKind.SECURITY)
        addGroup("internationalSecurity", "type", "International", "International", CheckpointKind.SECURITY)
        addGroup("emigration", "type", "Emigration", "International", CheckpointKind.PASSPORT)
        addGroup("immigration", "type", "Immigration", "International", CheckpointKind.PASSPORT)
        return out
    }
}

/**
 * Sydney (SYD): `[{"terminal":"Terminal 1","data":{"value":0}}]`.
 * `sydneyairport.com.au/securityscreening` `getTerminalInfoText` buckets `value` (in minutes) into 5-minute ranges
 * (`floor(v / 5) * 5` to `+5`), or `120+` when over 120.
 */
internal object SydParser {
    fun parse(body: String): List<Checkpoint> {
        val rows = gJson(body).gArr() ?: return emptyList()
        return rows.mapNotNull { el ->
            val o = el.gObj() ?: return@mapNotNull null
            val term = o["terminal"].gStr()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val value = o["data"].gObj()?.get("value").gNum()
                ?.takeIf { it.isFinite() && it >= 0 && it < 24 * 60 }
                ?: return@mapNotNull null
            if (value > 120.0) {
                Checkpoint(term, term, CheckpointKind.SECURITY, 120, null, CheckpointStatus.OPEN)
            } else {
                val start = floor(value / 5.0).toInt() * 5
                Checkpoint(term, term, CheckpointKind.SECURITY, start, start + 5, CheckpointStatus.OPEN)
            }
        }
    }
}

/**
 * Bogota El Dorado (BOG): `{"ab":{"biomig":15,"extranjeros":30,"nacionales":30},"c":5,"d":10,"g":2,"h":2,
 * "inmigracion":{"biomig":2,"tradicional":60},"metric":"minutos"}`.
 */
internal object BogParser {
    fun parse(body: String): List<Checkpoint> {
        val o = gJson(body).gObj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()
        for (pier in listOf("c", "d", "g", "h")) {
            val m = gMin(o[pier].gNum()) ?: continue
            val letter = pier.uppercase(Locale.ROOT)
            out += Checkpoint("Concourse $letter", "Domestic", CheckpointKind.SECURITY, m, m, CheckpointStatus.OPEN)
        }
        val ab = o["ab"].gObj()
        if (ab != null) {
            gMin(ab["nacionales"].gNum())?.let {
                out += Checkpoint("Gates A/B Nationals", "International", CheckpointKind.SECURITY, it, it, CheckpointStatus.OPEN)
            }
            gMin(ab["extranjeros"].gNum())?.let {
                out += Checkpoint("Gates A/B Foreigners", "International", CheckpointKind.SECURITY, it, it, CheckpointStatus.OPEN)
            }
            gMin(ab["biomig"].gNum())?.let {
                out += Checkpoint("Gates A/B BioMig", "International", CheckpointKind.SECURITY, it, it, CheckpointStatus.OPEN)
            }
        }
        val imm = o["inmigracion"].gObj()
        if (imm != null) {
            gMin(imm["tradicional"].gNum())?.let {
                out += Checkpoint("Immigration", "International", CheckpointKind.PASSPORT, it, it, CheckpointStatus.OPEN)
            }
            gMin(imm["biomig"].gNum())?.let {
                out += Checkpoint("Immigration BioMig", "International", CheckpointKind.PASSPORT, it, it, CheckpointStatus.OPEN)
            }
        }
        return out
    }
}

/** Registers the keyless global JSON adapters into [map]. Called once from `AirportAdapters.default()`. */
internal fun registerGlobalAirports(
    map: MutableMap<String, AirportAdapter>,
    fetcher: AirportFetcher,
    clock: () -> Long,
) {
    fun single(iata: String, source: String, url: String, parse: (String) -> List<Checkpoint>) {
        map[iata] = UrlAdapter(source, fetcher, clock, { if (it == iata) url else null }, parse)
    }
    single("DCA", "flyreagan.com", "https://www.flyreagan.com/security-wait-times", MwaaParser::parse)
    single("IAD", "flydulles.com", "https://www.flydulles.com/security-wait-times", MwaaParser::parse)
    single("PHL", "phl.org", "https://www.phl.org/phllivereach/metrics", PhlParser::parse)
    single("GSP", "gspairport.com", "https://gspairport.com/wp-json/gsp-tsa/v1/status", GspParser::parse)
    single("BER", "berlin-airport.de", "https://ber.berlin-airport.de/api.aplsv2.json?lang=en", BerParser::parse)
    single("MUC", "passngr.de", "https://www.passngr.de/info/generic/data/QueueWaitingTimeEDDM_en.json", MucParser::parse)
    val swedavia = UrlAdapter(
        "swedavia.com", fetcher, clock,
        { code -> if (code == "ARN" || code == "GOT") "https://www.swedavia.com/services/queuetimes/v2/airport/en/$code/true" else null },
        SwedaviaParser::parse,
    )
    map["ARN"] = swedavia
    map["GOT"] = swedavia
    val avinor = UrlAdapter(
        "avinor.no", fetcher, clock,
        { code -> if (code == "OSL" || code == "BGO" || code == "SVG") "https://avinor.no/api/v1/airportsecurity/waittime/$code?language=eng" else null },
        AvinorParser::parse,
    )
    map["OSL"] = avinor
    map["BGO"] = avinor
    map["SVG"] = avinor
    single("CPH", "cph.dk", "https://cphwaitingtime.z6.web.core.windows.net/waitingtime.json", CphParser::parse)
    map["HEL"] = UrlAdapter(
        "finavia.fi", fetcher, clock,
        { if (it == "HEL") "https://www.finavia.fi/api/security-waiting-time-stats" else null },
        { body -> HelParser.parse(body, clock()) },
    )
    single("LUX", "lux-airport.lu", "https://luxair-flightdata-1.azurewebsites.net/api/v1/SecurityCheckpoint", LuxParser::parse)
    single("HYD", "hyderabad.aero", "https://www.hyderabad.aero/next-api/wait-time", HydParser::parse)
    single("SYD", "sydneyairport.com.au", "https://www.sydneyairport.com.au/_a/security-wait-times", SydParser::parse)
    single("BOG", "eldorado.aero", "https://api.eldorado.aero/api/v2/tiempo-filas", BogParser::parse)
}
