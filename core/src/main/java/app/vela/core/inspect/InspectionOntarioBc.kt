package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.util.scan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * sp-hyg-b2-1206: six more Canadian public health portals, read live (nothing of a site's data is kept in the app).
 *   Durham Region and Grand Erie (Brantford, Brant, Haldimand, Norfolk), Ontario: Hedgerow list portals, read by the existing [HedgerowSource] through two [HedgerowDef]s here
 *     (Durham asks one place at a time like New Brunswick, Grand Erie reads the whole unit list once; Grand Erie's rating is a letter A, B, C or Closure).
 *   Vancouver Coastal Health, BC: the same Hedgerow engine, but the authority redacts the rating ("INFO_REDACTED") and the list has no date, so a place is found by the search
 *     call and its inspection history (dates and critical-infraction counts) is read from the portal's own inspectionDetails call: [VchSource] (green with no critical infraction, amber with one).
 *   Windsor-Essex (Ontario) and Interior Health (BC): Hedgehog portals whose list rows put their cells in another order than the older reader expects (Windsor has no community column, Interior Health a facility type before it, Windsor lists the inspection type before the date): [HedgehogCellsSource].
 *   Eastern Ontario Health Unit (Cornwall, Stormont Dundas Glengarry, Prescott-Russell): its own Drupal pages on Hedgehog data, Pass, Conditional Pass or Closure: [EohuSource].
 * Only [HedgerowSource] is shared with the older readers; the cell order, the counts-only history and the Drupal pages are layouts the older Hedgehog reader cannot read.
 */
internal object Hyg2Sites {
    /** Durham Region Health Department: the Hedgerow search call returns one page of 200 rows, so each place is asked by one word of its name. */
    val durham = HedgerowDef(
        "ca-on-durham", "Durham Region Health Department", "https://healthinspections.durham.ca", "e5f11fce-cff8-49fa-ab4b-3e1ab1d9d17d",
        listOf(43.80, -79.35, 44.50, -78.20), country = "CA", search = true,
    )

    /**
     * Grand Erie Public Health: the portal ignores a search and answers the whole unit list (about 1 MB), kept six hours. The rating is the authority's letter and the color its page draws
     * for it: A green, B light green, C yellow, Closure red (a Closure row scores 100 on its hazard scale). The legend text itself was not found on the portal, so the words stay the letters.
     */
    val grandErie = HedgerowDef(
        "ca-on-grand-erie", "Grand Erie Public Health", "https://inspectionreports.bchu.org/Disclosure", "42635db8-42d9-47bb-b797-0bed66de3b46",
        listOf(42.55, -80.65, 43.30, -79.60), country = "CA", ratings = mapOf(
            "a" to (InspectionStatus.PASS to "Rating A (green)"),
            "b" to (InspectionStatus.PASS to "Rating B (light green)"),
            "c" to (InspectionStatus.CONDITIONAL to "Rating C (yellow)"),
            "closure" to (InspectionStatus.CLOSED to "Closure"),
        ),
    )

    /** Vancouver Coastal Health: the box leaves Burnaby and the Fraser Valley (Fraser Health) out. */
    val vch = HedgerowDef(
        "ca-bc-vch", "Vancouver Coastal Health", "https://inspections.vch.ca", "bfecaebb-8c76-43aa-be0d-6a00092ac5f1",
        listOf(49.00, -123.60, 50.20, -123.02), country = "CA", search = true,
    )

    val windsor = HcDef("ca-on-windsor-essex", "Windsor-Essex County Health Unit", "https://disclosure55.wechu.org", "/disclosure", "/FoodSafety", listOf(41.90, -83.20, 42.45, -82.45), canadaOnly = false)

    val interior = HcDef("ca-bc-interior-health", "Interior Health", "https://hedgehogportal.interiorhealth.ca", "", "/Food", listOf(49.00, -121.00, 52.40, -114.60))

    val eohu = EohuDef(
        "ca-on-eohu", "Eastern Ontario Health Unit", "https://www.eohu.ca", "/en/hh-program-area/1f9ab68c-2840-4956-a31a-e7d26a91d337", listOf(44.85, -75.45, 45.65, -74.35),
    )
}

/** The sources of this file for the catalog. */
internal fun hyg2Sources(http: InspectionHttp): List<FoodInspectionSource> = listOf(
    HedgerowSource(Hyg2Sites.durham, http), Gate(HedgerowSource(Hyg2Sites.grandErie, UnitLeadHttp(http))) { lat, lng -> lat >= 43.10 && lng >= -80.12 }, VchSource(http),
    HedgehogCellsSource(Hyg2Sites.windsor, http), HedgehogCellsSource(Hyg2Sites.interior, http), EohuSource(Hyg2Sites.eohu, http),
)

private const val FORM = "application/x-www-form-urlencoded"

/**
 * A source that does not ask where [skip] says so. Grand Erie's box takes in the City of Hamilton (its own authority, listed by Pass or Fail), where a place would cost the one megabyte list
 * for nothing: the skipped corner is north of 43.10 and east of -80.12, which leaves Brantford, Brant County, Haldimand and Norfolk.
 */
internal class Gate(private val inner: FoodInspectionSource, private val skip: (Double, Double) -> Boolean) : FoodInspectionSource by inner {
    override fun covers(lat: Double, lng: Double, country: String?) = inner.covers(lat, lng, country) && !skip(lat, lng)
}

/** The color of a count-only inspection, the way Pass or Fail colors the same premises: a critical infraction is amber, none or only non-critical ones is green. */
internal fun color(critical: Int, @Suppress("UNUSED_PARAMETER") nonCritical: Int): InspectionStatus = if (critical > 0) InspectionStatus.CONDITIONAL else InspectionStatus.PASS

private val UNIT_LEAD = Regex(
    """^(?:unit\s+|suite\s+|#)?[A-Za-z0-9]{1,5}(?:[-/][A-Za-z0-9]{1,4})?[\s-]+(?=\d+[A-Za-z]?\s+(?!(?:st|street|ave|avenue|rd|road|dr|drive|blvd|ln|lane|ct|court)\b)[A-Za-z])""",
    RegexOption.IGNORE_CASE,
)

/**
 * The street address without a unit written in front of it: Hedgerow portals list "9 39 King George Rd" and "101B 265 King George Rd" for a unit and its building, and the matcher keys on
 * the first number, so the unit lead is dropped ("39 King George Rd"). A second number that begins a street name of its own ("10 20 Street") keeps its lead.
 */
internal fun stripUnitLead(address: String): String = UNIT_LEAD.replaceFirst(address, "")

/** A Hedgerow list reply with the unit lead dropped from every siteAddress (a unit before the street number, the list holds no coordinates for Grand Erie to match on instead). */
internal class UnitLeadHttp(private val inner: InspectionHttp) : InspectionHttp, InspectionForm {
    override suspend fun get(url: String): String? = inner.get(url)

    override suspend fun post(url: String, body: String, contentType: String): String? = (inner as? InspectionForm)?.post(url, body, contentType)?.let(::fix)

    override suspend fun postLarge(url: String, body: String, contentType: String, maxBytes: Long): String? =
        (inner as? InspectionForm)?.postLarge(url, body, contentType, maxBytes)?.let(::fix)

    /** One Matcher over the whole reply (a list is about 1 MB). */
    internal fun fix(reply: String): String {
        val m = ADDRESS.matcher(reply)
        val out = StringBuilder(reply.length)
        var last = 0
        while (m.find()) {
            out.append(reply, last, m.start(1)).append(stripUnitLead(m.group(1)))
            last = m.end(1)
        }
        return out.append(reply, last, reply.length).toString()
    }

    private companion object {
        val ADDRESS: java.util.regex.Pattern = java.util.regex.Pattern.compile("\"siteAddress\":\"((?:[^\"\\\\]|\\\\.)*)\"")
    }
}

/** Vancouver Coastal Health on the Hedgerow engine: the search call finds the place (id, name, address, coordinates), the inspectionDetails call gives dates and critical counts. */
internal class VchSource(private val http: InspectionHttp, private val def: HedgerowDef = Hyg2Sites.vch) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3]) && inCountry(lat, lng, "CA")

    /** The search call's request text and the longest-word choice are the Hedgerow reader's own. */
    private val base = HedgerowSource(def, http)

    internal class Row(val id: String, val name: String, val address: String, val lat: Double, val lng: Double)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        // the portal answers one page of 200 rows for one word: a common word ("Italian", "Downtown") may not reach the place, so the next longest words are tried (three at most)
        for (term in words(name, address)) {
            val body = form.post(def.root + "/api/v0/portal/disclosure/program/facilities", base.searchBody(term), "application/json") ?: continue
            val rows = rows(body)
            val p = InspectionMatcher.match(name, address, LatLng(lat, lng), rows.map { Premises(it.name, it.address, it.lat, it.lng, it.id) }) ?: continue
            val detail = http.get(def.root + "/api/v0/portal/disclosure/program/" + def.program + "/facility/" + enc(p.key) + "/inspectionDetails/") ?: return null
            return record(p.key, detail)
        }
        return null
    }

    /** The name's words of three letters or more, longest first, without the city of the address. */
    internal fun words(name: String, address: String?): List<String> {
        val city = address?.split(',')?.getOrNull(1)?.trim()?.lowercase().orEmpty()
        return InspectionMatcher.queryWords(name).filter { it.length >= 3 && it.all(Char::isLetterOrDigit) && it.lowercase() != city }.distinct().sortedByDescending { it.length }.take(3)
    }

    internal fun rows(body: String): List<Row> {
        val list = runCatching { Json.parseToJsonElement(body).jsonObject["result"] as? JsonArray }.getOrNull() ?: return emptyList()
        return list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            Row(o.str("id") ?: return@mapNotNull null, o.str("facilityName")?.trim() ?: return@mapNotNull null, stripUnitLead(o.str("siteAddress").orEmpty()),
                o.str("latitude")?.toDoubleOrNull() ?: Double.NaN, o.str("longitude")?.toDoubleOrNull() ?: Double.NaN)
        }
    }

    /**
     * The authority's rating is redacted, so each inspection shows its date and its count of critical infractions, colored as Pass or Fail colors the same premises: no critical infraction
     * is green, any critical infraction amber ([color]); an inspection with no count is neutral.
     */
    internal fun record(key: String, detail: String): InspectionRecord? {
        val list = runCatching { Json.parseToJsonElement(detail).jsonArray }.getOrNull() ?: return null
        val entries = list.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val date = day(o.str("inspectionDate")) ?: return@mapNotNull null
            val n = (o["criticalInfractionCount"] as? JsonPrimitive)?.intOrNull
            InspectionEntry(date, if (n == null) "Inspected" else countText(n, "critical infraction"), n?.let { color(it, 0) }, n)
        }.sortedByDescending { it.date }
        val top = entries.firstOrNull() ?: return null
        return InspectionRecord(def.authority, top.status, top.result, top.result, top.violations?.toString(), top.date, entries, def.root, null, if (top.status != null) "RESULT" else "COUNT")
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
}

