package app.vela.core.hazard

import app.vela.core.model.LatLng

/** CAP = the worldwide national feeds of [WorldAlertFeeds]; every one of them reads into this one source. */
enum class HazardSource { NWS, GDACS, EONET, ECCC, CAP }

/** Lower ordinal is worse severity. */
enum class HazardSeverity(val colorArgb: Int) {
    EXTREME(HazardPolicy.COLOR_EXTREME),
    SEVERE(HazardPolicy.COLOR_SEVERE),
    MODERATE(HazardPolicy.COLOR_MODERATE),
    MINOR(HazardPolicy.COLOR_MINOR),
    UNKNOWN(HazardPolicy.COLOR_UNKNOWN),
}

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
    EARTHQUAKE,
    VOLCANO,
    OTHER,
}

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
    val magnitudeText: String? = null,
    val url: String? = null,
    /** The source's own text when it is not English and [description] is the English summary that stands in for it. */
    val originalText: String? = null,
    /** English name of that language ("Spanish"), for the "Show original" row. */
    val originalLanguage: String? = null,
) {
    fun representativePoint(): LatLng? = point ?: HazardPolicy.largestRingCentroid(polygons)
}

data class HazardSnapshot(
    val hazards: List<Hazard> = emptyList(),
    val fetchedAtMs: Map<HazardSource, Long> = emptyMap(),
    val stale: Boolean = false,
) {
    fun oldestFetchedAtMs(): Long = fetchedAtMs.values.filter { it > 0L }.minOrNull() ?: 0L

    companion object {
        val EMPTY = HazardSnapshot()
    }
}
