package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.util.scan
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.Locale

/*
 * Australian state and council food hygiene sources beyond Brisbane, City of Sydney and NSW:
 *  - Logan City Council (QLD): Eat Safe Logan 3 to 5 star ratings from the council's public ArcGIS table (~88 KB JSON, cached 7 days, CERTIFIED).
 *  - City of Gold Coast (QLD): Eat Safe Gold Coast 3 to 5 star ratings from the council's ePathway search portal (wildcard search + detail confirmation, CERTIFIED).
 *  - Western Australia Department of Health: rolling 24-month Food Offenders Register (38 KB HTML table, cached 24 hours, PENALTY).
 *  - Safe Food Victoria: rolling 12-month Food Safety Register of Convictions (122 KB HTML table, cached 24 hours, PENALTY).
 *  - SA Health (South Australia): rolling 24-month Food Prosecution Register (54 KB HTML page, cached 24 hours, PENALTY).
 *
 * Conviction registers never read or retain individual offenders' personal names, only business trade names, street addresses, dates and official links.
 */

private val AU_POST = Regex("(?<!\\d)\\d{4}(?!\\d)")
private val AU_RANGE = Regex("(\\d+)\\s*[-\\u2013]\\s*(\\d+)")
private val AU_LEAD_RANGE = Regex("^(\\D*?)(\\d+[A-Za-z]?)\\s*[-\\u2013]\\s*\\d+[A-Za-z]?(?=\\s)")
private val AU_STATES = setOf("NSW", "QLD", "VIC", "WA", "SA", "TAS", "ACT", "NT")
private val AU_STATE_TOKEN = Regex("\\b(NSW|QLD|VIC|WA|SA|TAS|ACT|NT)\\b", RegexOption.IGNORE_CASE)

/** Expand a street range ("42-46 Blackwood Rd") to [number] when it lies inside the range, else collapse to the first number. */
internal fun auInRange(street: String, number: Int?): String {
    val clean = InspectionMatcher.stripUnit(street.trim())
    val m = AU_RANGE.find(clean) ?: return clean
    val lo = m.groupValues[1].toIntOrNull() ?: return clean
    val hi = m.groupValues[2].toIntOrNull() ?: return clean
    if (hi < lo || hi - lo > 80) return clean
    val picked = if (number != null && number in lo..hi) number else lo
    return clean.replaceRange(m.range, picked.toString())
}

/** Collapse a street range on the queried address to its first number so the matcher extracts a clean street key. */
internal fun auNormalizeAddress(address: String): String =
    AU_LEAD_RANGE.replaceFirst(InspectionMatcher.stripUnit(address.trim()), "$1$2")

/** True when [address] names [wantState] or names no conflicting Australian state. */
internal fun auStateAllowed(address: String, wantState: String): Boolean {
    val found = AU_STATE_TOKEN.findAll(address).map { it.groupValues[1].uppercase(Locale.ROOT) }.toSet()
    return found.isEmpty() || wantState in found || found.none { it in AU_STATES }
}

/** Last 4-digit Australian postcode in [address], or null. */
internal fun auPostcode(address: String): String? = AU_POST.findAll(address).lastOrNull()?.value

/** Suburb before an Australian state code ("Surfers Paradise QLD 4217" -> "Surfers Paradise"), or null. */
internal fun auSuburbOf(address: String, state: String): String? {
    val re = Regex("\\b$state\\b", RegexOption.IGNORE_CASE)
    val part = address.split(',').map { it.trim() }.firstOrNull { re.containsMatchIn(it) } ?: return null
    return part.replace(re, "|").substringBefore('|').trim().takeIf { it.length >= 3 && it.none { c -> c.isDigit() } }
}

/** True when [listedSuburb] appears in [address] (folded words), or [listedSuburb] is blank. */
internal fun auSuburbAgrees(address: String, listedSuburb: String): Boolean {
    val sub = foldWords(listedSuburb).replace(Regex("[^a-z0-9 ]"), "").trim()
    if (sub.isEmpty()) return true
    val hay = " " + foldWords(address).replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim() + " "
    return " $sub " in hay
}

