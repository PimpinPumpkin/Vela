package app.vela.core.nav

import app.vela.core.model.LatLng
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The stops a drive still has ahead, kept with the drive's resume record so a drive resumed after
 * its process died goes on through them: the visible ones and the silent points of a saved route
 * or a camera detour ([NavSession.NavStop.silent]). A JSON array of `{lat, lng, label, silent}`.
 */
object ResumeStops {
    fun encode(stops: List<NavSession.NavStop>): String = buildJsonArray {
        stops.forEach { s ->
            add(buildJsonObject {
                put("lat", s.location.lat); put("lng", s.location.lng)
                put("label", s.label)
                if (s.silent) put("silent", true)
            })
        }
    }.toString()

    /** The stops in [text], or none when it is missing or unreadable. */
    fun decode(text: String?): List<NavSession.NavStop> {
        if (text.isNullOrBlank()) return emptyList()
        val arr = runCatching { Json.parseToJsonElement(text) as JsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val lat = o["lat"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            val lng = o["lng"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
            NavSession.NavStop(
                LatLng(lat, lng),
                o["label"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                silent = o["silent"]?.jsonPrimitive?.booleanOrNull == true,
            )
        }
    }
}
