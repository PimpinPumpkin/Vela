package app.vela.core.data.google.parse

import app.vela.core.model.Photo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

/**
 * Parses the `batchexecute` `hspqX` (/MapsPhotoService.ListEntityPhotos) response
 * into a flat list of photo URLs — the full place gallery (~40+) vs the ~10 the
 * search response carries.
 *
 * The response is the chunked `batchexecute` envelope: `)]}'` then length-prefixed
 * rows. The data row is `["wrb.fr","hspqX","<payload-json-string>",…]`; the payload
 * (a JSON string) holds the photo list at `[0]`, each entry's FIFE URL at `[6][0]`
 * (the same `[6][0]` leaf the search preview uses) and its **posted date** at
 * `[21][6][8]` = `[year, month, day, hour]` → "May 2026". Calibrated live 2026-06-17,
 * date added 2026-06-20. (The contributor's *name* is NOT in this response — only a
 * date + an upload-source tag — so there's no author here, see [Photo].)
 *
 * IMPORTANT — the full *user-contributed* gallery is **gated behind a Google
 * sign-in**: an anonymous (keyless) session — which is all Vela ever has — gets
 * back only **Street View thumbnails** (`streetviewpixels-pa.googleapis.com`) at
 * the same `[6][0]` leaf, not the `lh*.googleusercontent.com` user photos. So we
 * keep **only `googleusercontent` URLs**; on the anonymous session that's empty,
 * and the caller (best-effort) falls back to the search-response photo preview.
 * (Don't "fix" this by dropping the filter — you'll show non-loading Street View
 * tiles as photos, which was the "placeholders everywhere" regression.)
 */
/** One page of the gallery: the photos, Google's total for the place, and the cursor for the next
 *  page (null on the last). Pages are 10 whatever count the request asks for (measured 2026-09-23). */
data class PhotoPage(val photos: List<Photo>, val nextToken: String?)

object PhotosParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val SIZE_SUFFIX = Regex("=w\\d+-h\\d+.*$")

    /** [parse] plus the next page's cursor, payload[5] (it goes back in the request at [4][2][2], see
     *  GoogleMapsDataSource). payload[1] is NOT the place's photo total: it read 201 for a 70-review
     *  convenience store and a department store alike (2026-09-25), so nothing reads it. */
    fun parsePage(rawBody: String): PhotoPage {
        val photos = parse(rawBody)
        val start = rawBody.indexOf("[[\"wrb.fr\"")
        val payload = if (start < 0) null else extractArray(rawBody, start)?.let { arr ->
            runCatching { json.parseToJsonElement(arr).jsonArray }.getOrNull()
                ?.firstOrNull { el -> (el as? JsonArray)?.getOrNull(0).let { it is JsonPrimitive && it.content == "wrb.fr" } }
                ?.let { row -> ((row as JsonArray).getOrNull(2) as? JsonPrimitive)?.content }
                ?.let { runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull() }
        }
        val next = (payload?.getOrNull(5) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && photos.isNotEmpty() }
        return PhotoPage(photos, next)
    }

    fun parse(rawBody: String): List<Photo> {
        val start = rawBody.indexOf("[[\"wrb.fr\"")
        if (start < 0) return emptyList()
        val arrStr = extractArray(rawBody, start) ?: return emptyList()
        val outer = runCatching { json.parseToJsonElement(arrStr).jsonArray }.getOrNull() ?: return emptyList()
        val row = outer.firstOrNull { el ->
            (el as? JsonArray)?.getOrNull(0).let { it is JsonPrimitive && it.content == "wrb.fr" }
        } as? JsonArray ?: return emptyList()
        val payloadStr = (row.getOrNull(2) as? JsonPrimitive)?.content ?: return emptyList()
        val payload = runCatching { json.parseToJsonElement(payloadStr).jsonArray }.getOrNull() ?: return emptyList()
        val photos = payload.getOrNull(0) as? JsonArray ?: return emptyList()
        return photos.mapNotNull { entry ->
            val e = entry as? JsonArray ?: return@mapNotNull null
            val url = ((e.getOrNull(6) as? JsonArray)?.getOrNull(0) as? JsonPrimitive)?.content
                ?.takeIf { it.startsWith("http") && it.contains("googleusercontent") }
                ?.replace(SIZE_SUFFIX, "=w1024-h768") ?: return@mapNotNull null
            Photo(url = url, postedText = postedDate(e))
        }.distinctBy { it.url }
    }

    /** The day it was posted, from the entry's `[21][6][8]` = `[year, month, day, hour]`, as "2026-09-12"
     *  ("2026-09" with no day), or null when absent or out of range. `PhotoAge` reads it back for display. */
    private fun postedDate(entry: JsonArray): String? {
        val ymd = (((entry.getOrNull(21) as? JsonArray)?.getOrNull(6) as? JsonArray)
            ?.getOrNull(8)) as? JsonArray ?: return null
        val year = (ymd.getOrNull(0) as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in 1990..2200 } ?: return null
        val month = (ymd.getOrNull(1) as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val day = (ymd.getOrNull(2) as? JsonPrimitive)?.content?.toIntOrNull()?.takeIf { it in 1..31 }
        return if (day != null) "%04d-%02d-%02d".format(java.util.Locale.ROOT, year, month, day) else "%04d-%02d".format(java.util.Locale.ROOT, year, month)
    }

    /** Slice the balanced JSON array starting at [start] (the batchexecute rows
     *  are length-prefixed, not a single top-level JSON document, so we can't just
     *  `parse` the whole body). */
    internal fun extractArray(s: String, start: Int): String? {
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
