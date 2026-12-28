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
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/*
 * Sources found by reading what the official websites load: MeteoAlarm's own map service (all of
 * Europe, every hazard type and level), the CWA Taiwan warning page data, and the INMET Brazil alert list. Each
 * one reads into the same [Hazard] model (source CAP) as the CAP feeds in WorldAlerts.kt.
 */

/** A small Mapbox vector tile reader: one named layer, its feature properties and polygon rings in tile units. */
internal object MvtReader {
    class Feature(val props: Map<String, Any>, val geomType: Int, val rings: List<IntArray>)

    class Layer(val extent: Int, val features: List<Feature>)

    private class Pb(val b: ByteArray, var p: Int, val end: Int) {
        fun more() = p < end

        fun varint(): Long {
            var r = 0L
            var s = 0
            while (true) {
                if (p >= end || s > 63) throw IllegalStateException("bad varint")
                val x = b[p++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl s)
                if (x < 0x80) return r
                s += 7
            }
        }

        fun len(): Int {
            val l = varint().toInt()
            if (l < 0 || p + l > end) throw IllegalStateException("bad length")
            return l
        }

        fun sub(): Pb {
            val l = len()
            val s = Pb(b, p, p + l)
            p += l
            return s
        }

        fun str(): String {
            val l = len()
            val s = String(b, p, l, Charsets.UTF_8)
            p += l
            return s
        }

        fun skip(wire: Int) {
            when (wire) {
                0 -> varint()
                1 -> p += 8
                2 -> p += len()
                5 -> p += 4
                else -> throw IllegalStateException("bad wire type")
            }
            if (p > end) throw IllegalStateException("overrun")
        }
    }

    /** The layer called [name], or null when the tile has none (or is not a vector tile). */
    fun layer(bytes: ByteArray, name: String): Layer? = runCatching {
        val tile = Pb(bytes, 0, bytes.size)
        var found: Layer? = null
        while (tile.more() && found == null) {
            val t = tile.varint().toInt()
            if ((t ushr 3) == 3 && (t and 7) == 2) found = readLayer(tile.sub(), name) else tile.skip(t and 7)
        }
        found
    }.getOrNull()

    private fun readLayer(l: Pb, want: String): Layer? {
        var name: String? = null
        var extent = 4096
        val keys = ArrayList<String>()
        val values = ArrayList<Any>()
        val feats = ArrayList<Pb>()
        while (l.more()) {
            val t = l.varint().toInt()
            val w = t and 7
            when {
                (t ushr 3) == 1 && w == 2 -> name = l.str()
                (t ushr 3) == 2 && w == 2 -> feats.add(l.sub())
                (t ushr 3) == 3 && w == 2 -> keys.add(l.str())
                (t ushr 3) == 4 && w == 2 -> values.add(readValue(l.sub()))
                (t ushr 3) == 5 && w == 0 -> extent = l.varint().toInt()
                else -> l.skip(w)
            }
        }
        if (name != want) return null
        return Layer(extent, feats.map { readFeature(it, keys, values) })
    }

    private fun readValue(v: Pb): Any {
        var out: Any = ""
        while (v.more()) {
            val t = v.varint().toInt()
            val w = t and 7
            when (t ushr 3) {
                1 -> out = v.str()
                4, 5 -> out = v.varint()
                6 -> { val z = v.varint(); out = (z ushr 1) xor -(z and 1) }
                7 -> out = v.varint() != 0L
                else -> v.skip(w) // float and double are never read here
            }
        }
        return out
    }

    private fun readFeature(f: Pb, keys: List<String>, values: List<Any>): Feature {
        var tags = LongArray(0)
        var type = 0
        var geom: Pb? = null
        while (f.more()) {
            val t = f.varint().toInt()
            val w = t and 7
            when {
                (t ushr 3) == 2 && w == 2 -> {
                    val s = f.sub()
                    val tmp = ArrayList<Long>()
                    while (s.more()) tmp.add(s.varint())
                    tags = tmp.toLongArray()
                }
                (t ushr 3) == 3 && w == 0 -> type = f.varint().toInt()
                (t ushr 3) == 4 && w == 2 -> geom = f.sub()
                else -> f.skip(w)
            }
        }
        val props = HashMap<String, Any>()
        var i = 0
        while (i + 1 < tags.size) {
            val k = keys.getOrNull(tags[i].toInt())
            val v = values.getOrNull(tags[i + 1].toInt())
            if (k != null && v != null) props[k] = v
            i += 2
        }
        return Feature(props, type, geom?.let(::readRings).orEmpty())
    }

