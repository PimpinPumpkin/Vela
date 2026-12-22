package app.vela.core.currency

import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import kotlin.math.abs

/** What replaces one line's prices: the line's own text with each price swapped, and the (original, replacement) pairs. */
data class PricePatch(val lineText: String, val swaps: List<Pair<String, String>>)

/**
 * [patches] by line index; [priced] converted figures; [missing] source currencies no rate source carries (those are NOT converted);
 * [viaFallback] the currencies of the converted figures (and the home currency) that came from the second source, not the ECB.
 */
data class PricePlan(val patches: Map<Int, PricePatch>, val priced: Int, val missing: Set<String>, val viaFallback: Set<String> = emptySet())

object PriceConverter {
    private val MONTHS = arrayOf("Jan.", "Feb.", "Mar.", "Apr.", "May", "Jun.", "Jul.", "Aug.", "Sep.", "Oct.", "Nov.", "Dec.")

    /** "2 Dec." for an ISO day; the input unchanged when it is not one. */
    fun shortDay(iso: String): String {
        val p = iso.split('-')
        val m = p.getOrNull(1)?.toIntOrNull()
        val d = p.getOrNull(2)?.toIntOrNull()
        return if (p.size == 3 && m in 1..12 && d != null) "$d ${MONTHS[m!! - 1]}".let { if (it.endsWith(".")) it else "$it." } else iso
    }

    /** One amount in [home] the way [locale] writes it: symbol placement from the locale, no decimals for yen or forint, whole units from 100. */
    fun format(amount: Double, home: String, locale: Locale): String {
        val whole = abs(amount) >= 100.0
        val digits = if (whole) 0 else CountryCurrency.fractionDigits(home)
        val nf = NumberFormat.getCurrencyInstance(locale)
        nf.currency = Currency.getInstance(home)
        nf.minimumFractionDigits = digits
        nf.maximumFractionDigits = digits
        return nf.format(if (whole) Math.rint(amount) else amount)
    }

    /** "≈ CA$12.40", two sizes "≈ CA$12.40 / CA$14.90", a range "≈ CA$12.40 - CA$14.90". */
    fun replacement(m: PriceMatch, rates: EcbRates, home: String, locale: Locale): String? {
        val converted = m.amounts.map { rates.convert(it, m.currency, home) ?: return null }
        return "≈ " + converted.joinToString(if (m.joiner == "/") " / " else " - ") { format(it, home, locale) }
    }

    fun plan(lines: List<String>, found: List<LinePrices>, rates: EcbRates, home: String, locale: Locale): PricePlan {
        if (!rates.has(home)) { // the home currency itself is not in the file: reported only when the photo has a price to convert
            val any = found.any { lp -> lines.getOrNull(lp.line) != null && lp.matches.any { it.currency != home } }
            return PricePlan(emptyMap(), 0, if (any) setOf(home) else emptySet())
        }
        val patches = LinkedHashMap<Int, PricePatch>()
        val missing = LinkedHashSet<String>()
        val viaFallback = LinkedHashSet<String>()
        var priced = 0
        for (lp in found) {
            val text = lines.getOrNull(lp.line) ?: continue
            val swaps = ArrayList<Triple<Int, Int, String>>()
            for (m in lp.matches) {
                if (m.currency == home) continue // already the home currency: nothing to say
                if (!rates.has(m.currency)) { missing += m.currency; continue }
                val r = replacement(m, rates, home, locale) ?: continue
                if (rates.fromFallback(m.currency)) viaFallback += m.currency
                if (rates.fromFallback(home)) viaFallback += home
                swaps += Triple(m.start, m.end, r)
            }
            if (swaps.isEmpty()) continue
            val sb = StringBuilder(text)
            for ((s, e, r) in swaps.sortedByDescending { it.first }) sb.replace(s, e, r)
            patches[lp.line] = PricePatch(sb.toString(), swaps.sortedBy { it.first }.map { text.substring(it.first, it.second) to it.third })
            priced += swaps.size
        }
        return PricePlan(patches, priced, missing, viaFallback)
    }
}
