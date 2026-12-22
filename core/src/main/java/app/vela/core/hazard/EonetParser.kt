package app.vela.core.hazard

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale

@Serializable
private data class EonetCollectionDto(
    val features: List<EonetFeatureDto> = emptyList(),
)

@Serializable
private data class EonetFeatureDto(
    val properties: EonetPropsDto? = null,
    val geometry: GeoJsonGeometryDto? = null,
)

@Serializable
private data class EonetPropsDto(
    val id: String? = null,
    val title: String? = null,
    val description: String? = null,
    val link: String? = null,
    val closed: JsonElement? = null,
    val date: String? = null,
    val magnitudeValue: Double? = null,
    val magnitudeUnit: String? = null,
    val categories: List<EonetCategoryDto> = emptyList(),
    val sources: List<EonetSourceDto> = emptyList(),
)

@Serializable
private data class EonetCategoryDto(
    val id: String? = null,
    val title: String? = null,
)

@Serializable
private data class EonetSourceDto(
    val id: String? = null,
    val url: String? = null,
)

object EonetParser {
    private val json = Json { ignoreUnknownKeys = true }

    fun parseEvents(text: String): List<Hazard> =
        parseEvents(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))

    @OptIn(ExperimentalSerializationApi::class)
    fun parseEvents(stream: InputStream): List<Hazard> {
        val col = json.decodeFromStream<EonetCollectionDto>(stream)
        val newestById = LinkedHashMap<String, Hazard>()
        for (f in col.features) {
            val p = f.properties ?: continue
            if (isClosed(p.closed)) continue
            val id = p.id?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val title = p.title?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val dateMs = NwsAlertsParser.parseIsoMs(p.date) ?: 0L
            val prev = newestById[id]
            if (prev != null && (prev.issuedMs ?: 0L) >= dateMs) continue
            val polygons = NwsAlertsParser.parsePolygons(f.geometry)
            val pt = NwsAlertsParser.parsePoint(f.geometry) ?: HazardPolicy.largestRingCentroid(polygons)
            if (pt == null && polygons.isEmpty()) continue
            val catId = p.categories.firstOrNull()?.id.orEmpty()
            val mag = formatMagnitude(p.magnitudeValue, p.magnitudeUnit)
            val url = p.sources.firstOrNull { !it.url.isNullOrBlank() }?.url?.trim()
                ?: p.link?.trim()?.takeIf { it.isNotEmpty() }
            newestById[id] = Hazard(
                id = id,
                source = HazardSource.EONET,
                kind = kindFor(catId, title),
                severity = HazardSeverity.MODERATE,
                title = title,
                headline = p.categories.firstOrNull()?.title?.trim()?.takeIf { it.isNotEmpty() },
                description = p.description?.trim().orEmpty(),
                issuedMs = dateMs.takeIf { it > 0L },
                startsMs = dateMs.takeIf { it > 0L },
                expiresMs = null,
                polygons = polygons,
                point = pt,
                issuer = "NASA EONET",
                magnitudeText = mag,
                url = url,
            )
        }
        return newestById.values.toList()
    }

    private fun isClosed(el: JsonElement?): Boolean {
        if (el == null || el is JsonNull) return false
        val str = (el as? JsonPrimitive)?.contentOrNull?.trim()
        return !str.isNullOrEmpty() && !str.equals("null", ignoreCase = true)
    }

    internal fun formatMagnitude(value: Double?, unit: String?): String? {
        if (value == null || !value.isFinite()) return null
        val num = if (value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", value)
        }
        val u = unit?.trim()?.takeIf { it.isNotEmpty() }
        return if (u != null) "$num $u" else num
    }

    private fun kindFor(categoryId: String, title: String): HazardKind {
        val c = categoryId.lowercase(Locale.US)
        return when {
            c.contains("wildfire") -> HazardKind.FIRE
            c.contains("flood") -> HazardKind.FLOOD
            c.contains("volcano") -> HazardKind.VOLCANO
            c.contains("severestorm") -> NwsAlertsParser.kindForEvent(title).let {
                if (it == HazardKind.OTHER) HazardKind.CYCLONE else it
            }
            else -> NwsAlertsParser.kindForEvent(title)
        }
    }
}
