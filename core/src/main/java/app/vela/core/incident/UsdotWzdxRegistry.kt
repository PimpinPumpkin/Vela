package app.vela.core.incident

import app.vela.core.data.OpenServiceDials
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * Resolves public WZDx feed addresses from the official US Department of Transportation WZDx Feed Registry
 * (`data.transportation.gov`). Feeds marked `active=true` and `needapikey=false` are returned by lowercase
 * `feedname` so no feed query token is stored in the codebase.
 */
object UsdotWzdxRegistry {
    const val REGISTRY_URL =
        "https://data.transportation.gov/resource/69qe-yiui.json?active=true&needapikey=false&\$limit=100"
    const val TTL_MS = 24 * 60 * 60_000L

    private val json = Json { ignoreUnknownKeys = true }

    /** Registry endpoint after applying remote `openDataUrls` overrides, or null when disabled. */
    fun registryUrl(): String? = OpenServiceDials.openDataUrl(REGISTRY_URL)

    /** Parses the USDOT WZDx registry array into `feedname.lowercase() -> https url`. Invalid or keyed rows are dropped. */
    fun parse(body: String): Map<String, String> {
        val arr = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (el in arr) {
            val o = el as? JsonObject ?: continue
            val active = (o["active"] as? JsonPrimitive)?.booleanOrNull ?: false
            val needsKey = (o["needapikey"] as? JsonPrimitive)?.booleanOrNull ?: true
            if (!active || needsKey) continue
            val name = (o["feedname"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: continue
            val rawUrl = ((o["url"] as? JsonObject)?.get("url") as? JsonPrimitive)?.contentOrNull
                ?: (o["url"] as? JsonPrimitive)?.contentOrNull
            val url = IncidentFeeds.address(rawUrl)?.takeIf { it.startsWith("https://") } ?: continue
            out[name] = url
        }
        return out
    }
}
