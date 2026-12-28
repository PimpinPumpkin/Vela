package app.vela.core.util

/** One match of [scan]: the matched text and its groups (an unmatched group is ""), like [MatchResult]. */
class RegexHit(val value: String, val groupValues: List<String>, val range: IntRange = IntRange.EMPTY)

/**
 * Every match of this regex in [input], read through ONE `java.util.regex.Matcher`.
 *
 * Kotlin's `findAll` builds a new Matcher for every match after the first, and on Android each Matcher copies its whole
 * input into native (ICU) memory that is freed only when the garbage collector finalizes it. Over a feed body of several
 * MB with thousands of records that is gigabytes of native heap within seconds: a DATEX II incident feed did that on a
 * 4 GB phone (native heap 80 MB to 1.2 GB in 3 s) and the low-memory killer took the app in the foreground. Use this for
 * any loop over a whole reply; `findAll` stays fine on short strings.
 */
fun Regex.scan(input: CharSequence): Sequence<RegexHit> = sequence {
    val m = toPattern().matcher(input)
    while (m.find()) yield(RegexHit(m.group(), List(m.groupCount() + 1) { m.group(it) ?: "" }, m.start() until m.end()))
}
