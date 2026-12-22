package app.vela.core.hazard

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale

@Serializable
internal data class EcccCollectionDto(
    val features: List<EcccFeatureDto> = emptyList(),
)

@Serializable
internal data class EcccFeatureDto(
    val id: String? = null,
    val properties: EcccPropsDto? = null,
    val geometry: GeoJsonGeometryDto? = null,
)

@Serializable
internal data class EcccPropsDto(
    val alert_code: String? = null,
    val alert_type: String? = null,
    val alert_name_en: String? = null,
    val alert_name_fr: String? = null,
    val alert_text_en: String? = null,
    val alert_text_fr: String? = null,
    val risk_colour_en: String? = null,
    val risk_colour_fr: String? = null,
    val feature_id: String? = null,
    val feature_name_en: String? = null,
    val feature_name_fr: String? = null,
    val status_en: String? = null,
    val status_fr: String? = null,
    val publication_datetime: String? = null,
    val validity_datetime: String? = null,
    val expiration_datetime: String? = null,
    val event_end_datetime: String? = null,
)

/**
 * Environment and Climate Change Canada alerts from the MSC GeoMet weather-alerts collection
 * (GeoJSON, one feature per alert and area, always with its own polygon, English and French text
 * side by side). Warnings and watches only; advisories and statements never reach the map.
 */
object EcccAlertsParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseAlerts(text: String, french: Boolean = false, nowMs: Long = System.currentTimeMillis()): List<Hazard> =
        parseAlerts(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)), french, nowMs)

    @OptIn(ExperimentalSerializationApi::class)
    fun parseAlerts(stream: InputStream, french: Boolean = false, nowMs: Long = System.currentTimeMillis()): List<Hazard> {
        val col = json.decodeFromStream<EcccCollectionDto>(stream)
        val out = ArrayList<Hazard>(col.features.size)
        for (f in col.features) {
            val p = f.properties ?: continue
            val type = p.alert_type?.trim()?.lowercase(Locale.US)
            if (type != "warning" && type != "watch") continue
            if (isEnded(p.status_en) || isEnded(p.status_fr)) continue
            // The bulletin's own expiry is checked as well as the event end: a bulletin that lapsed
            // without a renewal is not shown even when the event end is still ahead.
            val bulletinExpiry = NwsAlertsParser.parseIsoMs(p.expiration_datetime)
            if (bulletinExpiry != null && bulletinExpiry < nowMs) continue
            val eventEnd = NwsAlertsParser.parseIsoMs(p.event_end_datetime)
            val expiresMs = eventEnd ?: bulletinExpiry
            if (expiresMs != null && expiresMs < nowMs) continue
            val polygons = NwsAlertsParser.parsePolygons(f.geometry)
            if (polygons.isEmpty()) continue
            val code = p.alert_code?.trim().orEmpty()
            val id = f.id?.takeIf { it.isNotBlank() }
                ?: p.feature_id?.takeIf { it.isNotBlank() }?.let { "$it-$code" }
                ?: continue
            val nameEn = p.alert_name_en?.trim()?.takeIf { it.isNotEmpty() }
            val nameFr = p.alert_name_fr?.trim()?.takeIf { it.isNotEmpty() }
            val name = (if (french) nameFr else nameEn) ?: nameEn ?: nameFr ?: continue
            val title = if (name == nameEn) titleCase(name) else capitalizeFirst(name)
            val bodyEn = p.alert_text_en?.trim()?.takeIf { it.isNotEmpty() }
            val bodyFr = p.alert_text_fr?.trim()?.takeIf { it.isNotEmpty() }
            val body = (if (french) bodyFr else bodyEn) ?: bodyEn ?: bodyFr ?: ""
            val nl = body.indexOf('\n')
            val headline = if (nl > 0) body.substring(0, nl).trim().takeIf { it.isNotEmpty() } else null
            val description = if (nl > 0) body.substring(nl + 1).trim() else body
            val areaEn = p.feature_name_en?.trim()?.takeIf { it.isNotEmpty() }
            val areaFr = p.feature_name_fr?.trim()?.takeIf { it.isNotEmpty() }
            val area = (if (french) areaFr else areaEn) ?: areaEn ?: areaFr
            val colorEn = p.risk_colour_en?.trim()?.takeIf { it.isNotEmpty() }
            val colorFr = p.risk_colour_fr?.trim()?.takeIf { it.isNotEmpty() }
            val color = (if (french) colorFr else colorEn) ?: colorEn ?: colorFr
            val pt = HazardPolicy.largestRingCentroid(polygons)
            out.add(
                Hazard(
                    id = id,
                    source = HazardSource.ECCC,
                    kind = kindFor(nameEn ?: name),
                    severity = severityFor(type, p.risk_colour_en ?: p.risk_colour_fr),
                    title = title,
                    headline = headline,
                    description = description,
                    areaDesc = area,
                    issuedMs = NwsAlertsParser.parseIsoMs(p.publication_datetime),
                    startsMs = NwsAlertsParser.parseIsoMs(p.validity_datetime)
                        ?: NwsAlertsParser.parseIsoMs(p.publication_datetime),
                    expiresMs = expiresMs,
                    polygons = polygons,
                    point = pt,
                    magnitudeText = color?.let { capitalizeFirst(it) },
                    url = pt?.let { locationUrl(it.lat, it.lng, french) },
                ),
            )
        }
        return out
    }

    /**
     * Warnings follow the color Environment Canada gives them (red extreme, orange severe, yellow
     * moderate); a warning with no color is severe. A watch is a severe-level product (tornado,
     * severe thunderstorm, tropical storm), the same level the US list keeps.
     */
    fun severityFor(alertType: String?, riskColor: String?): HazardSeverity {
        if (alertType?.trim().equals("watch", ignoreCase = true)) return HazardSeverity.SEVERE
        return when (riskColor?.trim()?.lowercase(Locale.US)) {
            "red", "rouge" -> HazardSeverity.EXTREME
            "orange" -> HazardSeverity.SEVERE
            "yellow", "jaune" -> HazardSeverity.MODERATE
            else -> HazardSeverity.SEVERE
        }
    }

    fun kindFor(nameEn: String): HazardKind {
        val s = nameEn.lowercase(Locale.US)
        return when {
            s.contains("cold") || s.contains("arctic") -> HazardKind.WINTER
            s.contains("rain") && !s.contains("freezing") -> HazardKind.FLOOD
            s.contains("surge") -> HazardKind.MARINE
            else -> NwsAlertsParser.kindForEvent(nameEn)
        }
    }

    private fun isEnded(status: String?): Boolean {
        val s = status?.trim()?.lowercase(Locale.US) ?: return false
        return s == "ended" || s == "cancelled" || s == "canceled" || s.startsWith("termin") || s.startsWith("annul")
    }

    private fun titleCase(s: String): String =
        s.split(' ').joinToString(" ") { capitalizeFirst(it) }

    private fun capitalizeFirst(s: String): String =
        s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }

    private fun locationUrl(lat: Double, lng: Double, french: Boolean): String {
        val coords = String.format(Locale.US, "%.2f,%.2f", lat, lng)
        return if (french) "https://meteo.gc.ca/fr/location/index.html?coords=$coords"
        else "https://weather.gc.ca/en/location/index.html?coords=$coords"
    }
}
