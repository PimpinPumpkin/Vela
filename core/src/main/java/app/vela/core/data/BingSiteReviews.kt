package app.vela.core.data

import app.vela.core.model.SiteReview
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * More reviews of other sites than the three Bing's place card carries (SPEC 5.10), from the reviews
 * module Bing's own page calls. A site's reviews are asked for by their stars: each of the five answers
 * holds the newest three, so a site gives up to 15. The second site of a place (Tripadvisor beside Yelp)
 * is one request away, and its answer names its own counts.
 *
 * A place never costs more than [MAX_REQUESTS] requests, card included, [BATCH] at a time and [GAP_MS]
 * apart; two in a row without an answer end it.
 */
object BingSiteReviews {
    const val BATCH = 2
    const val GAP_MS = 750L
    const val MAX_REQUESTS = 18
    private const val MAX_FAILURES = 2

    /** How long the place's id from the card is used before the card is asked again. */
    internal const val WARM_MS = 4 * 60_000L

    /** Extra reviews one site may show, split over the stars as the site's own counts are. */
    private const val SHARE_TOTAL = 15
    private const val PER_STARS = 3
    /** Stars given by fewer than this share of the reviewers get one review at most. */
    private const val SMALL_SHARE = 0.10

    /** Compiled in, a pushed bundle can change it (`Calibration.bingReviewsPath`). */
    const val DEFAULT_PATH = "/local/mprreviewsdata?q=&ypid={ID}&eeptype=Entity&dg=cdb:datagroupid.multiproviderreviewswithfiltersV2" +
        "&twidth=415&PublisherId={SITE}&bucketId={STARS}&pdpnewstyle=false"

    internal fun usablePath(s: String): Boolean = s.startsWith("/") && s.length <= 1000 && s.all { it.code in 0x21..0x7E } &&
        listOf("{ID}", "{SITE}", "{STARS}").all { it in s }

    /** The sites whose reviews carry stars. */
    private val SITES = listOf("Yelp", "Tripadvisor", "Booking", "Booking.com", "Expedia", "Hotels.com")
    /** The sites that answer by stars even when the reply names no counts. */
    private val NO_COUNTS_NEEDED = setOf("yelp", "tripadvisor")

