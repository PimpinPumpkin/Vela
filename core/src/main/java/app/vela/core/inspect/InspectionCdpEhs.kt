package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/*
 * The CDP EHS public portals (public.cdpehs.com, an ASP.NET WebForms product): North Carolina's county food inspections and Salt Lake County, Utah.
 * Both are plain HTML postbacks. The ASP.NET form state ("__VIEWSTATE" and the other hidden fields, the text boxes and the chosen drop-down values) is read out of a page
 * by [aspFormFields] and sent back with the button that was "clicked" (__EVENTTARGET). No site needs the state for its first search (a bare postback with the filter
 * boxes answers, measured 2026-12-06), so the first request carries none; when the reply is not the page, or when a second postback follows (Salt Lake's history button),
 * the state of the page just received is sent. Owner, phone and inspector fields are present on these replies; nothing here keeps them.
 */

/** The fields a browser would send back from [html]: hidden inputs, text inputs and the selected value of every drop-down, in page order. Buttons, images and unchecked boxes are left out. */
internal fun aspFormFields(html: String): LinkedHashMap<String, String> {
    val out = LinkedHashMap<String, String>()
    for (m in INPUT.findAll(html)) {
        val tag = m.value
        val type = TYPE.find(tag)?.groupValues?.get(1)?.lowercase() ?: "text"
        if (type != "hidden" && type != "text") continue
        val name = NAME.find(tag)?.groupValues?.get(1) ?: continue
        out[name] = unquote(VALUE.find(tag)?.groupValues?.get(1) ?: "")
    }
    for (m in SELECT.findAll(html)) {
        val body = m.groupValues[2]
        val chosen = SELECTED.find(body)?.groupValues?.get(1) ?: FIRST_OPTION.find(body)?.groupValues?.get(1) ?: continue
        out[m.groupValues[1]] = unquote(chosen)
    }
    return out
}

