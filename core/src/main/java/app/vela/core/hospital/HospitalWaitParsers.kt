package app.vela.core.hospital

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Pure parsers for keyless public hospital / ER wait-time feeds. */
internal object HospitalWaitParsers {
    private val json = Json { ignoreUnknownKeys = true }
    private val AHS_COORD_RE = Regex("""query=(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""")
    private val HTML_TAG_RE = Regex("""<[^>]+>""")

    /**
     * Parses Alberta Health Services official WaitTimes JSON (`albertahealthservices.ca/Webapps/WaitTimes/api/WaitTimes`).
     * Structure: `{ "<City>": { "Emergency": [ ... ], "Urgent Care": [ ... ] } }`.
     */
    fun parseAhsJson(body: String, fetchedAtMs: Long): List<HospitalFeedEntry> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val out = mutableListOf<HospitalFeedEntry>()
        for ((_, cityEl) in root) {
            val cityObj = cityEl as? JsonObject ?: continue
            for ((catKey, listEl) in cityObj) {
                val arr = listEl as? JsonArray ?: continue
                for (item in arr) {
                    val obj = item as? JsonObject ?: continue
                    val name = obj.str("Name")?.takeIf { it.isNotBlank() } ?: continue
                    val unavailable = obj.str("TimesUnavailable").equals("true", ignoreCase = true)
                    val waitMins = if (unavailable) null else parseErDurationMinutes(obj.str("WaitTime"))
                    val coord = obj.str("GoogleMapsLinkDirection")?.let { link ->
                        AHS_COORD_RE.find(link)?.let { m ->
                            val lat = m.groupValues[1].toDoubleOrNull()
                            val lng = m.groupValues[2].toDoubleOrNull()
                            if (lat != null && lng != null) LatLng(lat, lng) else null
                        }
                    }
                    val note = obj.str("Note")
                        ?.replace(HTML_TAG_RE, " ")
                        ?.replace("&amp;", "&")
                        ?.replace(Regex("""\s+"""), " ")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    val url = obj.str("URL")?.takeIf { it.startsWith("http") }
                        ?: "https://www.albertahealthservices.ca/waittimes/waittimes.aspx"
                    val wait = HospitalWait(
                        hospitalName = name,
                        waitMinutes = waitMins,
                        category = obj.str("Category") ?: catKey,
                        isClosed = false,
                        isEstimate = false,
                        note = note,
                        sourceName = "Alberta Health Services",
                        sourceUrl = url,
                        fetchedAtMs = fetchedAtMs,
                    )
                    if (wait.hasData) out += HospitalFeedEntry(name = name, location = coord, wait = wait)
                }
            }
        }
        return out
    }

    /**
     * Parses ERstat Canada JSON (`api.erstat.ca/api/hospitals?province=XX`), covering 800+ Canadian hospitals.
     * Distinguishes live telemetry (`wait.state == "live"`) from modeled estimates (`"predicted"`) and closures.
     */
    fun parseErstatJson(body: String, fetchedAtMs: Long): List<HospitalFeedEntry> {
        val arr = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return emptyList()
        val out = mutableListOf<HospitalFeedEntry>()
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: continue
            val lat = obj.dbl("lat")
            val lng = obj.dbl("lng")
            val loc = if (lat != null && lng != null) LatLng(lat, lng) else null
            val waitObj = obj["wait"] as? JsonObject
            val state = waitObj?.str("state")?.lowercase()
            val officialStatus = obj.str("official_status")?.lowercase()
            val isClosed = state == "closed" || officialStatus == "closed" || !obj.str("er_closure_start").isNullOrBlank()
            val isEstimate = state == "predicted"
            val waitMins = waitObj?.int("wait_minutes")
                ?: obj.int("er_wait_minutes")
                ?: if (isEstimate) obj.int("predicted_wait_minutes") else null
            val waitLower = waitObj?.int("wait_lower") ?: if (isEstimate) obj.int("predicted_wait_lower") else null
            val waitUpper = waitObj?.int("wait_upper") ?: if (isEstimate) obj.int("predicted_wait_upper") else null
            val waiting = obj.int("er_patients_waiting")?.takeIf { it > 0 }
            val sourceName = waitObj?.str("source_name")
                ?: obj.str("wait_source_name")
                ?: "ERstat"
            val sourceUrl = obj.str("wait_source_url")?.takeIf { it.startsWith("http") }
                ?: "https://erstat.ca/hospitals"
            val note = obj.str("advisory_message") ?: obj.str("official_status_message")
            val wait = HospitalWait(
                hospitalName = name,
                waitMinutes = if (isClosed) null else waitMins,
                waitMinMinutes = if (isClosed) null else waitLower,
                waitMaxMinutes = if (isClosed) null else waitUpper,
                patientsWaiting = waiting,
                isClosed = isClosed,
                isEstimate = isEstimate,
                note = note,
                sourceName = sourceName,
                sourceUrl = sourceUrl,
                fetchedAtMs = fetchedAtMs,
            )
            if (wait.hasData) out += HospitalFeedEntry(name = name, location = loc, wait = wait)
        }
        return out
    }

    private val UK_RECORD_RE = Regex(
        """\\?"name\\?":\\?"([^"\\]{2,120})\\?",\\?"slug\\?":\\?"[^"\\]+\\?".*?\\?"lat\\?":(-?\d+(?:\.\d+)?),\\?"lng\\?":(-?\d+(?:\.\d+)?).*?\\?"trust_name\\?":\\?"([^"\\]*)\\?".*?\\?"wait_minutes\\?":(\d+|null),\\?"patients_waiting\\?":(\d+|null).*?\\?"freshness\\?":\\?"([^"\\]*)\\?"""",
    )

    /**
     * Parses embedded hospital JSON records from A&E Wait Times UK (`aewaittimes.co.uk`), covering UK A&E departments.
     */
    fun parseAeWaitTimesUkHtml(html: String, fetchedAtMs: Long): List<HospitalFeedEntry> {
        val out = mutableListOf<HospitalFeedEntry>()
        for (m in UK_RECORD_RE.findAll(html)) {
            val name = m.groupValues[1].trim()
            val lat = m.groupValues[2].toDoubleOrNull()
            val lng = m.groupValues[3].toDoubleOrNull()
            val trust = m.groupValues[4].trim().takeIf { it.isNotEmpty() }
            val waitMins = m.groupValues[5].toIntOrNull()
            val patients = m.groupValues[6].toIntOrNull()
            val freshness = m.groupValues[7].trim().lowercase()
            if (waitMins == null && patients == null) continue
            val loc = if (lat != null && lng != null) LatLng(lat, lng) else null
            val wait = HospitalWait(
                hospitalName = name,
                waitMinutes = waitMins,
                patientsWaiting = patients,
                isClosed = false,
                isEstimate = freshness != "live" && freshness.isNotEmpty(),
                sourceName = trust ?: "A&E Wait Times UK",
                sourceUrl = "https://aewaittimes.co.uk/",
                fetchedAtMs = fetchedAtMs,
            )
            out += HospitalFeedEntry(name = name, location = loc, wait = wait)
        }
        return out
    }

    private val ADVENT_RE = Regex(
        """<span class="depDisplayName">\s*([^<]+?)\s*</span>\s*<div class="waitTimeSection"[^>]*>\s*<span class="waitTimeNumber">\s*(\d+)\s*</span>\s*<span class="waitTimeUnit">\s*([^<]*?)\s*</span>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** Parses AdventHealth US Epic MyChart EDWaitTimeWidget HTML. */
    fun parseAdventHealthHtml(html: String, fetchedAtMs: Long): List<HospitalFeedEntry> {
        val out = mutableListOf<HospitalFeedEntry>()
        for (m in ADVENT_RE.findAll(html)) {
            val name = decodeHtml(m.groupValues[1])
            val rawNum = m.groupValues[2].toIntOrNull() ?: continue
            val unit = m.groupValues[3].lowercase()
            val mins = if (unit.contains("hr") || unit.contains("hour")) rawNum * 60 else rawNum
            val wait = HospitalWait(
                hospitalName = name,
                waitMinutes = mins,
                sourceName = "AdventHealth",
                sourceUrl = "https://mychart.adventhealth.com/mychartprd/Scheduling/EDWaitTime/EDWaitTimeWidget",
                fetchedAtMs = fetchedAtMs,
            )
            out += HospitalFeedEntry(name = name, location = null, wait = wait)
        }
        return out
    }

    private val WHITECROSS_RE = Regex(
        """data-clinic-name="([^"]+)"[^>]*data-is-open="(True|False)"[^>]*data-coordinates="([^"]+)"[^>]*data-wait-time-score="([^"]*)"""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** Parses White Cross Urgent Care (New Zealand) live wait times HTML. */
    fun parseWhiteCrossNzHtml(html: String, fetchedAtMs: Long): List<HospitalFeedEntry> {
        val out = mutableListOf<HospitalFeedEntry>()
        for (m in WHITECROSS_RE.findAll(html)) {
            val name = decodeHtml(m.groupValues[1])
            val isOpen = m.groupValues[2].equals("true", ignoreCase = true)
            val coords = m.groupValues[3].split(",")
            val lat = coords.getOrNull(0)?.trim()?.toDoubleOrNull()
            val lng = coords.getOrNull(1)?.trim()?.toDoubleOrNull()
            val loc = if (lat != null && lng != null) LatLng(lat, lng) else null
            val mins = m.groupValues[4].trim().toIntOrNull()
            if (isOpen && mins == null) continue
            val wait = HospitalWait(
                hospitalName = name,
                waitMinutes = if (isOpen) mins else null,
                isClosed = !isOpen,
                sourceName = "White Cross Urgent Care",
                sourceUrl = "https://www.whitecross.co.nz/urgent-care-wait-times",
                fetchedAtMs = fetchedAtMs,
            )
            if (wait.hasData) out += HospitalFeedEntry(name = name, location = loc, wait = wait)
        }
        return out
    }

    private val HUG_ITEM_RE = Regex(
        """class="hug_rug_label"[^>]*>\s*(?:<a[^>]*>)?([^<]+)(?:</a>)?\s*</div>[\s\S]{0,1200}?occupancy level-(\d)[\s\S]{0,200}?occupancy-status">\s*([^<]+?)\s*</div>""",
        setOf(RegexOption.IGNORE_CASE),
    )

    /** Parses Réseau Urgences Genève (HUG RUG, Switzerland) live crowding levels. */
    fun parseHugRugChHtml(html: String, fetchedAtMs: Long): List<HospitalFeedEntry> {
        val out = mutableListOf<HospitalFeedEntry>()
        for (m in HUG_ITEM_RE.findAll(html)) {
            val name = decodeHtml(m.groupValues[1])
            val level = m.groupValues[2].toIntOrNull()
            val status = decodeHtml(m.groupValues[3])
            val sev = when (level) {
                1, 2 -> ErWaitSeverity.GREEN
                3 -> ErWaitSeverity.AMBER
                4, 5 -> ErWaitSeverity.RED
                else -> ErWaitSeverity.UNKNOWN
            }
            val wait = HospitalWait(
                hospitalName = name,
                waitMinutes = null,
                statusLabel = status,
                statusSeverity = sev,
                sourceName = "Réseau Urgences Genève (HUG)",
                sourceUrl = "https://www.hug.ch/rug",
                fetchedAtMs = fetchedAtMs,
            )
            if (wait.hasData) out += HospitalFeedEntry(name = name, location = null, wait = wait)
        }
        return out
    }

    private val WA_HEALTH_RE = Regex(
        """<td[^>]*data-title="">\s*([^<]+?)\s*</td>\s*<td[^>]*data-title="T4 ave wait mins">\s*(\d+|--|-)\s*</td>\s*<td[^>]*data-title="in ED waiting">\s*(\d+|--|-)\s*</td>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** Parses WA Health (Western Australia) live Emergency Department activity HTML table. */
    fun parseWaHealthAuHtml(html: String, fetchedAtMs: Long): List<HospitalFeedEntry> {
        val out = mutableListOf<HospitalFeedEntry>()
        for (m in WA_HEALTH_RE.findAll(html)) {
            val name = decodeHtml(m.groupValues[1])
            val waitMins = m.groupValues[2].toIntOrNull()
            val waiting = m.groupValues[3].toIntOrNull()
            if (waitMins == null && waiting == null) continue
            val wait = HospitalWait(
                hospitalName = name,
                waitMinutes = waitMins,
                patientsWaiting = waiting,
                sourceName = "WA Health",
                sourceUrl = "https://www.health.wa.gov.au/Reports-and-publications/Emergency-Department-activity/Data?report=ed_activity_now",
                fetchedAtMs = fetchedAtMs,
            )
            out += HospitalFeedEntry(name = name, location = null, wait = wait)
        }
        return out
    }

    private fun decodeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&quot;", "\"")
        .replace("&#x14C;", "Ō")
        .replace("&#x101;", "ā")
        .replace(Regex("""\s+"""), " ")
        .trim()

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.dbl(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull
}
