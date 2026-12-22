package app.vela.core.hazard

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import java.util.Locale

/**
 * Australia: the Bureau of Meteorology's own public warning list (what bom.gov.au's warnings page reads)
 * and the CAP file of each warning, whose areas are BoM area codes (public weather district NSW_PW001, fire weather
 * district, coastal waters, river catchment, flood watch area). The codes are joined to the Bureau's published district
 * shapes (ftp.bom.gov.au/anon/home/adfd/spatial, product catalogue IDM00001 / 00007 / 00003 / 00017 / 00020), simplified
 * to about 3 km and kept as the resource `au_bom_areas.tsv` (one `CODE<TAB>json polygons` line per area, [lat, lng, ...]
 * rings), read line by line so only the codes in force are parsed.
 */
object BomAustralia {
    const val LIST_URL = "https://api.weather.bom.gov.au/v1/warnings"
    private const val RESOURCE = "au_bom_areas.tsv"
    private val json = Json { ignoreUnknownKeys = true }

    fun capUrl(id: String) = "https://www.bom.gov.au/fwo/$id.cap.xml"

    /** One entry of the Bureau's warning list. */
    data class Item(
        val id: String,
        val shortTitle: String,
        val states: List<String>,
        val phase: String,
        val issued: String,
        val expiryMs: Long?,
    )

    /** States of the entries a pass reads: only warnings whose state meets the view, you or the route (one box per state). */
    val STATE_BOXES: Map<String, HazardPolicy.Box> = mapOf(
        "NSW" to HazardPolicy.Box(-37.6, 140.9, -28.1, 153.7),
        "ACT" to HazardPolicy.Box(-35.95, 148.7, -35.1, 149.4),
        "VIC" to HazardPolicy.Box(-39.3, 140.9, -33.9, 150.1),
        "QLD" to HazardPolicy.Box(-29.2, 138.0, -9.0, 153.6),
        "SA" to HazardPolicy.Box(-38.2, 129.0, -26.0, 141.1),
        "WA" to HazardPolicy.Box(-35.2, 112.9, -13.7, 129.1),
        "TAS" to HazardPolicy.Box(-43.7, 143.8, -39.5, 148.6),
        "NT" to HazardPolicy.Box(-26.1, 129.0, -10.9, 138.1),
    )