    private fun zig(v: Long): Int = ((v ushr 1) xor -(v and 1)).toInt()

    private fun readRings(g: Pb): List<IntArray> {
        val rings = ArrayList<IntArray>()
        var cur = ArrayList<Int>()
        var x = 0
        var y = 0
        fun flush() {
            if (cur.size >= 6) rings.add(cur.toIntArray())
            cur = ArrayList()
        }
        while (g.more()) {
            val c = g.varint().toInt()
            val cmd = c and 7
            val count = c ushr 3
            if (cmd == 7) { flush(); continue }
            repeat(count) {
                x += zig(g.varint())
                y += zig(g.varint())
                if (cmd == 1) flush()
                cur.add(x)
                cur.add(y)
            }
        }
        flush()
        return rings
    }

    /** Polygons of one feature as lat/lng: a ring with positive area opens a polygon, a negative one is a hole of it. */
    fun polygons(f: Feature, z: Int, tx: Int, ty: Int, extent: Int): List<List<List<LatLng>>> {
        val out = ArrayList<MutableList<List<LatLng>>>()
        val n = (1 shl z).toDouble()
        for (r in f.rings) {
            var area = 0L
            val m = r.size / 2
            for (i in 0 until m) {
                val j = (i + 1) % m
                area += r[2 * i].toLong() * r[2 * j + 1] - r[2 * j].toLong() * r[2 * i + 1]
            }
            val pts = ArrayList<LatLng>(m + 1)
            for (i in 0 until m) {
                val lng = (tx + r[2 * i].toDouble() / extent) / n * 360.0 - 180.0
                val lat = Math.toDegrees(atan(sinh(PI * (1 - 2 * (ty + r[2 * i + 1].toDouble() / extent) / n))))
                pts.add(LatLng(lat, lng))
            }
            pts.add(pts[0])
            if (area > 0) out.add(mutableListOf(pts)) else if (area < 0 && out.isNotEmpty()) out.last().add(pts)
        }
        return out
    }

