package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/*
 * Maricopa County (Arizona), Philadelphia and Washington DC. Three keyless sites, no coordinates in any of them, so a place matches on name plus street
 * address through the existing matcher. Owner, license holder, phone and e-mail are present on some of these replies; nothing here has a field for them.
 */

/** True when (lat, lng) lies inside the polygon of (lat, lng) corners (even-odd rule). */
internal fun inPolygon(lat: Double, lng: Double, pts: List<Pair<Double, Double>>): Boolean {
    var inside = false
    var j = pts.size - 1
    for (i in pts.indices) {
        val (yi, xi) = pts[i]
        val (yj, xj) = pts[j]
        if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
        j = i
    }
    return inside
}

private fun count(n: Int, noun: String) = when (n) { 0 -> "No ${noun}s"; 1 -> "1 $noun"; else -> "$n ${noun}s" }

private val SLASH_DAY = Regex("""(\d{1,2})/(\d{1,2})/(\d{4})""")

private fun slashDay(s: String): String? = SLASH_DAY.find(s)?.let { "%s-%02d-%02d".format(java.util.Locale.ROOT, it.groupValues[3], it.groupValues[1].toInt(), it.groupValues[2].toInt()) }

/**
 * Maricopa County Environmental Services (Phoenix area). The search page gives an anti-forgery token (and its cookie, kept by the transport); the token is kept 20 minutes.
 * A place is one or two searches (the business name's longest word plus the ZIP, then the house number plus street word) and the matched permit's inspection page:
 * three requests at most after the session. Grading is voluntary: a letter A to D is the county's grade ("A" pass, "B" the conditional level, "C" and "D" fail), a visit
 * marked "Not Participating" shows only its priority violation count with no level, and a visit with no grade (review, advisory, re-inspection) is left out.
 * The county's own grade definition (the matrix on every permit page): grades come from the number of Priority and Priority Foundation violations at the visit, and
 * "any legal action for a pattern of non-compliance or permit suspension results in a D".
 */
internal class MaricopaSource(private val http: InspectionHttp, private val clock: () -> Long = System::currentTimeMillis) : FoodInspectionSource {
    override val id = "us-az-maricopa"

