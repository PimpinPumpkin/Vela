package app.vela.core.showtimes

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * One log line from the `diag` object [ShowtimesScript] adds to its reply: markers that tell the
 * widget-less "enable JavaScript" shell from the panel page, never page text or personal data.
 * Pure so the line format is tested.
 */
object ShowtimesDiag {
    private val json = Json { ignoreUnknownKeys = true }

    /** True when [raw] carries at least one film on one day (the panel was read). */
    fun hasPanel(raw: String?, nowSec: Long = System.currentTimeMillis() / 1000): Boolean =
        ShowtimesJson.parse(raw, nowSec) != null

    /** True when [raw] holds no panel page at all: blank, "null", or a reply whose `days` list is empty. A panel with days but no films is a theater with nothing showing, not a miss. */
    fun noPanelPage(raw: String?): Boolean {
        if (raw.isNullOrBlank() || raw.trim() == "null") return true
        val days = runCatching { (json.parseToJsonElement(raw) as? JsonObject)?.get("days") }.getOrNull()
            ?: return false
        return (days as? kotlinx.serialization.json.JsonArray)?.isEmpty() == true
    }

    /** `first=[...] second=[...] live=[...] found=[...]` for the parts the reply carries; blank when none. */
    fun describe(raw: String?): String {
        if (raw.isNullOrBlank() || raw.trim() == "null") return ""
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return ""
        val diag = root["diag"] as? JsonObject
        val parts = listOf("first", "second", "live").map { it to diag?.get(it) } + ("found" to root["found"])
        return parts.mapNotNull { (k, v) -> (v as? JsonObject)?.let { "$k=[" + part(it) + "]" } }.joinToString(" ")
    }

    private fun part(o: JsonObject): String =
        listOf("status", "bytes", "seiLen", "polls", "ms", "wid", "enablejs", "refresh", "sorry", "path", "days", "movies", "groups", "buttons", "sk").mapNotNull { k ->
            val p = o[k] as? JsonPrimitive ?: return@mapNotNull null
            val v = p.booleanOrNull?.let { if (it) "1" else "0" } ?: p.intOrNull?.toString() ?: p.content.take(24)
            "$k=$v"
        }.joinToString(" ")
}
