package app.vela.core.hazard

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

/**
 * South Africa: the South African Weather Service's own warning page data, `weathersa.co.za/api/WarningAlerts`
 * (a JSON list, each warning with its CAP fields and an outline as "lat,lng lat,lng" text). No key. The times carry no zone
 * (South Africa Standard Time, UTC+2).
 */
object SawsSouthAfrica {
    const val URL = "https://www.weathersa.co.za/api/WarningAlerts"
    private val SAST = ZoneOffset.ofHours(2)
    private val json = Json { ignoreUnknownKeys = true }

    private fun time(s: String?): Long? {
        val t = s?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        NwsAlertsParser.parseIsoMs(t)?.let { return it }
        return runCatching { LocalDateTime.parse(t).toInstant(SAST).toEpochMilli() }.getOrNull()
    }

    private fun ring(text: String?): List<LatLng>? {
        val pts = text.orEmpty().trim().split(Regex("\\s+")).mapNotNull { pair ->
            val c = pair.split(',')
            val lat = c.getOrNull(0)?.toDoubleOrNull()
            val lng = c.getOrNull(1)?.toDoubleOrNull()
            if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite()) null else LatLng(lat, lng)
        }
        if (pts.size < 3) return null
        val closed = if (pts.first() == pts.last()) pts else pts + pts.first()
        return closed.takeIf { it.size >= 4 }
    }

    fun parse(text: String, nowMs: Long): List<Hazard> {
        val arr = runCatching { json.parseToJsonElement(text) as? JsonArray }.getOrNull() ?: return emptyList()
        val out = ArrayList<Hazard>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            if (s("status")?.equals("Actual", ignoreCase = true) == false) continue
            if (s("msgType")?.equals("Cancel", ignoreCase = true) == true) continue
            val expires = time(s("expires"))
            if (expires != null && expires < nowMs) continue
            val event = s("eevent") ?: s("headline") ?: continue
            val polys = listOfNotNull(ring(s("polygon"))).map { listOf(it) }
            if (polys.isEmpty()) continue
            val id = s("warningID") ?: s("identifier") ?: continue
            out.add(
                Hazard(
                    id = "za-saws:$id",
                    source = HazardSource.CAP,
                    kind = WorldAlertRules.kindFor(event, s("headline")),
                    severity = NwsAlertsParser.severityFor(s("severity")),
                    title = event,
                    headline = s("headline"),
                    description = s("description").orEmpty(),
                    instruction = s("instruction"),
                    areaDesc = s("areaDesc"),
                    issuedMs = time(s("sent")),
                    startsMs = time(s("startTime")) ?: time(s("sent")),
                    expiresMs = expires,
                    polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys),
                    certainty = s("certainty"),
                    urgency = s("urgency"),
                    issuer = s("senderName") ?: "South African Weather Service",
                    url = s("web"),
                ),
            )
        }
        return out
    }
}

/**
 * Indonesia: BMKG's nowcasting site (nowcasting.bmkg.go.id) draws its warning areas from a public ArcGIS map
 * service layer, one polygon per sub-district with the report id, the impact categories and the validity window. The
 * service answers only with the site as referrer, as the page does. The active areas ("Area Terjadi") of one report are
 * merged into one alert; the categories are named in English and the Indonesian text rides along as the original.
 */
object BmkgIndonesia {
    const val REFERER = "https://nowcasting.bmkg.go.id/"
    private const val LAYER = "https://nowcasting.bmkg.go.id/arcgis/rest/services/production/nowcasting_publik_phase2/MapServer/2/query"
    private val json = Json { ignoreUnknownKeys = true }

    private val CATEGORIES = mapOf(
        "hujansedang-lebat" to "Moderate to Heavy Rain",
        "hujanlebat" to "Heavy Rain",
        "hujansedang" to "Moderate Rain",
        "kilat/petir" to "Lightning",
        "anginkencang" to "Strong Wind",
        "hujanes" to "Hail",
        "hujanes/angin" to "Hail",
    )

