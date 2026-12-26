package app.vela.core.hazard

import app.vela.core.model.LatLng
import app.vela.core.util.scan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.util.Locale
import kotlin.math.cos

/**
 * Weather alerts outside the US: official keyless feeds read into the same
 * [Hazard] model (source [HazardSource.CAP]), so the popup rule (alert covers "you"), the chip colors and the route
 * check apply unchanged. What shows is decided in one place, [WorldAlertRules.isShown], for every country: every
 * hazard type (wind, snow and ice, storms, heat, cold, fog, fire, coastal, flood, rain, avalanche...) at CAP Moderate
 * or worse, so a MeteoAlarm yellow level shows as "Moderate Snow Ice Warning" the way Google writes it.
 */
object WorldAlertRules {
    // Flood or heavy-rain products in the languages of the feeds below (substring match, lower case; "rain" is a word start, see RAIN).
    private val FLOOD_WORDS = listOf(
        "flood", "inundat", "precip", "torrential", "deluge", "lluvia", "inondation", "crue", "pluie",
        "alluvion", "pioggia", "idraul", "starkregen", "dauerregen", "hochwasser", "chuva", "cheia", "regn",
        "tulva", "poplav", "powod", "zaplav", "πλημμ", "павод",
        "навод", "ливн", "ливен", "дощ", "дожд",
    )
    private val RAIN = Regex("\\brain") // not "terrain", "Ukraine", "drain"

    // The notice that a warning ended or was withdrawn, and outlooks and statements, are never an alert (word starts, so
    // "Extended Heat Warning" and "uplift" are not end notices).
    private val NOT_A_WARNING = Regex(
        "\\b(lift|cancel|clear|remov|ended|terminat|discontinu|outlook|statement|aufhebung|entwarnung|annul|fin de)",
    )

    private val CYCLONE = Regex("\\b(hurricane|typhoon|cyclone|tropical)")
    private val THUNDER = Regex("\\b(thunder|lightning|hail)")
    private val WINTER = Regex("\\b(snow|ice|icy|icing|frost|freez|blizzard|cold|low temp|avalanche|winter|sleet)")
    private val HEAT = Regex("\\b(heat|high temp|hot)")
    private val FIRE = Regex("\\bfire")
    private val MARINE = Regex("\\b(marine|wave|coast|surge|tide|swell)")
    private val WIND = Regex("\\b(wind|gale|storm)")

    fun isFloodText(s: String?): Boolean {
        val t = s?.lowercase(Locale.ROOT) ?: return false
        return RAIN.containsMatchIn(t) || FLOOD_WORDS.any { t.contains(it) }
    }

    fun isWarningText(s: String?): Boolean {
        val t = s?.lowercase(Locale.ROOT) ?: return true
        return !NOT_A_WARNING.containsMatchIn(t)
    }

    /** Any hazard type at CAP Moderate (yellow) or worse (orange, red), and not an end notice. */
    fun isShown(h: Hazard): Boolean =
        h.severity.ordinal <= HazardSeverity.MODERATE.ordinal && isWarningText(h.title)

    fun kindFor(vararg text: String?): HazardKind {
        val joined = text.filterNotNull().joinToString(" ")
        val s = joined.lowercase(Locale.ROOT)
        return when {
            s.contains("tornado") -> HazardKind.TORNADO
            s.contains("flood") -> HazardKind.FLOOD
            CYCLONE.containsMatchIn(s) -> HazardKind.CYCLONE
            THUNDER.containsMatchIn(s) -> HazardKind.THUNDERSTORM
            WINTER.containsMatchIn(s) -> HazardKind.WINTER
            HEAT.containsMatchIn(s) -> HazardKind.HEAT
            FIRE.containsMatchIn(s) -> HazardKind.FIRE
            s.contains("tsunami") -> HazardKind.TSUNAMI
            MARINE.containsMatchIn(s) -> HazardKind.MARINE
            WIND.containsMatchIn(s) -> HazardKind.WIND
            isFloodText(joined) -> HazardKind.FLOOD
            else -> HazardKind.OTHER
        }
    }
}

enum class WorldFormat { ECCC, METEOALARM_ATOM, CAP_LIST, DWD_WFS, JMA, VIC_GEOJSON, METEOALARM_VIS, CWA_TW, INMET_BR, GDACS, BOM_AU, SAWS_ZA, BMKG_ID }

/** One national feed: where it applies (boxes), where it lives, how to read it. */
data class WorldAdapter(
    val id: String,
    val authority: String,
    val format: WorldFormat,
    val url: String,
    val boxes: List<HazardPolicy.Box>,
    val capBytes: Long = 1_500_000L,
    val ttlMs: Long = 10 * 60 * 1000L,
    /** METEOALARM_VIS: the two-letter MeteoAlarm region code. */
    val code: String = "",
    /** CAP_LIST: the newest alert files read per pass. */
    val maxFiles: Int = 20,
)

object WorldAlertFeeds {
    private fun b(s: Double, w: Double, n: Double, e: Double) = listOf(HazardPolicy.Box(s, w, n, e))
    private fun vis(code: String, name: String, s: Double, w: Double, n: Double, e: Double) = WorldAdapter(
        "ma-" + code.lowercase(Locale.ROOT), "MeteoAlarm ($name)", WorldFormat.METEOALARM_VIS, MeteoAlarmVis.BASE, b(s, w, n, e), code = code,
    )

