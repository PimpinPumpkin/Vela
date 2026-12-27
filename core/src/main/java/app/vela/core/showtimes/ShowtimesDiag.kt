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

    /** Google's refusal page is a few kilobytes; a results page can say "unusual traffic" in passing. */
    private const val SORRY_PAGE_BYTES = 20_000

    /** True when a reply with no day in it is Google's refusal: status 429, its `/sorry` address, or its short
     *  "unusual traffic" page (with the human check). */
    fun refused(raw: String?): Boolean {
        val diag = obj(raw)?.get("diag") as? JsonObject ?: return false
        if (dayBlocks(raw)) return false
        return diag.values.filterIsInstance<JsonObject>().any { m ->
            (m["status"] as? JsonPrimitive)?.intOrNull == 429 ||
                (m["path"] as? JsonPrimitive)?.content.orEmpty().startsWith("/sorry") ||
                (m["sorry"] as? JsonPrimitive)?.booleanOrNull == true && ((m["bytes"] as? JsonPrimitive)?.intOrNull ?: 0) < SORRY_PAGE_BYTES
        }
    }

    /** True when the fetched page is the one that needs its script, without a day in it: only that is loaded as a page. */
    fun needsScript(raw: String?): Boolean {
        val first = (obj(raw)?.get("diag") as? JsonObject)?.get("first") as? JsonObject ?: return false
        return !dayBlocks(raw) && !refused(raw) && (first["enablejs"] as? JsonPrimitive)?.booleanOrNull == true
    }

    private fun obj(raw: String?): JsonObject? = runCatching { json.parseToJsonElement(raw.orEmpty()) as? JsonObject }.getOrNull()

    /** True when the page held day blocks, whether or not a film was read from them. */
    fun dayBlocks(raw: String?): Boolean {
        val found = obj(raw)?.get("found") as? JsonObject ?: return false
        return ((found["days"] as? JsonPrimitive)?.intOrNull ?: 0) > 0
    }

    /** `first=[...] live=[...] found=[...]` for the parts the reply carries, and `shape=` where days held no film; blank when none. */
    fun describe(raw: String?): String {
        if (raw.isNullOrBlank() || raw.trim() == "null") return ""
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return ""
        val diag = root["diag"] as? JsonObject
        val parts = listOf("first", "live").map { it to diag?.get(it) } + ("found" to root["found"])
        val shape = (root["shape"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.let { listOf("shape=$it") }.orEmpty()
        return (parts.mapNotNull { (k, v) -> (v as? JsonObject)?.let { "$k=[" + part(it) + "]" } } + shape).joinToString(" ")
    }

    private fun part(o: JsonObject): String =
        listOf("status", "bytes", "polls", "ms", "wid", "enablejs", "refresh", "sorry", "path", "days", "movies", "sk").mapNotNull { k ->
            val p = o[k] as? JsonPrimitive ?: return@mapNotNull null
            val v = p.booleanOrNull?.let { if (it) "1" else "0" } ?: p.intOrNull?.toString() ?: p.content.take(24)
            "$k=$v"
        }.joinToString(" ")
}