private val INPUT = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
private val TYPE = Regex("""\btype="([^"]*)"""", RegexOption.IGNORE_CASE)
private val NAME = Regex("""\bname="([^"]*)"""", RegexOption.IGNORE_CASE)
private val VALUE = Regex("""\bvalue="([^"]*)"""", RegexOption.IGNORE_CASE)
private val SELECT = Regex("""<select\b[^>]*\bname="([^"]*)"[^>]*>(.*?)</select>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val SELECTED = Regex("""<option[^>]*selected="selected"[^>]*\bvalue="([^"]*)"""", RegexOption.IGNORE_CASE)
private val FIRST_OPTION = Regex("""<option[^>]*\bvalue="([^"]*)"""", RegexOption.IGNORE_CASE)

private fun unquote(s: String) = s.replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

private fun formBody(f: Map<String, String>) = f.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }

private const val FORM = "application/x-www-form-urlencoded"

private val SLASH_DATE = Regex("""(\d{1,2})/(\d{1,2})/(\d{4})""")

private fun cdpDay(s: String): String? = SLASH_DATE.find(s)?.let { "%s-%02d-%02d".format(java.util.Locale.ROOT, it.groupValues[3], it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

private fun cdpWord(name: String): String? =
    InspectionMatcher.queryWords(name).map { w -> w.filter { it.isLetterOrDigit() } }.filter { it.length >= 3 }.maxByOrNull { it.length }

/** One county of North Carolina on the portal: [n] is its place in the alphabetical list of the 100 counties (the page takes it as ESTTST_CTY), [box] south, west, north, east. */
internal class NcCounty(val n: Int, val name: String, val box: List<Double>) {
    fun has(lat: Double, lng: Double) = bbox(lat, lng, box[0], box[1], box[2], box[3])
}

/**
 * North Carolina county environmental health food inspections on public.cdpehs.com/NCENVPBL. The portal lists one row per inspection (name, address, state id, type,
 * final score, grade A, B or C); a place is found by a postback that filters the address (house number and street name, "516 N GRAHAM") and the longest word of the name,
 * then by the address alone when that finds no match (an owner's or hotel's name on the permit). The newest ten inspections answer, so the rows of one permit are the visits
 * of the last years. A grade is the state's own: A, B and C map to green, amber and red; a type with no grade shows only its score. Wake County has its own source.
 * One request when the name and address agree, two when the permit is under another name, and one more county only on the few borders where two boxes overlap.
 * Counties on the portal with fresh data (each read on 2026-12-06): the 22 listed below.
 */
internal class CdpNcSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-nc-cdpehs"
    override fun covers(lat: Double, lng: Double, country: String?) = COUNTIES.any { it.has(lat, lng) }

    internal class Row(val id: String, val name: String, val street: String, val city: String, val date: String, val type: String, val score: String, val grade: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val filter = addressFilter(address) ?: return null
        val word = cdpWord(name)
        for (county in COUNTIES.filter { it.has(lat, lng) }.take(2)) {
            for (name2 in if (word != null) listOf(word, null) else listOf(null)) {
                val rows = rows(search(county, filter, name2))
                val premises = rows.groupBy { it.id }.map { (key, rs) ->
                    val top = rs.maxByOrNull { it.date }!!
                    Premises(top.name, top.street + ", " + top.city, Double.NaN, Double.NaN, key)
                }
                val p = InspectionMatcher.match(name, address, LatLng(lat, lng), premises) ?: continue
                return record(county, rows.filter { it.id == p.key })
            }
        }
        return null
    }

    /** House number and street name as the portal's "contains" filter wants them: "101 S Tryon St #130" is "101 S TRYON"; null when the address has no house number. */
    internal fun addressFilter(address: String?): String? {
        val a = address?.takeIf { it.isNotBlank() } ?: return null
        var street = InspectionMatcher.stripUnit(a).substringBefore(',').trim()
        if (street.firstOrNull()?.isDigit() != true) street = a.split(',').map { it.trim() }.firstOrNull { it.firstOrNull()?.isDigit() == true } ?: return null
        street = UNIT_TAIL.replace(street, "")
        val words = street.split(Regex("\\s+")).filter { it.isNotEmpty() }.toMutableList()
        // the "B" of "231 N Graham St B" is a door of the house: the portal's street ends before it
        if (words.size >= 4 && words.last().length == 1 && words[words.lastIndex - 1].trimEnd('.').lowercase() in STREET_TYPES) words.removeAt(words.lastIndex)
        if (words.size >= 3 && words.last().trimEnd('.').lowercase() in STREET_TYPES) words.removeAt(words.lastIndex)
        // the portal writes "231 N GRAHAM ST": "231 NORTH GRAHAM" finds nothing (live 2026-12-25)
        if (words.size >= 3) words[1] = DIRECTIONS[words[1].trimEnd('.').lowercase()] ?: words[1]
        return if (words.size >= 2) words.joinToString(" ").uppercase() else null
    }

    private suspend fun search(county: NcCounty, address: String, name: String?): String {
        val form = http as? InspectionForm ?: throw InspectionFetchException("no form")
        val url = pageUrl(county)
        val own = LinkedHashMap<String, String>()
        own[ADDRESS_BOX] = address
        if (name != null) own[NAME_BOX] = name
        own["__EVENTTARGET"] = FILTER_BUTTON
        own["__EVENTARGUMENT"] = ""
        val first = form.post(url, formBody(own), FORM) ?: throw InspectionFetchException("no reply")
        if (isPage(first)) return first
        // not the portal's page (a session or error page): take the form state of a fresh page and send the filter again with it
        val page = http.get(url) ?: throw InspectionFetchException("no page")
        val state = aspFormFields(page)
        state.putAll(own)
        val second = form.post(url, formBody(state), FORM) ?: throw InspectionFetchException("no reply")
        return second.takeIf { isPage(it) } ?: throw InspectionFetchException("no table")
    }

    internal fun isPage(html: String) = "aspnetForm" in html && "ShowESTABLISHMENTTablePage" in html

    internal fun pageUrl(county: NcCounty) = "$ROOT?ESTTST_CTY=${county.n}"

    internal fun rows(html: String): List<Row> = ROW.findAll(html).mapNotNull { m ->
        val c = CELL.findAll(m.value).map { it.groupValues[1] }.toList()
        if (c.size < 8) return@mapNotNull null
        val lines = c[3].split(Regex("<br\\s*/?>")).map { htmlText(it) }.filter { it.isNotEmpty() }
        Row(htmlText(c[4]), htmlText(c[2]), lines.firstOrNull() ?: return@mapNotNull null, lines.drop(1).joinToString(" ").replace(" ,", ","), cdpDay(htmlText(c[1])) ?: return@mapNotNull null,
            htmlText(c[5]), htmlText(c[6]), htmlText(c[7]).uppercase()).takeIf { it.id.isNotEmpty() }
    }.toList()

    internal fun status(r: Row): InspectionStatus? = when (r.grade) {
        "A" -> InspectionStatus.PASS
        "B" -> InspectionStatus.CONDITIONAL
        "C" -> InspectionStatus.FAIL
        else -> null
    }

    internal fun scoreText(s: String): String? = s.toDoubleOrNull()?.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }

    internal fun text(r: Row): String {
        val score = scoreText(r.score)
        return when {
            status(r) != null -> "Grade ${r.grade}" + (score?.let { ", score $it" } ?: "")
            score != null -> "Inspection score $score of 100"
            else -> "Inspected"
        }
    }

    internal fun record(county: NcCounty, rows: List<Row>): InspectionRecord? {
        val e = rows.sortedByDescending { it.date }
        val top = e.firstOrNull() ?: return null
        val st = status(top)
        val headline = text(top)
        return InspectionRecord(
            AUTHORITY, st, headline, headline, if (st != null) top.grade else null, top.date,
            e.map { InspectionEntry(it.date, text(it), status(it), null) }, pageUrl(county), null, if (st != null) "RESULT" else "COUNT",
        )
    }

    companion object {
        const val ROOT = "https://public.cdpehs.com/NCENVPBL/ESTABLISHMENT/ShowESTABLISHMENTTablePage.aspx"
        const val AUTHORITY = "North Carolina county environmental health (food establishment inspections)"
        private const val ADDRESS_BOX = "ctl00\$PageContent\$SearchText"
        private const val NAME_BOX = "ctl00\$PageContent\$PREMISE_NAMEFilter"
        private const val FILTER_BUTTON = "ctl00\$PageContent\$FilterButton\$_Button"
        private val ROW = Regex("""<tr><td id="[^"]*ViolDtlRow".*?</tr>""", RegexOption.DOT_MATCHES_ALL)
        private val CELL = Regex("""<td[^>]*>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
        private val UNIT_TAIL = Regex("""\s+(?:#|ste\b|suite\b|unit\b|apt\b|bldg\b|building\b|fl\b|floor\b).*$""", RegexOption.IGNORE_CASE)
        private val DIRECTIONS = mapOf("north" to "N", "south" to "S", "east" to "E", "west" to "W")
        private val STREET_TYPES = setOf("st", "street", "ave", "avenue", "rd", "road", "blvd", "boulevard", "dr", "drive", "ln", "lane", "ct", "court", "pl", "place", "cir", "circle", "pkwy", "parkway", "hwy", "highway", "way", "trl", "trail")

        /** The 22 counties read on the portal with inspections dated within the week (south, west, north, east boxes from OpenStreetMap extents, rounded outward). */
        val COUNTIES = listOf(
            NcCounty(1, "Alamance", listOf(35.85, -79.60, 36.25, -79.10)),
            NcCounty(10, "Brunswick", listOf(33.85, -78.70, 34.50, -77.90)),
            NcCounty(13, "Cabarrus", listOf(35.20, -80.80, 35.50, -80.40)),
            NcCounty(18, "Catawba", listOf(35.52, -81.45, 35.85, -80.88)),
            NcCounty(23, "Cleveland", listOf(35.15, -81.75, 35.50, -81.30)),
            NcCounty(25, "Craven", listOf(34.75, -77.50, 35.30, -76.75)),
            NcCounty(26, "Cumberland", listOf(34.85, -79.20, 35.35, -78.60)),
            NcCounty(29, "Davidson", listOf(35.58, -80.50, 36.02, -80.05)),
            NcCounty(32, "Durham", listOf(35.87, -79.02, 36.24, -78.70)),
            NcCounty(34, "Forsyth", listOf(36.00, -80.45, 36.31, -80.03)),
            NcCounty(36, "Gaston", listOf(35.14, -81.54, 35.46, -80.98)),
            NcCounty(41, "Guilford", listOf(35.90, -80.05, 36.25, -79.53)),
            NcCounty(45, "Henderson", listOf(35.20, -82.70, 35.50, -82.20)),
            NcCounty(49, "Iredell", listOf(35.50, -81.10, 35.95, -80.65)),
            NcCounty(51, "Johnston", listOf(35.30, -78.65, 35.72, -78.10)), // stops short of Raleigh, which Wake's own source covers
            NcCounty(60, "Mecklenburg", listOf(35.00, -81.07, 35.52, -80.52)),
            NcCounty(65, "New Hanover", listOf(34.00, -78.00, 34.45, -77.70)),
            NcCounty(67, "Onslow", listOf(34.40, -77.75, 35.00, -77.10)),
            NcCounty(68, "Orange", listOf(35.78, -79.35, 36.27, -78.90)),
            NcCounty(74, "Pitt", listOf(35.38, -77.62, 35.78, -77.05)),
            NcCounty(79, "Rockingham", listOf(36.20, -80.20, 36.55, -79.50)),
            NcCounty(80, "Rowan", listOf(35.45, -80.90, 35.82, -80.25)),
        )
    }
}

