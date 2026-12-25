package app.vela.core.data

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Bing's drive time with and without traffic from the Bing Maps REST route service, using the
 * session key the bing.com/maps page hands every visitor (`dynamicProperties.sessionKey`). The
 * key is referrer-locked: the request carries `Origin` and `Referer` of https://www.bing.com.
 * One request when the key is cached, two with the page fetch.
 */
object BingEta {
    const val PAGE_URL = "https://www.bing.com/maps"
    const val ORIGIN = "https://www.bing.com"
    /** The key's lifetime is unknown: it is read again after a 401 or 403, and never more than once an hour. */
    const val KEY_REFETCH_MIN_MS = 60 * 60_000L

    fun url(o: LatLng, d: LatLng, key: String): String =
        "https://dev.virtualearth.net/REST/v1/Routes/Driving?wp.0=${o.lat},${o.lng}&wp.1=${d.lat},${d.lng}" +
            "&optimize=timeWithTraffic&routeAttributes=routeSummariesOnly&o=json&key=$key"

    private val keyRe = Regex("\"sessionKey\":\"([A-Za-z0-9_\\-]{20,})\"")

    /** The key out of the page's HTML, or null. */
    fun parseKey(html: String): String? = keyRe.find(html)?.groupValues?.get(1)

    /** May the page be fetched for a key now? Always the first time; then at most once per [KEY_REFETCH_MIN_MS]. */
    fun mayFetchKey(nowMs: Long, lastFetchMs: Long?): Boolean = lastFetchMs == null || nowMs - lastFetchMs >= KEY_REFETCH_MIN_MS

    private val json = Json { ignoreUnknownKeys = true }

    /** Live (`travelDurationTraffic`) and typical (`travelDuration`) seconds of the first route, or null. */
    fun parseRoute(body: String): EtaTimes? = parseTrip(body)?.first

    /** [parseRoute]'s times with the route's road length in meters (`travelDistance` is kilometers; null when absent). */
    fun parseTrip(body: String): Pair<EtaTimes, Double?>? = runCatching {
        val r = json.parseToJsonElement(body).jsonObject["resourceSets"]!!.jsonArray[0].jsonObject["resources"]!!.jsonArray[0].jsonObject
        val typical = r["travelDuration"]?.jsonPrimitive?.doubleOrNull
        val live = r["travelDurationTraffic"]?.jsonPrimitive?.doubleOrNull ?: typical ?: return null
        EtaTimes(live, typical) to r["travelDistance"]?.jsonPrimitive?.doubleOrNull?.let { it * 1000.0 }
    }.getOrNull()
}
