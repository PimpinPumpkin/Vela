package app.vela.core.inspect

import app.vela.core.util.scan
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Wisconsin. The state and 62 of its local health departments publish on one product (HealthSpace "Web Live"), each department in a site of its own (`wi_hs.tsv`: path,
 * authority, counties, and the cities when it serves only those). The site's own search box asks a keyless JSON service; the establishment's page lists every inspection with its count.
 * A place is asked at the department of its city, then at the county's: the search, then the establishment's page. Madison and Dane County keep a list of their own and are not on it.
 */
internal class WisconsinSource(private val http: InspectionHttp, private val clock: () -> Long = System::currentTimeMillis) : FoodInspectionSource {
    override val id = "us-wi-healthspace"
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 42.4, -93.0, 47.2, -86.2) && UsCounties.around(lat, lng).any { f -> SITES.any { f in it.counties } }

    internal class Site(val path: String, val authority: String, val counties: Set<String>, val cities: List<String>)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        if (address == null || InspectionMatcher.addressKey(address) == null) return null
        for (site in UsCounties.around(lat, lng).flatMap { sitesFor(it, address) }.distinct().take(3)) {
            for (t in terms(name)) {
                var list = ask(site, t)
                if (list.size >= FULL && ' ' !in t) list = list + ask(site, firstTwo(name) ?: t)
                val p = matchAlone(name, address, lat, lng, list) ?: continue
                val page = HOST + site.path + "/formFacility.xsp?id=" + enc(p.key)
                return toRecord(site, read(page), page)
            }
        }
        return null
    }

    private suspend fun ask(site: Site, term: String): List<Premises> = premises(read(HOST + site.path + SEARCH + enc(term)))

    @Volatile private var stopped = Long.MIN_VALUE

    /** The host shows a busy visitor a human check (status 405, "Human Verification"). That, a 403 or a 429 ends the asking for a day: no second try, no row. */
    private suspend fun read(url: String): String {
        if (stopped != Long.MIN_VALUE && clock() - stopped in 0 until DAY_MS) throw InspectionFetchException("host stopped")
        val body = try {
            http.get(url) ?: throw InspectionFetchException("no reply")
        } catch (e: InspectionFetchException) {
            if (REFUSED.containsMatchIn(e.message.orEmpty())) stopped = clock()
            throw e
        }
        if ("Human Verification" in body) {
            stopped = clock()
            throw InspectionFetchException("human check")
        }
        return body
    }

    private fun parts(name: String): List<String> = name.split(' ').filter { w -> w.any { it.isLetterOrDigit() } }.let { if (it.size > 1 && it[0].equals("the", true)) it.drop(1) else it }.map { it.split('\'', '\u2019', '`')[0] }

    private fun firstTwo(name: String): String? = parts(name).take(2).takeIf { it.size == 2 }?.joinToString(" ")

    /** The service finds names that BEGIN with the words typed and no addresses: the first word, the same behind "The", then the name's own longest word. */
    internal fun terms(name: String): List<String> {
        val first = parts(name).firstOrNull()?.takeIf { it.length >= 2 }
        return listOfNotNull(first, first?.let { "the $it" }, nameWord(name)).map { it.lowercase(Locale.ROOT) }.distinct()
    }

    /** The department of the address's city first ("Wauwatosa" inside Milwaukee County), then the one of the whole county. */
    internal fun sitesFor(fips: String, address: String): List<Site> {
        val a = address.lowercase(Locale.ROOT).replace(".", "")
        return SITES.filter { s -> fips in s.counties && (s.cities.isEmpty() || s.cities.any { c -> Regex(",\\s*" + Regex.escape(c) + "\\s*(?:,|$)").containsMatchIn(a) }) }.take(2)
    }

    /** Anything but a list is a refusal, never an empty search. */
    private fun list(reply: String): JsonArray = try {
        Json.parseToJsonElement(reply) as? JsonArray
    } catch (e: IllegalArgumentException) {
        null
    } ?: throw InspectionFetchException("no list")

    internal fun premises(reply: String): List<Premises> = list(reply).mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val address = o.at("Address").prim().orEmpty() + ", " + listOfNotNull(o.at("City").prim(), o.at("PostalCode").prim()).joinToString(" ")
        Premises(o.at("name").prim() ?: return@mapNotNull null, address, Double.NaN, Double.NaN, o.at("unid").prim() ?: return@mapNotNull null)
    }

    private fun toRecord(site: Site, html: String, page: String): InspectionRecord? {
        val entries = VISIT.scan(html).mapNotNull { m ->
            val (d, mon, y, kind, found) = m.groupValues.drop(1).map { htmlText(it).replace('\u00a0', ' ').trim() }
            val month = MONTHS.indexOf(mon).takeIf { it >= 0 } ?: return@mapNotNull null
            // "1 priority foundation, 1 repeat" is one violation, seen before
            val parts = PART.scan(found).map { it.groupValues[1].toInt() to it.groupValues[2].trim() }.filter { it.second != "repeat" }.toList()
            if (parts.isEmpty() && !found.startsWith("No items", true)) return@mapNotNull null
            val n = parts.sumOf { it.first }
            val text = countText(n, "violation") + (if (parts.isEmpty()) "" else " (" + parts.joinToString(", ") { "${it.first} ${it.second}" } + ")")
            InspectionEntry("%s-%02d-%02d".format(Locale.ROOT, y, month + 1, d.toInt()), (if (USUAL.containsMatchIn(kind)) "" else "$kind: ") + text, null, n)
        }.toList().sortedByDescending { it.date }
        val last = entries.firstOrNull() ?: return null
        val head = countText(last.violations ?: 0, "violation")
        return InspectionRecord(site.authority, null, head, head, null, last.date, entries, page, kind = "COUNT")
    }

    internal companion object {
        const val HOST = "https://www.healthspace.com/Clients/WI/"
        const val FULL = 50
        const val DAY_MS = 24L * 3600 * 1000
        const val SEARCH = "/restQuery.xsp/searchFacilities?maxcount=50&module=Food&viewname=XPagesFacilitiesByType&source=util_searchEstablishments.cc&query="
        val SITES: List<Site> by lazy {
            WisconsinSource::class.java.getResourceAsStream("/app/vela/core/inspect/wi_hs.tsv")?.bufferedReader(Charsets.UTF_8)?.useLines { ls ->
                ls.map { it.split('\t') }.filter { it.size >= 4 }.map { Site(it[0], it[1], it[2].split(' ').toSet(), it[3].split('|').filter { c -> c.isNotEmpty() }) }.toList()
            }.orEmpty()
        }
        private val REFUSED = Regex("""\b(?:403|405|429)\b""")
        private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        private val VISIT = Regex("""inspectionSummaryCF1">(\d{1,2})-([A-Z][a-z]{2})-(\d{4})&nbsp;-&nbsp;([^<]*)</span><br>\s*<span[^>]*inspectionTestCF1">([^<]*)</span>""")
        private val PART = Regex("""(\d+) ([a-z][a-z -]*)""")
        private val USUAL = Regex("""^(?:30 day )?routine""", RegexOption.IGNORE_CASE)
    }
}
