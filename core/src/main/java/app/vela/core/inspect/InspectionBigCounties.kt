package app.vela.core.inspect

import app.vela.core.util.scan
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Large counties of the United States that no older source answered for, each on a portal of its own. Every one is asked for the opened place only. */
internal fun bigCountySources(http: InspectionHttp): List<FoodInspectionSource> = listOf(CountyPortal(HedgerowSource(PIMA, http), "04019"), CountyPortal(HedgerowSource(ALAMEDA, http), "06001"), CountyPortal(HedgerowSource(LUBBOCK, http), "48303"), CountyPortal(HedgerowSource(WICHITA_FALLS, http), "48485"), SanBernardinoSource(http), ElPasoSource(http), MacombSource(http)) + OnlineSites.all.map { OnlineSource(it, http) }

/**
 * Pima County (Tucson), Arizona: a Hedgerow portal like Ottawa's; its server ignores a search word, so the whole list (5,203 premises, 0.4 MB on the wire) is read once in six hours.
 * The county's own four words; its map paints "Satisfactory", the third of them, orange.
 */
private val PIMA = HedgerowDef(
    "us-az-pima", "Pima County Health Department (Arizona)", "https://healthinspect.pima.gov/Portal", "c1df4447-c948-4d39-a649-b8855a33b857", listOf(31.33, -113.34, 32.52, -110.44),
    ratings = mapOf(
        "excellent" to (InspectionStatus.PASS to "Excellent"), "good" to (InspectionStatus.PASS to "Good"), "pass" to (InspectionStatus.PASS to "Pass"),
        "satisfactory" to (InspectionStatus.CONDITIONAL to "Satisfactory"), "needs improvement" to (InspectionStatus.FAIL to "Needs improvement"), "fail" to (InspectionStatus.FAIL to "Fail"),
    ),
)

/**
 * Alameda County (Oakland, Fremont, Hayward), California: the county's own portal, 7,813 premises, 0.5 MB on the wire. Its open data copy (`us-ca-alameda`) stopped on 2026-07-02.
 * The placard's words and colors are the county's.
 */
private val ALAMEDA = HedgerowDef(
    "us-ca-alameda-deh", "Alameda County Department of Environmental Health (California)", "https://ach-portal.hedgerowsoftware.com", "97f40f9b-5711-4e68-9d3b-3771c76ac65e", listOf(37.45, -122.38, 37.91, -121.46),
    ratings = mapOf(
        "pass/green" to (InspectionStatus.PASS to "Green placard"), "conditional pass/yellow" to (InspectionStatus.CONDITIONAL to "Yellow placard"), "closure/red" to (InspectionStatus.CLOSED to "Red placard, closed"),
    ),
)

/** Two Texas cities on the same product; their server does search, so one word of the name is one small reply. The cities' letters: A, B and C. */
private val LETTERS = mapOf(
    "a" to (InspectionStatus.PASS to "Grade A"), "b" to (InspectionStatus.CONDITIONAL to "Grade B"), "c" to (InspectionStatus.FAIL to "Grade C"), "d" to (InspectionStatus.FAIL to "Grade D"), "f" to (InspectionStatus.FAIL to "Grade F"),
)
private val LUBBOCK = HedgerowDef(
    "us-tx-lubbock", "City of Lubbock Environmental Health (Texas)", "https://clhd-portal.hedgerowsoftware.com", "d88b111d-edad-49f8-83a8-8c1d7931f99b", listOf(33.38, -102.09, 33.84, -101.55), search = true, ratings = LETTERS,
)
private val WICHITA_FALLS = HedgerowDef(
    "us-tx-wichitafalls", "Wichita Falls-Wichita County Public Health District (Texas)", "https://wfeh-portal.hedgerowsoftware.com", "d88b111d-edad-49f8-83a8-8c1d7931f99b", listOf(33.83, -98.96, 34.22, -98.42), search = true, ratings = LETTERS,
)

/** A Hedgerow portal of one county. */
private class CountyPortal(private val inner: HedgerowSource, private val fips: String) : FoodInspectionSource by inner {
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = inner.covers(lat, lng, country) && fips in UsCounties.around(lat, lng)
}

/** The words of a street that a register leaves out or shortens: what is left names the street ("1755 LUGONIA" for 1755 West Lugonia Avenue). */
private val PLAIN = setOf(
    "north", "south", "east", "west", "n", "s", "e", "w", "street", "st", "avenue", "ave", "av", "road", "rd", "boulevard", "blvd", "drive", "dr", "lane", "ln", "highway", "hwy", "way", "parkway", "pkwy",
    "court", "ct", "place", "pl", "circle", "suite", "ste", "unit",
)