    private fun utc(ms: Long): String =
        java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(ms))

    /** The site's service refuses short or app-style User-Agent strings (HTTP 403); a generic browser string, as the page sends. */
    const val USER_AGENT = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    /** The query for the active areas in [box] (south, west, north, east), generalized to about 500 m. */
    fun url(box: HazardPolicy.Box?, nowMs: Long = 0L): String {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val sb = StringBuilder(LAYER)
        sb.append("?where=").append(enc("tipearea='Area Terjadi'" + if (nowMs > 0L) " AND waktuberakhir > timestamp '${utc(nowMs)}'" else ""))
        sb.append("&outFields=").append(enc("idlaporan,namakecamatan,namakotakab,namaprovinsi,kategoridampak,waktuberlaku,waktuberakhir"))
        sb.append("&f=geojson&returnGeometry=true&maxAllowableOffset=0.005&geometryPrecision=3")
        if (box != null) {
            sb.append("&geometryType=esriGeometryEnvelope&inSR=4326&spatialRel=esriSpatialRelIntersects")
            sb.append("&geometry=").append(enc(String.format(Locale.US, "%.4f,%.4f,%.4f,%.4f", box.west, box.south, box.east, box.north)))
        }
        return sb.toString()
    }

    /** "['HujanSedang-Lebat', 'Kilat/Petir']" as English names. */
    fun categories(raw: String?): List<String> =
        Regex("[A-Za-z/\\-]+").findAll(raw.orEmpty()).map { it.value }
            .mapNotNull { CATEGORIES[it.lowercase(Locale.ROOT)] }
            .distinct().toList()

    private fun joinNames(names: List<String>): String = when (names.size) {
        0 -> "Weather"
        1 -> names[0]
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    }

    fun parse(text: String, nowMs: Long): List<Hazard> {
        val feats = (runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()?.get("features") as? JsonArray) ?: return emptyList()
        class Acc(val cats: LinkedHashSet<String>, val raw: String?, var start: Long?, var end: Long?) {
            val polys = ArrayList<List<List<LatLng>>>()
            val places = LinkedHashSet<String>()
            val regencies = LinkedHashSet<String>()
            val provinces = LinkedHashSet<String>()
        }
        val byReport = LinkedHashMap<String, Acc>()
        for (f in feats) {
            val fo = f as? JsonObject ?: continue
            val p = fo["properties"] as? JsonObject ?: continue
            fun s(k: String) = (p[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            fun l(k: String) = (p[k] as? JsonPrimitive)?.longOrNull
            val id = s("idlaporan") ?: continue
            val end = l("waktuberakhir")
            if (end != null && end < nowMs) continue
            val geom = NwsAlertsParser.polygonsOfJson(fo["geometry"])
            if (geom.isEmpty()) continue
            val acc = byReport.getOrPut(id) { Acc(LinkedHashSet(categories(s("kategoridampak"))), s("kategoridampak"), l("waktuberlaku"), end) }
            // One report's categories are the union over its sub-districts (the first feature may name only one).
            acc.cats.addAll(categories(s("kategoridampak")))
            acc.polys.addAll(geom)
            // The report's window is the widest one its sub-districts carry.
            l("waktuberlaku")?.let { v -> acc.start = acc.start?.let { minOf(it, v) } ?: v }
            if (end != null) acc.end = acc.end?.let { maxOf(it, end) } ?: end
            s("namakecamatan")?.let { acc.places.add(it) }
            s("namakotakab")?.let { acc.regencies.add(it) }
            s("namaprovinsi")?.let { acc.provinces.add(it.lowercase(Locale.ROOT).split(' ').joinToString(" ") { w -> w.replaceFirstChar { c -> c.titlecase(Locale.ROOT) } }) }
        }
        return byReport.map { (id, a) ->
            val polys = a.polys.take(150)
            // A category with no English name is never a title: the alert reads "Moderate Weather Warning" and the Indonesian text stays under "Show original".
            val title = if (a.cats.isEmpty()) "Moderate Weather Warning" else joinNames(a.cats.toList()) + " Warning"
            val area = (a.regencies.take(3) + a.provinces.take(1)).joinToString(", ").takeIf { it.isNotEmpty() }
            Hazard(
                id = "id-bmkg:$id",
                source = HazardSource.CAP,
                // A rain product leads the title and draws the flood waves; lightning and wind alone get their own kinds.
                kind = if (title.contains("Rain")) HazardKind.FLOOD else WorldAlertRules.kindFor(title),
                severity = HazardSeverity.MODERATE,
                title = title,
                description = WorldAlertEnglish.summary(title, area).let {
                    it + (if (a.places.size > 1) " ${a.places.size} sub-districts are in the warning area." else "")
                },
                areaDesc = area,
                issuedMs = a.start,
                startsMs = a.start,
                expiresMs = a.end,
                polygons = polys,
                point = HazardPolicy.largestRingCentroid(polys),
                issuer = "BMKG (Indonesia)",
                url = REFERER,
                originalText = a.raw?.let { "Dampak: $it" },
                originalLanguage = "Indonesian",
            )
        }
    }
}
