package app.vela.core.hotel

/**
 * Which currency a price text is written in, so one screen never mixes two. Google writes a hotel's partner rates in the
 * partner's own currency and the "from" figure in the reply's ("$232" beside "€121"), and nothing here can convert between
 * them (no exchange rates are kept), so a screen shows the one currency most of its rows agree on and drops the others.
 */
object PriceCurrency {
    private val LEADING = Regex("""^\s*(?:[A-Z]{1,3}\$|[A-Z]{3}(?=[\s\d ])|[^\d\s.,\-–]{1,3})""")
    private val TRAILING = Regex("""[\d)]\s*([A-Z]{3}|[^\d\s.,\-–]{1,3})\s*$""")

    /** The currency mark of [text] ("CA$" for "CA$1,027", "€" for "€121", "CHF" for "CHF 105", "kr" for "1 200 kr"), null for a bare number. */
    fun of(text: String?): String? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        LEADING.find(t)?.value?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return TRAILING.find(t)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * The currency [marks] mostly agree on (a tie goes to [prefer], then to the first mark seen); null when none carries a mark.
     */
    fun dominant(marks: List<String?>, prefer: String? = null): String? {
        val counts = LinkedHashMap<String, Int>()
        for (m in marks) if (m != null) counts[m] = (counts[m] ?: 0) + 1
        val top = counts.values.maxOrNull() ?: return null
        val leaders = counts.filterValues { it == top }.keys
        return if (prefer != null && prefer in leaders) prefer else leaders.first()
    }

    /** True when [text] may stand beside [currency]: same mark, or no mark to compare. */
    fun fits(text: String?, currency: String?): Boolean {
        val mark = of(text) ?: return true
        return currency == null || mark == currency
    }
}
