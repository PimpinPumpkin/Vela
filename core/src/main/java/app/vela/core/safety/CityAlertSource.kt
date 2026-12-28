package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.cos

/**
 * "Recent incidents" supplement from CityAlert.live (CC BY 4.0, attribute): last 7 days of crime incidents inside a
 * box around the place, keyless (`/api/incidents?format=json&category=crime&days=7&bbox=minLon,minLat,maxLon,maxLat`).
 * Only exact-point police and open-data feeds count: the reply marks geocoded press items `approximate` and their
 * source keys end in "-media". Calls-for-service rows (traffic stops, medical calls) are dropped by requiring the type
 * text to map to a [SafetyCategory]. Never scored: a week of reports is a pin, not a rate.
 */
class CityAlertSource(private val fetcher: SafetyFetcher, private val host: String = "https://cityalert.live") {
    val attribution = "CityAlert.live (CC BY 4.0)"

    fun url(lat: Double, lng: Double, radiusM: Int): String {
        val dLat = radiusM / 110_574.0
        val dLng = radiusM / (111_320.0 * cos(Math.toRadians(lat.coerceIn(-85.0, 85.0))))
        fun f(d: Double) = "%.5f".format(java.util.Locale.ROOT, d)
        return "$host/api/incidents?format=json&category=crime&days=7&limit=300&bbox=${f(lng - dLng)},${f(lat - dLat)},${f(lng + dLng)},${f(lat + dLat)}"
    }

    suspend fun near(lat: Double, lng: Double, radiusM: Int = 1000): List<RecentIncident>? {
        val body = fetcher.get(url(lat, lng, radiusM)) ?: return null
        return parse(body, lat, lng, radiusM)
    }

    fun parse(body: String, lat: Double, lng: Double, radiusM: Int): List<RecentIncident>? {
        val list = parseObject(body)?.get("incidents") as? JsonArray ?: return null
        val out = ArrayList<RecentIncident>()
        for (e in list) {
            val o = e as? JsonObject ?: continue
            val source = o.s("source") ?: continue
            if (source.endsWith("media") || (o["approximate"] as? JsonPrimitive)?.content == "true") continue
            val type = o.s("type") ?: ""
            val title = o.s("title") ?: ""
            if (OffenceMapper.map("$type $title") == null) continue
            val la = o["lat"].dbl() ?: continue
            val lo = o["lon"].dbl() ?: continue
            val d = SafetyScorer.distanceM(lat, lng, la, lo)
            if (d > radiusM) continue
            out += RecentIncident(la, lo, type, title, o.s("time") ?: "", source, d.toInt())
        }
        out.sortBy { it.timeIso }
        out.reverse()
        return out
    }
}