    val ALL: List<WorldAdapter> = listOf(
        WorldAdapter(
            "ca-eccc", "Environment and Climate Change Canada", WorldFormat.ECCC, "",
            listOf(HazardPolicy.Box(48.0, -141.0, 84.0, -52.0), HazardPolicy.Box(41.6, -89.5, 48.0, -52.0)),
        ),
        // Europe: MeteoAlarm's own map service (all hazard types, every level), one adapter per country.
        vis("AD", "Andorra", 42.33, 1.31, 42.75, 1.87),
        vis("AT", "Austria", 46.27, 9.43, 49.12, 17.26),
        vis("BE", "Belgium", 49.40, 2.45, 51.60, 6.51),
        vis("BA", "Bosnia and Herzegovina", 42.46, 15.63, 45.38, 19.72),
        vis("BG", "Bulgaria", 41.14, 22.26, 44.32, 28.71),
        vis("HR", "Croatia", 42.29, 13.39, 46.65, 19.55),
        vis("CY", "Cyprus", 34.46, 32.17, 35.81, 34.71),
        vis("CZ", "Czechia", 48.45, 11.99, 51.15, 18.96),
        vis("DK", "Denmark", 54.46, 7.98, 57.85, 15.29),
        vis("EE", "Estonia", 57.41, 21.67, 59.79, 28.31),
        vis("FI", "Finland", 59.67, 19.21, 70.19, 31.69),
        vis("FR", "France", 41.23, -5.24, 51.19, 9.66),
        vis("DE", "Germany", 47.17, 5.77, 55.16, 15.14),
        vis("GR", "Greece", 34.70, 19.27, 41.85, 29.75),
        vis("HU", "Hungary", 45.64, 16.01, 48.68, 23.00),
        vis("IS", "Iceland", 63.20, -24.63, 66.67, -13.40),
        vis("IE", "Ireland", 51.32, -10.76, 55.54, -5.90),
        vis("IL", "Israel", 29.39, 34.17, 33.39, 35.78),
        vis("IT", "Italy", 35.39, 6.53, 47.19, 18.62),
        vis("LV", "Latvia", 55.58, 20.87, 58.18, 28.34),
        vis("LT", "Lithuania", 53.80, 20.86, 56.55, 26.94),
        vis("LU", "Luxembourg", 49.35, 5.64, 50.28, 6.63),
        vis("MT", "Malta", 35.71, 14.08, 36.18, 14.67),
        vis("MD", "Moldova", 45.37, 26.52, 48.59, 30.26),
        vis("ME", "Montenegro", 41.74, 18.33, 43.66, 20.45),
        vis("NL", "Netherlands", 50.65, 3.26, 53.66, 7.33),
        vis("NO", "Norway", 57.86, 4.40, 71.28, 31.27),
        vis("PL", "Poland", 48.90, 14.02, 54.94, 24.25),
        vis("PT", "Portugal", 29.93, -31.37, 42.25, -6.09),
        vis("RO", "Romania", 43.52, 20.16, 48.36, 29.81),
        vis("RS", "Serbia", 41.76, 18.75, 46.29, 23.11),
        vis("SK", "Slovakia", 47.63, 16.73, 49.71, 22.67),
        vis("SI", "Slovenia", 45.32, 13.28, 46.98, 16.70),
        vis("ES", "Spain", 27.54, -18.26, 43.89, 4.42),
        vis("SE", "Sweden", 55.24, 10.87, 69.16, 24.27),
        vis("CH", "Switzerland", 45.72, 5.86, 47.91, 10.59),
        vis("UA", "Ukraine", 44.40, 22.06, 52.40, 40.19),
        vis("UK", "United Kingdom", 49.77, -8.75, 60.95, 1.86),
        WorldAdapter(
            "nz-metservice", "MetService New Zealand", WorldFormat.CAP_LIST,
            "https://alerts.metservice.com/cap/rss", b(-47.5, 166.0, -34.0, 178.8),
        ),
        WorldAdapter(
            "kr-kma", "Korea Meteorological Administration", WorldFormat.CAP_LIST,
            "https://www.weather.go.kr/w/rss/cap/warning.do", b(33.0, 124.5, 38.8, 131.9),
        ),
        WorldAdapter(
            "hk-hko", "Hong Kong Observatory", WorldFormat.CAP_LIST,
            "https://alerts.weather.gov.hk/V1/cap_atom.xml", b(22.1, 113.8, 22.6, 114.45),
        ),
        WorldAdapter(
            "sg-mss", "Meteorological Service Singapore", WorldFormat.CAP_LIST,
            "https://www.weather.gov.sg/files/rss/rsscapalert/rsscapalert.xml", b(1.15, 103.55, 1.5, 104.1),
        ),
        WorldAdapter(
            "sg-pub", "PUB Singapore", WorldFormat.CAP_LIST,
            "https://d2x63xuv21a9h4.cloudfront.net/IWMS/rsscapalert.xml", b(1.15, 103.55, 1.5, 104.1),
        ),
        WorldAdapter(
            "jp-jma", "Japan Meteorological Agency", WorldFormat.JMA,
            "https://www.jma.go.jp/bosai/warning/data/r8/map.json", b(24.0, 122.9, 45.7, 146.0), capBytes = 3_000_000L,
        ),
        WorldAdapter(
            "au-vic", "Emergency Victoria", WorldFormat.VIC_GEOJSON,
            "https://emergency.vic.gov.au/public/events-geojson.json", b(-39.3, 140.9, -33.9, 150.1),
        ),
        // Australia outside Victoria (and Victoria's BoM warnings): the Bureau's warning list + CAP files joined to its district shapes.
        WorldAdapter(
            "au-bom", "Bureau of Meteorology", WorldFormat.BOM_AU, BomAustralia.LIST_URL, b(-44.0, 112.0, -9.0, 154.0), capBytes = 600_000L,
        ),
        // Taiwan: the warning page's own data (warning codes in force per county) joined to open county outlines.
        WorldAdapter("tw-cwa", "Central Weather Administration", WorldFormat.CWA_TW, CwaTaiwan.WARN_URL, b(21.7, 118.0, 26.5, 122.1)),
        // Brazil: INMET's public alert list, a GeoJSON outline on every alert.
        WorldAdapter("br-inmet", "INMET", WorldFormat.INMET_BR, InmetBrazil.URL, b(-34.0, -74.0, 5.5, -34.0), capBytes = 3_000_000L),
        // Latin America and Macao: national CAP lists (WMO Alert Hub), read like New Zealand and Korea.
        WorldAdapter(
            "mx-smn", "Servicio Meteorologico Nacional (Mexico)", WorldFormat.CAP_LIST,
            "https://smn.conagua.gob.mx/tools/PHP/feedsmn/cap.php", b(14.4, -118.6, 32.8, -86.5), capBytes = 800_000L, ttlMs = 20 * 60 * 1000L,
        ),
        WorldAdapter(
            "cl-meteo", "Direccion Meteorologica de Chile", WorldFormat.CAP_LIST,
            "https://archivos.meteochile.gob.cl/portaldmc/rss/rss.php", b(-56.0, -76.0, -17.4, -66.4),
        ),
        WorldAdapter(
            "co-ideam", "IDEAM Colombia", WorldFormat.CAP_LIST,
            "https://alertascap.ideam.gov.co/ospa/xml", b(-4.3, -79.1, 13.5, -66.8),
        ),
        WorldAdapter(
            "mo-smg", "Macao Meteorological and Geophysical Bureau", WorldFormat.CAP_LIST,
            "https://rss.dsmg.gov.mo/cap_rss.xml", b(22.05, 113.5, 22.25, 113.65),
        ),
        // More Alert Hub national CAP lists whose files carry polygons (found through CityAlert's source list, read direct).
        WorldAdapter("pa-imhpa", "IMHPA Panama", WorldFormat.CAP_LIST, "https://cap-sources.s3.amazonaws.com/pa-imhpa-es/rss.xml", b(7.1, -83.1, 9.7, -77.1)),
        WorldAdapter("cr-imn", "IMN Costa Rica", WorldFormat.CAP_LIST, "https://cap-sources.s3.amazonaws.com/cr-imn-es/rss.xml", b(5.4, -86.1, 11.3, -82.4)),
        WorldAdapter("jo-meteo", "Jordan Meteorological Department", WorldFormat.CAP_LIST, "https://cap-sources.s3.amazonaws.com/jo-meteo-en/rss.xml", b(29.1, 34.8, 33.4, 39.4)),
        // India: NDMA SACHET, the national CAP list (IMD and the state disaster authorities); the outline is a second file per alert.
        WorldAdapter(
            "in-sachet", "NDMA SACHET (India)", WorldFormat.CAP_LIST,
            "https://sachet.ndma.gov.in/cap_public_website/rss/rss_india.xml", b(6.4, 68.0, 37.2, 97.5), maxFiles = 8, ttlMs = 20 * 60 * 1000L,
        ),
        // Africa and Asia: the national CAP lists whose files carry outlines (found in the WMO Alert Hub register, read at the
        // agency's own address), and the two agencies whose own sites publish JSON.
        WorldAdapter("za-saws", "South African Weather Service", WorldFormat.SAWS_ZA, SawsSouthAfrica.URL, b(-35.0, 16.3, -22.0, 33.0), capBytes = 1_500_000L),
        WorldAdapter("id-bmkg", "BMKG Indonesia", WorldFormat.BMKG_ID, "", b(-11.2, 94.9, 6.3, 141.1), capBytes = 4_000_000L, ttlMs = 15 * 60 * 1000L),
        WorldAdapter("th-tmd", "Thai Meteorological Department", WorldFormat.CAP_LIST, "https://www.tmd.go.th/en/api/xml/CAP", b(5.5, 97.3, 20.5, 105.7), maxFiles = 12),
        WorldAdapter("sa-ncm", "National Center for Meteorology (Saudi Arabia)", WorldFormat.CAP_LIST, "https://ncm.gov.sa/en/cap-alerts", b(16.3, 34.5, 32.2, 55.7), maxFiles = 12),
        WorldAdapter("lk-meteo", "Department of Meteorology Sri Lanka", WorldFormat.CAP_LIST, "https://was.meteo.gov.lk/cap/en/rss.xml", b(5.8, 79.6, 9.9, 81.9)),
        WorldAdapter("mv-met", "Maldives Meteorological Service", WorldFormat.CAP_LIST, "https://cap.meteorology.gov.mv/rss/alerts/", b(-0.8, 72.6, 7.2, 73.8)),
        WorldAdapter("tl-dnmg", "DNMG Timor-Leste", WorldFormat.CAP_LIST, "https://ms-api.dnmg.gov.tl/cap/feed/rss.xml", b(-9.5, 124.0, -8.1, 127.4)),
        WorldAdapter("kw-met", "Kuwait Meteorological Department", WorldFormat.CAP_LIST, "https://www.met.gov.kw/rss_eng/kuwait_cap.xml", b(28.5, 46.5, 30.1, 48.5)),
        // Argentina: the SMN's registered CAP list (an HTML page of links to polygon CAP files; the www site is behind a bot check, this host is not).
        WorldAdapter("ar-smn", "Servicio Meteorologico Nacional (Argentina)", WorldFormat.CAP_LIST, "https://ssl.smn.gob.ar/CAP/AR.php", b(-55.2, -73.6, -21.7, -53.5), capBytes = 400_000L, maxFiles = 40),
        // The global fallback for big events (tropical cyclones and floods at Orange or Red) where no national feed above
        // reads: Latin America, Africa, the Middle East, South and East Asia and Oceania. North America and Europe have their own.
        WorldAdapter(
            "gdacs", "GDACS", WorldFormat.GDACS, "",
            listOf(
                HazardPolicy.Box(-56.0, -92.0, 24.0, -34.0), HazardPolicy.Box(-36.0, -30.0, 40.0, 100.0),
                HazardPolicy.Box(-50.0, 95.0, 46.0, 180.0), HazardPolicy.Box(-50.0, -180.0, 25.0, -140.0),
            ),
            ttlMs = 30 * 60 * 1000L,
        ),
    )

