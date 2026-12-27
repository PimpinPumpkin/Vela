package app.vela.core.data.google.parse

import app.vela.core.config.Calibration
import app.vela.core.model.Review
import app.vela.core.model.VisitAnswer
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
 * writer's text with `<br>` line breaks (`[37]` the translation into `hl` when `[43] == 1`, from the
 * language `[36]` names), `[3][3]` how many reviews the author wrote, `[3][5][1]` 1 for a Local Guide,
 * `[2][2]` when it was written in milliseconds, `[5]` the review's id, `[4][2]` the owner's reply and `[4][1]` its age (translated as the text is, at
 * `[4][5]`, `[4][4]` and `[4][8]`), `[30]` the guided answers ([visitDetails],
 * [visitAnswers]), `[32]` when the visit was, `[2][1]` 2 on a review of
 * the last weeks.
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
            val body = pair(r.at(27).str(), r.at(37).str(), r.at(36).str(), r.at(43))
            val reply = pair(r.at(4, 2).str(), r.at(4, 5).str(), r.at(4, 4).str(), r.at(4, 8))
            Review(
                author = author,
                authorPhoto = r.at(3, 1).str(),
                rating = stars,
                relativeTime = r.at(2, 0).str(),
                text = body.shown,
                photos = (r.at(14) as? JsonArray)
                    ?.mapNotNull { p -> (p as? JsonArray)?.at(0).str()?.takeIf { it.startsWith("http") } }
                    .orEmpty(),
                postedAt = r.at(2, 2).str()?.toLongOrNull()?.takeIf { it > 0 },
                id = r.at(5).str()?.takeIf { it.isNotBlank() },
                authorReviews = (r.at(3, 3) as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 },
                localGuide = (r.at(3, 5, 1) as? JsonPrimitive)?.intOrNull == 1,
                visitDetails = visitDetails(r.at(30)),
                visitAnswers = visitAnswers(r.at(30)),
                visitPrice = headline(r.at(30), PRICE_QUESTION),
                visitMeal = headline(r.at(30), MEAL_QUESTION),
                visitedText = r.at(32).str()?.let(::plain)?.takeIf { it.isNotEmpty() },
                recent = (r.at(2, 1) as? JsonPrimitive)?.intOrNull == 2,
                ownerResponse = reply.shown,
                ownerResponseTime = r.at(4, 1).str()?.takeIf { it.isNotBlank() },
                originalText = body.original,
                originalLanguage = body.language,
                ownerResponseOriginal = reply.original,
                ownerResponseLanguage = reply.language,
            )
        }
        return ReviewFeed(reviews, end = token == null, nextToken = token)
    }

    /** One text of a reply: [shown] is what to draw (the translation into `hl` when Google made one),
     *  [original] the author's own words and [language] their language, both null when nothing was
     *  translated. */
    internal class Shown(val shown: String?, val original: String?, val language: String?)

    /** Google sends a translated text beside the original, with [flag] 1. It flags numbers, emoji and
     *  names too, and an identical text has nothing to switch. */
    internal fun pair(own: String?, translated: String?, language: String?, flag: JsonElement?): Shown {
        val orig = own?.let(::plain)?.takeIf { it.isNotBlank() }
        val tr = translated?.let(::plain)?.takeIf { it.isNotBlank() }
        if (tr == null || (flag as? JsonPrimitive)?.intOrNull != 1) return Shown(orig, null, null)
        if (orig == null || orig == tr) return Shown(tr, null, null)
        return Shown(tr, orig, language?.trim()?.takeIf { it.isNotEmpty() })
    }

    /**
     * The headline answers of the guided questions: each entry is
     * `[[id], question, [[[[value id], label, ...]], 1], ...]` with its group at `[13]`. Group 1 (how, which
     * meal, price per person) is the line under the stars. Several picks of one question are joined.
     */
    internal fun visitDetails(attrs: JsonElement?): List<String> =
        (attrs as? JsonArray)?.mapNotNull { a ->
            if ((a.at(13) as? JsonPrimitive)?.intOrNull != 1) return@mapNotNull null
            picked(a.at(2, 0)).joinToString(", ").takeIf { it.isNotEmpty() }
        }.orEmpty()

    internal const val PRICE_QUESTION = "GUIDED_DINING_PRICE_RANGE"
    internal const val MEAL_QUESTION = "GUIDED_DINING_MEAL_TYPE"

    /** The answer to the group-1 question [id] ([0][0], the same in every language), worded as on the line under the stars; null when not asked. */
    internal fun headline(attrs: JsonElement?, id: String): String? {
        val a = (attrs as? JsonArray)?.firstOrNull { it.at(0, 0).str() == id } ?: return null
        return picked(a.at(2, 0)).joinToString(", ").takeIf { it.isNotEmpty() }
    }

    /**
     * The other guided answers ([30]; the Maps feed's [2][6] has the same shape), groups 2 (scores) and 3 (the rest): [5] is Google's
     * short name, [11][0] a score, [2][0] one picked value, [3][0] several, [10] a typed answer (own words, then the translation).
     * Group 1 is the line under the stars and group 4 Google's prompt for more. An entry with no name or nothing answered is left out.
     */
    internal fun visitAnswers(attrs: JsonElement?): List<VisitAnswer> =
        (attrs as? JsonArray)?.mapNotNull { a ->
            val group = (a.at(13) as? JsonPrimitive)?.intOrNull
            if (group != 2 && group != 3) return@mapNotNull null
            val name = a.at(5).str()?.let(::plain)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val score = (a.at(11, 0) as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..5 }
            if (score != null) return@mapNotNull VisitAnswer(name, score = score)
            val typed = (a.at(10, 1).str()?.takeIf { it.isNotBlank() } ?: a.at(10, 0).str())?.let(::plain)?.takeIf { it.isNotEmpty() }
            val values = picked(a.at(2, 0)) + picked(a.at(3, 0)) + listOfNotNull(typed)
            if (values.isEmpty()) null else VisitAnswer(name, values = values)
        }.orEmpty()

    private fun picked(values: JsonElement?): List<String> =
        (values as? JsonArray)?.mapNotNull { v -> v.at(1).str()?.let(::plain)?.takeIf { it.isNotEmpty() } }.orEmpty()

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
