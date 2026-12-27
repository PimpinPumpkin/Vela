package app.vela.core.data.google.parse

import app.vela.core.data.google.arr
import app.vela.core.data.google.at
import app.vela.core.data.google.str
import app.vela.core.model.Photo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray

data class PhotoPage(val photos: List<Photo>, val nextToken: String?)

/** ListEntityPhotos (hspqX) returns length-prefixed batchexecute rows. A gallery row embeds
 *  the JSON payload as a string. Its category echo at [13][0] distinguishes filtered replies
 *  from the general gallery returned by limited sessions. */
object PhotosParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val SIZE_SUFFIX = Regex("=w\\d+-h\\d+.*$")

    /** [parse] plus the next page's cursor, payload[5] (it goes back in the request at [4][2][2], see
     *  GoogleMapsDataSource). payload[1] is NOT the place's photo total: it read 201 for a 70-review
     *  convenience store and a department store alike (2026-09-25), so nothing reads it. */
    fun parsePage(rawBody: String): PhotoPage {
        val payload = payload(rawBody) ?: return PhotoPage(emptyList(), null)
        val photos = photos(payload, false)
        val next = (payload.getOrNull(5) as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?.takeIf { it.isNotBlank() && photos.isNotEmpty() }
        return PhotoPage(photos, next)
    }

    private fun category(dishes: Boolean) = if (dishes) "CgIYIA" else "CgIYIQ"

    /** ListEntityPhotos field 16 holds gallery options. Preserve all other calibrated fields. */
    internal fun menuRequest(inner: String, dishes: Boolean): String {
        val root = app.vela.core.util.PlainJson.parse(inner, json).jsonArray.toMutableList()
        val options = root[15].jsonArray.toMutableList()
        options[0] = JsonArray(listOf(JsonPrimitive(category(dishes))))
        root[15] = JsonArray(options)
        return JsonArray(root).toString()
    }

    internal fun parseMenu(rawBody: String, dishes: Boolean): List<Photo> {
        val result = payload(rawBody) ?: return emptyList()
        if (result.at(13, 0).str()?.trimEnd('=') != category(dishes)) return emptyList()
        return photos(result, dishes)
    }

    fun parse(rawBody: String): List<Photo> = payload(rawBody)?.let { photos(it, false) }.orEmpty()

    private fun payload(rawBody: String): JsonArray? {
        val start = rawBody.indexOf("[[\"wrb.fr\"")
        if (start < 0) return null
        val arrStr = extractArray(rawBody, start) ?: return null
        val outer = runCatching { app.vela.core.util.PlainJson.parse(arrStr, json).jsonArray }.getOrNull() ?: return null
        val row = outer.firstOrNull { it.at(0).str() == "wrb.fr" }
        val payloadStr = row.at(2).str() ?: return null
        return runCatching { app.vela.core.util.PlainJson.parse(payloadStr, json).jsonArray }.getOrNull()
    }

    private fun photos(payload: JsonArray, visitorsOnly: Boolean): List<Photo> =
        payload.at(0).arr().orEmpty().mapNotNull { entry ->
            val contributor = entry.at(21, 6).arr()
            // 1 is the business, 2 a visitor. Omit unknown sources from Highlights.
            if (visitorsOnly && (contributor?.firstOrNull() as? JsonPrimitive)?.intOrNull != 2) return@mapNotNull null
            val url = entry.at(6, 0).str()
                ?.takeIf { it.startsWith("http") && it.contains("googleusercontent") }
                ?.replace(SIZE_SUFFIX, "=w1024-h768") ?: return@mapNotNull null
            Photo(url = url, postedText = postedDate(contributor?.getOrNull(8).arr()))
        }.distinctBy { it.url }

    /** Format the contributor's [year, month, day, hour] as "May 2026". */
    private fun postedDate(ymd: JsonArray?): String? {
        val year = ymd?.getOrNull(0).str()?.toIntOrNull() ?: return null
        val month = ymd?.getOrNull(1).str()?.toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        return "${MONTHS[month - 1]} $year"
    }

    private val MONTHS = listOf(
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    /** Slice the balanced JSON array starting at [start] (the batchexecute rows
     *  are length-prefixed, not a single top-level JSON document, so we can't just
     *  `parse` the whole body). */
    private fun extractArray(s: String, start: Int): String? {
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until s.length) {
            val c = s[i]
            if (inStr) {
                when {
                    esc -> esc = false
                    c == '\\' -> esc = true
                    c == '"' -> inStr = false
                }
            } else when (c) {
                '"' -> inStr = true
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) return s.substring(start, i + 1) }
            }
        }
        return null
    }
}