private fun houseNumber(address: String?): String? = InspectionMatcher.addressKey(address)?.first?.takeWhile { it.isDigit() }?.takeIf { it.isNotEmpty() }

/**
 * San Bernardino County, California. The search of its portal is one keyless JSON call that ranks by likeness and returns fifty rows with name, "1755 LUGONIA", city, newest date and one score
 * per permit of the premises. The letter is the county's own (its search filters by A, B and C: 90 and more, 80 to 89, below), given by the lowest score.
 */
internal class SanBernardinoSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-ca-sanbernardino"
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 33.8, -118.0, 35.9, -114.1) && "06071" in UsCounties.around(lat, lng)

    internal class Row(val premises: Premises, val date: String, val scores: List<Int>)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = http as? InspectionForm ?: return null
        val number = houseNumber(address) ?: return null
        val street = InspectionMatcher.stripUnit(address!!).substringBefore(',').split(' ').drop(1).filter { it.lowercase().trim('.') !in PLAIN }.maxByOrNull { it.length }
        val terms = listOfNotNull(nameWord(name) ?: return null, number, street).joinToString(" ")
        val reply = post.postLarge(SITE + "FacilityList.aspx/getFacilityList", ask(terms), "application/json", 1_000_000L) ?: return null
        val html = (Json.parseToJsonElement(reply) as? JsonObject)?.at("d").prim() ?: throw InspectionFetchException("no list")
        val found = rows(html)
        val r = matchAlone(name, address, lat, lng, found.map { it.premises })?.let { found[it.key.toInt()] } ?: sameNameAndNumber(name, number, address, found) ?: return null
        val low = r.scores.minOrNull() ?: return null
        val (letter, status) = when {
            low >= 90 -> "A" to InspectionStatus.PASS
            low >= 80 -> "B" to InspectionStatus.CONDITIONAL
            else -> "C" to InspectionStatus.FAIL
        }
        val head = "Grade $letter, " + (if (r.scores.size == 1) "score $low" else "scores " + r.scores.joinToString(", ")) + " of 100"
        return InspectionRecord("San Bernardino County Public Health (California)", status, letter, head, letter, r.date, listOf(InspectionEntry(r.date, head, status, null)), SITE + "FacilityList/food")
    }

    /** The register writes "BASELINE" for Base Line Road and "7TH" for Seventh Street: the very same name at the same house number in the same city is the place, when it stands there once. */
    private fun sameNameAndNumber(name: String, number: String, address: String, rows: List<Row>): Row? {
        val words = InspectionMatcher.nameTokens(name).toSet()
        val a = address.lowercase(Locale.ROOT)
        return rows.filter { r ->
            houseNumber(r.premises.address) == number && ", " + r.premises.address.orEmpty().substringAfterLast(", ").lowercase(Locale.ROOT) in a && InspectionMatcher.nameTokens(r.premises.name).toSet() == words
        }.singleOrNull()
    }

    internal fun ask(terms: String): String = buildJsonObject {
        put("mdl", buildJsonObject { put("latitude", 0); put("longitude", 0); put("Score", ""); put("Permit", "16"); put("Sort", "sortOrder"); put("Page", 1) })
        put("searchFor", terms)
    }.toString()

    internal fun rows(html: String): List<Row> = html.split("ViewFacInfo(").drop(1).mapNotNull { part ->
        val f = CELL.scan(part).associate { it.groupValues[1] to htmlText(it.groupValues[2]).trim() }
        val d = DAY.find(f["Inspection"].orEmpty())?.groupValues ?: return@mapNotNull null
        val name = f["Facility"]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        Triple(name, f["Address"].orEmpty() + ", " + f["City"].orEmpty(), "%s-%02d-%02d".format(Locale.ROOT, d[3], d[1].toInt(), d[2].toInt()) to SCORE.scan(part).map { it.groupValues[1].toInt() }.toList())
    }.mapIndexed { i, (n, a, v) -> Row(Premises(n, a, Double.NaN, Double.NaN, i.toString()), v.first, v.second) }

    private companion object {
        const val SITE = "https://ehscsp.dph.sbcounty.gov/"
        val CELL = Regex("""(Facility|Address|City|Inspection): &nbsp;</span>([^<]*)<""")
        val SCORE = Regex("""href='/Permits/[^']*'>(\d{1,3})</a>""")
        val DAY = Regex("""(\d{1,2})/(\d{1,2})/(\d{4})""")
    }
}