    const val JMA_AREAS_URL = "https://www.jma.go.jp/bosai/common/const/geojson/class10s.json"

    /** The adapters whose country box meets any of [areas] (the view, the place the map calls "you", a route). */
    fun covering(areas: List<HazardPolicy.Box>): List<WorldAdapter> =
        ALL.filter { a -> a.boxes.any { bx -> areas.any { bx.intersects(it.south, it.west, it.north, it.east) } } }

    /**
     * DWD county warnings by the WFS filter: heavy-rain group at Severe or Extreme. The answer holds only those, so it
     * stays small; the WFS box axis order is lat,lon and a box is not needed for a country-sized list.
     */
    const val DWD_URL =
        "https://maps.dwd.de/geoserver/dwd/ows?service=WFS&version=2.0.0&request=GetFeature" +
            "&typeName=dwd:Warnungen_Landkreise&outputFormat=application/json&count=400" +
            "&cql_filter=EC_GROUP%3D%27RAIN%27%20AND%20SEVERITY%20IN%20%28%27Severe%27%2C%27Extreme%27%29"
}

/** A small tolerant reader for CAP and Atom text (regex, no XML parser: the JVM unit tests have none for Android). */
internal object MiniXml {
    private val cache = HashMap<String, Regex>()

    private fun re(tag: String): Regex = synchronized(cache) {
        cache.getOrPut(tag) {
            val p = "(?:[A-Za-z0-9_.-]+:)?$tag"
            Regex("<$p(?:\\s[^>]*)?>(.*?)</$p\\s*>", RegexOption.DOT_MATCHES_ALL)
        }
    }

