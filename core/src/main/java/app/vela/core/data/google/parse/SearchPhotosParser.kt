package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.model.Photo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray

/**
 * The photo pager of Google Search's place page (`wTe8We`). A signed-out Maps session gets 10 photos a page
 * from Maps' own pager; this one gives 20 a page to the end of the gallery, in about 8 KB.
 *
 * Request: `f.req=[[["wTe8We","<proto>",null,"generic"]]]` with the proto of `Calibration.searchPhotosProto`:
 * the feature id, the cursor or null, and the tab's token ([FILTER_ALL], or one from [PhotoChipsParser]).
 * Reply: `[null, nextCursor|null, cells]`; a cell is `[entry, ...]` and an entry is
 * `[url, [10,id], null, kind, [h,w], null, hash, ...]` with kind 3 for a photo and 4 for a video, which is
 * left out. A page has no dates and no categories.
 */
object SearchPhotosParser {
    const val RPC = "wTe8We"
    /** The "All" tab. */
    const val FILTER_ALL = "CgIgAQ=="
    /** The "Menu" tab. The tab tokens are the same for every place. */
    const val FILTER_MENU = "CgIYIQ=="
    private const val KIND_PHOTO = 3
    private val json = Json { ignoreUnknownKeys = true }
    private val SIZE_SUFFIX = Regex("=w\\d+-h\\d+.*$")

    /** The `f.req` value (unencoded) for the page after [token] (null or empty = the first page) of the tab [filter]. */
    fun requestBody(featureId: String, token: String? = null, filter: String = FILTER_ALL, template: String = Calibration.DEFAULT_SEARCH_PHOTOS_PROTO): String {
        val proto = template.replace("{TOKEN}", token?.takeIf { it.isNotEmpty() }?.let { JsonPrimitive(it).toString() } ?: "null")
            .replace("{FILTER}", filter).replace("{FID}", featureId)
        return "[[[\"$RPC\",${JsonPrimitive(proto)},null,\"generic\"]]]"
    }

    /** One page: its photos and the cursor for the next (null on the last page, or when the reply is unreadable). */
    fun parse(rawBody: String): PhotoPage {
        val start = rawBody.indexOf("[[\"wrb.fr\"")
        if (start < 0) return PhotoPage(emptyList(), null)
        val rows = PhotosParser.extractArray(rawBody, start)?.let { runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull() }
            ?: return PhotoPage(emptyList(), null)
        val row = rows.firstOrNull { (it as? JsonArray)?.getOrNull(0).let { c -> c is JsonPrimitive && c.content == "wrb.fr" } } as? JsonArray
            ?: return PhotoPage(emptyList(), null)
        val payload = ((row.getOrNull(2) as? JsonPrimitive)?.takeIf { it.isString }?.content)
            ?.let { runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull() } ?: return PhotoPage(emptyList(), null)
        val cells = payload.getOrNull(2) as? JsonArray ?: JsonArray(emptyList())
        val photos = cells.mapNotNull { cell ->
            val e = (cell as? JsonArray)?.getOrNull(0) as? JsonArray ?: return@mapNotNull null
            if ((e.getOrNull(3) as? JsonPrimitive)?.content?.toIntOrNull() != KIND_PHOTO) return@mapNotNull null
            val url = (e.getOrNull(0) as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf { it.startsWith("http") && it.contains("googleusercontent") } ?: return@mapNotNull null
            Photo(url = SIZE_SUFFIX.replace(url, "=w1024-h768"))
        }.distinctBy { it.url }
        // A page of only videos still has a next page; an empty cell list is the end.
        val next = (payload.getOrNull(1) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && cells.isNotEmpty() }
        return PhotoPage(photos, next)
    }
}
