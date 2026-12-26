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
import java.util.Locale

private val SJSON = Json { isLenient = true; ignoreUnknownKeys = true }

private fun sParseJson(body: String): JsonElement = SJSON.parseToJsonElement(body)
private fun JsonElement?.sObj(): JsonObject? = this as? JsonObject
private fun JsonElement?.sArr(): JsonArray? = this as? JsonArray
private fun JsonElement?.sStr(): String? = (this as? JsonPrimitive)?.takeIf { it.isString || it.doubleOrNull != null }?.contentOrNull
private fun JsonElement?.sNum(): Double? = (this as? JsonPrimitive)?.doubleOrNull ?: sStr()?.trim()?.toDoubleOrNull()
private fun JsonElement?.sInt(): Int? = (this as? JsonPrimitive)?.intOrNull ?: sNum()?.takeIf { it.isFinite() }?.let { Math.round(it).toInt() }
private fun JsonElement?.sBool(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

private fun sMinutes(v: Double?): Int? = v?.takeIf { it.isFinite() && it >= 0.0 && it < 24 * 60 }?.let { Math.round(it).toInt() }

/**
 * Lufthaven public wait-time gateway (`lufthaven-api.admin-e34.workers.dev/api/tsa/wait?airport={IATA}`):
 * mirrors live official airport checkpoint feeds (`current` + `checkpoints[]`) with a 24-hour UTC `historical[]`
 * fallback when live data is temporarily absent or stale (> 3 hours old).
 */
internal object LufthavenParser {
    private const val MAX_AGE_MINUTES = 180.0

    fun parse(body: String, nowMs: Long): List<Checkpoint> {
        val root = sParseJson(body).sObj() ?: return emptyList()
        val cur = root["current"].sObj()
        val age = cur?.get("age_minutes").sNum()
        val fresh = cur != null && (age == null || (age.isFinite() && age <= MAX_AGE_MINUTES))

        if (fresh) {
            val out = ArrayList<Checkpoint>()
            val seen = HashSet<String>()
            val cps = root["checkpoints"].sArr().orEmpty()
            for (el in cps) {
                val o = el.sObj() ?: continue
                val rawName = o["name"].sStr()?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val low = rawName.lowercase(Locale.US)
                if ("staff" in low) continue
                val wait = sMinutes(o["wait"].sNum()) ?: continue
                val pre = o["precheck"].sBool() == true
                val kind = when {
                    "immigration" in low || "passport" in low -> CheckpointKind.PASSPORT
                    pre -> CheckpointKind.SECURITY_PRECHECK
                    else -> CheckpointKind.SECURITY
                }
                val name = if (kind == CheckpointKind.SECURITY_PRECHECK && "precheck" !in low) {
                    "$rawName PreCheck"
                } else {
                    rawName
                }
                val key = "${name.lowercase(Locale.US)}|${kind.name}"
                if (seen.add(key)) {
                    out += Checkpoint(name, null, kind, wait, wait, CheckpointStatus.OPEN)
                }
            }
            if (out.isNotEmpty()) return out

            val main = sMinutes(cur["wait_minutes"].sNum())
            val pre = sMinutes(cur["precheck_minutes"].sNum())
            if (main != null) out += Checkpoint("Security", null, CheckpointKind.SECURITY, main, main, CheckpointStatus.OPEN)
            if (pre != null) out += Checkpoint("PreCheck", null, CheckpointKind.SECURITY_PRECHECK, pre, pre, CheckpointStatus.OPEN)
            if (out.isNotEmpty()) return out
        }

        val hist = root["historical"].sArr() ?: return emptyList()
        val utcHour = (((nowMs / 3_600_000L) % 24L).toInt() + 24) % 24
        val row = hist.mapNotNull { it.sObj() }.firstOrNull { it["hour_utc"].sInt() == utcHour } ?: return emptyList()
        val samples = row["sample_count"].sInt()
        if (samples != null && samples <= 0) return emptyList()
        val est = sMinutes(row["p50"].sNum() ?: row["avg"].sNum()) ?: return emptyList()
        return listOf(Checkpoint("Security", null, CheckpointKind.SECURITY, est, est, CheckpointStatus.OPEN, note = "Estimate"))
    }
}

/**
 * FlightQueue server-rendered airport page (`flightqueue.com/airport/{IATA}`): extracts the embedded `waitTimes`
 * and `forecastRows` JSON slices directly without scanning the whole page with backtracking regexes.
 *
 * When `waitTimes.security.source` is `"realtime"` (or `provenance` is `"live"`), emits live per-terminal checkpoints
 * (or the live headline figure). Otherwise emits a clearly labeled `"Estimate"` checkpoint using the current-hour
 * modeled wait from `forecastRows` (falling back to `waitTimes.security.value`), plus estimated passport control rows
 * when `waitTimes.immigration` is present.
 */
internal object FlightQueueParser {
    private const val SLICE_WINDOW = 24_576

    fun parse(html: String): List<Checkpoint> {
        val wt = extractWaitTimes(html) ?: return emptyList()
        val sec = wt["security"].sObj() ?: return emptyList()
        val out = ArrayList<Checkpoint>()

        val secSrc = sec["source"].sStr()?.trim()?.lowercase(Locale.US).orEmpty()
        val secProv = sec["provenance"].sStr()?.trim()?.lowercase(Locale.US).orEmpty()
        val isLive = secSrc == "realtime" || secProv == "live"

        if (isLive) {
            val rawLive = extractJsonObject(html, "rawRealTimeData") { it["security"].sArr() != null }
                ?.get("security").sArr().orEmpty()
            val byTerminal = if (rawLive.isNotEmpty()) rawLive else sec["details"].sObj()?.get("byTerminal").sArr().orEmpty()
            val seen = HashSet<String>()
            for (el in byTerminal) {
                val o = el.sObj() ?: continue
                val mins = sMinutes(o["waitTimeMinutes"].sNum()) ?: continue
                val rawTerm = o["terminal"].sStr()?.trim().orEmpty()
                val rawCp = o["checkpoint"].sStr()?.trim().orEmpty()
                val (name, serves) = formatTerminalCheckpoint(rawTerm, rawCp)
                val key = name.lowercase(Locale.US)
                if (seen.add(key)) {
                    out += Checkpoint(name, serves, CheckpointKind.SECURITY, mins, mins, CheckpointStatus.OPEN)
                }
            }
            if (out.isEmpty()) {
                val v = sMinutes(sec["value"].sNum())
                if (v != null) {
                    out += Checkpoint("Security", null, CheckpointKind.SECURITY, v, v, CheckpointStatus.OPEN)
                }
            }
        } else {
            val nowMins = extractNowForecastMinutes(html) ?: sMinutes(sec["value"].sNum())
            if (nowMins != null) {
                out += Checkpoint("Security", null, CheckpointKind.SECURITY, nowMins, nowMins, CheckpointStatus.OPEN, note = "Estimate")
            }
        }

        if (out.isEmpty()) return emptyList()

        val imm = wt["immigration"].sObj()
        if (imm != null) {
            val immSrc = imm["source"].sStr()?.trim()?.lowercase(Locale.US).orEmpty()
            val immProv = imm["provenance"].sStr()?.trim()?.lowercase(Locale.US).orEmpty()
            val immNote = if (immSrc == "realtime" || immProv == "live") null else "Estimate"
            val immByT = imm["details"].sObj()?.get("byTerminal").sArr().orEmpty()
            val addedImm = ArrayList<Checkpoint>()
            val seenImm = HashSet<String>()
            for (el in immByT) {
                val o = el.sObj() ?: continue
                val mins = sMinutes(o["averageWait"].sNum() ?: o["nonUsaPassengerWait"].sNum() ?: o["usaPassengerWait"].sNum()) ?: continue
                val term = o["terminal"].sStr()?.trim().orEmpty()
                val generic = term.isEmpty() || term.equals("Main", ignoreCase = true) || term.equals("Terminal", ignoreCase = true)
                val name = if (generic) "Passport control" else "$term Passport control"
                val serves = if (generic) null else term
                if (seenImm.add(name.lowercase(Locale.US))) {
                    addedImm += Checkpoint(name, serves, CheckpointKind.PASSPORT, mins, mins, CheckpointStatus.OPEN, note = immNote)
                }
            }
            if (addedImm.isNotEmpty()) {
                out += addedImm
            } else {
                val range = imm["range"].sObj()
                val rMin = sMinutes(range?.get("min").sNum())
                val rMax = sMinutes(range?.get("max").sNum())
                if (rMin != null && rMax != null && rMin <= rMax) {
                    out += Checkpoint("Passport control", null, CheckpointKind.PASSPORT, rMin, rMax, CheckpointStatus.OPEN, note = immNote)
                } else {
                    val v = sMinutes(imm["value"].sNum())
                    if (v != null) {
                        out += Checkpoint("Passport control", null, CheckpointKind.PASSPORT, v, v, CheckpointStatus.OPEN, note = immNote)
                    }
                }
            }
        }

        return out
    }

    private fun formatTerminalCheckpoint(rawTerminal: String, rawCheckpoint: String): Pair<String, String?> {
        val cp = rawCheckpoint.ifEmpty { "Security" }
        val lowTerm = rawTerminal.lowercase(Locale.US)
        if (lowTerm.isEmpty() || lowTerm == "terminal" || lowTerm == "main terminal") {
            return cp to null
        }
        val cleanTerm = if (lowTerm.startsWith("terminal ") && rawTerminal.length > 11 && rawTerminal[9].isLetter()) {
            rawTerminal.substring(9).trim()
        } else {
            rawTerminal
        }
        val name = if (cp.lowercase(Locale.US) in cleanTerm.lowercase(Locale.US)) {
            cleanTerm
        } else {
            "$cleanTerm $cp"
        }
        return name to cleanTerm
    }

    private fun extractWaitTimes(html: String): JsonObject? {
        val obj = extractJsonObject(html, "waitTimes") { candidate ->
            candidate["security"].sObj() != null
        }
        return obj
    }

    private fun extractNowForecastMinutes(html: String): Int? {
        val arr = extractJsonArray(html, "forecastRows") ?: return null
        val row = arr.mapNotNull { it.sObj() }.firstOrNull { o ->
            o["isNow"].sBool() == true || o["hour"].sStr()?.equals("NOW", ignoreCase = true) == true
        } ?: return null
        return sMinutes(row["wait"].sNum())
    }

    private fun extractJsonObject(html: String, key: String, predicate: (JsonObject) -> Boolean): JsonObject? {
        for (escaped in booleanArrayOf(false, true)) {
            val needle = if (escaped) "\\\"$key\\\":\\{" else "\"$key\":{"
            val needleSimple = if (escaped) "\\\"$key\\\":{" else "\"$key\":{"
            var pos = 0
            while (pos < html.length) {
                val idx = html.indexOf(needleSimple, pos).takeIf { it >= 0 }
                    ?: if (escaped) html.indexOf(needle, pos) else -1
                if (idx < 0) break
                val bracePos = html.indexOf('{', idx + key.length)
                if (bracePos < 0) break
                val end = minOf(html.length, bracePos + SLICE_WINDOW)
                var slice = html.substring(bracePos, end)
                if (escaped) {
                    slice = slice.replace("\\\\\"", "\\\"").replace("\\\"", "\"")
                }
                val raw = balancedSlice(slice, '{', '}')
                if (raw != null) {
                    val parsed = runCatching { sParseJson(raw).sObj() }.getOrNull()
                    if (parsed != null && predicate(parsed)) return parsed
                }
                pos = bracePos + 1
            }
        }
        return null
    }

    private fun extractJsonArray(html: String, key: String): JsonArray? {
        for (escaped in booleanArrayOf(false, true)) {
            val needle = if (escaped) "\\\"$key\\\":[" else "\"$key\":["
            var pos = 0
            while (pos < html.length) {
                val idx = html.indexOf(needle, pos)
                if (idx < 0) break
                val bracketPos = idx + needle.length - 1
                val end = minOf(html.length, bracketPos + SLICE_WINDOW)
                var slice = html.substring(bracketPos, end)
                if (escaped) {
                    slice = slice.replace("\\\\\"", "\\\"").replace("\\\"", "\"")
                }
                val raw = balancedSlice(slice, '[', ']')
                if (raw != null) {
                    val parsed = runCatching { sParseJson(raw).sArr() }.getOrNull()
                    if (parsed != null) return parsed
                }
                pos = bracketPos + 1
            }
        }
        return null
    }

    private fun balancedSlice(s: String, open: Char, close: Char): String? {
        if (s.isEmpty() || s[0] != open) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in s.indices) {
            val c = s[i]
            if (inStr) {
                if (esc) {
                    esc = false
                } else if (c == '\\') {
                    esc = true
                } else if (c == '"') {
                    inStr = false
                }
            } else {
                when (c) {
                    '"' -> inStr = true
                    open -> depth++
                    close -> {
                        depth--
                        if (depth == 0) return s.substring(0, i + 1)
                    }
                }
            }
        }
        return null
    }
}

