package app.vela.core.hazard

import app.vela.core.model.LatLng

/** Who issued it: the US National Weather Service, or Environment and Climate Change Canada. */
enum class HazardSource { NWS, ECCC }

/** Lower ordinal is worse severity. */
enum class HazardSeverity { EXTREME, SEVERE, MODERATE, MINOR, UNKNOWN }

enum class HazardKind {
    TORNADO,
    FLOOD,
    CYCLONE,
    THUNDERSTORM,
    WIND,
    WINTER,
    HEAT,
    FIRE,
    TSUNAMI,
    MARINE,
    OTHER,
}

/** One weather warning. [polygons] is empty while its zones ([zoneIds]) are not resolved; times are epoch milliseconds. */
data class Hazard(
    val id: String,
    val source: HazardSource,
    val kind: HazardKind,
    val severity: HazardSeverity,
    val title: String,
    val headline: String? = null,
    val description: String = "",
    val instruction: String? = null,
    val areaDesc: String? = null,
    val issuedMs: Long? = null,
    val startsMs: Long? = null,
    val expiresMs: Long? = null,
    val polygons: List<List<List<LatLng>>> = emptyList(),
    val point: LatLng? = null,
    val zoneIds: List<String> = emptyList(),
    val certainty: String? = null,
    val urgency: String? = null,
    val issuer: String? = null,
    /** The color the issuer gives the warning, in words (Environment Canada). */
    val magnitudeText: String? = null,
    val url: String? = null,
) {
    fun representativePoint(): LatLng? = point ?: HazardPolicy.largestRingCentroid(polygons)
}
