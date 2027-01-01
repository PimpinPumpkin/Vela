package app.vela.core.inspect

import app.vela.core.util.scan
import java.util.Locale

/*
 * Whole states whose inspection search is an ASP.NET form: Pennsylvania, Arkansas and Iowa (one product, "PublicInspectionSearch"), Oklahoma, Alabama. A form page is read
 * once for its hidden fields and kept ten minutes; a search is one POST of the form with a word of the name and the house number (or the city). None gives coordinates: a place
 * matches by name plus street address. Telephone numbers stand on some of the pages; nothing here has a field for them.
 */
internal object WebForm {
    private val INPUT = Regex("""<input\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val SELECT = Regex("""<select\b[^>]*\bname="([^"]+)"[^>]*>(.*?)</select>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val VALUE = Regex("""\bvalue="([^"]*)"""")
    private val BUTTON = Regex("""\btype=["'](?:submit|checkbox|image|button|radio)["']""", RegexOption.IGNORE_CASE)
    private val CHOSEN = Regex("""selected="selected"[^>]*\bvalue="([^"]*)"""")

    /** What a browser would send back with nothing typed: every field with its value, without buttons and boxes that are not ticked. */
    fun fields(html: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        for (m in INPUT.scan(html)) {
            if (BUTTON.containsMatchIn(m.value)) continue
            out[htmlAttr(m.value, "name") ?: continue] = htmlAttr(m.value, "value")?.let(::htmlText).orEmpty()
        }
        for (m in SELECT.scan(html)) out[m.groupValues[1]] = htmlText((CHOSEN.find(m.groupValues[2]) ?: VALUE.find(m.groupValues[2]))?.groupValues?.get(1).orEmpty())
        return out
    }

    fun encode(fields: Map<String, String>): String = fields.entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }

    const val TYPE = "application/x-www-form-urlencoded"
}

/** The hidden fields of one form page, kept for ten minutes. */
internal class FormPage(private val mark: String = "__VIEWSTATE", private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile
    private var held: Triple<Long, String, Map<String, String>>? = null

    /** The address to post to and the fields; [load] gives the address and the page. */
    suspend fun get(load: suspend () -> Pair<String, String>?): Pair<String, Map<String, String>>? {
        held?.takeIf { clock() - it.first < 10 * 60_000L }?.let { return it.second to it.third }
        val (url, html) = load() ?: return null
        val f = WebForm.fields(html).takeIf { mark in it } ?: throw InspectionFetchException("no form")
        held = Triple(clock(), url, f)
        return url to f
    }

    fun drop() { held = null }
}

private fun slashDate(m: String, d: String, y: String) = "%s-%02d-%02d".format(Locale.ROOT, y, m.toInt(), d.toInt())

/** One authority on the "PublicInspectionSearch" product. */
internal class SearchFormDef(val id: String, val authority: String, val page: String, val area: String, /** "violation" or "observation", the authority's own word. */ val noun: String, /** The grid shows the state's 0 to 100 score instead of a count; a row without one is lodging. */ val score: Boolean = false)

internal object SearchForms {
    val all = listOf(
        SearchFormDef("us-pa-pda", "Pennsylvania Department of Agriculture, Bureau of Food Safety", "https://www.pafoodsafety.pa.gov/Web/Inspection/PublicInspectionSearch.aspx", "42*", "violation"),
        SearchFormDef("us-ar-adh", "Arkansas Department of Health", "https://foodserviceprod.adh.arkansas.gov/Web/inspection/publicinspectionsearch.aspx", "05*", "observation"),
        // Iowa moved to a new system on 2026-10-19: this site keeps the inspections until 2026-10-14, each shown with its date
        SearchFormDef("us-ia-dial", "Iowa Department of Inspections, Appeals, and Licensing", "https://iowa.safefoodinspection.com/Inspection/PublicInspectionSearch.aspx", "19*", "violation"),
        SearchFormDef("us-vt-doh", "Vermont Department of Health", "https://vtdoh.safefoodinspection.com/Inspection/PublicInspectionSearch.aspx", "50*", "violation", score = true),
        // the state inspects where no county department does: Laramie, Natrona, Sublette, Sweetwater and Teton counties have their own
        SearchFormDef(
            "us-wy-wda", "Wyoming Department of Agriculture, Consumer Health Services", "https://wda.safefoodinspection.com/Inspection/PublicInspectionSearch.aspx",
            "56001 56003 56005 56007 56009 56011 56013 56015 56017 56019 56023 56027 56029 56031 56033 56041 56043 56045", "violation",
        ),
        // Anchorage inspects itself (`us-ak-anchorage`)
        SearchFormDef(
            "us-ak-adec", "Alaska Department of Environmental Conservation", "https://adec.safefoodinspection.com/Inspection/PublicInspectionSearch.aspx",
            "02013 02016 02050 02060 02068 02070 02090 02100 02105 02110 02122 02130 02150 " +
                "02164 02170 02180 02185 02188 02195 02198 02220 02230 02240 02261 02270 02275 02282 02290",
            "violation",
        ),
        // Fargo, Bismarck and the First District (Minot, `us-nd-firstdistrict`) inspect themselves
        SearchFormDef(
            "us-nd-hhs", "North Dakota Health and Human Services", "https://fims.doh.nd.gov/Web/Inspection/PublicInspectionSearch.aspx",
            "38001 38003 38005 38007 38011 38019 38021 38023 38025 38027 38029 38031 38033 38035 " +
                "38037 38039 38041 38043 38045 38047 38051 38053 38057 38059 38061 38063 38065 38067 " +
                "38069 38071 38073 38077 38079 38081 38085 38087 38089 38091 38093 38095 38097 38099 38103 38105",
            "violation",
        ),
        SearchFormDef("us-sd-doh", "South Dakota Department of Health", "https://sddoh.safefoodinspection.com/Inspection/publicinspectionsearch.aspx", "46*", "violation", score = true),
    )
}