    fun blocks(xml: String, tag: String): List<String> = re(tag).scan(xml).map { it.groupValues[1] }.toList()

    fun first(xml: String, tag: String): String? =
        re(tag).find(xml)?.groupValues?.get(1)?.let(::decode)?.trim()?.takeIf { it.isNotEmpty() }

    fun all(xml: String, tag: String): List<String> =
        blocks(xml, tag).map { decode(it).trim() }.filter { it.isNotEmpty() }

    /** Every start tag of [tag] (with its attributes) in [xml], for `<link href="..."/>`. */
    fun startTags(xml: String, tag: String): List<String> =
        Regex("<(?:[A-Za-z0-9_.-]+:)?$tag(?:\\s[^>]*)?/?>").scan(xml).map { it.value }.toList()

    fun attr(startTag: String, name: String): String? =
        Regex("\\s$name\\s*=\\s*(\"([^\"]*)\"|'([^']*)')").find(startTag)?.let {
            decode(it.groupValues[2].ifEmpty { it.groupValues[3] })
        }

    fun decode(s: String): String {
        var t = s
        if (t.contains("<![CDATA[")) t = Regex("<!\\[CDATA\\[(.*?)]]>", RegexOption.DOT_MATCHES_ALL).replace(t) { it.groupValues[1] }
        if (!t.contains('&')) return t
        return Regex("&(#x?[0-9A-Fa-f]+|lt|gt|amp|quot|apos);").replace(t) { m ->
            when (val g = m.groupValues[1]) {
                "lt" -> "<"; "gt" -> ">"; "amp" -> "&"; "quot" -> "\""; "apos" -> "'"
                else -> runCatching {
                    val code = if (g[1] == 'x' || g[1] == 'X') g.substring(2).toInt(16) else g.substring(1).toInt()
                    String(Character.toChars(code))
                }.getOrDefault("")
            }
        }
    }
}

/** CAP 1.2 text (a file, or a MeteoAlarm Atom entry) into hazards that carry their own outline. */
object WorldAlertParser {

