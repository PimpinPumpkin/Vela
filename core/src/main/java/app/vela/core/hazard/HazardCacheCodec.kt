package app.vela.core.hazard

import app.vela.core.model.LatLng
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object HazardCacheCodec {
    const val VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    data class CachedZone(
        val id: String,
        val polygons: List<List<List<DoubleArray>>> = emptyList(),
        val fetchedAtMs: Long = 0L,
    )

    @Serializable
    private data class SnapshotEnvelope(
        val version: Int = VERSION,
        val fetchedAtMs: Map<String, Long> = emptyMap(),
        val hazards: List<HazardDto> = emptyList(),
    )

    @Serializable
    private data class ZonesEnvelope(
        val version: Int = VERSION,
        val zones: List<CachedZone> = emptyList(),
    )

    @Serializable
    private data class HazardDto(
        val id: String,
        val source: String,
        val kind: String,
        val severity: String,
        val title: String,
        val headline: String? = null,
        val description: String = "",
        val instruction: String? = null,
        val areaDesc: String? = null,
        val issuedMs: Long? = null,
        val startsMs: Long? = null,
        val expiresMs: Long? = null,
        val polygons: List<List<List<DoubleArray>>> = emptyList(),
        val pointLat: Double? = null,
        val pointLng: Double? = null,
        val zoneIds: List<String> = emptyList(),
        val certainty: String? = null,
        val urgency: String? = null,
        val issuer: String? = null,
        val magnitudeText: String? = null,
        val url: String? = null,
    )

    data class DecodedZone(
        val id: String,
        val polygons: List<List<List<LatLng>>>,
        val fetchedAtMs: Long,
    )

    data class DecodedCache(
        val snapshot: HazardSnapshot,
        val zones: Map<String, DecodedZone>,
    )

    fun encode(snapshot: HazardSnapshot, zones: Map<String, DecodedZone> = emptyMap()): String {
        val env = SnapshotEnvelope(
            version = VERSION,
            fetchedAtMs = snapshot.fetchedAtMs.mapKeys { it.key.name },
            hazards = snapshot.hazards.map { it.toDto() },
        )
        return json.encodeToString(env)
    }

    fun decode(text: String): DecodedCache? = runCatching {
        if (text.isBlank()) return null
        val env = json.decodeFromString<SnapshotEnvelope>(text)
        if (env.version != VERSION) return null
        val fetched = LinkedHashMap<HazardSource, Long>()
        for ((k, v) in env.fetchedAtMs) {
            val src = runCatching { HazardSource.valueOf(k) }.getOrNull() ?: continue
            fetched[src] = v
        }
        val list = env.hazards.mapNotNull { it.toModel() }
        DecodedCache(
            snapshot = HazardSnapshot(hazards = list, fetchedAtMs = fetched, stale = false),
            zones = emptyMap(),
        )
    }.getOrNull()

    fun encodeZones(zones: Collection<DecodedZone>): String {
        val env = ZonesEnvelope(
            version = VERSION,
            zones = zones.map { z ->
                CachedZone(
                    id = z.id,
                    polygons = encodePolygons(z.polygons),
                    fetchedAtMs = z.fetchedAtMs,
                )
            },
        )
        return json.encodeToString(env)
    }

    fun decodeZones(text: String): List<DecodedZone>? = runCatching {
        if (text.isBlank()) return null
        val env = json.decodeFromString<ZonesEnvelope>(text)
        if (env.version != VERSION) return null
        env.zones.mapNotNull { z ->
            val polys = decodePolygons(z.polygons)
            if (z.id.isBlank() || polys.isEmpty()) null
            else DecodedZone(z.id, polys, z.fetchedAtMs)
        }
    }.getOrNull()

    private fun Hazard.toDto(): HazardDto = HazardDto(
        id = id,
        source = source.name,
        kind = kind.name,
        severity = severity.name,
        title = title,
        headline = headline,
        description = description,
        instruction = instruction,
        areaDesc = areaDesc,
        issuedMs = issuedMs,
        startsMs = startsMs,
        expiresMs = expiresMs,
        polygons = encodePolygons(polygons),
        pointLat = point?.lat,
        pointLng = point?.lng,
        zoneIds = zoneIds,
        certainty = certainty,
        urgency = urgency,
        issuer = issuer,
        magnitudeText = magnitudeText,
        url = url,
    )

    private fun HazardDto.toModel(): Hazard? {
        val src = runCatching { HazardSource.valueOf(source) }.getOrNull() ?: return null
        val knd = runCatching { HazardKind.valueOf(kind) }.getOrDefault(HazardKind.OTHER)
        val sev = runCatching { HazardSeverity.valueOf(severity) }.getOrDefault(HazardSeverity.UNKNOWN)
        val pt = if (pointLat != null && pointLng != null) LatLng(pointLat, pointLng) else null
        return Hazard(
            id = id,
            source = src,
            kind = knd,
            severity = sev,
            title = title,
            headline = headline,
            description = description,
            instruction = instruction,
            areaDesc = areaDesc,
            issuedMs = issuedMs,
            startsMs = startsMs,
            expiresMs = expiresMs,
            polygons = decodePolygons(polygons),
            point = pt,
            zoneIds = zoneIds,
            certainty = certainty,
            urgency = urgency,
            issuer = issuer,
            magnitudeText = magnitudeText,
            url = url,
        )
    }

    private fun encodePolygons(polys: List<List<List<LatLng>>>): List<List<List<DoubleArray>>> =
        polys.map { poly ->
            poly.map { ring ->
                ring.map { doubleArrayOf(it.lat, it.lng) }
            }
        }

    private fun decodePolygons(raw: List<List<List<DoubleArray>>>): List<List<List<LatLng>>> =
        raw.mapNotNull { poly ->
            poly.mapNotNull { ring ->
                ring.mapNotNull { pair ->
                    if (pair.size >= 2) LatLng(pair[0], pair[1]) else null
                }.takeIf { it.size >= 3 }
            }.takeIf { it.isNotEmpty() }
        }
}
