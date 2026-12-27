package app.vela.ui.place

import app.vela.core.model.Review
import app.vela.core.model.ReviewTopic

/** One quoted line of the Overview: [text] as drawn, the topic in it from [boldFrom] to [boldTo], and the [review] it is from. */
internal data class ReviewSnippet(val review: Review, val text: String, val boldFrom: Int, val boldTo: Int)

/** Quotes for the Overview, cut from the reviews in hand: per topic, most mentioned first, the first
 *  review that names it, at most one quote per review. */
internal object ReviewSnippets {
    private const val WINDOW = 120
    private const val BEFORE = 45
    private val SPACES = Regex("\\s+")

    fun pick(topics: List<ReviewTopic>, reviews: List<Review>, max: Int = 2): List<ReviewSnippet> {
        val used = HashSet<Int>()
        return topics.asSequence().mapNotNull { t ->
            val word = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(t.label.trim()) + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
            reviews.withIndex().firstNotNullOfOrNull { (i, r) ->
                val body = r.text?.takeIf { i !in used && t.label.isNotBlank() } ?: return@firstNotNullOfOrNull null
                word.find(body)?.let { used += i; excerpt(r, body, it.range.first, it.range.last + 1) }
            }
        }.take(max).toList()
    }

    /** A line break, or . ! ? before a space or the end (not the dot in "4.5"). */
    private fun endsSentence(s: String, i: Int) = s[i] == '\n' || (s[i] in ".!?" && (i + 1 >= s.length || s[i + 1].isWhitespace()))

    /** The sentence around [from] to [to], cut to a window when it is long, in quotes, with "\u2026" where words were left out. */
    internal fun excerpt(review: Review, body: String, from: Int, to: Int): ReviewSnippet {
        var s = from
        while (s > 0 && !endsSentence(body, s - 1)) s--
        var e = to
        while (e < body.length && !endsSentence(body, e - 1)) e++
        while (s < from && body[s].isWhitespace()) s++
        while (e > to && body[e - 1].isWhitespace()) e--
        if (e - s > WINDOW) {
            var cut = maxOf(s, from - BEFORE)
            if (cut > s) while (cut < from && !body[cut - 1].isWhitespace()) cut++
            var end = maxOf(to, minOf(e, cut + WINDOW))
            if (end < e) while (end > to && !body[end].isWhitespace()) end--
            s = cut; e = end
        }
        fun plain(a: Int, b: Int) = body.substring(a, b).replace(SPACES, " ")
        val lead = if (body.substring(0, s).isBlank()) "\u201c" else "\u201c\u2026"
        val tail = if (body.substring(e).isBlank()) "\u201d" else "\u2026\u201d"
        val bold = lead.length + plain(s, from).length
        return ReviewSnippet(review, lead + plain(s, e) + tail, bold, bold + plain(from, to).length)
    }
}