/** [canadaOnly] false for a box that takes in the far bank of a border river, where the country outline cannot be trusted to the street (Windsor and Detroit). */
internal class HcDef(val id: String, val authority: String, val root: String, val prefix: String, val program: String, val box: List<Double>, val canadaOnly: Boolean = true)

/**
 * A Hedgehog portal (Windsor-Essex County and Interior Health) whose rows are read by the class of each cell, in any order, where the older [HedgehogSource] expects name, community and
 * address side by side and the inspection date first. The disclaimer, the one search by the longest name word and the city, the facility page and the match are the same steps.
 * Interior Health's facility page already carries each inspection's infraction counts (green with none or only non-critical ones, amber with a critical one, as Pass or Fail colors it). Windsor-Essex's carries only dates, so the latest inspection page is read for its
 * result: "Satisfactory - No Infractions Noted" is green, any listed item (Not In Compliance, Corrected During Inspection) is a neutral count.
 */
internal class HedgehogCellsSource(private val def: HcDef, private val http: InspectionHttp) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3]) && (!def.canadaOnly || inCountry(lat, lng, "CA"))


    internal class Card(val href: String, val fields: Map<String, String>) {
        operator fun get(label: String) = fields[label].orEmpty()
    }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        // the portal needs every typed word in the name or the address: the longest name word and the city, then the next two longest words
        for (term in terms(name, address)) {
            val rows = cards(page(def.root + def.prefix + def.program + "/Search?SearchText=" + enc(term) + "&viewMode=Table") ?: continue, "Facility")
            val p = InspectionMatcher.match(name, address, LatLng(lat, lng), rows.filter { it["facilityName"].isNotEmpty() }.map { Premises(it["facilityName"], stripUnitLead(it["siteAddress"]), Double.NaN, Double.NaN, it.href) }) ?: continue
            val visits = cards(page(def.root + p.key) ?: return null, "Inspection").mapNotNull { c -> cardDay(c["inspectionDate"])?.let { it to c } }.sortedByDescending { it.first }
            val top = visits.firstOrNull() ?: return null
            if (top.second.fields.containsKey("criticalInfractionsCount")) return countRecord(p.key, visits)
            return resultRecord(p.key, top.first, page(def.root + top.second.href) ?: return null)
        }
        return null
    }

    /** One search text per name word of three letters or more (longest first, three at most), each with the city of the address when it has one. */
    internal fun terms(name: String, address: String?): List<String> {
        val city = address?.split(',')?.getOrNull(1)?.trim()?.takeIf { it.length >= 3 && it.none { c -> c.isDigit() } }
        return InspectionMatcher.queryWords(name).filter { it.length >= 3 && it.all(Char::isLetterOrDigit) }.distinct().sortedByDescending { it.length }.take(3)
            .map { w -> listOfNotNull(w, city).joinToString(" ") }
    }

    /** The first request of a session meets the disclaimer: accept it (a POST of the Accept button, whose value the portal does not check) and ask again. */
    private suspend fun page(url: String): String? {
        val html = http.get(url) ?: return null
        if (DISCLAIMER !in html) return html
        val form = http as? InspectionForm ?: return null
        val action = FORM_ACTION.find(html)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return null
        form.post(def.root + action, "AcceptDisclaimerButton=", FORM)
        return http.get(url)?.takeIf { DISCLAIMER !in it }
    }

    /** The rows of one kind ("Facility" or "Inspection") on a page: the link and the text of every cell by its class. */
    internal fun cards(html: String, kind: String): List<Card> =
        ROW.scan(html).filter { "/$kind/Details/" in it.groupValues[1] }.map { m ->
            Card(m.groupValues[1], FIELD.scan(m.groupValues[2]).associate { f -> f.groupValues[1].trim() to value(f.groupValues[2]) })
        }.toList()

    private fun value(raw: String) = htmlText(raw.trim().replace(Regex("\\s*\\n\\s*"), ", "))

    internal fun countRecord(key: String, visits: List<Pair<String, Card>>): InspectionRecord? {
        fun n(c: Card, label: String) = c[label].toIntOrNull() ?: 0
        fun text(c: Card): String {
            val crit = n(c, "criticalInfractionsCount")
            val non = n(c, "nonCriticalInfractionsCount")
            return when {
                crit + non == 0 -> "No infractions"
                crit == 0 -> countText(non, "non-critical infraction")
                non == 0 -> countText(crit, "critical infraction")
                else -> "$crit critical and $non non-critical infractions"
            }
        }
        val entries = visits.map { (d, c) -> InspectionEntry(d, text(c), color(n(c, "criticalInfractionsCount"), n(c, "nonCriticalInfractionsCount")), n(c, "criticalInfractionsCount") + n(c, "nonCriticalInfractionsCount")) }
        val top = entries.first()
        return InspectionRecord(def.authority, top.status, top.result, top.result, top.violations?.toString(), top.date, entries, def.root + key, null, "RESULT")
    }

    internal fun resultRecord(key: String, date: String, detail: String): InspectionRecord? {
        val text = htmlText(detail.substringAfter("Inspection Results", "").substringBefore("Actions Taken"))
        val items = ITEM.findAll(text).count()
        val clean = SATISFACTORY.containsMatchIn(text)
        if (items == 0 && !clean) return null
        val (status, headline) = if (clean && items == 0) InspectionStatus.PASS to "Satisfactory, no infractions noted" else null to countText(items, "infraction")
        return InspectionRecord(
            def.authority, status, headline, headline, null, date, listOf(InspectionEntry(date, headline, status, if (status == null) items else 0)), def.root + key, null,
            if (status != null) "RESULT" else "COUNT",
        )
    }

    /** yyyy-MM-dd out of "2026-08-13" or "25-Sep-2026". */
    internal fun cardDay(s: String): String? {
        ISO.find(s)?.let { return it.value }
        val m = TEXT_DAY.find(s) ?: return null
        val month = MONTHS.indexOf(m.groupValues[2].lowercase().take(3)) + 1
        if (month == 0) return null
        return "%s-%02d-%02d".format(java.util.Locale.ROOT, m.groupValues[3], month, m.groupValues[1].toInt())
    }

    companion object {
        private const val DISCLAIMER = "AcceptDisclaimerButton"
        private val FORM_ACTION = Regex("""<form action="([^"]*)" method="post">""")
        private val ROW = Regex("""location\.href\s*=\s*'(/[^']*(?:Facility|Inspection)/Details/[^']+)'\s*"?>(.*?)</tr>""", RegexOption.DOT_MATCHES_ALL)
        private val FIELD = Regex("""<td class="([A-Za-z]+)">\s*(.*?)\s*</td>""", RegexOption.DOT_MATCHES_ALL)
        private val ITEM = Regex("not in compliance|corrected during inspection", RegexOption.IGNORE_CASE)
        private val SATISFACTORY = Regex("satisfactory\\s*-\\s*no infractions", RegexOption.IGNORE_CASE)
        private val ISO = Regex("""\d{4}-\d{2}-\d{2}""")
        private val TEXT_DAY = Regex("""(\d{1,2})-([A-Za-z]{3,9})-(\d{4})""")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    }
}

