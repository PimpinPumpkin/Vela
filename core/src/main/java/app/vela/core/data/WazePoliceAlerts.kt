package app.vela.core.data

import app.vela.core.model.LatLng
import app.vela.core.nav.RouteProjection
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import java.util.Locale

enum class WazeAlertCategory(val rawType: String, val iconId: String) {
    POLICE("POLICE", "vela-waze-police-badge"),
    ACCIDENT("ACCIDENT", "vela-waze-accident-badge"),
    HAZARD("HAZARD", "vela-waze-hazard-badge"),
    ROAD_CLOSED("ROAD_CLOSED", "vela-waze-closure-badge"),
    JAM("JAM", "vela-waze-jam-badge"),
    OTHER("OTHER", "vela-waze-hazard-badge");

    companion object {
        private val CAMERA_TOKENS = arrayOf("CAMERA", "SPEED_CAM")

        fun fromType(raw: String?): WazeAlertCategory {
            if (raw == null) return OTHER
            val u = raw.uppercase(Locale.US)
            return when {
                u.contains("POLICE") || CAMERA_TOKENS.any { u.contains(it) } -> POLICE
                u.contains("ACCIDENT") || u.contains("CRASH") -> ACCIDENT
                u.contains("HAZARD") || u.contains("WEATHER") || u.contains("CONSTRUCTION") ||
                    u.contains("BLOCKED_LANE") || u.contains("ANIMAL") -> HAZARD
                u.contains("ROAD_CLOSED") || u.contains("CLOSURE") -> ROAD_CLOSED
                u.contains("JAM") || u.contains("TRAFFIC") -> JAM
                else -> OTHER
            }
        }

        /** True when [raw] type or subtype denotes a fixed or reported camera (not a police trap). */
        fun isCamera(type: String, subtype: String?): Boolean {
            val t = type.uppercase(Locale.US)
            val s = subtype?.uppercase(Locale.US) ?: ""
            return CAMERA_TOKENS.any { it in t || it in s }
        }
    }
}

/**
 * Active crowdsourced road alert from Waze (`InsightsServingExternal/getInsightsTile`).
 *
 * [subtype] carries alert detail (e.g. "POLICE_VISIBLE", "CRASH_MAJOR", "HAZARD_ON_ROAD_POT_HOLE").
 * [nThumbsUp] counts driver confirmations.
 */
@Serializable
data class WazePoliceAlert(
    val id: String,
    val loc: LatLng,
    val type: String = "POLICE",
    val subtype: String? = null,
    val street: String? = null,
    val city: String? = null,
    val reliability: Int = 0,
    val confidence: Int = 0,
    val nThumbsUp: Int = 0,
    val pubMillis: Long = 0L,
    val line: List<LatLng> = emptyList(),
) {
    fun category(): WazeAlertCategory = WazeAlertCategory.fromType(type)
    fun isCamera(): Boolean = WazeAlertCategory.isCamera(type, subtype)
    fun isPothole(): Boolean {
        val s = subtype?.uppercase(Locale.US) ?: return false
        return "POT_HOLE" in s || "POTHOLE" in s
    }
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean = WazePoliceAlerts.isExpired(this, nowMs)
}

/**
 * Crowdsourced road alerts from Waze (`InsightsServingExternal/getInsightsTile` via [WazeInsightsClient]).
 */
object WazePoliceAlerts {
    const val MIN_ZOOM = 7.0

    /**
     * An alert is expired when its age exceeds its retention window:
     * - Police: 25 min (unconfirmed) / 40 min (confirmed)
     * - Accident: 40 min (unconfirmed) / 60 min (confirmed)
     * - Hazard / Weather: 45 min (unconfirmed) / 90 min (confirmed)
     * - Road Closed: 90 min (unconfirmed) / 180 min (confirmed)
     * - Jam: 20 min (unconfirmed) / 35 min (confirmed)
     */
    fun isExpired(alert: WazePoliceAlert, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (alert.pubMillis <= 0L) return false
        val age = nowMs - alert.pubMillis
        if (age < 0L) return false
        val isConfirmed = alert.nThumbsUp > 0
        val maxAgeMs = when (alert.category()) {
            WazeAlertCategory.POLICE -> if (isConfirmed) 40 * 60 * 1000L else 25 * 60 * 1000L
            WazeAlertCategory.ACCIDENT -> if (isConfirmed) 60 * 60 * 1000L else 40 * 60 * 1000L
            WazeAlertCategory.HAZARD -> if (isConfirmed) 90 * 60 * 1000L else 45 * 60 * 1000L
            WazeAlertCategory.ROAD_CLOSED -> if (isConfirmed) 180 * 60 * 1000L else 90 * 60 * 1000L
            WazeAlertCategory.JAM -> if (isConfirmed) 35 * 60 * 1000L else 20 * 60 * 1000L
            WazeAlertCategory.OTHER -> if (isConfirmed) 60 * 60 * 1000L else 30 * 60 * 1000L
        }
        return age > maxAgeMs
    }