internal class SearchFormSource(private val def: SearchFormDef, private val http: InspectionHttp) : FoodInspectionSource {
    override val id = def.id
    override val openedOnly get() = true
    private val area = UsArea(def.area)
    private val form = FormPage()
    override fun covers(lat: Double, lng: Double, country: String?) = area.has(lat, lng)

    /** [within]: Pennsylvania's own verdict, "In" or "Out" of compliance; the other states print none. */
    internal class Visit(val date: String, val type: String, val within: Boolean?, val count: Int, val score: Int? = null)
    internal class Row(val premises: Premises, val visits: List<Visit>)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = http as? InspectionForm ?: return null
        val number = InspectionMatcher.addressKey(address)?.first ?: return null
        val (url, fields) = form.get { http.get(def.page)?.let { def.page to it } } ?: return null
        for ((word, street) in listOf(nameWord(name).orEmpty() to number, "" to (MhdNetSource.street(address) ?: number))) {
            val body = WebForm.encode(fields + mapOf(M + "txtEstablistmentName" to word, M + "txtStreetAddress" to street, M + "btnSearch" to "Search"))
            val html = try {
                post.postLarge(url, body, WebForm.TYPE, CAP)
            } catch (e: InspectionFetchException) {
                form.drop()
                throw e
            } ?: continue
            val rows = rows(html)
            val p = matchAlone(name, address, lat, lng, rows.map { it.premises }) ?: continue
            return toRecord(rows.first { it.premises === p }.visits)
        }
        return null
    }

    /** Every premises of the result page: its name, its address, then its newest and its earlier inspections. */
    internal fun rows(html: String): List<Row> {
        val heads = HEAD.scan(html).toList()
        return heads.mapIndexedNotNull { i, h ->
            val part = html.substring(h.range.last + 1, heads.getOrNull(i + 1)?.range?.first ?: html.length)
            val dates = DATE.scan(part).toList()
            val visits = dates.mapIndexed { j, d ->
                val rest = part.substring(d.range.last + 1, dates.getOrNull(j + 1)?.range?.first ?: part.length)
                val g = d.groupValues
                Visit(slashDate(g[1], g[2], g[3]), htmlText(g[4]), WITHIN.find(rest)?.let { it.groupValues[1] == "In" }, COUNT.find(rest)?.groupValues?.get(1)?.toIntOrNull() ?: 0, if (def.score) SCORE.find(rest)?.groupValues?.get(1)?.toIntOrNull() else null)
            }.filterNot { it.type.endsWith("- LOC") }.sortedByDescending { it.date } // Alaska's letter of correction is paper, no visit
            if (visits.isEmpty() || (def.score && visits.none { it.score != null })) null else Row(Premises(htmlText(h.groupValues[1]), htmlText(h.groupValues[2]), Double.NaN, Double.NaN, i.toString()), visits)
        }
    }

    internal fun toRecord(visits: List<Visit>): InspectionRecord? {
        val last = visits.firstOrNull() ?: return null
        if (def.score) {
            // the earlier visits stand without their score, Vermont's also without a count
            fun text(v: Visit) = listOfNotNull(v.score?.let { "Inspection score $it of 100" }, if (v.count > 0) countText(v.count, def.noun) else null).joinToString(", ").ifEmpty { "Inspected" }
            val list = visits.map { v -> InspectionEntry(v.date, if (v.type.isEmpty() || USUAL.containsMatchIn(v.type)) text(v) else v.type + ": " + text(v).replaceFirstChar { it.lowercase(Locale.ROOT) }, null, null) }
            val head = last.score?.let { "Inspection score $it of 100" } ?: text(last)
            return InspectionRecord(def.authority, null, head, head, last.score?.toString(), last.date, list, def.page, kind = "COUNT")
        }
        val entries = visits.map { v ->
            val found = countText(v.count, def.noun)
            val text = when (v.within) { true -> "In compliance" + (if (v.count > 0) ", $found" else ""); false -> "Out of compliance" + (if (v.count > 0) ", $found" else ""); null -> found }
            val status = when (v.within) { true -> InspectionStatus.PASS; false -> InspectionStatus.FAIL; null -> null }
            InspectionEntry(v.date, if (v.type.isEmpty() || USUAL.containsMatchIn(v.type)) text else v.type + ": " + text.replaceFirstChar { it.lowercase(Locale.ROOT) }, status, v.count)
        }
        val head = when (last.within) { true -> "In compliance"; false -> "Out of compliance"; null -> countText(last.count, def.noun) }
        return InspectionRecord(def.authority, entries[0].status, head, head, null, last.date, entries, def.page, kind = if (entries[0].status == null) "COUNT" else "RESULT")
    }

    private companion object {
        const val M = "ctl00\$MainContent\$"
        const val CAP = 1_500_000L
        val HEAD = Regex("""<td[^>]*>\s*([^<>]+?)\s*<BR\s*/?>\s*<div[^>]*>(.*?)</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val DATE = Regex(""">\s*(\d{2})/(\d{2})/(\d{4})\s*</td>\s*<td[^>]*>([^<]*)</td>""")
        val COUNT = Regex("""(?:Violation|Observation)\(s\)\s*(\d+)""")
        val SCORE = Regex("""^\s*<td[^>]*>\s*(\d{1,3})\s*</td>""")
        val WITHIN = Regex("""<td[^>]*>\s*(In|Out)\s*</td>""")
        val USUAL = Regex("""^(?:routine|regular)\b""", RegexOption.IGNORE_CASE)
    }
}

/** Oklahoma State Department of Health: search by county and name (percent signs stand for any letters), then the page of one establishment with every inspection. Three requests, more only for a chain with many branches in the county. */
internal class OklahomaSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-ok-osdh"
    override val openedOnly get() = true
    private val form = FormPage()
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 33.6, -103.1, 37.1, -94.4) && UsCounties.around(lat, lng).any { it.startsWith("40") }

    internal class Visit(val date: String, val violations: List<String>, val serious: Int)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = http as? InspectionForm ?: return null
        if (address == null || InspectionMatcher.addressKey(address) == null) return null
        val word = nameWord(name) ?: return null
        // the site numbers the 77 counties in the order of their names, as the odd FIPS codes do: 40109 (Oklahoma) is its 55
        for (fips in UsCounties.around(lat, lng).filter { it.startsWith("40") }) search(post, name, address, lat, lng, word, (fips.drop(2).toInt() + 1) / 2)?.let { return it }
        return null
    }

    private suspend fun search(post: InspectionForm, name: String, address: String, lat: Double, lng: Double, word: String, county: Int): InspectionRecord? {
        val (url, fields) = form.get { http.get(PAGE)?.let { PAGE to it } } ?: return null
        val ask = mapOf("cmbCounties" to county.toString(), "txtSearch" to "%$word%")
        var list = post.postLarge(url, WebForm.encode(fields + ask + ("cmdSearch" to "Find")), WebForm.TYPE, CAP) ?: return null
        // fifteen names a page, in the order of the alphabet: a chain with many branches in the county stands on several
        for (next in 2..PAGES + 1) {
            matchAlone(name, plainOrdinals(address), lat, lng, premises(list))?.let { p ->
                val page = post.postLarge(url, WebForm.encode(WebForm.fields(list) + ask + ("__EVENTTARGET" to p.key)), WebForm.TYPE, CAP) ?: return null
                return toRecord(visits(page))
            }
            val turn = TURN.scan(list).firstOrNull { it.groupValues[2] == next.toString() } ?: return null
            if (next > PAGES) return null
            list = post.postLarge(url, WebForm.encode(WebForm.fields(list) + ask + ("__EVENTTARGET" to turn.groupValues[1])), WebForm.TYPE, CAP) ?: return null
        }
        return null
    }

    internal fun premises(html: String): List<Premises> = ROW.scan(html.substring(html.indexOf("id=\"dgRestaurants\"").coerceAtLeast(0))).map { m ->
        val g = m.groupValues
        Premises(htmlText(g[1]), plainOrdinals(htmlText(g[2])) + ", " + htmlText(g[3]) + " " + htmlText(g[4]), Double.NaN, Double.NaN, g[5])
    }.toList()

    internal fun visits(html: String): List<Visit> {
        val table = html.substring(html.indexOf("id=\"dgViolations\"").takeIf { it >= 0 } ?: return emptyList())
        return table.split("class=\"vDates\"").drop(1).mapNotNull { part ->
            val d = DAY.find(part) ?: return@mapNotNull null
            val items = ITEM.scan(part).map { (it.groupValues[1].contains(SERIOUS)) to htmlText(it.groupValues[2]) }.filter { it.second.isNotEmpty() && !it.second.startsWith("No violations") }.toList()
            Visit(slashDate(d.groupValues[1], d.groupValues[2], d.groupValues[3]), items.map { it.second.take(140) }, items.count { it.first })
        }.sortedByDescending { it.date }
    }

    /** The page marks in orange the violations "that directly relate to causes of foodborne illnesses"; their number stands beside the total. */
    internal fun toRecord(visits: List<Visit>): InspectionRecord? {
        val last = visits.firstOrNull() ?: return null
        fun head(v: Visit) = countText(v.violations.size, "violation") + (if (v.serious > 0) ", ${v.serious} linked to foodborne illness" else "")
        val entries = visits.mapIndexed { i, v ->
            val more = if (i > 0 || v.violations.isEmpty()) "" else ": " + v.violations.take(3).joinToString("; ") + (if (v.violations.size > 3) "; and ${v.violations.size - 3} more" else "")
            InspectionEntry(v.date, head(v) + more, null, v.violations.size)
        }
        return InspectionRecord("Oklahoma State Department of Health", null, head(last), head(last), null, last.date, entries, PAGE, kind = "COUNT")
    }

    private companion object {
        const val PAGE = "https://www.phin.state.ok.us/inspections/"
        const val CAP = 700_000L
        const val PAGES = 4
        const val SERIOUS = "#EB8D29"
        val TURN = Regex("""__doPostBack\(&#39;(dgRestaurants\$[^&]+)&#39;,&#39;&#39;\)"[^>]*>(\d+)<""")
        val ROW = Regex("""<tr class="dgText"[^>]*>\s*<td>(.*?)</td><td>(.*?)</td><td>(.*?)</td><td>(.*?)</td><td>.*?</td><td>.*?__doPostBack\(&#39;([^&]+)&#39;""", RegexOption.DOT_MATCHES_ALL)
        val DAY = Regex("""Inspection Date:\s*(\d{1,2})/(\d{1,2})/(\d{4})""")
        val ITEM = Regex("""<tr class="dgText"([^>]*)>\s*<td>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
    }
}

/**
 * Alabama Department of Public Health, food service scores of the counties the state inspects (Jefferson County, with Birmingham, and Mobile County keep their own lists). The site puts its session
 * into the address, so the form is posted to the address the first GET ends at ([InspectionForm.landing]). One search gives name, address, score and date.
 */
internal class AlabamaSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-al-adph"
    override val openedOnly get() = true
    private val form = FormPage()
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 30.1, -88.6, 35.1, -84.8) && UsCounties.around(lat, lng).any { it.startsWith("01") && it != "01073" && it != "01097" }

    internal class Row(val premises: Premises, val score: String, val date: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = http as? InspectionForm ?: return null
        if (InspectionMatcher.addressKey(address) == null) return null
        val word = nameWord(name) ?: return null
        val city = address?.split(',')?.map { it.trim() }?.filter { p -> p.isNotEmpty() && p.none { it.isDigit() } && p.length > 2 && !p.equals("USA", true) && !p.equals("Alabama", true) }?.lastOrNull() ?: return null
        val (url, fields) = form.get { post.landing(PAGE)?.let { at -> http.get(at)?.let { at to it } } } ?: return null
        val typed = mapOf(C + "TxtEstdNm" to "%$word%", C + "txtCity" to city, C + "BtnSearch.x" to "10", C + "BtnSearch.y" to "10")
        val html = post.postLarge(url, WebForm.encode(fields + typed), WebForm.TYPE, 700_000L) ?: return null
        val rows = rows(html)
        val p = matchAlone(name, address, lat, lng, rows.map { it.premises }) ?: return null
        val r = rows.first { it.premises === p }
        val text = "Inspection score ${r.score} of 100"
        return record("Alabama Department of Public Health", listOf(InspectionEntry(r.date, text, null, null)), text, null, PAGE)?.copy(kind = "COUNT")
    }

    internal fun rows(html: String): List<Row> = html.split("_LblEst\">").drop(1).mapIndexedNotNull { i, part ->
        fun after(label: String): String {
            val at = part.indexOf(label)
            val from = if (at < 0) -1 else part.indexOf('>', at)
            return if (from < 0) "" else htmlText(part.substring(from + 1, part.indexOf('<', from).takeIf { it > 0 } ?: part.length))
        }
        val score = after("_LblScore\"").toDoubleOrNull() ?: return@mapIndexedNotNull null
        val d = DAY.find(after("_LblInDt\"")) ?: return@mapIndexedNotNull null
        val at = after("_LnkAdd\"") + ", " + after("_Label1\"") + " " + after("_Label2\"")
        Row(
            Premises(htmlText(part.substringBefore('<')), at, Double.NaN, Double.NaN, i.toString()), if (score % 1.0 == 0.0) score.toInt().toString() else score.toString(),
            slashDate(d.groupValues[1], d.groupValues[2], d.groupValues[3]),
        )
    }

    private companion object {
        const val PAGE = "https://foodscores.state.al.us/"
        const val C = "ctl00\$ContentPlaceHolder1\$"
        val DAY = Regex("""^(\d{1,2})/(\d{1,2})/(\d{4})""")
    }
}

/** The sources of this file for the catalog. */
/**
 * Maine, the state's Health Inspection Program and the towns that inspect themselves (their licenses begin with "MUN"): one form with a token, answered by a page that lists the
 * restaurant with the date of every inspection since 2016 and beside each the state's Pass or Fail. The search looks for parts of the name and of the street.
 */
internal class MaineSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-me-hip"
    override val openedOnly get() = true
    private val form = FormPage("_csrf")
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 42.9, -71.2, 47.5, -66.8) && UsCounties.around(lat, lng).any { it.startsWith("23") }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = http as? InspectionForm ?: return null
        val number = InspectionMatcher.addressKey(address)?.first?.takeWhile { it.isDigit() } ?: return null
        val word = nameWord(name) ?: return null
        val (url, fields) = form.get { http.get(PAGE)?.let { PAGE to it } } ?: return null
        for (street in listOf(number, "")) {
            val html = try {
                post.postLarge(url, WebForm.encode(fields + mapOf("name" to word, "street" to street)), WebForm.TYPE, 1_500_000L)
            } catch (e: InspectionFetchException) {
                form.drop()
                throw e
            } ?: return null
            val rows = rows(html)
            val p = matchAlone(name, address, lat, lng, rows.map { it.first }) ?: continue
            val entries = rows.first { it.first === p }.second
            val last = entries.firstOrNull() ?: return null
            return InspectionRecord("Maine Center for Disease Control, Health Inspection Program", last.status, last.result, last.result, null, last.date, entries, PAGE)
        }
        return null
    }

    internal fun rows(html: String): List<Pair<Premises, List<InspectionEntry>>> = ROW.scan(html).mapNotNull { m ->
        val g = m.groupValues
        val results = g[5].split(BREAK).map { htmlText(it).trim() }
        val entries = DAY.scan(g[4]).mapIndexedNotNull { i, d ->
            val status = when (results.getOrNull(i)?.lowercase(Locale.ROOT)) { "pass" -> InspectionStatus.PASS; "fail" -> InspectionStatus.FAIL; else -> return@mapIndexedNotNull null }
            InspectionEntry(d.value, if (status == InspectionStatus.PASS) "Pass" else "Fail", status, null)
        }.toList().sortedByDescending { it.date }
        if (entries.isEmpty()) null else Premises(htmlText(g[2]).trim(), htmlText(g[3]).trim(), Double.NaN, Double.NaN, g[1]) to entries
    }.toList()

    private companion object {
        const val PAGE = "https://apps.web.maine.gov/online/hip_search/health-inspection-search.html"
        val BREAK = Regex("""<br\s*/?>""")
        val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
        val ROW = Regex("""<tr>\s*<td>\s*(\d+) - (.*?)<br\s*/?>(.*?)<br\s*/?>.*?</td>\s*<td>[^<]*</td>\s*<td>(.*?)</td>\s*<td>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
    }
}

internal fun stateFormSources(http: InspectionHttp): List<FoodInspectionSource> = SearchForms.all.map { SearchFormSource(it, http) } + listOf(OklahomaSource(http), AlabamaSource(http), MaineSource(http))
