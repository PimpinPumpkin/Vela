package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.util.scan

/**
 * Nova Scotia Environment, "Food Establishment Inspection Reports" (an ASP.NET form). The search page is read for its hidden state fields, a POST
 * of the name and house number lists the establishments (name, address, a details link), and the details page, which only answers inside the same
 * session cookie, lists each inspection with its date and its deficiencies. The authority publishes deficiencies and warning reports and no grade,
 * so the row is the newest inspection's own count, neutral. Requests: the form, the search, the details of a matched establishment.
 */
internal class NovaScotiaSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "ca-ns-environment"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 43.40, -66.50, 47.05, -59.60)

    internal class Row(val href: String, val name: String, val address: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        val word = searchWord(name) ?: return null
        val number = InspectionMatcher.addressKey(address)?.first.orEmpty()
        val page = http.get(URL) ?: return null
        val state = hidden(page)
        if (state.isEmpty()) return null
        val body = (state + listOf("TxtEstablishmentName" to word, "TxtEstablishmentStreetNo" to number, "TxtEstablishmentStreet" to "", "TxtCity" to "", "BttnSubmit" to "Search"))
            .joinToString("&") { enc(it.first) + "=" + enc(it.second) }
        val rows = rows(form.post(URL, body, "application/x-www-form-urlencoded") ?: return null)
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), rows.map { Premises(it.name, it.address, Double.NaN, Double.NaN, it.href) }) ?: return null
        val detail = http.get(URL + p.key) ?: return null
        return record(detail, URL + p.key)
    }

    /** The longest run of letters or digits of the name as written: the site matches inside the establishment name, so "Alexandra's" is asked as "Alexandra". */
    internal fun searchWord(name: String): String? = WORD.scan(name).map { it.value }.filter { it.length >= 3 }.maxByOrNull { it.length }

    internal fun hidden(html: String): List<Pair<String, String>> =
        HIDDEN.scan(html).map { it.groupValues[1] to htmlText(it.groupValues[2]) }.toList()

    internal fun rows(html: String): List<Row> =
        ROW.scan(html).map { Row(it.groupValues[1], htmlText(it.groupValues[2]), htmlText(it.groupValues[3])) }.distinctBy { it.href + it.name }.toList()

    /** The newest inspection of a details page: its date and the count of its deficiencies. */
    internal fun record(html: String, page: String): InspectionRecord? {
        val hits = DATE.scan(html).map { it.groupValues }.toList()
        var pos = 0
        val starts = hits.map { g -> html.indexOf(g[0], pos).also { pos = it + 1 } }
        val entries = hits.mapIndexedNotNull { i, g ->
            val iso = isoDay(g[1]) ?: return@mapIndexedNotNull null
            val block = html.substring(starts[i], if (i + 1 < starts.size) starts[i + 1] else html.length)
            val k = DEFICIENCY.findAll(block).count()
            InspectionEntry(iso, deficiencies(k), null, k)
        }.sortedByDescending { it.date }
        val newest = entries.firstOrNull() ?: return null
        return InspectionRecord(
            "Nova Scotia Environment, Inspection, Compliance and Enforcement", null, newest.result, newest.result, newest.violations.toString(), newest.date, entries, page, null, "COUNT",
        )
    }

    private fun deficiencies(n: Int) = if (n == 0) "No violations" else if (n == 1) "1 violation" else "$n violations"

    private fun isoDay(s: String): String? {
        val m = DAY.find(s) ?: return null
        val month = MONTHS.indexOf(m.groupValues[2].lowercase().take(3)) + 1
        if (month == 0) return null
        return "%s-%02d-%02d".format(java.util.Locale.ROOT, m.groupValues[3], month, m.groupValues[1].toInt())
    }

    companion object {
        const val URL = "https://novascotia.ca/nse/food-protection/reports/"
        private val HIDDEN = Regex("""<input[^>]*name="(__[A-Z]+)"[^>]*value="([^"]*)"""")
        private val ROW = Regex("""<a href="(Details\.aspx\?Id1=\d+)"[^>]*>([^<]+)</a></td><td[^>]*>([^<]*)</td>""")
        private val DATE = Regex("""LabelInspectionDateStatus">Date Inspected: ([^<]+)<""")
        private val WORD = Regex("""[\p{L}\p{N}]+""")
        private val DEFICIENCY = Regex(">Deficiency<")
        private val DAY = Regex("""(\d{1,2}) ([A-Za-z]{3,9}),? (\d{4})""")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    }
}