    /** Maricopa County's OpenStreetMap extent (relation 1832201). */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 32.50, -113.34, 34.05, -111.04)

    private val lock = Mutex()
    private var token: Pair<String, Long>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val key = InspectionMatcher.addressKey(address)
        val zip = address?.let { ZIP.findAll(it).lastOrNull()?.value }
        val word = searchWord(name)
        val byName = word?.let { w -> mapOf("BusinessName" to w) + (zip?.let { mapOf("Zip" to it) } ?: emptyMap()) }
        val byAddress = key?.let { mapOf("AddressNum" to it.first, "StreetName" to it.second) }
        var found: Premises? = null
        for (q in if (zip != null) listOfNotNull(byName, byAddress) else listOfNotNull(byAddress, byName)) {
            val list = permits(search(q))
            found = InspectionMatcher.match(name, address, LatLng(lat, lng), list) ?: continue
            break
        }
        val p = found ?: return null
        return record(p.key, inspections(http.get(PERMIT_URL + enc(p.key)) ?: return null))
    }

    internal fun searchWord(name: String): String? =
        partWords(name).map { w -> w.filter { it.isLetterOrDigit() } }.filter { it.length >= 3 }.maxByOrNull { it.length }

    internal fun searchForm(q: Map<String, String>, token: String): String {
        val f = (FIELDS.associateWith { "" } + q).entries.joinToString("&") { enc("licenseSearchParams[${it.key}]") + "=" + enc(it.value) }
        return f + "&__RequestVerificationToken=" + enc(token)
    }

    private suspend fun session(force: Boolean): String = lock.withLock {
        token?.let { if (!force && clock() - it.second < SESSION_MS) return@withLock it.first }
        // the county needs 4 to 10 s for this page (three times on 2026-12-25), more than a usual request may take
        val page = (if (http is InspectionLargeGet) http.getLarge(PAGE_URL, CAP) else http.get(PAGE_URL)) ?: throw InspectionFetchException("no search page")
        val tag = TOKEN_TAG.find(page)?.value ?: throw InspectionFetchException("no token")
        val t = TOKEN_VALUE.find(tag)?.groupValues?.get(1) ?: throw InspectionFetchException("no token")
        t.also { token = it to clock() }
    }

    private suspend fun search(q: Map<String, String>): String {
        val form = http as? InspectionForm ?: throw InspectionFetchException("no form")
        for (attempt in 0..1) {
            val t = session(force = attempt > 0)
            try {
                return form.postWith(
                    SEARCH_URL, searchForm(q, t), "application/x-www-form-urlencoded; charset=UTF-8",
                    mapOf("RequestVerificationToken" to t, "X-Requested-With" to "XMLHttpRequest", "Referer" to PAGE_URL, "Origin" to BASE), CAP,
                ) ?: ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: InspectionFetchException) {
                if (attempt == 1 || e.message?.startsWith("backoff") == true) throw e // a refused token is made again once
            }
        }
        throw InspectionFetchException("search refused")
    }

    /** The food establishments of a search reply (mobile units have no street address and are left out). */
    internal fun permits(reply: String): List<Premises> {
        if (reply.isBlank()) return emptyList()
        val rows = try {
            ((Json.parseToJsonElement(reply) as? JsonObject)?.get("data") as? JsonArray) ?: throw InspectionFetchException("bad json")
        } catch (e: InspectionFetchException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        }
        return rows.mapNotNull { it as? JsonObject }.filter { it.str("permitType")?.startsWith("Food Establishment", ignoreCase = true) == true }.mapNotNull { o ->
            Premises(o.str("businessName") ?: return@mapNotNull null, o.str("businessAddressConcat"), Double.NaN, Double.NaN, o.str("permitId") ?: return@mapNotNull null)
        }
    }

    internal class Visit(val date: String, val grade: String, val priority: Int)

    /** The graded and not-participating visits of a permit page, newest first. */
    internal fun inspections(html: String): List<Visit> {
        val body = html.substringAfter("<tbody>", "").substringBefore("</tbody>")
        return ROW.findAll(body).mapNotNull { r ->
            val c = CELL.findAll(r.groupValues[1]).map { htmlText(it.groupValues[1]) }.toList()
            if (c.size < 5) return@mapNotNull null
            val grade = c[2].uppercase()
            if (grade !in setOf("A", "A+", "B", "C", "D", "NOT PARTICIPATING", "NP")) return@mapNotNull null
            Visit(slashDay(c[0]) ?: return@mapNotNull null, if (grade == "NP") "NOT PARTICIPATING" else grade, c[4].toIntOrNull() ?: return@mapNotNull null)
        }.sortedByDescending { it.date }.toList()
    }

    internal fun level(grade: String): InspectionStatus? = when (grade) {
        "A", "A+" -> InspectionStatus.PASS
        "B" -> InspectionStatus.CONDITIONAL
        "C", "D" -> InspectionStatus.FAIL
        else -> null
    }

    internal fun record(key: String, visits: List<Visit>): InspectionRecord? {
        val entries = visits.map { v ->
            val n = count(v.priority, "priority violation")
            val st = level(v.grade)
            InspectionEntry(v.date, if (st != null) "Grade ${v.grade}: $n" else n, st, null)
        }
        val top = visits.firstOrNull() ?: return null
        val st = level(top.grade)
        val headline = if (st != null) "Grade ${top.grade}" else count(top.priority, "priority violation")
        return InspectionRecord(AUTHORITY, st, headline, headline, if (st != null) top.grade else null, top.date, entries, PERMIT_URL + enc(key), null, if (st != null) "RESULT" else "COUNT")
    }

    companion object {
        const val BASE = "https://envapp.maricopa.gov"
        const val PAGE_URL = "$BASE/EnvironmentalHealth/FoodInspections"
        const val SEARCH_URL = "$BASE/Search/Results"
        const val PERMIT_URL = "$BASE/Permit/PermitResults/"
        const val AUTHORITY = "Maricopa County Environmental Services Department"
        const val SESSION_MS = 20L * 60 * 1000
        const val CAP = 1_500_000L
        private val FIELDS = listOf("BusinessName", "AddressNum", "StreetName", "PreDirection", "StreetType", "City", "Zip")
        private val ZIP = Regex("(?<!\\d)\\d{5}(?!\\d)")
        private val TOKEN_TAG = Regex("""<input[^>]*__RequestVerificationToken[^>]*>""")
        private val TOKEN_VALUE = Regex("""value="([^"]+)"""")
        private val ROW = Regex("""<tr>(.*?)</tr>""", RegexOption.DOT_MATCHES_ALL)
        private val CELL = Regex("""<td[^>]*>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
    }
}

/** One site of the healthinspections.us family (ColdFusion): Philadelphia reads a GET search and a facility page, DC a POST search and the inspection reports. */
internal class HiDef(val id: String, val authority: String, val base: String, val outline: List<Pair<Double, Double>>, val post: Boolean)

internal object HiSites {
    /** The District's outline from its OpenStreetMap extent (38.7916 to 38.9960, -77.1198 to -76.9094): the diamond's corners, with the Potomac side kept on the District's bank so Arlington, Rosslyn and Alexandria are outside. */
    val DC = listOf(
        38.9958 to -77.0400, 38.8933 to -76.9094, 38.7916 to -77.0399, 38.8200 to -77.0300, 38.8700 to -77.0380, 38.8890 to -77.0570,
        38.8970 to -77.0600, 38.9030 to -77.0690, 38.9150 to -77.0900, 38.9250 to -77.1060, 38.9348 to -77.1198,
    )

    /** Philadelphia's OpenStreetMap extent (39.8670 to 40.1380, -75.2803 to -74.9558) with the east side drawn down the middle of the Delaware, so Camden is outside. */
    val PHILADELPHIA = listOf(
        39.8670 to -75.2800, 40.1380 to -75.2800, 40.1380 to -74.9558, 40.0500 to -74.9750, 40.0150 to -75.0450, 39.9800 to -75.0950,
        39.9500 to -75.1280, 39.9100 to -75.1350, 39.8800 to -75.1650, 39.8670 to -75.1900,
    )

    val all = listOf(
        HiDef("us-pa-philadelphia", "Philadelphia Department of Public Health", "https://philadelphia-pa.healthinspections.us/philadelphia/", PHILADELPHIA, false),
        HiDef("us-dc-health", "District of Columbia Department of Health, Health Regulation and Licensing Administration", "https://dc.healthinspections.us/", DC, true),
    )
}

/** Neither city publishes a grade: every row is a neutral count of violations. At most three requests per place. */
internal class HealthInspectionsSource(private val def: HiDef, private val http: InspectionHttp, private val today: () -> java.time.LocalDate = { java.time.LocalDate.now() }) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = inPolygon(lat, lng, def.outline)

    internal class Place(val id: String, val name: String, val address: String, val visits: List<Visit>)

    /** [type] is the authority's word ("Routine", "Follow-up"; Philadelphia has none), [report] the page of the visit's report. */
    internal class Visit(val date: String, val type: String?, val report: String?)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val key = InspectionMatcher.addressKey(address) ?: return null // a name alone is never enough
        val word = InspectionMatcher.queryWords(name).map { w -> w.filter { it.isLetterOrDigit() } }.filter { it.length >= 3 }.maxByOrNull { it.length } ?: return null
        var used = 0
        var places = emptyList<Place>()
        var p: Place? = null
        val tries = if (def.post) listOf(name.trim(), word).distinct() else listOf(word to key.second, word to null)
        for (t in tries) {
            val reply = (if (def.post) post(t as String) else http.get(listUrl(t as Pair<*, *>))) ?: continue
            used++
            places = if (def.post) dcPlaces(reply) else phlPlaces(reply)
            val m = InspectionMatcher.match(name, address, LatLng(lat, lng), places.map { Premises(it.name, it.address, Double.NaN, Double.NaN, it.id) })
            p = m?.let { k -> places.first { it.id == k.key } }
            if (p != null) break
        }
        val place = p ?: return null
        return if (def.post) dcRecord(place, used) else phlRecord(place)
    }

    private suspend fun post(term: String): String? {
        val form = http as? InspectionForm ?: return null
        val d = today()
        val fmt = java.time.format.DateTimeFormatter.ofPattern("MM/dd/yyyy", java.util.Locale.ROOT)
        val f = listOf(
            "a" to "Inspections", "inputEstabName" to term, "inputPermitType" to "ANY", "inputInspType" to "ANY", "inputWard" to "ANY", "inputQuad" to "ANY",
            "startDate" to d.minusYears(3).format(fmt), "endDate" to d.format(fmt), "btnSearch" to "Search",
        )
        return form.postLarge(def.base + "index.cfm", f.joinToString("&") { enc(it.first) + "=" + enc(it.second) }, "application/x-www-form-urlencoded", CAP)
    }

    /** Philadelphia: the short query the site answers (a long empty one returned 503): the name word, and the street word when there is one. */
    internal fun listUrl(t: Pair<*, *>): String =
        def.base + "search.cfm?1=1&kw1=" + enc(t.first as String) + "&rel1=F.organization_facility" + (t.second?.let { "&kw2=" + enc(it as String) + "&rel2=F.address_full_facility" } ?: "")

    // ---- Philadelphia ----

    internal fun phlPlaces(html: String): List<Place> = PHL_ROW.findAll(html).map { m ->
        Place(m.groupValues[1], htmlText(m.groupValues[2]), htmlText(m.groupValues[3]), emptyList())
    }.toList()

    private suspend fun phlRecord(p: Place): InspectionRecord? {
        val blocks = phlInspections(http.get(def.base + "estab.cfm?facilityID=" + enc(p.id)) ?: return null)
        if (blocks.isEmpty()) return null
        val entries = blocks.mapIndexed { i, b ->
            val n = count(b.second.size, "violation")
            val text = if (i == 0 && b.second.isNotEmpty()) n + ": " + b.second.take(3).joinToString("; ") + (if (b.second.size > 3) "; and ${b.second.size - 3} more" else "") else n
            InspectionEntry(b.first, text, null, b.second.size)
        }
        val head = count(blocks[0].second.size, "violation")
        return InspectionRecord(def.authority, null, head, head, null, blocks[0].first, entries, def.base + "estab.cfm?facilityID=" + enc(p.id), null, "COUNT")
    }

    /** Each inspection of a facility page, newest first: its date and the violation lines (the authority's code in brackets, then its comment). */
    internal fun phlInspections(html: String): List<Pair<String, List<String>>> {
        val at = Regex("""Inspection Date:</b>""").findAll(html).map { it.range.first }.toList()
        return at.mapIndexedNotNull { i, s ->
            val block = html.substring(s, at.getOrNull(i + 1) ?: html.length)
            val day = slashDay(block.substringBefore("<br", "")) ?: return@mapIndexedNotNull null
            day to PHL_VIOLATION.findAll(block).map { htmlText(it.groupValues[1]) }.filter { it.isNotEmpty() }.map { v ->
                val m = Regex("""^(\d+)\s*-?\s*(.*)$""").find(v)
                (if (m != null && m.groupValues[2].isNotEmpty()) "(${m.groupValues[1]}) ${m.groupValues[2]}" else v).take(160)
            }.toList()
        }.sortedByDescending { it.first }
    }

    // ---- Washington DC ----

    internal fun dcPlaces(html: String): List<Place> {
        val heads = DC_HEAD.findAll(html).toList()
        return heads.mapIndexed { i, h ->
            val seg = html.substring(h.range.last, heads.getOrNull(i + 1)?.range?.first ?: html.length)
            val visits = DC_VISIT.findAll(seg).mapNotNull { v ->
                val text = htmlText(v.groupValues[2])
                val d = DC_DATE.find(text.substringAfter(':')) ?: return@mapNotNull null
                val month = MONTHS.indexOf(d.groupValues[1].lowercase().take(3)) + 1
                if (month == 0) return@mapNotNull null
                Visit("%s-%02d-%02d".format(java.util.Locale.ROOT, d.groupValues[3], month, d.groupValues[2].toInt()), text.substringBefore(':').trim().ifEmpty { null }, v.groupValues[1].replace("&amp;", "&"))
            }.toList()
            Place(h.groupValues[1], htmlText(h.groupValues[2]), htmlText(h.groupValues[3]), visits)
        }
    }

    private suspend fun dcRecord(p: Place, used: Int): InspectionRecord? {
        val visits = p.visits.sortedByDescending { it.date }
        val newest = visits.firstOrNull() ?: return null
        var left = 3 - used
        val counts = HashMap<String, Int>()
        suspend fun fetch(v: Visit) {
            if (left <= 0 || v.report == null) return
            left--
            val href = v.report.removePrefix("../").removePrefix("/")
            val n = try { priority(http.get(def.base + href)) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            if (n != null) counts[v.date + v.report] = n
        }
        fetch(newest)
        // a follow-up only lists what was still open: the last full visit is read as well while a request is left
        if (newest.type.equals("Follow-up", true)) visits.firstOrNull { !it.type.equals("Follow-up", true) }?.let { fetch(it) }
        val entries = visits.map { v ->
            val label = (v.type?.let { "$it inspection" } ?: "Inspection")
            InspectionEntry(v.date, counts[v.date + v.report]?.let { "$label: ${count(it, "priority violation").replaceFirstChar { c -> c.lowercase() }}" } ?: label, null, null)
        }
        val head = entries[0].result
        return InspectionRecord(def.authority, null, head, head, null, newest.date, entries, def.base + "index.cfm?a=Inspections&permitID=" + enc(p.id), null, "COUNT")
    }

    /** The priority violations of a report page (its first number is the count; the next two are corrected on site and repeat). */
    internal fun priority(html: String?): Int? = html?.let { DC_PRIORITY.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    companion object {
        const val CAP = 1_500_000L
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val PHL_ROW = Regex("""facilityID=([0-9A-Fa-f-]+)"><b>(.*?)</b></a>(.*?)Last Inspection Date""", RegexOption.DOT_MATCHES_ALL)
        private val PHL_VIOLATION = Regex("""<div style="background-color:#EFEFEF;padding:5px;">(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
        private val DC_HEAD = Regex("""<h3><a href="\?a=inspections&(?:amp;)?permitID=(\d+)">(.*?)</a></h3>\s*(.*?)<br""", RegexOption.DOT_MATCHES_ALL)
        private val DC_VISIT = Regex("""href="([^"]*_paper_food_inspection_report\.cfm\?inspectionID=\d+[^"]*)"[^>]*>([^<]+)</a>""")
        private val DC_DATE = Regex("""([A-Za-z]{3,9})\s+(\d{1,2}),\s*(\d{4})""")
        private val DC_PRIORITY = Regex("""<b>Priority</b>\s*Violations</td>\s*<td[^>]*>\s*(?:&nbsp;)?\s*(\d+)""")
    }
}

/** The sources of this file for the catalog. */
internal fun usCitySources(http: InspectionHttp): List<FoodInspectionSource> = listOf(MaricopaSource(http)) + HiSites.all.map { HealthInspectionsSource(it, http) }
