package app.vela.core.fuel

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/** One column of the place sheet's fuel card: the grade over its price; [stale] when the price is older than a day. */
data class FuelCell(val grade: String?, val price: String, val stale: Boolean = false)

/** One price as Google writes it: the [price] ("$5.34") and the [grade] ("Regular"), null when it names none. */
data class FuelPrice(val grade: String?, val price: String)

/**
 * How a fuel price is written, the same on a result, on the map and on the page: "$1.30", the dollar sign
 * with two decimals. And how Google's one grade and GasBuddy's join: Google's value stays for the grade it
 * gives, GasBuddy fills the others.
 */
object FuelCard {
    const val MAX_CELLS = 4

    /** An older price gets a star. */
    const val STALE_MS = 24L * 60 * 60 * 1000

    private val ORDER = listOf("regular", "midgrade", "premium", "diesel")
    private val NUMBER = Regex("""\d[\d.,]*""")

    /** The letters Google puts before "$" for the dollar countries GasBuddy covers (none, Canada, US, Mexico). */
    private val DOLLAR_LETTERS = setOf("", "CA", "US", "MX")

    /** "CA$1.30", "$1.299" or "US$4.5" the way the card writes them: "$1.30", "$1.30", "$4.50".
     *  The letters in front of the dollar sign go and a plain decimal number rounds to two places. Any other
     *  currency (EUR 1.789 per litre, GBP 1.459, pence "142.9p") stays exactly as the source wrote it, with its own
     *  symbol, decimals and unit. */
    fun amount(text: String): String {
        val t = text.trim()
        val m = NUMBER.find(t) ?: return t
        val lead = t.substring(0, m.range.first)
        val sign = lead.filterNot { it.isLetter() || it.isWhitespace() }
        val letters = lead.filter { it.isLetter() }.uppercase()
        if (sign != "$" || letters !in DOLLAR_LETTERS) return t
        val number = m.value.trimEnd('.', ',')
        val tail = t.substring(m.range.first + number.length).trim()
        val shown = if (Regex("""\d+\.\d+""").matches(number)) BigDecimal(number).setScale(2, RoundingMode.HALF_UP).toPlainString() else number
        return sign + shown + (if (tail.isEmpty()) "" else " $tail")
    }

    /** GasBuddy's grade in the same shape: "$1.30" (US, Canadian and Mexican dollars alike). */
    fun amount(g: FuelGrade): String = when (g.currency) {
        "USD", "CAD", "MXN", null -> "$" + String.format(Locale.US, "%.2f", g.price)
        else -> g.format(2)
    }

    /** "CA$1.30/Regular" gives "$1.30/Regular": the results line and, before the slash, the pin bubble. */
    fun lead(raw: String?): String? {
        val t = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val grade = t.substringAfter('/', "").trim()
        return amount(t.substringBefore('/')) + if (grade.isEmpty()) "" else "/$grade"
    }

    private val UNIT = Regex("(?i)(us )?(gal|gallon|l|liter|litre)\\.?")

    /** Google's text of one or more prices: "$5.34/Regular", "$3.89/gal", "E85/$3.49". */
    fun pricesOf(raw: String?): List<FuelPrice> = raw.orEmpty().split('\n', ';', '·').mapNotNull { part ->
        val t = part.trim()
        if (t.length > 40 || t.none(Char::isDigit)) return@mapNotNull null
        val a = t.substringBefore('/').trim()
        val b = t.substringAfter('/', "").trim()
        when {
            b.isEmpty() || UNIT.matches(b) -> FuelPrice(null, a)
            '$' in b && '$' !in a -> FuelPrice(a, b) // the grade first
            else -> FuelPrice(b, a)
        }
    }.distinct()

    /**
     * The card's columns: Google's grades first (same shape, never marked stale: its reply has no time), then
     * every GasBuddy grade Google has no price for (starred when its newest report is over a day old as of
     * [now]); the usual four in their order, at most [MAX_CELLS].
     */
    fun cells(google: List<FuelPrice>, station: FuelStation?, now: Long): List<FuelCell> {
        val own = google.filter { it.price.isNotBlank() }.map { FuelCell(it.grade?.trim()?.ifEmpty { null }, amount(it.price)) }
            .distinctBy { it.grade?.lowercase() ?: it.price }
        val have = own.mapNotNull { it.grade?.lowercase() }.toSet()
        val bareAmount = own.any { it.grade == null }
        val filled = station?.grades.orEmpty()
            .filter { it.name.lowercase() !in have && !(bareAmount && it.name.equals("Regular", ignoreCase = true)) }
            .map { g -> FuelCell(g.name, amount(g), g.postedEpochMs?.let { now - it > STALE_MS } == true) }
        return (own + filled).sortedBy { c -> if (c.grade == null) -1 else ORDER.indexOf(c.grade.lowercase()).let { if (it < 0) ORDER.size else it } }
            .take(MAX_CELLS)
    }
}