    /** The tile column and row of a place at zoom [z]. */
    fun tileOf(lat: Double, lng: Double, z: Int): Pair<Int, Int> {
        val n = 1 shl z
        val x = floor((lng + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
        val la = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val y = floor((1.0 - ln(tan(la) + 1.0 / kotlin.math.cos(la)) / PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
        return x to y
    }
}

private val sjson = Json { ignoreUnknownKeys = true }

private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.i(k: String): Int? = (this[k] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()

private fun geometryOf(e: JsonElement?): GeoJsonGeometryDto? {
    val o = e as? JsonObject ?: return null
    return GeoJsonGeometryDto(o.s("type"), o["coordinates"])
}

/**
 * MeteoAlarm's own map service (`visservice.meteoalarm.org`, what meteoalarm.org draws): for a country the active
 * warnings by area, level and hazard type, the area names, and the area outlines as vector tiles. It covers all 38
 * participating countries with every level the website shows (yellow Moderate included).
 */
object MeteoAlarmVis {
    const val BASE = "https://visservice.meteoalarm.org"
    const val ZOOM = 5
    const val MAX_TILES = 16
    private const val TILE_SET_CAP = 256 // a corrupt box cannot grow the candidate set past this
    const val WEB = "https://meteoalarm.org/en/live/"
    private const val STACK_STEP_DEG = 0.07

    class Active(val featureId: String, val levelId: Int, val typeId: Int)

    class Area(val name: String, val west: Double, val south: Double, val east: Double, val north: Double)

    class Regional(val active: List<Active>, val areas: Map<String, Area>)

    class Detail(
        val typeId: Int,
        val levelId: Int,
        val description: String?,
        val instruction: String?,
        val sentMs: Long?,
        val startMs: Long?,
        val endMs: Long?,
        val issuer: String?,
        val url: String?,
        /** The text in the service's own language when it has no English one ([description] is then null), and that language's code. */
        val original: String? = null,
        val originalLang: String? = null,
    )

    private val TYPES = mapOf(
        1 to ("Wind" to HazardKind.WIND), 2 to ("Snow and Ice" to HazardKind.WINTER), 3 to ("Thunderstorm" to HazardKind.THUNDERSTORM),
        4 to ("Fog" to HazardKind.OTHER), 5 to ("Heat" to HazardKind.HEAT), 6 to ("Cold" to HazardKind.WINTER),
        7 to ("Coastal" to HazardKind.MARINE), 8 to ("Wildfire" to HazardKind.FIRE), 9 to ("Avalanche" to HazardKind.WINTER),
        10 to ("Rain" to HazardKind.FLOOD), 12 to ("Flood" to HazardKind.FLOOD), 13 to ("Rain and Flooding" to HazardKind.FLOOD),
        14 to ("Marine" to HazardKind.MARINE), 15 to ("Drought" to HazardKind.OTHER),
    )

    private val LEVELS = mapOf(
        1 to ("Extreme" to HazardSeverity.EXTREME), 2 to ("Severe" to HazardSeverity.SEVERE), 3 to ("Moderate" to HazardSeverity.MODERATE),
    )

    fun regionalUrl(code: String, ref: String) = "$BASE/api/v1/stream-buffers/live/hazards/$code?language=en&preset=now&referenceDate=$ref"

    fun detailsUrl(featureId: String, ref: String) =
        "$BASE/api/v1/stream-buffers/live/features/$featureId/warnings?language=en&preset=now&referenceDate=$ref"

    fun tileUrl(z: Int, x: Int, y: Int, ref: String) = "$BASE/stream-buffers/live/tiles/$z/$x/$y.mvt?preset=now&referenceDate=$ref"

    /** The reference time as the website sends it (an ISO instant, colons and all encoded). */
    fun reference(nowMs: Long): String =
        java.net.URLEncoder.encode(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(java.time.Instant.ofEpochMilli(nowMs).atOffset(ZoneOffset.UTC)), "UTF-8")

    fun parseRegional(text: String): Regional? = runCatching {
        val root = sjson.parseToJsonElement(text).jsonObject
        val areas = HashMap<String, Area>()
        for (a in root["areas"]?.jsonArray.orEmpty()) {
            val o = a.jsonObject
            val id = o.s("featureId") ?: continue
            val bb = o["bb"]?.jsonArray ?: continue
            val sw = bb[0].jsonArray
            val ne = bb[1].jsonArray
            areas[id] = Area(
                o.s("name").orEmpty(), sw[0].toString().toDouble(), sw[1].toString().toDouble(),
                ne[0].toString().toDouble(), ne[1].toString().toDouble(),
            )
        }
        val active = root["hazards"]?.jsonArray.orEmpty().mapNotNull { h ->
            val o = h.jsonObject
            val f = o.s("featureId") ?: return@mapNotNull null
            val l = o.i("levelId") ?: return@mapNotNull null
            val t = o.i("typeId") ?: return@mapNotNull null
            if (l in LEVELS) Active(f, l, t) else null
        }
        Regional(active, areas)
    }.getOrNull()

    /** The English text of a `{"en": ..., "fr": ...}` field; null when the service has none. */
    private fun english(e: JsonElement?): String? {
        val o = e as? JsonObject ?: return (e as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        return o.s("en") ?: o.s("en-GB") ?: o.s("en-US")
    }

    /** The first non-English text of such a field with its language code. */
    private fun foreign(e: JsonElement?): Pair<String, String>? =
        (e as? JsonObject)?.entries?.firstNotNullOfOrNull { (k, v) ->
            (v as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && !k.startsWith("en") }?.let { k to it }
        }

    fun parseDetails(text: String): List<Detail> = runCatching {
        sjson.parseToJsonElement(text).jsonObject["warnings"]?.jsonArray.orEmpty().mapNotNull { w ->
            val o = w.jsonObject
            val orig = o["originator"] as? JsonObject
            val desc = english(o["description"])
            val instr = english(o["instruction"])
            val fd = if (desc == null) foreign(o["description"]) else null
            val fi = if (instr == null) foreign(o["instruction"]) else null
            Detail(
                typeId = o.i("typeId") ?: return@mapNotNull null,
                levelId = o.i("levelId") ?: return@mapNotNull null,
                description = desc,
                instruction = instr,
                original = listOfNotNull(fd?.second, fi?.second).joinToString("\n\n").takeIf { it.isNotEmpty() },
                originalLang = fd?.first ?: fi?.first,
                sentMs = NwsAlertsParser.parseIsoMs(o.s("sent")),
                startMs = NwsAlertsParser.parseIsoMs(o.s("startDate")),
                endMs = NwsAlertsParser.parseIsoMs(o.s("endDate")),
                issuer = orig?.s("name"),
                url = orig?.s("url"),
            )
        }
    }.getOrDefault(emptyList())

    /** Every tile (zoom [ZOOM]) that any of the area boxes touches; the caller reads at most [MAX_TILES] of them. */
    fun tilesFor(areas: Collection<Area>): List<Pair<Int, Int>> {
        val out = LinkedHashSet<Pair<Int, Int>>()
        for (a in areas) {
            val (xa, ya) = MvtReader.tileOf(a.south, a.west, ZOOM)
            val (xb, yb) = MvtReader.tileOf(a.north, a.east, ZOOM)
            for (x in minOf(xa, xb)..maxOf(xa, xb)) for (y in minOf(ya, yb)..maxOf(ya, yb)) {
                if (out.size >= TILE_SET_CAP) return out.toList()
                out.add(x to y)
            }
        }
        return out.toList()
    }

    /** The outlines of [wanted] features found in one `areas` tile. */
    fun shapesIn(bytes: ByteArray, x: Int, y: Int, wanted: Set<String>): Map<String, List<List<List<LatLng>>>> {
        val layer = MvtReader.layer(bytes, "areas") ?: return emptyMap()
        val out = HashMap<String, MutableList<List<List<LatLng>>>>()
        for (f in layer.features) {
            val id = f.props["uuid"] as? String ?: continue
            if (id !in wanted) continue
            out.getOrPut(id) { ArrayList() }.addAll(MvtReader.polygons(f, ZOOM, x, y, layer.extent))
        }
        return out
    }

    private fun vertices(p: List<List<List<LatLng>>>) = p.sumOf { poly -> poly.sumOf { it.size } }

    /**
     * An area that sits on several tiles is in each of them, whole or cut at the tile's buffer; the copy with the most
     * vertices is the whole one.
     */
    fun richer(a: List<List<List<LatLng>>>?, b: List<List<List<LatLng>>>): List<List<List<LatLng>>> =
        if (a == null || vertices(b) > vertices(a)) b else a

    fun typeLabel(typeId: Int): String = TYPES[typeId]?.first ?: "Weather"

    /** One hazard per active (area, type); [shapes] and [details] come from the caller's caches. */
    fun build(
        code: String,
        regional: Regional,
        shapes: (String) -> List<List<List<LatLng>>>?,
        details: (String) -> List<Detail>,
        nowMs: Long,
    ): List<Hazard> {
        val worst = HashMap<Pair<String, Int>, Active>()
        for (a in regional.active) {
            val k = a.featureId to a.typeId
            val old = worst[k]
            if (old == null || a.levelId < old.levelId) worst[k] = a
        }
        val out = ArrayList<Hazard>(worst.size)
        // Several types on one area share its center: each further one sits a little south of the last so the labels do not print over each other.
        val stacked = HashMap<String, Int>()
        for (a in worst.values.sortedWith(compareBy({ it.featureId }, { it.typeId }))) {
            val polys = shapes(a.featureId)?.takeIf { it.isNotEmpty() } ?: continue
            val (levelName, severity) = LEVELS[a.levelId] ?: continue
            val (typeName, kind) = TYPES[a.typeId] ?: ("Weather" to HazardKind.OTHER)
            // An expired window of the same area and type must not hide a live one: look only at the windows still running.
            val all = details(a.featureId).filter { it.typeId == a.typeId }
            val live = all.filter { it.endMs == null || it.endMs >= nowMs }
            val d = live.firstOrNull { it.levelId == a.levelId } ?: live.firstOrNull()
            if (d == null && all.isNotEmpty()) continue // every window of it is over
            val title = "$levelName $typeName Warning"
            val area = regional.areas[a.featureId]?.name?.takeIf { it.isNotEmpty() }
            out.add(
                Hazard(
                    id = "ma-$code:${a.featureId}:${a.typeId}",
                    source = HazardSource.CAP,
                    kind = kind,
                    severity = severity,
                    title = title,
                    // Always English: a service text with no English version becomes one summary sentence, the original kept apart.
                    description = d?.description ?: if (d?.original != null) WorldAlertEnglish.summary(title, area) else "",
                    originalText = d?.original,
                    originalLanguage = d?.originalLang?.let(WorldAlertEnglish::languageName),
                    instruction = d?.instruction,
                    areaDesc = regional.areas[a.featureId]?.name?.takeIf { it.isNotEmpty() },
                    issuedMs = d?.sentMs,
                    startsMs = d?.startMs,
                    expiresMs = d?.endMs,
                    polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys)?.let { c ->
                        val n = stacked.merge(a.featureId, 1, Int::plus)!! - 1
                        if (n == 0) c else LatLng(c.lat - STACK_STEP_DEG * n, c.lng)
                    },
                    issuer = d?.issuer ?: "MeteoAlarm",
                    url = d?.url ?: WEB,
                ),
            )
        }
        return out
    }
}

/**
 * CWA Taiwan: the warning page's own data. `Warning_Taiwan.js` lists the warning codes in force per county,
 * `Warning_Content.js` carries the English bulletin; the county outlines come from geoBoundaries (open data), joined by name.
 */
object CwaTaiwan {
    const val WARN_URL = "https://www.cwa.gov.tw/Data/js/warn/Warning_Taiwan.js"
    const val CONTENT_URL = "https://www.cwa.gov.tw/Data/js/warn/Warning_Content.js"
    const val BOUNDS_API = "https://www.geoboundaries.org/api/current/gbOpen/TWN/ADM1/"
    const val WEB = "https://www.cwa.gov.tw/V8/E/W/Warning/"

    class County(val id: String, val en: String, val shape: String)

    val COUNTIES = listOf(
        County("10017", "Keelung City", "Keelung"), County("63", "Taipei City", "Taipei"), County("65", "New Taipei City", "New Taipei"),
        County("68", "Taoyuan City", "Taoyuan"), County("10018", "Hsinchu City", "Hsinchu"), County("10004", "Hsinchu County", "Hsinchu County"),
        County("10005", "Miaoli County", "Miaoli County"), County("66", "Taichung City", "Taichung"), County("10007", "Changhua County", "Changhua County"),
        County("10008", "Nantou County", "Nantou County"), County("10009", "Yunlin County", "Yunlin County"), County("10020", "Chiayi City", "Chiayi"),
        County("10010", "Chiayi County", "Chiayi County"), County("67", "Tainan City", "Tainan"), County("64", "Kaohsiung City", "Kaohsiung"),
        County("10013", "Pingtung County", "Pingtung County"), County("10002", "Yilan County", "Yilan County"), County("10015", "Hualien County", "Hualien County"),
        County("10014", "Taitung County", "Taitung County"), County("10016", "Penghu County", "Penghu"), County("09020", "Kinmen County", "Kinmen"),
        County("09007", "Lienchiang County", "Matsu Islands"),
    )

    class Info(val title: String, val severity: HazardSeverity, val kind: HazardKind)

    private val M = HazardSeverity.MODERATE
    private val S = HazardSeverity.SEVERE
    private val X = HazardSeverity.EXTREME

    /** Warning code (W25-2 = strong wind, orange) to its English name, level and kind; null for a code this does not know. */
    fun info(code: String): Info? = when (code) {
        "W21" -> Info("Typhoon Warning", S, HazardKind.CYCLONE)
        "W25", "W25-1" -> Info("Strong Wind Advisory", M, HazardKind.WIND)
        "W25-2" -> Info("Strong Wind Advisory", S, HazardKind.WIND)
        "W25-3" -> Info("Strong Wind Advisory", X, HazardKind.WIND)
        "W26", "W26-1" -> Info("Heavy Rain Advisory", M, HazardKind.FLOOD)
        "W26-2" -> Info("Extremely Heavy Rain Advisory", S, HazardKind.FLOOD)
        "W26-3" -> Info("Torrential Rain Advisory", S, HazardKind.FLOOD)
        "W26-4" -> Info("Extremely Torrential Rain Advisory", X, HazardKind.FLOOD)
        "W27" -> Info("Dense Fog Advisory", M, HazardKind.OTHER)
        "W28", "W28-1" -> Info("Cold Surge Advisory", M, HazardKind.WINTER)
        "W28-2" -> Info("Cold Surge Advisory", S, HazardKind.WINTER)
        "W28-3" -> Info("Cold Surge Advisory", X, HazardKind.WINTER)
        "W29", "W29-1" -> Info("Heat Advisory", M, HazardKind.HEAT)
        "W29-2" -> Info("Heat Advisory", S, HazardKind.HEAT)
        "W29-3" -> Info("Heat Advisory", X, HazardKind.HEAT)
        "W33" -> Info("Severe Thunderstorm Alert", S, HazardKind.THUNDERSTORM)
        else -> null
    }

    /** County id to the warning codes in force there, from `var WarnTown = { '63':{'T':[],'C':['W25-1']}, ... }`. */
    fun parseActive(js: String): Map<String, Set<String>> {
        val out = HashMap<String, Set<String>>()
        val code = Regex("'(W\\d+(?:-\\d+)?)'")
        for (m in Regex("'(\\d{2,5})'\\s*:\\s*\\{([^}]*)\\}").scan(js)) {
            val codes = code.findAll(m.groupValues[2]).map { it.groupValues[1] }.toSet()
            if (codes.isNotEmpty()) out[m.groupValues[1]] = out[m.groupValues[1]].orEmpty() + codes
        }
        return out
    }

    class Content(val title: String, val issuedMs: Long?, val validToMs: Long?, val text: String)

    private fun unescapeJs(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> sb.append('\n')
                    'r' -> {} // the bulletins write \r\n: the \n alone breaks the line
                    't' -> sb.append('\t')
                    'u' -> if (i + 5 < s.length) {
                        sb.append(s.substring(i + 2, i + 6).toIntOrNull(16)?.toChar() ?: '?')
                        i += 4
                    } else {
                        i = s.length // a cut-off escape at the end of the text
                    }
                    else -> sb.append(n)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun jsField(block: String, name: String): String? =
        Regex("'$name'\\s*:\\s*'((?:[^'\\\\]|\\\\.)*)'", RegexOption.DOT_MATCHES_ALL).find(block)?.groupValues?.get(1)?.let(::unescapeJs)

    private val TAGS = Regex("<[^>]*>")
    private val BREAKS = Regex("(?i)<br\\s*/?>|</p>")
    private val BLANKS = Regex("[ \\t]+")
    private val BLANK_LINES = Regex("\\n\\s*\\n+")

    /** The bulletin as plain text: tags dropped, the common entities decoded, blank runs squeezed. */
    private fun plainText(s: String): String =
        s.replace(BREAKS, "\n").replace(TAGS, "").replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace(BLANKS, " ").replace(BLANK_LINES, "\n").trim()

    private val TIME = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")

    private fun taipeiMs(s: String?): Long? =
        // "2026/11/29 03:00", also with "-" separators or seconds: only the first 16 characters are read.
        runCatching { LocalDateTime.parse(s!!.trim().replace('-', '/').take(16), TIME).toInstant(ZoneOffset.ofHours(8)).toEpochMilli() }.getOrNull()

    /** The English bulletin per base code (`W25`), from `var WarnContent = { 'W25':{'C':{...},'E':{...}} }`. */
    fun parseContent(js: String): Map<String, Content> {
        val out = HashMap<String, Content>()
        val body = js.substringAfter("var WarnContent =", js)
        val heads = Regex("'(W\\d+)'\\s*:\\s*\\{").scan(body).toList()
        for ((i, h) in heads.withIndex()) {
            val seg = body.substring(h.range.last, heads.getOrNull(i + 1)?.range?.first ?: body.length)
            val e = seg.substringAfter("'E':", "").takeIf { it.isNotEmpty() } ?: continue
            val title = jsField(e, "title") ?: continue
            val text = plainText((jsField(e, "content_web") ?: jsField(e, "content")).orEmpty())
            out[h.groupValues[1]] = Content(title, taipeiMs(jsField(e, "issued")), taipeiMs(jsField(e, "validto")), text.take(1500))
        }
        return out
    }

    /** The simplified county outline file named by the geoBoundaries API reply. */
    fun shapeUrl(apiJson: String): String? = runCatching {
        sjson.parseToJsonElement(apiJson).jsonObject.s("simplifiedGeometryGeoJSON")?.takeIf { it.startsWith("https://") }
    }.getOrNull()

    fun build(active: Map<String, Set<String>>, content: Map<String, Content>, outlines: String, nowMs: Long): List<Hazard> {
        if (active.isEmpty()) return emptyList()
        val shapes = HashMap<String, List<List<List<LatLng>>>>()
        val features = runCatching { (sjson.parseToJsonElement(outlines) as? JsonObject)?.get("features") as? JsonArray }.getOrNull() ?: return emptyList()
        for (f in features) {
            val fo = f as? JsonObject ?: continue
            val name = (fo["properties"] as? JsonObject)?.s("shapeName") ?: continue
            val polys = NwsAlertsParser.parsePolygons(geometryOf(fo["geometry"]))
            if (polys.isNotEmpty()) shapes[name] = shapes[name].orEmpty() + polys // a county on several features keeps all of them
        }
        val out = ArrayList<Hazard>()
        for (c in COUNTIES) {
            val codes = active[c.id] ?: continue
            val polys = shapes[c.shape] ?: continue
            // One hazard per hazard family in a county: the worst level of it.
            val byFamily = codes.mapNotNull { code -> info(code)?.let { code to it } }.groupBy { it.first.substringBefore('-') }
            for ((family, list) in byFamily) {
                val inf = list.minByOrNull { it.second.severity.ordinal }?.second ?: continue
                val ct = content[family]
                if (ct?.validToMs != null && ct.validToMs < nowMs) continue
                out.add(
                    Hazard(
                        id = "tw-cwa:${c.id}:$family", source = HazardSource.CAP, kind = inf.kind, severity = inf.severity,
                        title = inf.title, headline = ct?.title, description = ct?.text.orEmpty(), areaDesc = c.en,
                        issuedMs = ct?.issuedMs, startsMs = ct?.issuedMs, expiresMs = ct?.validToMs, polygons = polys,
                        point = HazardPolicy.largestRingCentroid(polys), issuer = "Central Weather Administration", url = WEB,
                    ),
                )
            }
        }
        return out
    }
}

/** INMET Brazil: the public alert list the institute's own site reads (`avisos/ativos`), each alert with its GeoJSON outline. */
object InmetBrazil {
    const val URL = "https://apiprevmet3.inmet.gov.br/avisos/ativos"
    const val WEB = "https://alertas2.inmet.gov.br/"
    private const val LOOKAHEAD_MS = 6 * 3_600_000L

    private val NAMES = listOf(
        // Accents removed, lower case; the first match wins, so the specific and compound names come first.
        "acumulado de chuva" to "Accumulated Rain", "onda de frio" to "Cold Wave", "onda de calor" to "Heat Wave",
        "declinio de temperatura" to "Temperature Drop", "baixa umidade" to "Low Humidity",
        "tempestade" to "Thunderstorm", "granizo" to "Hail", "descargas" to "Lightning", "trovoada" to "Thunderstorm",
        "ventania" to "Strong Wind", "vendaval" to "Strong Wind", "vento" to "Strong Wind", "tornado" to "Tornado", "ciclone" to "Cyclone",
        "inundacao" to "Flood", "alagamento" to "Flood", "cheia" to "River Flood", "deslizamento" to "Landslide", "chuva" to "Heavy Rain",
        "friagem" to "Cold Spell", "geada" to "Frost", "ressaca" to "High Seas", "onda" to "High Waves", "incendio" to "Wildfire",
        "seca" to "Drought", "estiagem" to "Drought", "neve" to "Snow", "nevoeiro" to "Fog", "calor" to "Heat", "frio" to "Cold",
    )

    fun englishName(pt: String): String {
        val s = WorldAlertEnglish.plain(pt)
        return NAMES.firstOrNull { s.contains(it.first) }?.second ?: "Weather"
    }

    private fun kindOf(en: String): HazardKind {
        val s = en.lowercase(Locale.ROOT)
        return when {
            s.contains("rain") || s.contains("flood") -> HazardKind.FLOOD
            s.contains("thunder") || s.contains("hail") || s.contains("lightning") -> HazardKind.THUNDERSTORM
            s.contains("wind") -> HazardKind.WIND
            s.contains("heat") -> HazardKind.HEAT
            s.contains("cold") || s.contains("frost") || s.contains("snow") || s.contains("temperature") -> HazardKind.WINTER
            s.contains("fire") -> HazardKind.FIRE
            s.contains("seas") || s.contains("wave") -> HazardKind.MARINE
            s.contains("cyclone") -> HazardKind.CYCLONE
            s.contains("tornado") -> HazardKind.TORNADO
            else -> HazardKind.OTHER
        }
    }

    private fun severityOf(s: String?): HazardSeverity {
        val t = s?.lowercase(Locale.ROOT).orEmpty()
        return when {
            t.contains("grande perigo") -> HazardSeverity.EXTREME
            t.contains("potencial") -> HazardSeverity.MODERATE
            t.contains("perigo") -> HazardSeverity.SEVERE
            else -> HazardSeverity.UNKNOWN
        }
    }

    // INMET writes a Python list as text: "['a', 'b']".
    private fun listText(s: String?): String? =
        s?.trim()?.removePrefix("[")?.removeSuffix("]")?.split("', '", "\", \"")?.joinToString(" ") { it.trim('\'', '"', ' ') }
            ?.trim()?.takeIf { it.isNotEmpty() }

    // The date is "YYYY-MM-DD" (maybe with a time after it), the hour "H:mm" or "HH:mm" (maybe with seconds); Brasilia time.
    private fun timeMs(date: String?, hour: String?): Long? = runCatching {
        val hm = hour!!.trim().split(':')
        val hh = hm[0].padStart(2, '0')
        val mm = hm.getOrElse(1) { "00" }.take(2).padStart(2, '0')
        OffsetDateTime.parse(date!!.trim().take(10) + "T$hh:$mm:00-03:00").toInstant().toEpochMilli()
    }.getOrNull()

    fun parse(text: String, nowMs: Long): List<Hazard> {
        val root = sjson.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        // "hoje" (today) and "futuro" (later): an alert starting within the look-ahead can sit in either.
        val today = (root["hoje"] as? JsonArray).orEmpty() + (root["futuro"] as? JsonArray).orEmpty()
        val out = ArrayList<Hazard>()
        for (e in today) {
            val o = e as? JsonObject ?: continue
            if (o.s("encerrado").equals("true", true)) continue
            val start = timeMs(o.s("data_inicio"), o.s("hora_inicio"))
            val end = timeMs(o.s("data_fim"), o.s("hora_fim"))
            if (end != null && end < nowMs || start != null && start > nowMs + LOOKAHEAD_MS) continue
            val severity = severityOf(o.s("severidade"))
            if (severity == HazardSeverity.UNKNOWN) continue
            val geom = o.s("poligono")?.let { runCatching { sjson.parseToJsonElement(it) }.getOrNull() }
            val polys = NwsAlertsParser.parsePolygons(geometryOf(geom)).takeIf { it.isNotEmpty() } ?: continue
            val pt = o.s("descricao") ?: continue
            val en = englishName(pt)
            val level = when (severity) { HazardSeverity.EXTREME -> "Extreme"; HazardSeverity.SEVERE -> "Severe"; else -> "Moderate" }
            out.add(
                Hazard(
                    id = "br-inmet:" + (o.s("id") ?: o.s("id_aviso") ?: continue),
                    source = HazardSource.CAP, kind = kindOf(en), severity = severity, title = "$level $en Warning",
                    // The institute writes Portuguese: one English sentence stands in, the original text is kept apart.
                    description = WorldAlertEnglish.summary("$level $en Warning", o.s("estados")?.split(',')?.joinToString(", ") { it.trim() }),
                    // An event name with no English match is kept here, so the Portuguese words stay reachable.
                    originalText = listOfNotNull(pt.takeIf { en == "Weather" }, listText(o.s("riscos")), listText(o.s("instrucoes"))).joinToString("\n\n").takeIf { it.isNotEmpty() },
                    originalLanguage = "Portuguese",
                    areaDesc = o.s("estados")?.split(',')?.joinToString("; ") { it.trim() },
                    issuedMs = start, startsMs = start, expiresMs = end, polygons = polys,
                    point = HazardPolicy.largestRingCentroid(polys), issuer = "INMET", url = WEB,
                ),
            )
        }
        return out
    }
}

/** GDACS (UN and European Commission) tropical cyclones and floods as the fallback for big events outside the national feeds. */
object GdacsWorld {
    /** The event as a CAP-source hazard with its outline; null when it has no outline or is below Orange. */
    fun fromEvent(h: Hazard, polygons: List<List<List<LatLng>>>): Hazard? {
        if (polygons.isEmpty() || h.severity.ordinal > HazardSeverity.SEVERE.ordinal) return null
        return h.copy(
            id = "gdacs:" + h.id.removePrefix("GDACS_"),
            source = HazardSource.CAP,
            polygons = polygons,
            point = HazardPolicy.largestRingCentroid(polygons),
            zoneIds = emptyList(),
            issuer = "GDACS",
        )
    }
}