internal class EohuDef(val id: String, val authority: String, val root: String, val program: String, val box: List<Double>)

/**
 * The Eastern Ontario Health Unit's public pages (eohu.ca, plain GETs): a keyword search lists facilities with the last inspection's date and its result, and the facility page lists every
 * inspection on file with its result: Pass, Conditional Pass or Closure. One search per name word (the longest first, three words at most) and one facility page.
 */
internal class EohuSource(private val def: EohuDef, private val http: InspectionHttp) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3]) && inCountry(lat, lng, "CA")

    internal class Row(val href: String, val name: String, val address: String, val date: String, val result: String)

    internal class Visit(val date: String, val result: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val words = InspectionMatcher.queryWords(name).filter { it.length >= 3 && it.all(Char::isLetterOrDigit) }.distinct().sortedByDescending { it.length }.take(3)
        for (word in words) {
            val rows = rows(http.get(def.root + def.program + "?keyword=" + enc(word)) ?: continue)
            val p = InspectionMatcher.match(name, address, LatLng(lat, lng), rows.map { Premises(it.name, it.address, Double.NaN, Double.NaN, it.href) }) ?: continue
            val row = rows.first { it.href == p.key }
            val history = http.get(def.root + p.key)?.let { visits(it) }.orEmpty().ifEmpty { listOf(Visit(row.date, row.result)) }
            return record(row, history)
        }
        return null
    }

    internal fun rows(html: String): List<Row> = LIST_ROW.scan(html).map { m ->
        val g = m.groupValues
        Row(g[1], htmlText(g[2]), htmlText(g[3]), g[4], htmlText(g[5]))
    }.toList()

    internal fun visits(html: String): List<Visit> = VISIT.scan(html).map { m -> Visit(m.groupValues[1], htmlText(m.groupValues[3])) }.toList()

    internal fun status(result: String): Pair<InspectionStatus?, String> = when {
        result.equals("pass", true) -> InspectionStatus.PASS to "Passed inspection"
        result.startsWith("conditional", true) -> InspectionStatus.CONDITIONAL to "Conditional pass"
        result.equals("closure", true) || result.equals("closed", true) -> InspectionStatus.CLOSED to "Closure"
        else -> null to result
    }

    internal fun record(row: Row, visits: List<Visit>): InspectionRecord? {
        val entries = visits.filter { it.date.length == 10 && it.result.isNotEmpty() }.sortedByDescending { it.date }.map { v -> status(v.result).let { (s, text) -> InspectionEntry(v.date, text, s, null) } }
        val top = entries.firstOrNull() ?: return null
        val shown = visits.first { it.date == top.date }.result
        return InspectionRecord(def.authority, top.status, shown, top.result, null, top.date, entries, def.root + row.href, null, if (top.status != null) "RESULT" else "COUNT")
    }

    companion object {
        private val LIST_ROW = Regex(
            """<a href="(/en/facility/[0-9A-Fa-f-]+)">(.*?)</a>\s*</td>\s*<td>\s*(.*?)\s*</td>\s*<td>\s*(\d{4}-\d{2}-\d{2})\s*</td>\s*<td>\s*<div class="inspection-result-container-listing">\s*(?:<span class="inspection-[a-z-]*">(.*?)</span>)?""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val VISIT = Regex(
            """(?:<a href="/en/inspection/[0-9A-Fa-f-]+">)?(\d{4}-\d{2}-\d{2})(?:</a>)?\s*</td>\s*<td>(.*?)</td>\s*<td>\s*<div class="inspection-result-container-listing">\s*(?:<span class="inspection-[a-z-]*">(.*?)</span>)?""",
            RegexOption.DOT_MATCHES_ALL,
        )
    }
}
