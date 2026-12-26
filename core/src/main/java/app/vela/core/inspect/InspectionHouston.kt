package app.vela.core.inspect

import app.vela.core.util.scan
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * City of Houston, Houston Health Department (the county outside the city is `us-tx-harris`). The search page of houston-tx.healthinspections.us/media sets a session cookie
 * and answers a search only with it and with the page as the referrer; one row per inspection and site, name and address, newest first. The site column says what was visited:
 * the establishment or its kitchen, or a grease trap ("FOG 101810"), a permit ("248491") or a dog patio, whose empty checklist says nothing about food.
 * The newest one's page lists the items marked "Violation". Three requests. A busy site answers "The service is unavailable." with status 200: that is a failure, never a miss.
 */
internal class HoustonSource(private val http: InspectionHttp, private val today: () -> LocalDate = { LocalDate.now() }) : FoodInspectionSource {
    override val id = "us-tx-houston"
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 29.52, -95.79, 30.11, -95.01)

    internal class Row(val premises: Premises, val link: String, val date: String, val site: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        if (InspectionMatcher.addressKey(address) == null) return null
        val word = nameWord(name) ?: return null
        page(http.get(BASE + "search.cfm"))
        val zip = ZIP.findAll(address.orEmpty()).lastOrNull()?.value ?: "ALL"
        val found = rows(page(form.getWith(BASE + query(word, zip), REFERRER)))
        val p = matchAlone(name, address, lat, lng, found.map { it.premises }.distinctBy { it.name + it.address }) ?: return null
        val visits = found.filter { it.premises.name == p.name && it.premises.address == p.address }.sortedWith(compareByDescending<Row> { it.date }.thenBy { rank(it.site) }).distinctBy { it.date }
        val last = visits.first()
        val items = items(page(form.getWith(BASE + last.link, REFERRER)))
        val head = countText(items.size, "violation")
        val more = if (items.isEmpty()) "" else ": " + items.take(3).joinToString("; ") + (if (items.size > 3) "; and ${items.size - 3} more" else "")
        val entries = visits.mapIndexed { i, v -> if (i == 0) InspectionEntry(v.date, head + more, null, items.size) else InspectionEntry(v.date, "Inspected", null, null) }
        return InspectionRecord("Houston Health Department (Texas)", null, head, head, null, last.date, entries, BASE + "search.cfm", kind = "COUNT")
    }

    private fun page(html: String?): String = html?.takeIf { it.length > 1000 } ?: throw InspectionFetchException("busy")

    internal fun query(word: String, zip: String): String {
        val f = DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.ROOT)
        return "search.cfm?q=s&e=" + enc(word) + "&tp=ALL&z=$zip&m=LIKE&maxrows=100&k=&r=&sd=" + today().minusYears(3).format(f) + "&ed=" + today().format(f)
    }

    internal fun rows(html: String): List<Row> = ROW.scan(html).mapIndexed { i, m ->
        val g = m.groupValues
        Row(Premises(htmlText(g[2]), htmlText(g[3]), Double.NaN, Double.NaN, i.toString()), g[1].replace("&amp;", "&"), "${g[7]}-${g[5]}-${g[6]}", g[4])
    }.toList()

    /** On one day the whole establishment stands before its kitchen, that before any other part; the column is typed by hand ("ESTABLISNMENT"). */
    private fun rank(site: String): Int = if (site.startsWith("es", true) || site.startsWith("total", true)) 0 else if (site.startsWith("kitchen", true)) 1 else 2

    /** The checklist lines marked "Violation", with the ordinance's number and the rule in the page's own words. */
    internal fun items(html: String): List<String> = ITEM.scan(html).map { m -> (htmlText(m.groupValues[2]).removePrefix("Houston Ordinance Violation:").trim() + " " + htmlText(m.groupValues[1]).trim()).trim().take(140) }.toList()

    private companion object {
        const val BASE = "https://houston-tx.healthinspections.us/media/"
        val REFERRER = mapOf("Referer" to BASE + "search.cfm")
        val ZIP = Regex("""(?<!\d)77\d{3}(?!\d)""")
        val ROW = Regex("""<a href="(search\.cfm\?q=d&(?:amp;)?f=[^"]+)">([^<]*)</a><br>\s*([^<]*?)\s*</td>\s*<td[^>]*>\s*((?:es|total|kitchen|premises|restaurant|store|bar)[^<\d]*?)\s*</td>\s*<td[^>]*>\s*(\d{2})/(\d{2})/(\d{4})\s*</td>""", RegexOption.IGNORE_CASE)
        val ITEM = Regex("""ddrivetip\('((?:[^'\\]|\\.)*)'[^>]*>([^<]*)</a></td>\s*<td[^>]*width="130">\s*Violation\s*</td>""")
    }
}