/** 17 live official-sensor airports mirrored cleanly via Lufthaven (none already in the direct official registry). */
internal val LUFTHAVEN_LIVE_CODES: Set<String> = linkedSetOf(
    "AMS", "BCN", "BOS", "BRU", "BSL", "CDG", "DOH", "EMA", "HAM", "LYS", "MAD", "MAN", "ORY", "SAN", "SEA", "STN",
    "ZRH",
)

/** 309 global airports across all six inhabited continents served via FlightQueue (live where available, else labeled Estimate). */
internal val FLIGHTQUEUE_CODES: Set<String> = linkedSetOf(
    "AAL", "ABJ", "ABQ", "ABV", "ACC", "ADB", "ADD", "ADL", "AEP", "AGP", "AKL", "ALA", "ALC", "ALG", "AMD", "AMM",
    "ANC", "ANU", "APW", "ASU", "ATH", "AUA", "AUH", "AUS", "AYT", "BAH", "BDA", "BDL", "BEG", "BEY", "BFS", "BGI",
    "BGW", "BGY", "BHX", "BIO", "BJL", "BKK", "BLL", "BNE", "BOD", "BOM", "BQN", "BRE", "BRS", "BSB", "BTS", "BUF",
    "BUR", "BWN", "BZE", "CAI", "CAN", "CBR", "CCS", "CCU", "CEB", "CGH", "CGK", "CHC", "CKG", "CLO", "CMB", "CMN",
    "CNF", "CNS", "CNX", "COK", "COO", "CPT", "CRL", "CTA", "CTG", "CTS", "CTU", "CUN", "CUR", "DAC", "DAD", "DAL",
    "DAR", "DEL", "DLA", "DMK", "DMM", "DPS", "DRW", "DSS", "DUR", "DXB", "EBB", "EDI", "EIN", "ELP", "ESB", "EVN",
    "EZE", "FAO", "FIH", "FLL", "FNC", "FUK", "GBE", "GCM", "GDL", "GDN", "GIG", "GLA", "GOI", "GRR", "GRU", "GUA",
    "GUM", "GVA", "GYD", "GYE", "HAJ", "HAN", "HAV", "HBA", "HGH", "HKG", "HKT", "HNL", "HRE", "HRG", "IBZ", "IND",
    "ISB", "ITM", "JAI", "JED", "JNB", "JRO", "KEF", "KGL", "KHH", "KHI", "KIN", "KIX", "KMG", "KRK", "KTM", "KUL",
    "KWI", "LAD", "LAX", "LCA", "LEJ", "LEX", "LFW", "LGW", "LHE", "LIM", "LIN", "LIS", "LJU", "LOS", "LPA", "LPB",
    "LPL", "LTN", "LUN", "MAA", "MBA", "MBJ", "MCI", "MCT", "MDE", "MDW", "MED", "MEL", "MEX", "MFM", "MGA", "MKE",
    "MLA", "MLE", "MMX", "MNL", "MPM", "MRS", "MRU", "MSY", "MTY", "MVD", "MXP", "NAN", "NAP", "NAS", "NBO", "NCE",
    "NCL", "NGO", "NOU", "NQZ", "NTE", "NUE", "OAK", "OGG", "OKA", "ONT", "OOL", "OPO", "ORD", "OTP", "OUA", "PAP",
    "PBI", "PDL", "PEK", "PEN", "PER", "PFO", "PKX", "PLS", "PMI", "PMO", "PNH", "PNQ", "POA", "POM", "POS", "PPT",
    "PRG", "PSA", "PSP", "PTY", "PUJ", "PVD", "PVG", "PVR", "RAK", "RAR", "RDU", "REC", "RGN", "RIC", "RIX", "RMQ",
    "ROB", "RSW", "RTM", "RUH", "SAL", "SAP", "SAT", "SAW", "SCL", "SDQ", "SEZ", "SGN", "SHA", "SHJ", "SIN", "SJC",
    "SJD", "SJJ", "SJO", "SJU", "SKG", "SKP", "SMF", "SNA", "SOF", "SPU", "SSA", "SSH", "STI", "STR", "STT", "SUB",
    "SUV", "SVQ", "SXM", "SZX", "TAS", "TBS", "TFS", "TFU", "TIA", "TIJ", "TLL", "TLS", "TLV", "TNR", "TOS", "TPA",
    "TRD", "TUL", "TUN", "TUS", "UIO", "ULN", "UVF", "VCE", "VCP", "VIE", "VLC", "VNO", "VTE", "VVI", "WAW", "WDH",
    "WLG", "XIY", "ZAG", "ZNZ", "ZQN",
)

/**
 * Registers secondary live-mirror and modeled-estimate adapters without ever replacing a direct official feed.
 */
internal fun registerSecondaryAirports(
    map: MutableMap<String, AirportAdapter>,
    fetcher: AirportFetcher,
    clock: () -> Long,
) {
    val lufthaven = UrlAdapter(
        source = "lufthaven.app",
        fetcher = fetcher,
        clock = clock,
        urlFor = { c -> if (c in LUFTHAVEN_LIVE_CODES) "https://lufthaven-api.admin-e34.workers.dev/api/tsa/wait?airport=$c" else null },
        parse = { body -> LufthavenParser.parse(body, clock()) },
    )
    LUFTHAVEN_LIVE_CODES.forEach { code ->
        if (code !in map) map[code] = lufthaven
    }

    val flightQueue = UrlAdapter(
        source = "flightqueue.com",
        fetcher = fetcher,
        clock = clock,
        urlFor = { c -> if (c in FLIGHTQUEUE_CODES) "https://flightqueue.com/airport/$c" else null },
        parse = FlightQueueParser::parse,
    )
    FLIGHTQUEUE_CODES.forEach { code ->
        if (code !in map) map[code] = flightQueue
    }
}