/**
 * Salt Lake County Health Department on public.cdpehs.com/UTEnvPbl ("Inspection Reports"). The site keeps its session in the URL ("/UTEnvPbl/(S(id))/..."), so a request
 * without one is sent on to a new session: an ASP.NET async postback to the bare page answers with the new session path (one short reply, no page), which is kept
 * [SESSION_MS] and used for every later search. A search by the longest word of the name (food service permits only) lists name, street and city with one "Inspections" button
 * per row; the button of the matched row, sent back with the search reply's form state, answers with the permit's history: date, type, demerit points (higher is worse), critical
 * and non-critical violation counts. The county publishes no grade, so the row is the authority's own counts, neutral. Three requests for a first place, two after that.
 * A reply that does not echo the searched word (the session lapsed and the site sent a fresh page) is asked again once with a new session.
 */
internal class CdpSlcoSource(private val http: InspectionHttp, private val clock: () -> Long = System::currentTimeMillis) : FoodInspectionSource {
    override val id = "us-ut-slco"

    /** Salt Lake County (OpenStreetMap extent, with the Great Salt Lake shore): Park City and Utah County are outside. */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 40.40, -112.20, 40.93, -111.55)

    private val lock = Mutex()
    private var session: Pair<String, Long>? = null

    internal class Row(val index: Int, val name: String, val street: String, val city: String)

    internal class Visit(val date: String, val type: String, val points: Int, val critical: Int, val other: Int)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val word = cdpWord(name) ?: return null
        val form = http as? InspectionForm ?: throw InspectionFetchException("no form")
        var reply = ""
        var base = ""
        for (attempt in 0..1) {
            base = sessionPage(attempt > 0)
            reply = form.post(base, formBody(searchFields(word)), FORM) ?: ""
            if (echoes(reply, word)) break
            lock.withLock { session = null }
            if (attempt == 1) throw InspectionFetchException("session lost")
        }
        val rows = rows(reply)
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), rows.map { Premises(it.name, it.street + ", " + it.city + ", UT", Double.NaN, Double.NaN, it.index.toString()) }) ?: return null
        val row = rows.first { it.index.toString() == p.key }
        val state = aspFormFields(reply)
        state["__EVENTTARGET"] = "ctl00\$PageContent\$VW_EST_PUBLICTableControlRepeater\$ctl%02d\$InspButton\$_Button".format(java.util.Locale.ROOT, row.index)
        state["__EVENTARGUMENT"] = ""
        val history = form.post(base, formBody(state), FORM) ?: return null
        // the page names the permit it opened: a different one means the rows moved between the two requests
        val opened = NAME_CELL.find(history)?.groupValues?.get(1)?.let { htmlText(it) }
        if (opened == null || !opened.equals(row.name, ignoreCase = true)) return null
        return record(visits(history))
    }

    internal fun searchFields(word: String): LinkedHashMap<String, String> = linkedMapOf(
        "ctl00\$PageContent\$VW_EST_PUBLICSearch" to word,
        "ctl00\$PageContent\$CODE_DESCRIPTIONFilter" to "Food Service",
        "__EVENTTARGET" to "ctl00\$PageContent\$VW_EST_PUBLICSearchButton\$_Button",
        "__EVENTARGUMENT" to "",
    )

    /** The search box of a postback reply holds the searched word; the bare page a lapsed session is sent to holds nothing. */
    internal fun echoes(reply: String, word: String) = reply.contains("value=\"$word\"", ignoreCase = true)

    /** The session page URL: kept [SESSION_MS], made by one async postback to the bare page, whose reply is "...pageRedirect||%2fUTEnvPbl%2f(S(id))%2f...". */
    private suspend fun sessionPage(force: Boolean): String = lock.withLock {
        session?.let { if (!force && clock() - it.second < SESSION_MS) return@withLock it.first }
        val form = http as? InspectionForm ?: throw InspectionFetchException("no form")
        val reply = form.post(ROOT + PAGE, "__ASYNCPOST=true", FORM) ?: throw InspectionFetchException("no session")
        val id = sessionId(reply) ?: throw InspectionFetchException("no session")
        (ROOT + "(S($id))/" + PAGE).also { session = it to clock() }
    }

    internal fun sessionId(reply: String): String? = SESSION.find(reply)?.groupValues?.get(1)

    internal fun rows(html: String): List<Row> = ROW.findAll(html).mapNotNull { m ->
        Row(m.groupValues[1].toInt(), htmlText(m.groupValues[2]), htmlText(m.groupValues[3]), htmlText(m.groupValues[4]))
    }.toList()

    /** The inspections of a history page, newest first. A blank count is none. */
    internal fun visits(html: String): List<Visit> = VISIT.findAll(html).mapNotNull { m ->
        val g = m.groupValues
        Visit(cdpDay(g[1]) ?: return@mapNotNull null, htmlText(g[2]).replace(Regex("^\\d+\\s*-\\s*"), ""), htmlText(g[3]).toIntOrNull() ?: return@mapNotNull null, htmlText(g[4]).toIntOrNull() ?: 0, htmlText(g[5]).toIntOrNull() ?: 0)
    }.sortedByDescending { it.date }.toList()

    internal fun text(v: Visit) = "${v.type.ifEmpty { "Inspection" }}: ${points(v.points)}, ${count(v.critical, "critical violation")}, ${count(v.other, "non-critical violation")}"

    private fun points(n: Int) = if (n == 1) "1 demerit point" else "$n demerit points"

    private fun count(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"

    internal fun record(visits: List<Visit>): InspectionRecord? {
        val top = visits.firstOrNull() ?: return null
        val headline = points(top.points) + ", " + count(top.critical, "critical violation")
        return InspectionRecord(AUTHORITY, null, headline, headline, null, top.date, visits.map { InspectionEntry(it.date, text(it), null, it.critical + it.other) }, ROOT + PAGE, null, "COUNT")
    }

    companion object {
        const val ROOT = "https://public.cdpehs.com/UTEnvPbl/"
        const val PAGE = "VW_EST_PUBLIC/ShowVW_EST_PUBLICTablePage.aspx"
        const val AUTHORITY = "Salt Lake County Health Department"
        const val SESSION_MS = 15L * 60 * 1000
        private val SESSION = Regex("""\(S\(([a-z0-9]+)\)\)""")
        private val ROW = Regex(
            """TableControlRepeater\${'$'}ctl(\d+)\${'$'}InspButton.*?<td class="ttc"[^>]*>(.*?)</td><td class="ttc"[^>]*>(.*?)</td><td class="ttc"[^>]*>(.*?)</td>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val NAME_CELL = Regex("""<td class="fls">Name</td><td class="dfv">(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
        private val VISIT = Regex(
            """<td class="ttc">(\d{1,2}/\d{1,2}/\d{4})\s*</td><td class="ttc">(.*?)</td><td[^>]*colscore[^>]*>(.*?)</td>\s*<td[^>]*colcritical[^>]*>(.*?)</td>\s*<td[^>]*colnoncritical[^>]*>(.*?)</td>""",
            RegexOption.DOT_MATCHES_ALL,
        )
    }
}

/** The sources of this file for the catalog. */
internal fun cdpEhsSources(http: InspectionHttp): List<FoodInspectionSource> = listOf(CdpNcSource(http), CdpSlcoSource(http))