    private val BASE = Regex("""reqBaseUrl="([^"]*)"""")
    private val OTHER_SITE = Regex("""data-fetchurl="(/local/mprreviewsdata[^"]*)"""")
    private val ID = Regex("""[?&;]ypid=([A-Za-z0-9]+)""")
    private val SITE = Regex("""PublisherId=([A-Za-z.]+)""")

    /** One request still to make: [stars] in Bing's own scale (10 is five stars), null for a site's first. */
    internal data class Step(val site: String, val path: String, val stars: Int? = null, val keep: Int = PER_STARS)

    /** One place's reviews so far, and what is left to ask. */
    data class Pages internal constructor(
        val reviews: List<SiteReview>,
        internal val id: String,
        internal val queue: List<Step>,
        internal val requests: Int = 1,
        internal val failures: Int = 0,
        internal val askedAt: Long = 0L,
    ) {
        val hasMore: Boolean get() = queue.isNotEmpty() && requests < MAX_REQUESTS && failures < MAX_FAILURES
    }

    /** What a place's [card] names: its own site's stars, and the other site. Null when it has no reviews module. */
    internal fun plan(card: String, own: List<SiteReview>, now: Long): Pages? {
        val base = BASE.find(card)?.let { BingPlaces.unescape(it.groupValues[1]) } ?: return null
        val id = ID.find(base)?.groupValues?.get(1) ?: return null
        val site = SITE.find(base)?.groupValues?.get(1) ?: return null
        val others = OTHER_SITE.findAll(card).map { BingPlaces.unescape(it.groupValues[1]) }
            .mapNotNull { p -> SITE.find(p)?.groupValues?.get(1)?.takeIf(::known)?.let { Step(it, p.replace(' ', '+')) } }
        return Pages(own, id, others.toList() + byStars(BingPlaces.reviewData(card), id, site), askedAt = now)
    }

    private fun known(site: String) = SITES.any { it.equals(site.trim(), ignoreCase = true) }

    /** The stars to ask [site] for, five first, each with how many reviews it may add: its share of the
     *  site's own counts. With no counts the low stars of a well rated place add one each. */
    internal fun byStars(data: JsonObject?, id: String, site: String): List<Step> {
        if (!known(site)) return emptyList()
        val counts = ((data?.get("Histogram") as? JsonObject)?.get("Values") as? JsonArray)?.mapNotNull { v ->
            val o = v as? JsonObject ?: return@mapNotNull null
            val stars = o.num("BucketId")?.toInt() ?: return@mapNotNull null
            o.num("Count")?.takeIf { it > 0 }?.let { stars to it }
        }?.distinctBy { it.first }
        val keep: List<Pair<Int, Int>> = if (counts != null) {
            val total = counts.sumOf { it.second }
            counts.sortedByDescending { it.first }.map { (stars, n) ->
                val q = Math.round(n / total * SHARE_TOTAL).toInt().coerceIn(0, PER_STARS)
                stars to if (n / total < SMALL_SHARE) minOf(q, 1) else q
            }.filter { it.second > 0 }
        } else {
            if (site.trim().lowercase() !in NO_COUNTS_NEEDED) return emptyList()
            val avg = (data?.get("Provider") as? JsonObject)?.num("AverageRating")?.let { if (it > 5) it / 2 else it }
            listOf(10, 8, 6, 4, 2).map { it to if (avg != null && avg >= 4 && it <= 4) 1 else PER_STARS }
        }
        val path = BingPlaces.source().bingReviewsPath
        return keep.map { (stars, n) ->
            Step(site, path.replace("{ID}", id).replace("{SITE}", site).replace("{STARS}", stars.toString()), stars, n)
        }
    }

    private fun JsonObject.num(k: String): Double? = (this[k] as? JsonPrimitive)?.doubleOrNull

    /**
     * The next [BATCH] requests of [p] through [get] (null: no answer). [card] asks the place's card again
     * when its id is older than [WARM_MS], which is what keeps the id good.
     */
    suspend fun next(
        p: Pages, get: suspend (path: String) -> String?, card: suspend () -> Unit,
        now: () -> Long = System::currentTimeMillis, pause: suspend (Long) -> Unit = { delay(it) },
    ): Pages {
        var s = p
        if (s.hasMore && now() - s.askedAt > WARM_MS) {
            card()
            s = s.copy(requests = s.requests + 1, askedAt = now())
            pause(GAP_MS)
        }
        repeat(BATCH) { n ->
            if (!s.hasMore) return s
            if (n > 0) pause(GAP_MS)
            val step = s.queue.first()
            val data = get(step.path)?.let(BingPlaces::reviewData)
            s = s.copy(queue = s.queue.drop(1), requests = s.requests + 1)
            if (data == null) {
                // One site's stars not answering says nothing about the other site.
                val rest = s.queue.filterNot { step.stars != null && it.stars != null && it.site == step.site }
                s = if (rest.any { it.site != step.site }) s.copy(queue = rest) else s.copy(failures = s.failures + 1)
                return@repeat
            }
            val have = s.reviews.mapTo(HashSet()) { it.key() }
            val fresh = BingPlaces.reviewsOf(data).filter { have.add(it.key()) }
            s = s.copy(
                reviews = s.reviews + if (step.stars == null) fresh else fresh.take(step.keep),
                queue = s.queue + if (step.stars == null) byStars(data, s.id, step.site) else emptyList(),
                failures = 0,
            )
        }
        return s
    }

    private fun SiteReview.key() = site.lowercase() + "|" + author + "|" + text.take(60)
}
