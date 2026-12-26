package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.model.Review
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * Google Search's review pages for a place: the keyless GET defined by
 * [Calibration.searchReviewsUrl] and [Calibration.searchReviewsPayload] that Search's place sheet
 * sends for "More user reviews". Search is not in Google Maps' limited view for signed-out
 * sessions: it pages 20 reviews at a time where the Maps feed (`qv9Egd`) stops after a handful.
 *
 * Body: `)]}'` line, then JSON; `[1][10][2]` is the page of reviews and `[1][10][6]` the token for
 * the next page (absent on the last one). Each review: `[1]` stars, `[2][0]` relative time
 * ("3 months ago"), `[3][0]` author, `[3][1]` avatar, `[14][k][0]` the review's photos, `[27]` the
 * writer's text with `<br>` line breaks (`[37]` the translation into `hl` when `[43] == 1`).
 */
object SearchReviewParser {
    private val json = Json { ignoreUnknownKeys = true }

    /** Marks a next-page token as Search's in [ReviewFeed.nextToken], so the next page goes back to
     *  Search and never to the Maps feed (`qv9Egd`), which cannot read it. Maps tokens hold no colon. */
    const val TOKEN_PREFIX = "s:"

    fun isSearchToken(token: String?): Boolean = token?.startsWith(TOKEN_PREFIX) == true

    fun searchToken(bare: String): String = TOKEN_PREFIX + bare

    fun bareToken(token: String): String = token.removePrefix(TOKEN_PREFIX)

    /** Fill `{FID}` and `{TOKEN}` in [template] for one page. [token] null or blank = the first page. */
    fun requestPayload(
        featureId: String,
        token: String?,
        template: String = Calibration.DEFAULT_SEARCH_REVIEWS_PAYLOAD,
    ): String {
        val fid = featureId.filter { it.isLetterOrDigit() || it == ':' }
        val tok = token?.filter { it.isLetterOrDigit() || it == '-' || it == '_' || it == '=' }
            ?.takeIf { it.isNotEmpty() }
            ?.let { "\"$it\"" } ?: "null"
        return template.replace("{FID}", fid).replace("{TOKEN}", tok)
    }

    fun parse(rawBody: String): ReviewFeed? {
        val start = rawBody.indexOf('[').takeIf { it >= 0 } ?: return null
        // Skip the `)]}'` guard line: the JSON starts on the next line.
        val body = if (rawBody.startsWith(")]}'")) rawBody.substringAfter('\n', "") else rawBody.substring(start)
        val root = runCatching { json.parseToJsonElement(body) as? JsonArray }.getOrNull() ?: return null
        val block = root.at(1, 10) as? JsonArray ?: return null
        val token = block.at(6).str()?.takeIf { it.isNotBlank() }
        val list = block.at(2) as? JsonArray ?: return ReviewFeed(emptyList(), end = token == null, nextToken = token)
        val reviews = list.mapNotNull { e ->
            val r = e as? JsonArray ?: return@mapNotNull null
            val author = r.at(3, 0).str()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val stars = (r.at(1) as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..5 } ?: return@mapNotNull null
            val translated = (r.at(43) as? JsonPrimitive)?.intOrNull == 1
            val rawText = (if (translated) r.at(37).str() else null) ?: r.at(27).str()
            Review(
                author = author,
                authorPhoto = r.at(3, 1).str(),
                rating = stars,
                relativeTime = r.at(2, 0).str(),
                text = rawText?.let(::plain)?.takeIf { it.isNotBlank() },
                photos = (r.at(14) as? JsonArray)
                    ?.mapNotNull { p -> (p as? JsonArray)?.at(0).str()?.takeIf { it.startsWith("http") } }
                    .orEmpty(),
            )
        }
        return ReviewFeed(reviews, end = token == null, nextToken = token)
    }

    /** `<br>` to a line break and the few entities Google leaves in review text. */
    internal fun plain(html: String): String = html
        .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        .trim()

    private fun JsonElement?.at(vararg path: Int): JsonElement? {
        var x: JsonElement? = this
        for (i in path) x = (x as? JsonArray)?.getOrNull(i) ?: return null
        return x
    }

    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
}
