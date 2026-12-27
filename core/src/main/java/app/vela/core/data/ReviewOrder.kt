package app.vela.core.data

import app.vela.core.model.Review
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The Reviews tab as one list: Google's reviews and those of other sites ([Review.site]). As it opens the
 * order is Google's first ones, then the other sites one after another, then the pages of Google's list
 * that arrive later, so nothing is put in above what is being read. Search, stars and a topic filter the
 * whole list, and Newest, Highest and Lowest sort it across the sites.
 */
object ReviewOrder {
    enum class Sort { RELEVANT, NEWEST, HIGHEST, LOWEST }

    /** The other sites' order; any other site follows by name. */
    internal val SITES = listOf("yelp", "tripadvisor", "opentable", "booking.com")

    private val bySite = compareBy<String> { s -> SITES.indexOf(s).let { if (it < 0) SITES.size else it } }.thenBy { it }

    /** Texts are compared over this many letters and digits; a shorter one than [KEY_MIN] ("Great food!")
     *  is too common to call two reviews the same. */
    internal const val KEY_CHARS = 80
    internal const val KEY_MIN = 30

    private val NOT_WORDS = Regex("[^\\p{L}\\p{N}]+")

    internal fun normalized(t: String?): String = t.orEmpty().lowercase().replace(NOT_WORDS, " ").trim()

    /** Both texts open with the same words: the same review seen through two sites. */
    internal fun sameOpening(a: String, b: String): Boolean {
        val n = minOf(KEY_CHARS, a.length, b.length)
        return n >= KEY_MIN && a.regionMatches(0, b, 0, n)
    }

    /**
     * Google's list has two parts: the ones already in hand when it was [latched], and the later pages.
     * -1 is "not latched yet", and everything is in the first part.
     */
    fun firstCount(latched: Int, size: Int): Int = if (latched < 0) size else minOf(latched, size)

    /** The whole list as it opens. A review of another site that Google has too is dropped, and none is
     *  in the list twice. [first] is [firstCount]. */
    fun merged(google: List<Review>, first: Int, other: List<Review>): List<Review> {
        val ids = HashSet<String>()
        fun fresh(l: List<Review>) = l.filter { r -> r.id?.let { ids.add(it) } != false }
        val lead = fresh(google.take(first))
        val later = fresh(google.drop(first))
        val seen = (lead + later).flatMap { listOf(normalized(it.text), normalized(it.originalText)) }.filter { it.length >= KEY_MIN }.toMutableList()
        val exact = HashSet<String>()
        val sites = other.filter { r ->
            val key = normalized(r.text)
            if (!exact.add(r.author + "\u0000" + key) || seen.any { sameOpening(it, key) }) return@filter false
            if (key.length >= KEY_MIN) seen += key
            true
        }.groupBy { it.site?.trim()?.lowercase().orEmpty() }
        return lead + sites.keys.sortedWith(bySite).flatMap { sites.getValue(it) } + later
    }

    /** The search text (in the review or its author), the stars (0: any), the topic and what was paid and eaten, for every site's reviews alike. */
    fun matches(r: Review, query: String, stars: Int, topic: String?, price: String? = null, meal: String? = null): Boolean =
        (query.isEmpty() || says(r, query) || r.author.contains(query, ignoreCase = true)) &&
            (stars == 0 || r.rating == stars) && (topic == null || says(r, topic)) &&
            (price == null || r.visitPrice == price) && (meal == null || r.visitMeal == meal)

    private fun says(r: Review, words: String) =
        r.text?.contains(words, ignoreCase = true) == true || r.originalText?.contains(words, ignoreCase = true) == true

    private val AMOUNT = Regex("\\d[\\d.,]*")

    /** What the loaded reviews say was paid per person, cheapest first, in Google's words. */
    fun prices(list: List<Review>): List<String> = list.mapNotNull { it.visitPrice }.distinct()
        .sortedBy { p -> AMOUNT.find(p)?.value?.filter(Char::isDigit)?.toLongOrNull() ?: Long.MAX_VALUE }

    /** The meals the loaded reviews name, the most named first. */
    fun meals(list: List<Review>): List<String> =
        list.mapNotNull { it.visitMeal }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key }

    /** [list] in the order picked, Newest by [ReviewAge]. A review with no stars or no age that can be read goes last. */
    fun sorted(list: List<Review>, sort: Sort, now: Long): List<Review> = when (sort) {
        Sort.RELEVANT -> list
        Sort.HIGHEST -> list.sortedByDescending { it.rating }
        Sort.LOWEST -> list.sortedBy { if (it.rating == 0) 6 else it.rating }
        Sort.NEWEST -> ReviewAge.sorted(list, now)
    }

    private val WRITTEN = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

    /** The day another site gives ("Nov 7, 2026" or "2026-11-07"). */
    fun dateOf(text: String?): LocalDate? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { LocalDate.parse(t) }.getOrNull() ?: runCatching { LocalDate.parse(t, WRITTEN) }.getOrNull()
    }

    fun daysSince(day: LocalDate, now: Long): Long =
        ChronoUnit.DAYS.between(day, java.time.Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate()).coerceAtLeast(0)

    /** How long the other sites wait for Google's first reviews before they show alone. */
    const val HOLD_OTHERS_MS = 6_000L
}

/** When the hidden reviews page is given up (the script in `WebReviewsFetcher` counts the ticks, one every 250 ms). */
object ReviewPoll {
    /** Ticks with no new review once the list is open and has some: 10 s. A limited view of five reviews
     *  never said it was at its end and was read for half a minute. */
    const val STALL_TICKS = 40
}