/** City of El Paso, Texas, for the whole county: one form POST by name word and house number returns every inspection of three years with its score; the city writes that 70 or above is passing. */
internal class ElPasoSource(private val http: InspectionHttp, private val today: () -> LocalDate = { LocalDate.now() }) : FoodInspectionSource {
    override val id = "us-tx-elpaso"
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 31.1, -106.7, 32.1, -105.9) && "48141" in UsCounties.around(lat, lng)

    internal class Row(val premises: Premises, val date: String, val kind: String, val score: Int)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = http as? InspectionForm ?: return null
        val number = houseNumber(address) ?: return null
        val word = nameWord(name) ?: return null
        val f = DateTimeFormatter.ISO_LOCAL_DATE
        val form = linkedMapOf(
            "businessName" to word, "address" to number, "city" to "", "zipCode" to "", "fromDate" to today().minusYears(3).format(f), "toDate" to today().format(f), "minScore" to "0", "maxScore" to "100", "search" to "",
        )
        val html = post.postLarge(SITE + "index.php", WebForm.encode(form), WebForm.TYPE, 2_000_000L) ?: return null
        if ("businessName" !in html) throw InspectionFetchException("not the search page")
        val all = rows(html)
        val p = matchAlone(name, address, lat, lng, all.map { it.premises }.distinctBy { it.key }) ?: return null
        val visits = all.filter { it.premises.key == p.key }.sortedByDescending { it.date }
        fun text(r: Row) = "Inspection score ${r.score} of 100"
        fun status(r: Row) = if (r.score >= 70) InspectionStatus.PASS else InspectionStatus.FAIL
        val last = visits.first()
        val entries = visits.map { InspectionEntry(it.date, (if (it.kind.startsWith("Routine", true)) "" else it.kind + ": ") + text(it), status(it), null) }
        return InspectionRecord("City of El Paso Department of Public Health (Texas)", status(last), text(last), text(last), last.score.toString(), last.date, entries, SITE)
    }

    internal fun rows(html: String): List<Row> = html.split("<tr>").drop(1).mapNotNull { part ->
        val c = CELL.scan(part.replace(NOTE, "")).map { htmlText(it.groupValues[1]).trim() }.toList()
        val d = c.getOrNull(1)?.let { DAY.matchEntire(it)?.groupValues } ?: return@mapNotNull null
        val score = c.getOrNull(7)?.toIntOrNull() ?: return@mapNotNull null
        Row(Premises(c[2], c[3], Double.NaN, Double.NaN, c[0]), "${d[3]}-${d[1]}-${d[2]}", c[6].dropWhile { it.isDigit() || it == ' ' }, score)
    }

    private companion object {
        const val SITE = "https://foodscores.elpasotexas.gov/"
        val CELL = Regex("""<td>([^<]*)</td>""")
        val NOTE = Regex("""<!--[^>]*-->""")
        val DAY = Regex("""(\d{2})/(\d{2})/(\d{4})""")
    }
}

/** An agency on "Inspections Online" (inspectionsonline.us), one database each: the path, the counties, and the city when it serves only that. */
internal class OnlineDef(val id: String, val authority: String, val db: String, val area: String, val city: String? = null)

internal object OnlineSites {
    val all = listOf(
        OnlineDef("us-mo-kansascity", "Kansas City Health Department (Missouri)", "mo/usakansascity", "29095 29047 29165 29037", "Kansas City"),
        OnlineDef("us-mo-clay", "Clay County Public Health Center (Missouri)", "mo/clayliberty", "29047"),
        OnlineDef("us-ut-webermorgan", "Weber-Morgan Health Department (Utah)", "ut/weberogden", "49057 49029"),
        OnlineDef("us-id-eastern", "Eastern Idaho Public Health", "id/bonnevilleidahofalls", "16019 16033 16037 16043 16051 16059 16065 16081"),
        OnlineDef("us-id-southeastern", "Southeastern Idaho Public Health", "id/bannockpocatello", "16005 16007 16011 16023 16029 16041 16071 16077"),
        OnlineDef("us-ne-central", "Central District Health Department (Nebraska)", "ne/hallgrandisland", "31079 31081 31121"),
        OnlineDef("us-mt-gallatin", "Gallatin City-County Health Department (Montana)", "mt/gallatinbozeman", "30031"),
        OnlineDef("us-mt-missoula", "Missoula Public Health (Montana)", "mt/missoulamissoula", "30063"),
    )
}

/**
 * "Inspections Online": Kansas City and other agencies on the same product. The search page asks a view of the database by a word of the name (a star stands for any ending); the
 * establishment's page lists every inspection with the number of critical violations ("RFI": risk factor or intervention). Two requests.
 */