private val AU_MONTHS = mapOf(
    "jan" to 1, "january" to 1, "feb" to 2, "february" to 2, "mar" to 3, "march" to 3,
    "apr" to 4, "april" to 4, "may" to 5, "jun" to 6, "june" to 6, "jul" to 7, "july" to 7,
    "aug" to 8, "august" to 8, "sep" to 9, "sept" to 9, "september" to 9, "oct" to 10, "october" to 10,
    "nov" to 11, "november" to 11, "dec" to 12, "december" to 12,
)
private val AU_TEXT_DATE = Regex("(\\d{1,2})\\s+([A-Za-z]+)\\s+(\\d{4})")
private val AU_DMY_DATE = Regex("(\\d{1,2})/(\\d{1,2})/(\\d{4})")

/** Parse "21 Sep 2026", "21 July 2025" or "27/11/2026" to "yyyy-MM-dd". */
internal fun auParseDate(s: String?): String? {
    if (s.isNullOrBlank()) return null
    AU_DMY_DATE.find(s)?.let { m ->
        val d = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        val y = m.groupValues[3].toIntOrNull() ?: return null
        if (mo in 1..12 && d in 1..31) return "%04d-%02d-%02d".format(Locale.ROOT, y, mo, d)
    }
    AU_TEXT_DATE.find(s)?.let { m ->
        val d = m.groupValues[1].toIntOrNull() ?: return null
        val mo = AU_MONTHS[m.groupValues[2].lowercase(Locale.ROOT)] ?: return null
        val y = m.groupValues[3].toIntOrNull() ?: return null
        if (d in 1..31) return "%04d-%02d-%02d".format(Locale.ROOT, y, mo, d)
    }
    return null
}

private val EAT_SAFE_LABELS = mapOf(5 to "Excellent", 4 to "Very Good", 3 to "Good")

/**
 * Logan City Council (Queensland, Australia): Eat Safe Logan 3 to 5 star ratings from the council's public ArcGIS table.
 * Positive-only CERTIFIED list (businesses rated below 3 stars show "Rating Not Displayed" and are excluded). One GET
 * reads all rated rows (~88 KB JSON) and caches the parsed list for 7 days.
 */
