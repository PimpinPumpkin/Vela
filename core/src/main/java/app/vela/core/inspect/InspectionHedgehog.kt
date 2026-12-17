package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.util.scan

/*
 * Hedgehog portals: the public inspection sites several Canadian health authorities run on one product (Saskatchewan "Inspection InSite"; Interior Health and the Region of Peel run the same product with a different page layout). A search page lists facilities (name, community, address) and links each to a facility page; the facility page lists its
 * inspections with dates and links each to an inspection page whose "Not In Compliance" answers are the infractions. The site asks the visitor to
 * accept a disclaimer first (a POST of the Accept button, then a session cookie), which [OkInspectionHttp] keeps in memory. The authority publishes
 * a list of infractions and no grade, so the row is the authority's own count, neutral. Requests: one search, one facility page after a name and
 * address match, one inspection page; the disclaimer adds one POST and one repeat search on the first lookup of a session.
 */
internal class HhDef(
    val id: String,
    val authority: String,
    /** Scheme and host. */
    val root: String,
    /** The product's path prefix on the host ("" or "/Portal"). */
    val prefix: String,
    /** The program area that holds restaurants ("/Restaurants", "/Food"). */
    val program: String,
    val box: List<Double>,
    val page: String,
    /** True for the layout whose list rows carry the result word (Region of Peel): "/Table?searchText=" with name, address, type, last date and the result as an image's alt text, no community column and no second page to read. */
    val listed: Boolean = false,
)

internal object HedgehogSites {
    val all = listOf(
        HhDef("ca-sk-insite", "Saskatchewan Health, Inspection InSite", "https://healthinspections.saskatchewan.ca", "", "/Restaurants",
            listOf(49.00, -110.00, 60.00, -101.36), "https://healthinspections.saskatchewan.ca/Restaurants"),
        // sp-cafood-1203: Peel Region (Mississauga, Brampton, Caledon); the disclaimer button's value is "Accept"
        HhDef("ca-on-peel", "Region of Peel Public Health", "https://rmop.hedgerowsoftware.com", "/Portal", "/Food",
            listOf(43.48, -80.15, 44.10, -79.55), "https://rmop.hedgerowsoftware.com/Portal/Food", listed = true),
    )
}

