package app.vela.core.hazard

import app.vela.core.VelaConfig
import app.vela.core.config.CalibrationStore
import app.vela.core.model.LatLng
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The requests behind the weather warnings (SPEC 4.9b). Each call blocks, asks only for the area given and
 * returns null when the service failed, so a failure never reads as "no warnings". They are sent with Vela's
 * own name ([VelaConfig.VELA_UA]), which the National Weather Service asks for.
 */
object HazardFetch {
    /** The services by the name the remote settings know them (`weatherWarningServers`, SPEC 11). */
    const val NWS = "nws"
    const val NWS_ZONES = "nwsZones"
    const val ECCC = "eccc"

    val SERVERS: Map<String, String> = mapOf(
        NWS to "https://api.weather.gov",
        NWS_ZONES to "https://mapservices.weather.noaa.gov/static/rest/services/nws_reference_maps/nws_reference_map/MapServer",
        ECCC to "https://api.weather.gc.ca",
    )

    /** The address of [id]: the remote settings' one, else the compiled one; null when they switched it off. */
    internal fun server(id: String, moved: Map<String, String> = CalibrationStore.latest.weatherWarningServers): String? =
        (moved[id] ?: SERVERS.getValue(id)).ifEmpty { null }

    private const val MB = 1024L * 1024L

    /** The US warnings at Moderate or worse for the states and waters in [view]. Many come with zone codes and no outline ([zones]). */
    fun nws(http: OkHttpClient, view: HazardPolicy.Box, nowMs: Long = System.currentTimeMillis()): List<Hazard>? {
        val base = server(NWS) ?: return emptyList()
        val areas = HazardPolicy.nwsAreas(view)
        if (areas.isEmpty()) return emptyList()
        val url = "$base/alerts/active?status=actual&message_type=alert,update&severity=Extreme,Severe,Moderate&area=" + areas.joinToString(",")
        return read(http, url, 12 * MB) { NwsAlertsParser.parseAlerts(it, nowMs) }
    }

    /** Environment Canada's warnings and watches in [view], in English or French. */
    fun eccc(http: OkHttpClient, view: HazardPolicy.Box, french: Boolean, nowMs: Long = System.currentTimeMillis()): List<Hazard>? {
        val base = server(ECCC) ?: return emptyList()
        if (!HazardPolicy.inEcccCoverage(view.south, view.west, view.north, view.east)) return emptyList()
        // The service filters by one type per request. Watches alone never stand in for the list.
        fun url(type: String) = "$base/collections/weather-alerts/items?f=json&limit=2000&lang=${if (french) "fr" else "en"}&alert_type=$type&bbox=" +
            String.format(Locale.US, "%.2f,%.2f,%.2f,%.2f", view.west, view.south, view.east, view.north)
        val warnings = read(http, url("warning"), 24 * MB) { EcccAlertsParser.parseAlerts(it, french, nowMs) } ?: return null
        return warnings + read(http, url("watch"), 24 * MB) { EcccAlertsParser.parseAlerts(it, french, nowMs) }.orEmpty()
    }

    /**
     * The outlines of the US zones the warnings name ([Hazard.zoneIds]), by [HazardPolicy.zoneKey], from the map service the NWS
     * draws its own warning map from: up to [NwsZoneQueries.ZONE_BATCH] zones a request, where api.weather.gov takes one request
     * of about 70 KB per zone. A zone the service does not know is absent; null when nothing could be read.
     */
    fun zones(http: OkHttpClient, zones: List<String>): Map<String, List<List<List<LatLng>>>>? {
        val base = server(NWS_ZONES) ?: return emptyMap()
        val out = LinkedHashMap<String, List<List<List<LatLng>>>>()
        var failed = false
        for (q in NwsZoneQueries.plan(zones)) {
            val rows = read(http, "$base/${q.layer}/query?${q.query}", 4 * MB) { NwsAlertsParser.parseZoneBatch(it) }
            if (rows == null) { failed = true; continue }
            for ((props, polygons) in rows) {
                val key = q.keyOf(props) ?: continue
                // One zone can come as several features (split counties): the parts are joined.
                if (polygons.isNotEmpty()) out[key] = out[key].orEmpty() + polygons
            }
        }
        return if (failed && out.isEmpty()) null else out
    }

    internal fun <T> read(http: OkHttpClient, url: String, maxBytes: Long, timeoutSec: Long = 30, parse: (InputStream) -> T): T? = runCatching {
        val client = http.newBuilder().callTimeout(timeoutSec, TimeUnit.SECONDS).readTimeout(timeoutSec, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).header("User-Agent", VelaConfig.VELA_UA).build()).execute().use { r ->
            val body = r.body
            if (!r.isSuccessful || body == null) null else parse(Capped(body.byteStream(), maxBytes))
        }
    }.getOrNull()

    /** A stream that fails past [max] bytes, so a reply of any size cannot fill the memory. */
    internal class Capped(private val from: InputStream, private val max: Long) : InputStream() {
        private var total = 0L
        private fun count(n: Int): Int {
            if (n > 0) { total += n; if (total > max) throw IOException("reply larger than $max bytes") }
            return n
        }
        override fun read(): Int = from.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = count(from.read(b, off, len))
        override fun close() = from.close()
    }
}