internal class LoganEatSafeSource(
    private val http: InspectionHttp,
    private val clock: () -> Long = System::currentTimeMillis,
) : FoodInspectionSource {
    override val id = "au-qld-logan"

    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, -27.95, 152.80, -27.55, 153.36)

    internal class Row(val name: String, val street: String, val suburb: String, val stars: Int)

    @Volatile private var cached: Pair<Long, List<Row>>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val rawAddr = address ?: return null
        if (!auStateAllowed(rawAddr, "QLD")) return null
        val normAddr = auNormalizeAddress(rawAddr)
        val key = InspectionMatcher.addressKey(normAddr) ?: return null
        val num = key.first.toIntOrNull()
        val rows = list() ?: return null
        val pool = rows.filter { auSuburbAgrees(rawAddr, it.suburb) }
        if (pool.isEmpty()) return null
        val cands = pool.mapIndexed { i, r -> Premises(r.name, "${auInRange(r.street, num)}, ${r.suburb}", Double.NaN, Double.NaN, i.toString()) }
        val p = InspectionMatcher.match(name, normAddr, LatLng(lat, lng), cands) ?: return null
        return toRecord(pool[p.key.toInt()])
    }

    override suspend fun preload() { list() }

    private suspend fun list(): List<Row>? {
        val now = clock()
        cached?.let { (at, rows) -> if (now - at in 0 until TTL_MS) return rows }
        val body = http.get(URL) ?: return null
        val rows = parse(body)
        if (rows.isEmpty()) throw InspectionFetchException("no rows")
        cached = now to rows
        return rows
    }

    internal fun parse(body: String): List<Row> {
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        } ?: throw InspectionFetchException("bad json")
        val features = (root["features"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        return features.mapNotNull { f ->
            val a = f["attributes"] as? JsonObject ?: return@mapNotNull null
            val name = a.str("FoodStoreName") ?: return@mapNotNull null
            val stars = a.str("StarRating")?.trim()?.toIntOrNull()?.takeIf { it in 3..5 } ?: return@mapNotNull null
            val rawAddr = a.str("PropertyAddress") ?: return@mapNotNull null
            val street = streetLine(rawAddr) ?: return@mapNotNull null
            val suburb = a.str("PropertySuburb").orEmpty()
            Row(name, street, suburb, stars)
        }
    }

    internal fun toRecord(r: Row): InspectionRecord {
        val label = EAT_SAFE_LABELS.getValue(r.stars)
        val text = "Eat Safe rating: ${r.stars} stars ($label)"
        return InspectionRecord(
            AUTHORITY, InspectionStatus.PASS, label, text, r.stars.toString(), "",
            listOf(InspectionEntry("", text, InspectionStatus.PASS, null)), PAGE, null, "CERTIFIED",
        )
    }

    companion object {
        const val URL = "https://services5.arcgis.com/ZUCWDRj8F77Xo351/ArcGIS/rest/services/Granicus%20Tables%20v3/FeatureServer/3/query?where=StarRating+NOT+LIKE+%27%25Not%25%27&outFields=FoodStoreName,PropertyAddress,PropertySuburb,StarRating&resultRecordCount=2000&f=json"
        const val PAGE = "https://www.logan.qld.gov.au/business-and-investment/licensing/food-business/eat-safe-logan/star-ratings"
        const val AUTHORITY = "Logan City Council, Eat Safe Logan"
        const val TTL_MS = 7L * 24 * 3600 * 1000

        /** Pick the street line with a house number from multi-line addresses ("LOGAN PLAZA\\r92-102 Chambers Flat Road"). */
        internal fun streetLine(raw: String): String? {
            val lines = raw.split(Regex("[\\r\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }
            return lines.firstOrNull { it.any(Char::isDigit) } ?: lines.firstOrNull()
        }
    }
}

/**
 * City of Gold Coast (Queensland, Australia): Eat Safe Gold Coast 3 to 5 star ratings from the council's public ePathway
 * register. A lookup opens the search form, submits a wildcard query by name word and suburb, and reads at most two matching
 * detail views to confirm the exact street number and street before returning a CERTIFIED row.
 */
internal class GoldCoastEatSafeSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "au-qld-goldcoast"

    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, -28.20, 153.15, -27.70, 153.56)

    internal class SummaryRow(val detailPath: String, val name: String, val street: String, val suburb: String, val stars: Int)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val rawAddr = address ?: return null
        if (!auStateAllowed(rawAddr, "QLD")) return null
        val normAddr = auNormalizeAddress(rawAddr)
        val addrKey = InspectionMatcher.addressKey(normAddr) ?: return null
        val num = addrKey.first.toIntOrNull()
        val form = http as? InspectionForm ?: return null
        val word = queryWord(name) ?: return null

        val formHtml = http.get(START_URL) ?: return null
        val action = parseFormAction(formHtml) ?: return null
        val postUrl = BASE + action
        val summaryReferer = BASE + action.replace("EnquirySearch.aspx", "EnquirySummaryView.aspx")
        val suburb = auSuburbOf(rawAddr, "QLD")
        val payload = buildPostBody(formHtml, "*$word*", suburb?.let { "*$it*" })
        val summaryHtml = form.post(postUrl, payload, "application/x-www-form-urlencoded") ?: return null

        val rows = parseSummary(summaryHtml)
            .filter { r ->
                InspectionMatcher.sameBusiness(name, r.name) &&
                    streetWordAgrees(addrKey.second, r.street) &&
                    auSuburbAgrees(rawAddr, r.suburb)
            }
            .sortedByDescending { InspectionMatcher.nameSimilarity(name, it.name) }
            .take(MAX_DETAILS)
        InspectionMatcher.lastCandidates = rows.size
        for (r in rows) {
            val detailUrl = BASE + r.detailPath
            val referer = DETAIL_ERB.find(r.detailPath)?.groupValues?.get(1)?.let { "${BASE}EnquirySummaryView.aspx?EnquiryListId=111&ERB=$it" } ?: summaryReferer
            val detailHtml = form.getWith(detailUrl, mapOf("Referer" to referer)) ?: continue
            val loc = parseDetailLocation(detailHtml) ?: continue
            if (InspectionMatcher.sameAddress(normAddr, auInRange(loc, num))) {
                InspectionMatcher.noteMatch(name, r.name, loc, "address")
                return toRecord(r)
            }
        }
        return null
    }

    internal fun queryWord(name: String): String? =
        partWords(name).filter { it.length >= 3 && it.all { c -> c.isLetterOrDigit() } }.maxByOrNull { it.length }

    internal fun parseFormAction(html: String): String? =
        FORM_ACTION.find(html)?.groupValues?.get(1)?.let { htmlText(it) }?.removePrefix("./")?.takeIf { "EnquirySearch.aspx" in it }

    internal fun buildPostBody(formHtml: String, nameWildcard: String, locationWildcard: String?): String {
        val pairs = ArrayList<Pair<String, String>>()
        for (m in HIDDEN_INPUT.scan(formHtml)) {
            val tag = m.value
            val n = ATTR_NAME.find(tag)?.groupValues?.get(1) ?: continue
            val v = ATTR_VALUE.find(tag)?.groupValues?.get(1)?.let { unescapeHtml(it) }.orEmpty()
            pairs.add(n to v)
        }
        pairs.add(FIELD_NAME to nameWildcard)
        if (!locationWildcard.isNullOrBlank()) pairs.add(FIELD_LOC to locationWildcard)
        pairs.add(BTN_SEARCH to "Search")
        return pairs.joinToString("&") { (k, v) -> java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8") }
    }

    internal fun parseSummary(html: String): List<SummaryRow> =
        SUMMARY_ROW.scan(html).mapNotNull { m ->
            val inner = m.groupValues[1]
            val cells = CELL.findAll(inner).map { it.groupValues[1] }.toList()
            if (cells.size < 5) return@mapNotNull null
            val detail = DETAIL_HREF.find(cells[0])?.groupValues?.get(1)?.let { unescapeHtml(it) } ?: return@mapNotNull null
            val name = htmlText(cells[0]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val street = htmlText(cells[1]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val suburb = htmlText(cells[2])
            val stars = STAR_TEXT.find(htmlText(cells[4]))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 3..5 } ?: return@mapNotNull null
            SummaryRow(detail, name, street, suburb, stars)
        }.toList()

    internal fun parseDetailLocation(html: String): String? =
        DETAIL_LOC.find(html)?.groupValues?.get(1)?.let { htmlText(it) }?.takeIf { it.isNotEmpty() }

    private fun streetWordAgrees(wantStreetWord: String, listedStreet: String): Boolean {
        val first = foldWords(listedStreet).split(Regex("[^a-z0-9]+")).firstOrNull { it.length > 1 } ?: return false
        return first == wantStreetWord
    }

    internal fun toRecord(r: SummaryRow): InspectionRecord {
        val label = EAT_SAFE_LABELS.getValue(r.stars)
        val text = "Eat Safe rating: ${r.stars} stars ($label)"
        return InspectionRecord(
            AUTHORITY, InspectionStatus.PASS, label, text, r.stars.toString(), "",
            listOf(InspectionEntry("", text, InspectionStatus.PASS, null)), PAGE, null, "CERTIFIED",
        )
    }

    companion object {
        const val BASE = "https://cogc.cloud.infor.com/ePathway/epthprod/Web/GeneralEnquiry/"
        const val START_URL = "${BASE}ExternalRequestBroker.aspx?Module=EGECRG&Class=CRG04&TYPE=CRG04"
        const val PAGE = "https://www.goldcoast.qld.gov.au/Invest-do-business/Business-regulation/Eat-Safe-Gold-Coast"
        const val AUTHORITY = "City of Gold Coast, Eat Safe Gold Coast"
        const val MAX_DETAILS = 2
        private const val FIELD_NAME = "ctl00\$MainBodyContent\$mGeneralEnquirySearchControl\$mTabControl\$mDynamicEnquirySearchControl\$fromSearchField_1"
        private const val FIELD_LOC = "ctl00\$MainBodyContent\$mGeneralEnquirySearchControl\$mTabControl\$mDynamicEnquirySearchControl\$fromSearchField_2"
        private const val BTN_SEARCH = "ctl00\$MainBodyContent\$mGeneralEnquirySearchControl\$mSearchButton"
        private val FORM_ACTION = Regex("""<form[^>]*action=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val HIDDEN_INPUT = Regex("""<input[^>]*type=["']hidden["'][^>]*>""", RegexOption.IGNORE_CASE)
        private val ATTR_NAME = Regex("""name=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val ATTR_VALUE = Regex("""value=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        private val SUMMARY_ROW = Regex("""<tr[^>]*class=["'](?:Alternate)?ContentPanel["'][^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val CELL = Regex("""<td[^>]*>(.*?)</td>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val DETAIL_HREF = Regex("""href=["'](EnquiryDetailView\.aspx\?[^"']+)["']""", RegexOption.IGNORE_CASE)
        private val DETAIL_ERB = Regex("""\bERB=(\d+)""", RegexOption.IGNORE_CASE)
        private val STAR_TEXT = Regex("""([345])\s*star""", RegexOption.IGNORE_CASE)
        private val DETAIL_LOC = Regex("""Location</span>\s*<td[^>]*>\s*<div[^>]*>(.*?)</div>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
}

/** Shared representation for Australian state food-conviction registers (WA, VIC, SA). Never stores personal names. */
internal class AuConvictionRow(
    val name: String,
    val address: String,
    val postcode: String?,
    val date: String,
    val url: String,
    val detail: String? = null,
)

internal abstract class AuConvictionRegisterSource(
    private val http: InspectionHttp,
    private val clock: () -> Long,
) : FoodInspectionSource {
    protected abstract val stateCode: String
    protected abstract val url: String
    protected abstract val authority: String
    protected abstract val page: String
    protected abstract val box: List<Double>

    internal abstract fun parse(html: String): List<AuConvictionRow>

    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, box[0], box[1], box[2], box[3])

    @Volatile private var cached: Pair<Long, List<AuConvictionRow>>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val rawAddr = address ?: return null
        if (!auStateAllowed(rawAddr, stateCode)) return null
        val normAddr = auNormalizeAddress(rawAddr)
        val addrKey = InspectionMatcher.addressKey(normAddr) ?: return null
        val num = addrKey.first.toIntOrNull()
        val post = auPostcode(rawAddr)
        val rows = list() ?: return null
        val pool = rows.filter { r -> post == null || r.postcode == null || r.postcode == post }
        if (pool.isEmpty()) return null
        val cands = pool.mapIndexed { i, r -> Premises(r.name, auInRange(r.address, num), Double.NaN, Double.NaN, i.toString()) }
        val p = InspectionMatcher.match(name, normAddr, LatLng(lat, lng), cands) ?: return null
        return toRecord(pool[p.key.toInt()])
    }

    override suspend fun preload() { list() }

    private suspend fun list(): List<AuConvictionRow>? {
        val now = clock()
        cached?.let { (at, rows) -> if (now - at in 0 until TTL_MS) return rows }
        val html = http.get(url) ?: return null
        val rows = parse(html)
        cached = now to rows
        return rows
    }

    internal fun toRecord(r: AuConvictionRow): InspectionRecord {
        val text = "Convicted of a food safety offense"
        val entryText = if (r.detail.isNullOrBlank()) text else "$text (${r.detail})"
        return InspectionRecord(
            authority, null, text, text, null, r.date,
            listOf(InspectionEntry(r.date, entryText, null, null)), r.url, null, "PENALTY",
        )
    }

    companion object {
        const val TTL_MS = 24L * 3600 * 1000
    }
}

/** Western Australia Department of Health: Food Offenders Register (rolling 24 months, ~38 KB HTML table). */
internal class WaFoodOffendersSource(
    http: InspectionHttp,
    clock: () -> Long = System::currentTimeMillis,
) : AuConvictionRegisterSource(http, clock) {
    override val id = "au-wa-offenders"
    override val stateCode = "WA"
    override val url = URL
    override val authority = "Western Australia Department of Health, Food Offenders Register"
    override val page = URL
    override val box = listOf(-35.2, 112.9, -13.6, 129.0)

    override fun parse(html: String): List<AuConvictionRow> {
        val table = TABLE.find(html)?.value ?: return emptyList()
        return ROW.scan(table).mapNotNull { m ->
            val cells = CELL.findAll(m.groupValues[1]).map { it.groupValues[1] }.toList()
            if (cells.size < 4) return@mapNotNull null
            val date = auParseDate(htmlText(cells[0])) ?: return@mapNotNull null
            val link = LINK.find(cells[1]) ?: return@mapNotNull null
            val href = unescapeHtml(link.groupValues[1]).trim()
            val fullUrl = when {
                href.startsWith("http") -> href
                href.startsWith("/") -> "https://www.health.wa.gov.au$href"
                else -> URL
            }
            val name = PDF_TAG.replace(htmlText(link.groupValues[2]), "").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val addr = htmlText(cells[1].substring(link.range.last + 1)).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            // cells[2] is the convicted person's name and is deliberately ignored
            val council = htmlText(cells[3]).takeIf { it.isNotEmpty() }
            AuConvictionRow(name, addr, auPostcode(addr), date, fullUrl, council)
        }.toList()
    }

    companion object {
        const val URL = "https://www.health.wa.gov.au/Articles/F_I/Food-offenders/Publication-of-names-of-offenders-list"
        private val TABLE = Regex("""<table.*?</table>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ROW = Regex("""<tr[^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val CELL = Regex("""<td[^>]*>(.*?)</td>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val LINK = Regex("""<a[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val PDF_TAG = Regex("""\s*\(PDF[^)]*\)""", RegexOption.IGNORE_CASE)
    }
}

/** Safe Food Victoria: Food Safety Register of Convictions (rolling 12 months, ~122 KB HTML table). */
internal class VicConvictionsSource(
    http: InspectionHttp,
    clock: () -> Long = System::currentTimeMillis,
) : AuConvictionRegisterSource(http, clock) {
    override val id = "au-vic-convictions"
    override val stateCode = "VIC"
    override val url = URL
    override val authority = "Safe Food Victoria, Register of Convictions"
    override val page = URL
    override val box = listOf(-39.2, 140.9, -33.9, 150.1)

    override fun parse(html: String): List<AuConvictionRow> {
        val table = TABLE.find(html)?.value ?: return emptyList()
        return ROW.scan(table).mapNotNull { m ->
            val cells = CELL.findAll(m.groupValues[1]).map { it.groupValues[1] }.toList()
            if (cells.size < 2) return@mapNotNull null
            val name = htmlText(cells[0]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val href = HREF.find(cells[0])?.groupValues?.get(1)?.let { unescapeHtml(it).trim() }
            val fullUrl = when {
                href == null -> URL
                href.startsWith("http") -> href
                href.startsWith("//") -> "https:$href"
                href.startsWith("/") -> "https://www.safefood.vic.gov.au$href"
                else -> URL
            }
            val body = htmlText(cells[1])
            val date = DATE_LINE.find(body)?.groupValues?.get(1)?.let(::auParseDate) ?: return@mapNotNull null
            // Segments are separated by "|", Cyrillic U+04C0 ("Ӏ") or a standalone "I"; keep only the address segment holding "VIC 3xxx"
            val parts = SEP.split(body).map { it.trim() }
            val addr = parts.firstOrNull { VIC_POST.containsMatchIn(it) } ?: return@mapNotNull null
            val convNo = CONV_NO.find(body)?.groupValues?.get(1)?.let { "Conviction #$it" }
            AuConvictionRow(name, addr, auPostcode(addr), date, fullUrl, convNo)
        }.toList()
    }

    companion object {
        const val URL = "https://www.safefood.vic.gov.au/food-safety-register-convictions"
        private val TABLE = Regex("""<table.*?</table>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ROW = Regex("""<tr[^>]*>(.*?)</tr>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val CELL = Regex("""<td[^>]*>(.*?)</td>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val HREF = Regex("""href=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val DATE_LINE = Regex("""Date of conviction:\s*([0-9]{1,2}\s+[A-Za-z]+\s+\d{4})""", RegexOption.IGNORE_CASE)
        private val SEP = Regex("""\s+[|\u04c0I]\s+""")
        private val VIC_POST = Regex("""\bVIC\s+\d{4}\b""", RegexOption.IGNORE_CASE)
        private val CONV_NO = Regex("""Conviction number\s+(\d+)""", RegexOption.IGNORE_CASE)
    }
}

/** SA Health (South Australia): Food Prosecution Register (rolling 24 months, ~54 KB HTML page). */
internal class SaProsecutionsSource(
    http: InspectionHttp,
    clock: () -> Long = System::currentTimeMillis,
) : AuConvictionRegisterSource(http, clock) {
    override val id = "au-sa-prosecutions"
    override val stateCode = "SA"
    override val url = URL
    override val authority = "SA Health, Food Prosecution Register"
    override val page = URL
    override val box = listOf(-38.1, 129.0, -25.9, 141.1)

    override fun parse(html: String): List<AuConvictionRow> {
        val sections = html.split(Regex("""<h2[^>]*>""", RegexOption.IGNORE_CASE)).drop(1)
        return sections.mapNotNull { sec ->
            if (!sec.contains("Address of business", ignoreCase = true)) return@mapNotNull null
            val name = TRADING.find(sec)?.groupValues?.get(1)?.let { htmlText(it) }?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val addr = ADDRESS.find(sec)?.groupValues?.get(1)?.let { htmlText(it) }?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val date = DECISION.find(sec)?.groupValues?.get(1)?.let { auParseDate(htmlText(it)) }
                ?: OFFENCE_DATE.find(sec)?.groupValues?.get(1)?.let { auParseDate(htmlText(it)) }
                ?: return@mapNotNull null
            val council = BROUGHT_BY.find(sec)?.groupValues?.get(1)?.let { htmlText(it) }?.takeIf { it.isNotEmpty() }
            AuConvictionRow(name, addr, auPostcode(addr), date, URL, council)
        }
    }

    companion object {
        const val URL = "https://www.sahealth.sa.gov.au/wps/wcm/connect/public+content/sa+health+internet/about+us/legislation/food+legislation/food+prosecution+register"
        private val TRADING = Regex("""Trading name[^<]*</(?:strong|b)>\s*:\s*(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val ADDRESS = Regex("""Address of business[^<]*</(?:strong|b)>\s*:\s*(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val DECISION = Regex("""Court decision date[^<]*</(?:strong|b)>\s*:\s*(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val OFFENCE_DATE = Regex("""Date of offence[^<]*</(?:strong|b)>\s*:\s*(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val BROUGHT_BY = Regex("""Prosecution brought by[^<]*</(?:strong|b)>\s*:\s*(.*?)</p>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    }
}

/** The Australian expansion sources for the catalog. */
internal fun australiaExtraSources(http: InspectionHttp): List<FoodInspectionSource> = listOf(
    WaFoodOffendersSource(http),
    VicConvictionsSource(http),
    SaProsecutionsSource(http),
    LoganEatSafeSource(http),
    GoldCoastEatSafeSource(http),
)