internal class OnlineSource(private val def: OnlineDef, private val http: InspectionHttp) : FoodInspectionSource {
    override val id = def.id
    override val openedOnly get() = true
    private val area = UsArea(def.area)
    private val base = "https://www.inspectionsonline.us/" + def.db + "/inspect.nsf/"
    override fun covers(lat: Double, lng: Double, country: String?) = area.has(lat, lng)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        if (address == null || (def.city != null && !address.contains(def.city, true))) return null
        val word = enc(nameWord(name) ?: return null)
        val list = http.get(base + "SearchEstabMS?SearchView&Query=(%5Bfld_EstabName%5D+CONTAINS+$word*+OR+%5Bfld_FaciName%5D+CONTAINS+$word*)&SearchOrder=4&SearchWV=TRUE&SearchFuzzy=FALSE") ?: return null
        val p = matchAlone(name, address, lat, lng, premises(list)) ?: return null
        val page = base + "vw_InspectionsPubSumm-MS?OpenView&RestrictToCategory=" + p.key
        val entries = visits(http.get(page) ?: return null)
        val last = entries.firstOrNull() ?: return null
        val head = last.result.substringAfter(": ")
        return InspectionRecord(def.authority, null, head, head, null, last.date, entries, page, kind = "COUNT")
    }

    internal fun premises(html: String): List<Premises> = ROW.scan(html).map { m -> Premises(htmlText(m.groupValues[2]).trim(), htmlText(m.groupValues[3]).trim(), Double.NaN, Double.NaN, m.groupValues[1]) }.toList()

    internal fun visits(html: String): List<InspectionEntry> = VISIT.scan(html).map { m ->
        val g = m.groupValues
        val noun = if (g[6].equals("RFI", true)) "risk factor violation" else "critical violation"
        InspectionEntry("${g[4]}-${g[2]}-${g[3]}", (if (g[1].startsWith("Routine", true)) "" else g[1] + ": ") + countText(g[5].toInt(), noun), null, g[5].toInt())
    }.toList().sortedByDescending { it.date }

    private companion object {
        val ROW = Regex("""RestrictToCategory=([0-9A-F]+)' TARGET=_self>([^<]*)</A></TD>.*?RestrictToCategory=[0-9A-F]+>([^<]*)</A>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val VISIT = Regex("""TARGET=_self>([^<]*)</A></TD><TD[^>]*><A[^>]*>(\d\d)/(\d\d)/(\d{4})</A></TD><TD[^>]*><A[^>]*>(\d+) (critical|RFI)</A>""", RegexOption.IGNORE_CASE)
    }
}

/**
 * Macomb County, Michigan: a page per ZIP code lists every restaurant with its house number and street, a page per restaurant gives the date of its latest routine inspection and that
 * visit's priority and priority foundation violations (the county publishes no others). Two requests. A restaurant without an inspection has an empty table and, through the server's
 * session, may carry the date of the page read before it: such a page says nothing.
 */
internal class MacombSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-mi-macomb"
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 42.4, -83.2, 42.95, -82.6) && "26099" in UsCounties.around(lat, lng)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val zip = address?.let { ZIP.findAll(it).lastOrNull()?.value } ?: return null
        val p = matchAlone(name, address, lat, lng, premises(http.get(SITE + "FacilitySelection.aspx?ZipCode=" + zip) ?: return null)) ?: return null
        val page = SITE + "InspectionReport.aspx?FacilityID=" + p.key
        val html = http.get(page) ?: return null
        val d = DAY.find(html)?.groupValues ?: return null
        val found = LINE.scan(html).map { m -> (m.groupValues[1] + " " + htmlText(m.groupValues[2]).trim()).take(140) }.toList()
        if (found.isEmpty() && "Reference Number" in html) return null
        val head = countText(found.size, "priority violation")
        val more = if (found.isEmpty()) "" else ": " + found.take(3).joinToString("; ") + (if (found.size > 3) "; and ${found.size - 3} more" else "")
        val date = "${d[3]}-${d[1]}-${d[2]}"
        return InspectionRecord("Macomb County Health Department (Michigan)", null, head, head, null, date, listOf(InspectionEntry(date, head + more, null, found.size)), page, kind = "COUNT")
    }

    internal fun premises(html: String): List<Premises> = ROW.scan(html).map { m -> Premises(htmlText(m.groupValues[2]).trim(), htmlText(m.groupValues[3]).trim(), Double.NaN, Double.NaN, m.groupValues[1]) }.toList()

    private companion object {
        const val SITE = "https://apps.macombgov.org/inspectionresult/"
        val ZIP = Regex("""\b48\d{3}\b""")
        val ROW = Regex("""FacilityID=([0-9a-fA-F-]{36})"><font[^>]*>(.*?) \(([^()]*)\)</font>""")
        val DAY = Regex("""Inspection Date: *(\d{2})/(\d{2})/(\d{4})""")
        val LINE = Regex("""NarrativeID=[^>]*>([^<]*)</a></font>\s*</td>\s*<td[^>]*>\s*<font[^>]*>([^<]*)</font>""")
    }
}