internal class HedgehogSource(private val def: HhDef, private val http: InspectionHttp) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3])

    internal class Row(val href: String, val name: String, val community: String, val address: String, val date: String = "", val result: String = "")

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        if (def.listed) return listLookup(name, address, lat, lng)
        val term = searchTerm(name, address) ?: return null
        val rows = rows(page(def.root + def.prefix + def.program + "/Search?SearchText=" + enc(term) + "&viewMode=Table") ?: return null)
        val cands = rows.map { Premises(it.name, it.address, Double.NaN, Double.NaN, it.href) }
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), cands) ?: return null
        val facility = http.get(def.root + p.key) ?: return null
        val last = inspections(facility).maxByOrNull { it.first } ?: return null
        val detail = http.get(def.root + last.second) ?: return null
        return record(rows.first { it.href == p.key }, last.first, detail)
    }

    /** One search by the longest name word and the house number (the portal needs every typed word in the name or address); the row itself carries date and result. */
    private suspend fun listLookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val word = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.maxByOrNull { it.length } ?: return null
        val term = listOfNotNull(word, InspectionMatcher.addressKey(address)?.first).joinToString(" ")
        val rows = listRows(page(def.root + def.prefix + def.program + "/Table?searchText=" + enc(term)) ?: return null)
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), rows.map { Premises(it.name, it.address, Double.NaN, Double.NaN, it.href) }) ?: return null
        return listRecord(rows.first { it.href == p.key })
    }

    internal fun listRows(html: String): List<Row> =
        LIST_ROW.scan(html).map { m -> val g = m.groupValues; Row(g[1], htmlText(g[2]), "", htmlText(g[3]), htmlText(g[4]).take(10), htmlText(g[5])) }.toList()

    /** The authority's own result word of the latest inspection: Pass, Conditional Pass or Closed; any other word is no result. */
    internal fun listRecord(row: Row): InspectionRecord? {
        val (status, text) = when (row.result.lowercase()) {
            "pass" -> InspectionStatus.PASS to "Passed inspection"
            "conditional pass" -> InspectionStatus.CONDITIONAL to "Conditional pass"
            "closed" -> InspectionStatus.CLOSED to "Closed by inspector"
            else -> return null
        }
        val date = row.date.takeIf { ISO.matches(it) } ?: return null
        return InspectionRecord(def.authority, status, row.result, text, null, date, listOf(InspectionEntry(date, text, status, null)), def.root + row.href, null, "RESULT")
    }

    /** The first request of a session meets the disclaimer: accept it (a POST of the Accept button) and ask again. */
    private suspend fun page(url: String): String? {
        val html = http.get(url) ?: return null
        if (DISCLAIMER !in html) return html
        val form = http as? InspectionForm ?: return null
        val action = FORM_ACTION.find(html)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return null
        form.post(def.root + action, if (def.listed) "AcceptDisclaimerButton=Accept" else "AcceptDisclaimerButton=", "application/x-www-form-urlencoded")
        return http.get(url)?.takeIf { DISCLAIMER !in it }
    }

    /** The longest name word beside the city of the address: the portal searches names, addresses and communities. */
    internal fun searchTerm(name: String, address: String?): String? {
        val word = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.maxByOrNull { it.length } ?: return null
        val city = address?.split(',')?.getOrNull(1)?.trim()?.takeIf { it.length >= 3 && it.none { c -> c.isDigit() } }
        return listOfNotNull(word, city).joinToString(" ")
    }

    internal fun rows(html: String): List<Row> =
        ROW.scan(html).map { m -> Row(m.groupValues[1], htmlText(m.groupValues[2]), htmlText(m.groupValues[3]), htmlText(m.groupValues[4])) }.toList()

    /** Date (yyyy-MM-dd) and page of every inspection of a facility page. */
    internal fun inspections(html: String): List<Pair<String, String>> =
        INSPECTION.scan(html).mapNotNull { m -> day(htmlText(m.groupValues[2]))?.let { it to m.groupValues[1] } }.toList()

    internal fun record(row: Row, date: String, detail: String): InspectionRecord? {
        val text = htmlText(detail.substring(detail.indexOf("article-title").coerceAtLeast(0)))
        val n = Regex("not in compliance", RegexOption.IGNORE_CASE).findAll(text).count()
        if (n == 0 && !text.contains("no infractions", ignoreCase = true) && !text.contains("Inspection Results", ignoreCase = true)) return null
        val headline = countText(n, "violation")
        return InspectionRecord(
            def.authority, null, headline, headline, n.toString(), date, listOf(InspectionEntry(date, headline, null, n)), def.root + row.href, null, "COUNT",
        )
    }

    private fun day(s: String): String? {
        ISO.find(s)?.let { return it.value }
        val m = TEXT_DAY.find(s) ?: return null
        val month = MONTHS.indexOf(m.groupValues[2].lowercase().take(3)) + 1
        if (month == 0) return null
        return "%s-%02d-%02d".format(java.util.Locale.ROOT, m.groupValues[3], month, m.groupValues[1].toInt())
    }

    companion object {
        private const val DISCLAIMER = "AcceptDisclaimerButton"
        private val FORM_ACTION = Regex("""<form action="([^"]*)" method="post">""")
        private val ROW = Regex(
            """location\.href = '(/[^']*Facility/Details/[^']+)'\s*"\s*>\s*<td class="facilityName">(.*?)</td>\s*<td class="community">(.*?)</td>\s*<td class="siteAddress">(.*?)</td>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val LIST_ROW = Regex(
            """location\.href = '(/[^']*Facility/Details/[^']+)'\s*"\s*>\s*<td class="facilityName">(.*?)</td>\s*<td class="siteAddress">(.*?)</td>\s*<td class="facilityType">.*?</td>\s*<td class="lastInspectionDate">(.*?)</td>\s*<td>\s*<img[^>]*?alt="([^"]*)"""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val INSPECTION = Regex(
            """location\.href = '(/[^']*Inspection/Details/[^']+)'\s*"\s*>\s*<td class="inspectionDate">(.*?)</td>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val ISO = Regex("""\d{4}-\d{2}-\d{2}""")
        private val TEXT_DAY = Regex("""(\d{1,2})-([A-Za-z]{3,9})-(\d{4})""")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    }
}
