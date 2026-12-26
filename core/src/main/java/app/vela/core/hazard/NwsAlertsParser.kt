package app.vela.core.hazard

import app.vela.core.model.LatLng
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.doubleOrNull
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.time.OffsetDateTime
import java.util.Locale

@Serializable
internal data class NwsCollectionDto(
    val features: List<NwsFeatureDto> = emptyList(),
)

@Serializable
internal data class NwsFeatureDto(
    val id: String? = null,
    val properties: NwsPropsDto? = null,
    val geometry: GeoJsonGeometryDto? = null,
)

@Serializable
internal data class NwsPropsDto(
    val id: String? = null,
    val status: String? = null,
    val messageType: String? = null,
    val event: String? = null,
    val severity: String? = null,
    val urgency: String? = null,
    val certainty: String? = null,
    val headline: String? = null,
    val description: String? = null,
    val instruction: String? = null,
    val areaDesc: String? = null,
    val sent: String? = null,
    val effective: String? = null,
    val onset: String? = null,
    val expires: String? = null,
    val ends: String? = null,
    val senderName: String? = null,
    val web: String? = null,
    val geocode: NwsGeocodeDto? = null,
    val affectedZones: List<String> = emptyList(),
)

@Serializable
internal data class NwsGeocodeDto(
    val UGC: List<String> = emptyList(),
)

@Serializable
internal data class NwsZoneRowDto(
    val properties: JsonObject? = null,
    val geometry: GeoJsonGeometryDto? = null,
)

@Serializable
internal data class NwsZoneRowsDto(
    val features: List<NwsZoneRowDto> = emptyList(),
    /** ArcGIS answers HTTP 200 with {"error": {...}} when a query fails. */
    val error: JsonElement? = null,
)

@Serializable
internal data class GeoJsonGeometryDto(
    val type: String? = null,
    val coordinates: JsonElement? = null,
)

object NwsAlertsParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseAlerts(text: String, nowMs: Long = System.currentTimeMillis()): List<Hazard> =
        parseAlerts(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), nowMs)

    @OptIn(ExperimentalSerializationApi::class)
    fun parseAlerts(stream: InputStream, nowMs: Long = System.currentTimeMillis()): List<Hazard> {
        val col = json.decodeFromStream<NwsCollectionDto>(stream)
        val out = ArrayList<Hazard>(col.features.size)
        for (f in col.features) {
            val p = f.properties ?: continue
            if (p.status != null && !p.status.equals("Actual", ignoreCase = true)) continue
            if (p.messageType != null && p.messageType.equals("Cancel", ignoreCase = true)) continue
            val expiresMs = parseIsoMs(p.expires) ?: parseIsoMs(p.ends)
            if (expiresMs != null && expiresMs < nowMs) continue
            val id = p.id?.takeIf { it.isNotBlank() } ?: f.id?.takeIf { it.isNotBlank() } ?: continue
            val event = p.event?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val polygons = parsePolygons(f.geometry)
            val pt = parsePoint(f.geometry) ?: HazardPolicy.largestRingCentroid(polygons)
            // The zone URLs first: they carry the zone TYPE (county, forecast, fire), and a fire
            // zone shares its code with a different forecast zone, so a code alone can fetch the
            // wrong outline. A UGC code with no URL is kept bare and resolved by its letter.
            val zones = LinkedHashMap<String, String>()
            p.affectedZones.forEach { url ->
                val clean = url.trim()
                if (clean.isNotEmpty()) zones.putIfAbsent(HazardPolicy.zoneKey(clean), clean)
            }
            p.geocode?.UGC?.forEach { u ->
                val clean = u.trim().uppercase(Locale.US)
                if (clean.isNotEmpty() && zones.keys.none { it.endsWith("/$clean") }) {
                    zones.putIfAbsent(HazardPolicy.zoneKey(clean), clean)
                }
            }
            out.add(
                Hazard(
                    id = id,
                    source = HazardSource.NWS,
                    kind = kindForEvent(event),
                    severity = severityFor(p.severity),
                    title = event,
                    headline = p.headline?.trim()?.takeIf { it.isNotEmpty() },
                    description = p.description?.trim().orEmpty(),
                    instruction = p.instruction?.trim()?.takeIf { it.isNotEmpty() },
                    areaDesc = p.areaDesc?.trim()?.takeIf { it.isNotEmpty() },
                    issuedMs = parseIsoMs(p.effective) ?: parseIsoMs(p.sent),
                    startsMs = parseIsoMs(p.onset) ?: parseIsoMs(p.effective),
                    expiresMs = expiresMs,
                    polygons = polygons,
                    point = pt,
                    zoneIds = zones.values.toList(),
                    certainty = p.certainty?.trim()?.takeIf { it.isNotEmpty() },
                    urgency = p.urgency?.trim()?.takeIf { it.isNotEmpty() },
                    issuer = p.senderName?.trim()?.takeIf { it.isNotEmpty() },
                    url = p.web?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }
        return out
    }

    fun parseZoneGeometry(text: String): List<List<List<LatLng>>> =
        parseZoneGeometry(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))

    @OptIn(ExperimentalSerializationApi::class)
    fun parseZoneGeometry(stream: InputStream): List<List<List<LatLng>>> {
        val feat = json.decodeFromStream<NwsFeatureDto>(stream)
        return parsePolygons(feat.geometry)
    }

    /** A batched zone reply from the map service: each feature's text properties and its outline. */
    @OptIn(ExperimentalSerializationApi::class)
    fun parseZoneBatch(stream: InputStream): List<Pair<Map<String, String>, List<List<List<LatLng>>>>> {
        val col = json.decodeFromStream<NwsZoneRowsDto>(stream)
        if (col.error != null && col.error !is JsonNull) throw java.io.IOException("map service error: " + col.error.toString().take(120))
        return col.features.map { f ->
            val props = HashMap<String, String>()
            f.properties?.forEach { (k, v) -> if (v is JsonPrimitive && v !is JsonNull) props[k] = v.content }
            props to parsePolygons(f.geometry)
        }
    }

    fun parseZoneBatch(text: String): List<Pair<Map<String, String>, List<List<List<LatLng>>>>> =
        parseZoneBatch(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))

    fun severityFor(severity: String?): HazardSeverity = when (severity?.trim()?.lowercase(Locale.US)) {
        "extreme" -> HazardSeverity.EXTREME
        "severe" -> HazardSeverity.SEVERE
        "moderate" -> HazardSeverity.MODERATE
        "minor" -> HazardSeverity.MINOR
        else -> HazardSeverity.UNKNOWN
    }

    fun kindForEvent(event: String): HazardKind {
        val s = event.lowercase(Locale.US)
        return when {
            s.contains("tornado") -> HazardKind.TORNADO
            s.contains("flood") || s.contains("surge") -> HazardKind.FLOOD
            s.contains("chill") || s.contains("cold") || s.contains("avalanche") -> HazardKind.WINTER
            s.contains("hurricane") || s.contains("typhoon") || s.contains("tropical") -> HazardKind.CYCLONE
            s.contains("thunderstorm") -> HazardKind.THUNDERSTORM
            s.contains("wind") || s.contains("gale") || s.startsWith("storm ") -> HazardKind.WIND
            s.contains("winter") || s.contains("blizzard") || s.contains("snow") ||
                s.contains("ice") || s.contains("freez") || s.contains("frost") -> HazardKind.WINTER
            s.contains("heat") -> HazardKind.HEAT
            s.contains("fire") || s.contains("red flag") -> HazardKind.FIRE
            s.contains("tsunami") -> HazardKind.TSUNAMI
            s.contains("marine") || s.contains("surf") || s.contains("seas") || s.contains("rip current") -> HazardKind.MARINE
            else -> HazardKind.OTHER
        }
    }

    internal fun parseIsoMs(iso: String?): Long? {
        if (iso.isNullOrBlank()) return null
        return runCatching { OffsetDateTime.parse(iso.trim()).toInstant().toEpochMilli() }.getOrNull()
    }

    /** A GeoJSON `geometry` element (Polygon or MultiPolygon, extra z values ignored) as polygons; empty for anything else. */
    internal fun polygonsOfJson(el: JsonElement?): List<List<List<LatLng>>> {
        val o = el as? JsonObject ?: return emptyList()
        val type = (o["type"] as? JsonPrimitive)?.content
        return parsePolygons(GeoJsonGeometryDto(type = type, coordinates = o["coordinates"]))
    }

    internal fun parsePoint(geom: GeoJsonGeometryDto?): LatLng? {
        if (geom == null || !geom.type.equals("Point", ignoreCase = true)) return null
        val arr = geom.coordinates as? JsonArray ?: return null
        return parseLonLat(arr)
    }

    internal fun parsePolygons(geom: GeoJsonGeometryDto?): List<List<List<LatLng>>> {
        if (geom == null) return emptyList()
        val coords = geom.coordinates as? JsonArray ?: return emptyList()
        return when {
            geom.type.equals("Polygon", ignoreCase = true) -> {
                val poly = parsePolygonRings(coords)
                if (poly.isEmpty()) emptyList() else listOf(poly)
            }
            geom.type.equals("MultiPolygon", ignoreCase = true) -> {
                coords.mapNotNull { el ->
                    val polyArr = el as? JsonArray ?: return@mapNotNull null
                    parsePolygonRings(polyArr).takeIf { it.isNotEmpty() }
                }
            }
            else -> emptyList()
        }
    }

    private fun parsePolygonRings(ringsArr: JsonArray): List<List<LatLng>> =
        ringsArr.mapNotNull { ringEl ->
            val ptsArr = ringEl as? JsonArray ?: return@mapNotNull null
            val pts = ArrayList<LatLng>(ptsArr.size)
            for (ptEl in ptsArr) {
                val pair = ptEl as? JsonArray ?: continue
                val ll = parseLonLat(pair) ?: continue
                pts.add(ll)
            }
            pts.takeIf { it.size >= 3 }
        }

    private fun parseLonLat(pair: JsonArray): LatLng? {
        if (pair.size < 2) return null
        val lon = (pair[0] as? JsonPrimitive)?.doubleOrNull ?: return null
        val lat = (pair[1] as? JsonPrimitive)?.doubleOrNull ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        return LatLng(lat, lon)
    }
}