    fun parseList(text: String, nowMs: Long): List<Item> = runCatching {
        val data = (json.parseToJsonElement(text) as? JsonObject)?.get("data") as? JsonArray
            ?: return@runCatching emptyList()
        data.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val id = s("id") ?: return@mapNotNull null
            val states = ((o["states"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList())
                .ifEmpty { listOfNotNull(s("state")) }
            val expiry = NwsAlertsParser.parseIsoMs(s("expiry_time"))
            if (expiry != null && expiry < nowMs) return@mapNotNull null
            val phase = s("phase")?.lowercase(Locale.ROOT).orEmpty()
            if (phase == "cancelled" || phase == "canceled") return@mapNotNull null
            Item(id, s("short_title") ?: s("title") ?: "Warning", states, phase, s("issue_time").orEmpty(), expiry)
        }
    }.getOrDefault(emptyList())

    /** Every `AMOC-AreaCode` the CAP file names. */
    fun areaCodes(capXml: String): Set<String> =
        MiniXml.blocks(capXml, "geocode")
            .filter { MiniXml.first(it, "valueName").equals("AMOC-AreaCode", ignoreCase = true) }
            .mapNotNull { MiniXml.first(it, "value")?.uppercase(Locale.ROOT) }
            .toSet()

    // Parsed areas are kept (a few hundred at most) so a refresh does not read the 0.9 MB file again for codes already seen.
    private val parsed = java.util.concurrent.ConcurrentHashMap<String, List<List<List<LatLng>>>>()

    /** The outlines of [codes] from the bundled shapes; a code with no shape (a river station point) is absent. */
    fun outlines(codes: Set<String>): Map<String, List<List<List<LatLng>>>> {
        if (codes.isEmpty()) return emptyMap()
        val out = HashMap<String, List<List<List<LatLng>>>>()
        for (c in codes) parsed[c]?.let { out[c] = it }
        if (out.size == codes.size) return out
        val stream = BomAustralia::class.java.getResourceAsStream(RESOURCE) ?: return emptyMap()
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val code = line.substring(0, tab)
                if (code !in codes || code in out) continue
                runCatching { parsePolygons(json.parseToJsonElement(line.substring(tab + 1))) }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }?.let { out[code] = it; if (parsed.size < 800) parsed[code] = it }
                if (out.size == codes.size) break
            }
        }
        return out
    }

    internal fun parsePolygons(el: JsonElement): List<List<List<LatLng>>> =
        el.jsonArray.map { poly ->
            poly.jsonArray.mapNotNull { ring ->
                val a = ring.jsonArray
                val pts = ArrayList<LatLng>(a.size / 2)
                var i = 0
                while (i + 1 < a.size) {
                    val lat = (a[i] as? JsonPrimitive)?.doubleOrNull
                    val lng = (a[i + 1] as? JsonPrimitive)?.doubleOrNull
                    if (lat != null && lng != null) pts.add(LatLng(lat, lng))
                    i += 2
                }
                pts.takeIf { it.size >= 4 }
            }
        }.filter { it.isNotEmpty() }

    /**
     * One CAP file into hazards: one per `info` block (a flood warning has one per flood class), the polygons being the
     * outlines of that block's areas. [shapes] maps an area code to its outline. A cancel, a test, or a block with no
     * known outline gives nothing.
     */
    fun parse(
        xml: String,
        item: Item?,
        shapes: Map<String, List<List<List<LatLng>>>>,
        nowMs: Long,
    ): List<Hazard> {
        if (MiniXml.first(xml, "status")?.equals("Actual", ignoreCase = true) == false) return emptyList()
        if (MiniXml.first(xml, "msgType").equals("Cancel", ignoreCase = true)) return emptyList()
        val identifier = MiniXml.first(xml, "identifier") ?: return emptyList()
        val sent = NwsAlertsParser.parseIsoMs(MiniXml.first(xml, "sent"))
        val infos = MiniXml.blocks(xml, "info")
        val out = ArrayList<Hazard>()
        infos.forEachIndexed { idx, info ->
            val expires = NwsAlertsParser.parseIsoMs(MiniXml.first(info, "expires"))
            if (expires != null && expires < nowMs) return@forEachIndexed
            val codes = MiniXml.blocks(info, "geocode")
                .filter { MiniXml.first(it, "valueName").equals("AMOC-AreaCode", ignoreCase = true) }
                .mapNotNull { MiniXml.first(it, "value")?.uppercase(Locale.ROOT) }
                .distinct()
            val polys = codes.flatMap { shapes[it].orEmpty() }
            if (polys.isEmpty()) return@forEachIndexed
            val event = MiniXml.first(info, "event").orEmpty()
            val headline = MiniXml.first(info, "headline")
            val title = (headline?.substringBefore(" for ")?.takeIf { it.isNotBlank() } ?: item?.shortTitle ?: event)
                .ifBlank { return@forEachIndexed }
            out.add(
                Hazard(
                    id = "au-bom:" + (item?.id ?: identifier) + (if (infos.size > 1) "#$idx" else ""),
                    source = HazardSource.CAP,
                    kind = WorldAlertRules.kindFor(event, title),
                    severity = NwsAlertsParser.severityFor(MiniXml.first(info, "severity")),
                    title = title,
                    headline = headline,
                    description = MiniXml.first(info, "description").orEmpty(),
                    instruction = MiniXml.first(info, "instruction"),
                    areaDesc = MiniXml.all(info, "areaDesc").joinToString("; ").takeIf { it.isNotEmpty() },
                    issuedMs = NwsAlertsParser.parseIsoMs(MiniXml.first(info, "effective")) ?: sent,
                    startsMs = NwsAlertsParser.parseIsoMs(MiniXml.first(info, "onset")) ?: sent,
                    expiresMs = expires,
                    polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys),
                    certainty = MiniXml.first(info, "certainty")?.takeIf { it != "Unknown" },
                    urgency = MiniXml.first(info, "urgency")?.takeIf { it != "Unknown" },
                    issuer = MiniXml.first(info, "senderName") ?: "Bureau of Meteorology",
                    url = MiniXml.first(info, "web"),
                ),
            )
        }
        return out
    }
}