    /**
     * Fetches active alerts within a bounding box via [WazeInsightsClient.fetchInBox].
     * Returns null on auth/network failure (so callers do not cache).
     */
    fun fetchInBox(
        http: OkHttpClient,
        south: Double,
        west: Double,
        north: Double,
        east: Double,
    ): List<WazePoliceAlert>? = WazeInsightsClient.fetchInBox(http, south, west, north, east)

    /**
     * Fetches alerts along a driven route corridor, splitting long routes into bounding boxes.
     */
    fun fetchAlongCorridor(
        http: OkHttpClient,
        polyline: List<LatLng>,
        radiusM: Double = 250.0,
    ): List<WazePoliceAlert>? {
        if (polyline.size < 2) return emptyList()

        val degPad = (radiusM / 111_000.0) * 1.5
        val minLat = polyline.minOf { it.lat } - degPad
        val maxLat = polyline.maxOf { it.lat } + degPad
        val minLng = polyline.minOf { it.lng } - degPad
        val maxLng = polyline.maxOf { it.lng } + degPad

        val latSpan = maxLat - minLat
        val lngSpan = maxLng - minLng

        val allAlerts = mutableListOf<WazePoliceAlert>()

        if (latSpan <= 0.5 && lngSpan <= 0.5) {
            val alerts = fetchInBox(http, minLat, minLng, maxLat, maxLng) ?: return null
            allAlerts.addAll(alerts)
        } else {
            val stepSize = (polyline.size / 4).coerceAtLeast(1)
            var idx = 0
            while (idx < polyline.size) {
                val nextIdx = (idx + stepSize).coerceAtMost(polyline.size - 1)
                val sub = polyline.subList(idx, nextIdx + 1)
                val s = sub.minOf { it.lat } - degPad
                val n = sub.maxOf { it.lat } + degPad
                val w = sub.minOf { it.lng } - degPad
                val e = sub.maxOf { it.lng } + degPad

                val alerts = fetchInBox(http, s, w, n, e)
                if (alerts != null) allAlerts.addAll(alerts)

                if (nextIdx >= polyline.size - 1) break
                idx = nextIdx
            }
        }

        val distinct = allAlerts.distinctBy { it.id }
        return distinct.filter { alert -> isNearPolyline(alert.loc, polyline, radiusM) }
    }

    private fun isNearPolyline(pt: LatLng, poly: List<LatLng>, maxDistanceM: Double): Boolean {
        if (poly.size < 2) return false
        val cum = RouteProjection.cumulative(poly)
        return RouteProjection.alongMeters(poly, cum, pt, maxDistanceM) != null
    }

    /** Along-route distances in meters (sorted) for police alerts within [maxOffRouteM] of [polyline],
     *  skipping alerts within [endMarginM] of the start or end where a detour cannot bypass them. */
    fun policeAlongMeters(
        alerts: List<WazePoliceAlert>,
        polyline: List<LatLng>,
        maxOffRouteM: Double = 60.0,
        endMarginM: Double = 0.0,
    ): List<Double> {
        if (alerts.isEmpty() || polyline.size < 2) return emptyList()
        val cum = RouteProjection.cumulative(polyline)
        val totalM = cum.last()
        return alerts.mapNotNull { alert ->
            if (alert.category() == WazeAlertCategory.POLICE) {
                RouteProjection.alongMeters(polyline, cum, alert.loc, maxOffRouteM)
                    ?.takeIf { m -> endMarginM <= 0.0 || (m >= endMarginM && m <= totalM - endMarginM) }
            } else null
        }.sorted()
    }

    /** Per-category Waze alert counts along a candidate route. */
    fun summarizeAlongRoute(
        alerts: List<WazePoliceAlert>,
        polyline: List<LatLng>,
        maxOffRouteM: Double = 60.0,
    ): WazeRouteAlertCounts {
        if (alerts.isEmpty() || polyline.size < 2) return WazeRouteAlertCounts()
        val cum = RouteProjection.cumulative(polyline)
        var police = 0
        var accidents = 0
        var hazards = 0
        var closures = 0
        var jams = 0
        for (alert in alerts) {
            if (RouteProjection.alongMeters(polyline, cum, alert.loc, maxOffRouteM) == null) continue
            when (alert.category()) {
                WazeAlertCategory.POLICE -> police++
                WazeAlertCategory.ACCIDENT -> accidents++
                WazeAlertCategory.HAZARD -> hazards++
                WazeAlertCategory.ROAD_CLOSED -> closures++
                WazeAlertCategory.JAM -> jams++
                WazeAlertCategory.OTHER -> hazards++
            }
        }
        return WazeRouteAlertCounts(
            police = police,
            accidents = accidents,
            hazards = hazards,
            closures = closures,
            jams = jams,
        )
    }
}

data class WazeRouteAlertCounts(
    val police: Int = 0,
    val accidents: Int = 0,
    val hazards: Int = 0,
    val closures: Int = 0,
    val jams: Int = 0,
) {
    val total: Int get() = police + accidents + hazards + closures + jams
    val isEmpty: Boolean get() = total == 0
}