    private fun ring(text: String): List<LatLng>? {
        val pts = text.trim().split(Regex("\\s+")).mapNotNull { pair ->
            val c = pair.split(',')
            val lat = c.getOrNull(0)?.toDoubleOrNull()
            val lng = c.getOrNull(1)?.toDoubleOrNull()
            if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite()) null else LatLng(lat, lng)
        }
        if (pts.size < 3) return null
        return if (pts.first() == pts.last()) pts else pts + pts.first()
    }

    /** A CAP `<circle>` ("lat,lng radiusKm") as a 24-sided outline. */
    private fun circle(text: String): List<LatLng>? {
        val parts = text.trim().split(Regex("\\s+"))
        val c = parts.getOrNull(0)?.split(',') ?: return null
        val lat = c.getOrNull(0)?.toDoubleOrNull() ?: return null
        val lng = c.getOrNull(1)?.toDoubleOrNull() ?: return null
        val km = parts.getOrNull(1)?.toDoubleOrNull() ?: return null
        val dLat = km / 111.32
        val dLng = km / (111.32 * cos(Math.toRadians(lat)).coerceAtLeast(0.05))
        val pts = (0 until 24).map { i ->
            val a = Math.toRadians(i * 15.0)
            LatLng(lat + dLat * kotlin.math.sin(a), lng + dLng * cos(a))
        }
        return pts + pts.first()
    }

    private fun polygonsOf(xml: String): List<List<List<LatLng>>> =
        (MiniXml.all(xml, "polygon").mapNotNull(::ring) + MiniXml.all(xml, "circle").mapNotNull(::circle)).map { listOf(it) }

    private fun cap(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() }

    /** One CAP file: the English `info` when there is one (else the first language), every area's outline merged. */
    fun parseCap(xml: String, authority: String, idPrefix: String, nowMs: Long = System.currentTimeMillis()): List<Hazard> {
        val status = MiniXml.first(xml, "status")
        if (status != null && !status.equals("Actual", ignoreCase = true)) return emptyList()
        if (MiniXml.first(xml, "msgType").equals("Cancel", ignoreCase = true)) return emptyList()
        val scope = MiniXml.first(xml, "scope")
        if (scope != null && !scope.equals("Public", ignoreCase = true)) return emptyList()
        val identifier = MiniXml.first(xml, "identifier") ?: return emptyList()
        val sent = NwsAlertsParser.parseIsoMs(MiniXml.first(xml, "sent"))
        val infos = MiniXml.blocks(xml.substringBefore("<Signature").ifEmpty { xml }, "info")
        if (infos.isEmpty()) return emptyList()
        val lang = { i: String -> MiniXml.first(i, "language")?.lowercase(Locale.ROOT).orEmpty() }
        // Always English: the en / en-GB / en-US block when the file has one, else the first language, shown through an English
        // title and summary built from the structured fields, with the original text kept for "Show original (<language>)".
        val english = infos.filter { lang(it).startsWith("en") }
        val foreign = english.isEmpty()
        val chosen = english.ifEmpty { infos.filter { lang(it) == lang(infos[0]) } }
        val out = ArrayList<Hazard>()
        chosen.forEachIndexed { idx, info ->
            val expires = NwsAlertsParser.parseIsoMs(MiniXml.first(info, "expires"))
            if (expires != null && expires < nowMs) return@forEachIndexed
            val polys = MiniXml.blocks(info, "area").flatMap(::polygonsOf)
            if (polys.isEmpty()) return@forEachIndexed
            val event = MiniXml.first(info, "event").orEmpty()
            val headline = MiniXml.first(info, "headline")
            val area = MiniXml.all(info, "areaDesc").joinToString("; ").takeIf { it.isNotEmpty() }
            val title: String
            val kind: HazardKind
            var description = MiniXml.first(info, "description").orEmpty()
            var instruction = cap(MiniXml.first(info, "instruction"))
            var original: String? = null
            var originalLang: String? = null
            if (!foreign) {
                title = ((event.takeIf { it.length >= 6 } ?: headline ?: event).ifEmpty { return@forEachIndexed })
                    .replaceFirstChar { it.titlecase(Locale.ROOT) }
                kind = WorldAlertRules.kindFor(event, headline)
            } else {
                if (event.isEmpty() && headline == null) return@forEachIndexed
                // The event names the product ("Aviso de lluvias"); the headline is only read when the event says nothing.
                val name = WorldAlertEnglish.eventName(capParam(info, "awareness_type"), event)
                    .let { if (it == "Weather") WorldAlertEnglish.eventName(null, headline) else it }
                title = WorldAlertEnglish.title(WorldAlertEnglish.levelWord(MiniXml.first(info, "severity"), capParam(info, "awareness_level")), name)
                kind = WorldAlertRules.kindFor(title)
                original = listOfNotNull(headline, description.takeIf { it.isNotEmpty() }, instruction).joinToString("\n\n").takeIf { it.isNotEmpty() }
                originalLang = WorldAlertEnglish.languageName(lang(info))
                description = WorldAlertEnglish.summary(title, area)
                instruction = null
            }
            out.add(
                Hazard(
                    id = if (chosen.size > 1) "$idPrefix:$identifier#$idx" else "$idPrefix:$identifier",
                    source = HazardSource.CAP,
                    kind = kind,
                    severity = NwsAlertsParser.severityFor(MiniXml.first(info, "severity")),
                    title = title,
                    headline = if (foreign) null else headline,
                    description = description,
                    instruction = instruction,
                    areaDesc = area,
                    issuedMs = NwsAlertsParser.parseIsoMs(MiniXml.first(info, "effective")) ?: sent,
                    startsMs = NwsAlertsParser.parseIsoMs(MiniXml.first(info, "onset")) ?: sent,
                    expiresMs = expires,
                    polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys),
                    certainty = cap(MiniXml.first(info, "certainty")),
                    urgency = cap(MiniXml.first(info, "urgency")),
                    issuer = cap(MiniXml.first(info, "senderName")) ?: authority,
                    url = cap(MiniXml.first(info, "web")),
                    originalText = original,
                    originalLanguage = originalLang,
                ),
            )
        }
        return out
    }

    /** One CAP `parameter` value by its valueName (MeteoAlarm's awareness_type and awareness_level). */
    private fun capParam(info: String, name: String): String? =
        MiniXml.blocks(info, "parameter").firstOrNull { MiniXml.first(it, "valueName").equals(name, ignoreCase = true) }
            ?.let { MiniXml.first(it, "value") }

    /**
     * MeteoAlarm "legacy Atom": one entry per warned area, the outline inline (`cap:polygon`) for the countries that
     * publish one; an entry with no outline is dropped (a region code alone cannot say where "you" are).
     */
    fun parseMeteoAlarmAtom(xml: String, authority: String, idPrefix: String, nowMs: Long = System.currentTimeMillis()): List<Hazard> {
        val region = MiniXml.startTags(xml.substringBefore("<entry"), "link")
        val out = ArrayList<Hazard>()
        for (e in MiniXml.blocks(xml, "entry")) {
            val poly = MiniXml.first(e, "polygon")?.let(::ring) ?: continue
            if (!MiniXml.first(e, "status").equals("Actual", ignoreCase = true)) continue
            if (MiniXml.first(e, "message_type").equals("Cancel", ignoreCase = true)) continue
            val expires = NwsAlertsParser.parseIsoMs(MiniXml.first(e, "expires"))
            if (expires != null && expires < nowMs) continue
            val event = MiniXml.first(e, "event") ?: continue
            val polys = listOf(listOf(poly))
            val link = MiniXml.startTags(e, "link").firstOrNull { MiniXml.attr(it, "rel") == "related" }?.let { MiniXml.attr(it, "href") }
            val sent = NwsAlertsParser.parseIsoMs(MiniXml.first(e, "sent"))
            out.add(
                Hazard(
                    id = "$idPrefix:" + (MiniXml.first(e, "id") ?: MiniXml.first(e, "identifier") ?: continue),
                    source = HazardSource.CAP,
                    kind = WorldAlertRules.kindFor(event, MiniXml.first(e, "title")),
                    severity = NwsAlertsParser.severityFor(MiniXml.first(e, "severity")),
                    title = event.replaceFirstChar { it.titlecase(Locale.ROOT) },
                    headline = MiniXml.first(e, "title"),
                    areaDesc = MiniXml.first(e, "areaDesc"),
                    issuedMs = NwsAlertsParser.parseIsoMs(MiniXml.first(e, "effective")) ?: sent,
                    startsMs = NwsAlertsParser.parseIsoMs(MiniXml.first(e, "onset")) ?: sent,
                    expiresMs = expires,
                    polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys),
                    certainty = cap(MiniXml.first(e, "certainty")),
                    urgency = cap(MiniXml.first(e, "urgency")),
                    issuer = authority,
                    url = link ?: region.firstOrNull()?.let { MiniXml.attr(it, "href") },
                ),
            )
        }
        return out
    }

    /** The address of the outline file of a CAP file that has no polygon of its own (parameter "Polygon URL"), only on the file's own host. */
    fun outlineUrl(xml: String, fileUrl: String): String? {
        if (MiniXml.first(xml, "polygon") != null || MiniXml.first(xml, "circle") != null) return null
        val m = Regex("Polygon URL</(?:[A-Za-z0-9_.-]+:)?valueName>\\s*<(?:[A-Za-z0-9_.-]+:)?value>\\s*(https://[^<\\s]+)").find(xml) ?: return null
        val host = { u: String -> u.substringAfter("://").substringBefore('/') }
        return m.groupValues[1].takeIf { host(it) == host(fileUrl) }
    }

    /** The CAP file with the outline file's polygons added as one more area, so [parseCap] sees them. */
    fun withOutline(xml: String, outlineXml: String): String {
        val polys = MiniXml.all(outlineXml, "polygon")
        if (polys.isEmpty()) return xml
        val area = "<area><areaDesc>outline</areaDesc>" + polys.joinToString("") { "<polygon>$it</polygon>" } + "</area>"
        val end = Regex("</(?:[A-Za-z0-9_.-]+:)?info>").find(xml) ?: return xml
        return xml.substring(0, end.range.first) + area + xml.substring(end.range.first)
    }

    class FeedItem(val title: String, val link: String, val summary: String, val pubMs: Long? = null)

    /** An RSS `pubDate` (RFC 1123) or an Atom/ISO time, in epoch milliseconds. */
    fun feedTime(s: String?): Long? {
        // A named UTC zone is GMT for the RFC 1123 reader; any other zone name or language falls to the ISO reader or to null.
        val v = s?.trim()?.takeIf { it.isNotEmpty() }?.replace(Regex("\\s(UTC|UT|Z)$"), " GMT") ?: return null
        return runCatching { java.time.ZonedDateTime.parse(v, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
            ?: NwsAlertsParser.parseIsoMs(v)
    }

    /**
     * Argentina's SMN publishes its CAP list as a web page (ssl.smn.gob.ar/CAP/AR.php): one `div.item` per alert with
     * `titulo`, `fecha` (an RFC 1123 time), `descripcion` and a link to the CAP file.
     */
    /** `&aacute;` / `&#225;` / `&amp;` as the SMN page writes them, to plain text for the English title. */
    internal fun unesc(s: String): String {
        var t = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        t = Regex("&#(\\d+);").replace(t) { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it in 32..0x10FFFF }?.let { String(Character.toChars(it)) } ?: m.value
        }
        return Regex("&([a-zA-Z]+);").replace(t) {
            when (it.groupValues[1]) {
                "aacute" -> "á"; "eacute" -> "é"; "iacute" -> "í"; "oacute" -> "ó"; "uacute" -> "ú"
                "ntilde" -> "ñ"; "uuml" -> "ü"; "iexcl" -> "¡"; "iquest" -> "¿"
                "Aacute" -> "Á"; "Eacute" -> "É"; "Iacute" -> "Í"; "Oacute" -> "Ó"; "Uacute" -> "Ú"; "Ntilde" -> "Ñ"
                else -> it.value
            }
        }
    }

    internal fun parseHtmlFeedItems(html: String): List<FeedItem> =
        html.split("class=\"item\"").drop(1).mapNotNull { b ->
            // The last chunk runs to the end of the page: only its first CAP link and first text rows belong to the item.
            val link = Regex("href=\"(https?://[^\"]+[.]xml)\"").find(b)?.groupValues?.get(1) ?: return@mapNotNull null
            fun div(cls: String) = Regex("class=\"$cls\">(.*?)</div>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1)?.trim().orEmpty().let(::unesc)
            FeedItem(div("titulo"), link, div("descripcion"), feedTime(div("fecha")))
        }

    /** The alert files an RSS or Atom list points at (`<link>` text, or the `href` of an alternate link). */
    fun parseFeedItems(xml: String): List<FeedItem> {
        val blocks = MiniXml.blocks(xml, "item").ifEmpty { MiniXml.blocks(xml, "entry") }
        if (blocks.isEmpty() && xml.contains("class=\"item\"")) return parseHtmlFeedItems(xml)
        return blocks.mapNotNull { b ->
            val text = MiniXml.first(b, "link")?.takeIf { it.startsWith("http") }
            val href = MiniXml.startTags(b, "link")
                .filter { MiniXml.attr(it, "rel").let { r -> r == null || r == "alternate" } }
                .firstNotNullOfOrNull { MiniXml.attr(it, "href") }
            // Colombia's IDEAM lists each CAP file as rel="related" type="application/cap+xml" and has no alternate link.
            val related = MiniXml.startTags(b, "link")
                .filter { MiniXml.attr(it, "rel") == "related" && MiniXml.attr(it, "type")?.contains("cap+xml") == true }
                .firstNotNullOfOrNull { MiniXml.attr(it, "href") }
            val link = text ?: href ?: related ?: return@mapNotNull null
            FeedItem(
                MiniXml.first(b, "title").orEmpty(), link,
                (MiniXml.first(b, "description") ?: MiniXml.first(b, "summary")).orEmpty(),
                feedTime(MiniXml.first(b, "pubDate")) ?: feedTime(MiniXml.first(b, "updated")) ?: feedTime(MiniXml.first(b, "published")),
            )
        }
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** DWD county warnings (WFS GeoJSON), already filtered to heavy rain at Severe or Extreme by the request. */
    fun parseDwd(text: String, nowMs: Long = System.currentTimeMillis()): List<Hazard> {
        val feats = json.parseToJsonElement(text).jsonObject["features"]?.jsonArray ?: return emptyList()
        val out = ArrayList<Hazard>()
        for (f in feats) {
            val p = f.jsonObject["properties"]?.jsonObject ?: continue
            if (p.str("STATUS")?.equals("Actual", true) == false || p.str("MSGTYPE").equals("Cancel", true)) continue
            val expires = NwsAlertsParser.parseIsoMs(p.str("EXPIRES"))
            if (expires != null && expires < nowMs) continue
            val polys = NwsAlertsParser.parsePolygons(geometry(f.jsonObject["geometry"])).takeIf { it.isNotEmpty() } ?: continue
            val group = p.str("EC_GROUP")
            out.add(
                Hazard(
                    id = "de-dwd:" + (p.str("IDENTIFIER") ?: continue) + "/" + (p.str("GC_WARNCELLID") ?: p.str("AREADESC")),
                    source = HazardSource.CAP,
                    kind = if (group.equals("RAIN", true)) HazardKind.FLOOD else NwsAlertsParser.kindForEvent(p.str("EVENT").orEmpty()),
                    severity = NwsAlertsParser.severityFor(p.str("SEVERITY")),
                    title = if (group.equals("RAIN", true)) "Heavy Rain Warning" else {
                        // DWD publishes German event types ("STARKREGEN"); the title is English, the German text stays in the description.
                        WorldAlertEnglish.title(WorldAlertEnglish.levelWord(p.str("SEVERITY"), null), WorldAlertEnglish.dwdEventName(p.str("EVENT") ?: continue))
                    },
                    headline = p.str("HEADLINE"),
                    description = p.str("DESCRIPTION").orEmpty(),
                    instruction = p.str("INSTRUCTION"),
                    areaDesc = p.str("AREADESC"),
                    issuedMs = NwsAlertsParser.parseIsoMs(p.str("EFFECTIVE")) ?: NwsAlertsParser.parseIsoMs(p.str("SENT")),
                    startsMs = NwsAlertsParser.parseIsoMs(p.str("ONSET")),
                    expiresMs = expires,
                    polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys),
                    certainty = p.str("CERTAINTY"),
                    urgency = p.str("URGENCY"),
                    issuer = p.str("SENDERNAME") ?: "Deutscher Wetterdienst",
                    url = p.str("WEB"),
                ),
            )
        }
        return out
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun geometry(e: JsonElement?): GeoJsonGeometryDto? {
        val o = e as? JsonObject ?: return null
        return GeoJsonGeometryDto(o.str("type"), o["coordinates"])
    }

    /** Emergency Victoria warnings: the CAP fields ride in `cap`, the outlines in a GeometryCollection. */
    fun parseVic(text: String, nowMs: Long = System.currentTimeMillis()): List<Hazard> {
        val feats = json.parseToJsonElement(text).jsonObject["features"]?.jsonArray ?: return emptyList()
        val out = ArrayList<Hazard>()
        for (f in feats) {
            val p = f.jsonObject["properties"]?.jsonObject ?: continue
            if (p.str("feedType") != "warning") continue
            val cap = p["cap"] as? JsonObject ?: continue
            val event = cap.str("event") ?: continue
            val g = f.jsonObject["geometry"] as? JsonObject ?: continue
            val geoms = (g["geometries"] as? JsonArray)?.mapNotNull { geometry(it) } ?: listOfNotNull(geometry(g))
            val polys = geoms.flatMap { NwsAlertsParser.parsePolygons(it) }.takeIf { it.isNotEmpty() } ?: continue
            val updated = NwsAlertsParser.parseIsoMs(p.str("updated"))
            val level = p.str("sourceTitle")
            out.add(
                Hazard(
                    id = "au-vic:" + (p.str("id") ?: continue),
                    source = HazardSource.CAP,
                    kind = WorldAlertRules.kindFor(event, level),
                    severity = NwsAlertsParser.severityFor(cap.str("severity")),
                    title = event,
                    headline = level,
                    description = p.str("webBody")?.let { Regex("<[^>]*>").replace(it, " ") }
                        ?.let { MiniXml.decode(it).replace(Regex("\\s+"), " ").trim() }.orEmpty(),
                    areaDesc = p.str("location"),
                    issuedMs = NwsAlertsParser.parseIsoMs(p.str("created")) ?: updated,
                    startsMs = updated,
                    expiresMs = null,
                    polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys),
                    certainty = cap.str("certainty"),
                    urgency = cap.str("urgency"),
                    issuer = cap.str("senderName") ?: "Emergency Victoria",
                    url = p.str("url"),
                ),
            )
        }
        return out
    }

    /** JMA warning codes that are the flood-class products: 03 heavy rain, 04 flood, 33 heavy-rain emergency. */
    val JMA_FLOOD = mapOf(
        "03" to ("Heavy Rain Warning" to HazardSeverity.SEVERE),
        "04" to ("Flood Warning" to HazardSeverity.SEVERE),
        "33" to ("Heavy Rain Emergency Warning" to HazardSeverity.EXTREME),
    )

    /** Every JMA warning (Severe), special warning (Extreme) and advisory (Moderate, the 5-level system's yellow). */
    val JMA_ALL: Map<String, Pair<String, HazardSeverity>> = JMA_FLOOD + mapOf(
        "02" to ("Snowstorm Warning" to HazardSeverity.SEVERE),
        "05" to ("Storm Warning" to HazardSeverity.SEVERE),
        "06" to ("Heavy Snow Warning" to HazardSeverity.SEVERE),
        "07" to ("High Waves Warning" to HazardSeverity.SEVERE),
        "08" to ("Storm Surge Warning" to HazardSeverity.SEVERE),
        "32" to ("Snowstorm Emergency Warning" to HazardSeverity.EXTREME),
        "35" to ("Storm Emergency Warning" to HazardSeverity.EXTREME),
        "36" to ("Heavy Snow Emergency Warning" to HazardSeverity.EXTREME),
        "37" to ("High Waves Emergency Warning" to HazardSeverity.EXTREME),
        "38" to ("Storm Surge Emergency Warning" to HazardSeverity.EXTREME),
        "10" to ("Heavy Rain Advisory" to HazardSeverity.MODERATE),
        "12" to ("Heavy Snow Advisory" to HazardSeverity.MODERATE),
        "13" to ("Blowing Snow Advisory" to HazardSeverity.MODERATE),
        "14" to ("Thunderstorm Advisory" to HazardSeverity.MODERATE),
        "15" to ("Strong Wind Advisory" to HazardSeverity.MODERATE),
        "16" to ("High Waves Advisory" to HazardSeverity.MODERATE),
        "17" to ("Snow Melt Advisory" to HazardSeverity.MODERATE),
        "18" to ("Flood Advisory" to HazardSeverity.MODERATE),
        "19" to ("Storm Surge Advisory" to HazardSeverity.MODERATE),
        "20" to ("Dense Fog Advisory" to HazardSeverity.MODERATE),
        "21" to ("Dry Air Advisory" to HazardSeverity.MODERATE),
        "22" to ("Avalanche Advisory" to HazardSeverity.MODERATE),
        "23" to ("Low Temperature Advisory" to HazardSeverity.MODERATE),
        "24" to ("Frost Advisory" to HazardSeverity.MODERATE),
        "25" to ("Ice Accretion Advisory" to HazardSeverity.MODERATE),
        "26" to ("Snow Accretion Advisory" to HazardSeverity.MODERATE),
    )

    /** The forecast areas (code to name) with a flood-class JMA warning right now, from the r8 report stream. */
    fun parseJmaActive(
        text: String,
        nowMs: Long = System.currentTimeMillis(),
        codes: Map<String, Pair<String, HazardSeverity>> = JMA_FLOOD,
    ): Map<String, List<String>> {
        val reports = json.parseToJsonElement(text).jsonArray.map { it.jsonObject }
            .sortedBy { it.str("controlDatetime").orEmpty() }
        val state = HashMap<String, Pair<Long, List<String>>>()
        for (r in reports) {
            val at = NwsAlertsParser.parseIsoMs(r.str("reportDatetime")) ?: continue
            val items = (r["warning"] as? JsonObject)?.get("class10Items") as? JsonArray ?: continue
            for (it in items) {
                val o = it.jsonObject
                val area = o.str("areaCode") ?: continue
                val active = (o["kinds"] as? JsonArray).orEmpty().mapNotNull { k ->
                    val ko = k.jsonObject
                    ko.str("code")?.takeIf { ko.str("status") != "\u89e3\u9664" }
                }
                state[area] = at to active
            }
        }
        // A report older than 36 h that was never followed by a cancel is stale data, not a live warning.
        return state.filter { nowMs - it.value.first <= 36 * 3_600_000L }
            .mapValues { e -> e.value.second.filter { it in codes } }.filter { it.value.isNotEmpty() }
    }

    /** JMA flood-class areas joined with the forecast-area outlines (`class10s.json`: code, English name, MultiPolygon). */
    fun parseJma(
        active: Map<String, List<String>>,
        areasGeoJson: String,
        nowMs: Long = System.currentTimeMillis(),
        codes: Map<String, Pair<String, HazardSeverity>> = JMA_FLOOD,
    ): List<Hazard> {
        if (active.isEmpty()) return emptyList()
        val out = ArrayList<Hazard>()
        for (f in json.parseToJsonElement(areasGeoJson).jsonObject["features"]?.jsonArray.orEmpty()) {
            val p = f.jsonObject["properties"]?.jsonObject ?: continue
            val code = p.str("code") ?: continue
            val kinds = active[code] ?: continue
            val polys = NwsAlertsParser.parsePolygons(geometry(f.jsonObject["geometry"])).takeIf { it.isNotEmpty() } ?: continue
            val center = HazardPolicy.largestRingCentroid(polys)
            for ((n, k) in kinds.sortedBy { codes[it]?.second?.ordinal ?: 9 }.withIndex()) {
                val (title, sev) = codes[k] ?: continue
                out.add(
                    Hazard(
                        id = "jp-jma:$code-$k", source = HazardSource.CAP, kind = WorldAlertRules.kindFor(title), severity = sev, title = title,
                        areaDesc = p.str("enName") ?: p.str("name"), issuedMs = nowMs, expiresMs = nowMs + 6 * 3_600_000L,
                        polygons = polys, point = center?.let { c -> if (n == 0) c else LatLng(c.lat - 0.07 * n, c.lng) },
                        issuer = "Japan Meteorological Agency", url = "https://www.jma.go.jp/bosai/warning/",
                    ),
                )
            }
        }
        return out
    }
}
