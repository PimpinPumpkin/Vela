package app.vela.core.hazard

import app.vela.core.model.LatLng
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale

@Serializable
private data class GdacsCollectionDto(
    val features: List<GdacsFeatureDto> = emptyList(),
)

@Serializable
private data class GdacsFeatureDto(
    val id: JsonElement? = null,
    val properties: JsonObject? = null,
    val geometry: GeoJsonGeometryDto? = null,
)

@Serializable
private data class GdacsSeverityDto(
    val severity: Double? = null,
    val severitytext: String? = null,
    val severityunit: String? = null,
)

@Serializable
private data class GdacsUrlDto(
    val geometry: String? = null,
    val report: String? = null,
    val details: String? = null,
)

object GdacsParser {
    private val json = Json { ignoreUnknownKeys = true }
    const val GEOMETRY_PREFIX = "https://www.gdacs.org/gdacsapi/api/polygons/getgeometry?"

    fun parseEvents(text: String): List<Hazard> =
        parseEvents(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))

    @OptIn(ExperimentalSerializationApi::class)
    fun parseEvents(stream: InputStream): List<Hazard> {
        val col = json.decodeFromStream<GdacsCollectionDto>(stream)
        val out = ArrayList<Hazard>(col.features.size)
        for (f in col.features) {
            val props = f.properties ?: continue
            // The SEARCH window is two weeks, so it also lists events that have ended.
            if (props.str("iscurrent").equals("false", ignoreCase = true)) continue
            val eventType = props.str("eventtype")?.uppercase(Locale.US) ?: continue
            val eventId = props.str("eventid") ?: continue
            val episodeId = props.str("episodeid") ?: "1"
            val name = props.str("name")?.let(::fixMojibake) ?: eventType
            val htmlDesc = props.str("htmldescription")?.let(::fixMojibake)?.let(::stripTags).orEmpty()
            val country = props.str("country")?.let(::fixMojibake)?.takeIf { it.isNotBlank() }
            val alertLevel = props.str("alertlevel")
            val sevDto = props["severitydata"]?.let { runCatching { json.decodeFromJsonElement(GdacsSeverityDto.serializer(), it) }.getOrNull() }
            val urlDto = props["url"]?.let { runCatching { json.decodeFromJsonElement(GdacsUrlDto.serializer(), it) }.getOrNull() }
            val fromMs = parseUtcMs(props.str("fromdate"))
            val toMs = parseUtcMs(props.str("todate"))
            val modMs = parseUtcMs(props.str("datemodified"))
            val pt = NwsAlertsParser.parsePoint(f.geometry)
            val polygons = NwsAlertsParser.parsePolygons(f.geometry)
            // Fetched later on a tap, so only ever from GDACS itself, whatever the reply names.
            val geomUrl = urlDto?.geometry?.trim()?.takeIf { it.startsWith(GEOMETRY_PREFIX) }
            val sevText = sevDto?.severitytext?.let(::fixMojibake)?.let(::stripTags)?.takeIf { it.isNotBlank() }
            out.add(
                Hazard(
                    id = "GDACS_${eventType}_${eventId}_$episodeId",
                    source = HazardSource.GDACS,
                    kind = kindFor(eventType),
                    severity = severityFor(alertLevel),
                    title = name,
                    headline = country,
                    description = htmlDesc,
                    areaDesc = country,
                    issuedMs = modMs ?: toMs ?: fromMs,
                    startsMs = fromMs,
                    expiresMs = null,
                    polygons = polygons,
                    point = pt ?: HazardPolicy.largestRingCentroid(polygons),
                    zoneIds = if (geomUrl != null) listOf(geomUrl) else emptyList(),
                    urgency = alertLevel?.trim()?.takeIf { it.isNotEmpty() },
                    issuer = "GDACS",
                    magnitudeText = sevText,
                    url = urlDto?.report?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }
        return out
    }

    fun parseGeometry(text: String, eventtype: String): List<List<List<LatLng>>> =
        parseGeometry(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), eventtype)

    @OptIn(ExperimentalSerializationApi::class)
    fun parseGeometry(stream: InputStream, eventtype: String): List<List<List<LatLng>>> {
        if (eventtype.equals("EQ", ignoreCase = true)) return emptyList()
        val col = json.decodeFromStream<GdacsCollectionDto>(stream)
        val candidates = ArrayList<Pair<String, List<List<List<LatLng>>>>>()
        for (f in col.features) {
            val polys = NwsAlertsParser.parsePolygons(f.geometry)
            if (polys.isEmpty()) continue
            val tag = buildString {
                (f.id as? JsonPrimitive)?.contentOrNull?.let { append(it).append(' ') }
                f.properties?.values?.forEach { v ->
                    (v as? JsonPrimitive)?.contentOrNull?.let { append(it).append(' ') }
                }
            }
            if (tag.contains("Poly_Global", ignoreCase = true) || tag.contains("Global", ignoreCase = true)) continue
            candidates.add(tag to polys)
        }
        if (candidates.isEmpty()) return emptyList()
        val wanted = when (eventtype.uppercase(Locale.US)) {
            "TC" -> "Poly_Cones"
            "FL" -> "Poly_Affected"
            else -> null
        }
        if (wanted != null) {
            val matched = candidates.filter { it.first.contains(wanted, ignoreCase = true) }.flatMap { it.second }
            if (matched.isNotEmpty()) return matched
        }
        return candidates.first().second
    }

    fun fixMojibake(s: String): String {
        if (!s.contains('Ã') && !s.contains('Â')) return s
        return runCatching { String(s.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8) }.getOrDefault(s)
    }

    fun stripTags(s: String): String {
        val sb = StringBuilder(s.length)
        var inTag = false
        for (c in s) {
            if (c == '<') inTag = true
            else if (c == '>') inTag = false
            else if (!inTag) sb.append(c)
        }
        return sb.toString()
            .replace("&gt;", ">")
            .replace("&lt;", "<")
            .replace("&amp;", "&")
            .replace("&nbsp;", " ")
            .trim()
    }

    fun severityFor(alertLevel: String?): HazardSeverity = when (alertLevel?.trim()?.lowercase(Locale.US)) {
        "red" -> HazardSeverity.EXTREME
        "orange" -> HazardSeverity.SEVERE
        "green" -> HazardSeverity.MINOR
        else -> HazardSeverity.UNKNOWN
    }

    fun kindFor(eventType: String): HazardKind = when (eventType.trim().uppercase(Locale.US)) {
        "TC" -> HazardKind.CYCLONE
        "FL" -> HazardKind.FLOOD
        "VO" -> HazardKind.VOLCANO
        "EQ" -> HazardKind.EARTHQUAKE
        else -> HazardKind.OTHER
    }

    internal fun parseUtcMs(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        val clean = s.trim()
        return runCatching { LocalDateTime.parse(clean).toInstant(ZoneOffset.UTC).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(clean).toInstant().toEpochMilli() }
            .getOrNull()
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
}
