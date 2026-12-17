package app.vela.core.inspect

import app.vela.core.model.LatLng
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Hong Kong, Food and Environmental Hygiene Department: the list of food premises whose licenses were suspended under the Demerit Points System (one HTML table
 * on fehd.gov.hk, 7 to 30 day suspensions of the last year, English addresses, shop signs in English or Chinese). A CLOSED_BY_ORDER list: a premises that is not
 * on it shows no row, because its absence says nothing. One GET of the 18 KB page per place (the parsed list is kept for ten minutes), only inside Hong Kong.
 * The shop sign and the street and house number must both agree through [InspectionMatcher]; a premises on the list whose suspension has not started yet
 * shows nothing. The list of cancelled licenses is not read: a cancelled premises no longer trades. The row is CLOSED while the suspension runs, then FAIL
 * ("reopened"), with the dates.
 */
internal class FehdSuspensionSource(
    private val http: InspectionHttp,
    private val today: () -> LocalDate = { LocalDate.now(java.time.ZoneId.of("Asia/Hong_Kong")) },
) : FoodInspectionSource {
    override val id = "hk-fehd-dps"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 22.15, 113.82, 22.57, 114.45)

    internal class Row(val type: String, val address: String, val sign: String, val from: LocalDate, val to: LocalDate)

    @Volatile private var cached: Pair<Long, List<Row>>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val addr = address ?: return null
        val rows = list() ?: return null
        val now = today()
        val started = rows.filter { !it.from.isAfter(now) }
        // house number and street, as every other source
        val street = streetPart(addr)
        if (street != null) {
            val cands = started.mapNotNull { r -> streetPart(r.address)?.let { Premises(r.sign, it, Double.NaN, Double.NaN, "") to r } }
            val p = InspectionMatcher.match(name, street, LatLng(lat, lng), cands.map { it.first }) ?: return null
            return toRecord(cands.first { it.first === p }.second, now)
        }
        // a house number that is not on the list is another outlet; the map often gives a Hong Kong place its street and district but no house number ("Reclamation Street, Yau Ma Tei"): then the same business on the same
        // street and in the same district, once on the list
        val st = streetName(addr) ?: return null
        val same = started.filter { r -> sameStreet(st, r.address) && inSameArea(addr, r.address) && InspectionMatcher.sameBusiness(name, r.sign) }
        val one = same.distinctBy { it.sign to it.address }.singleOrNull() ?: return null
        InspectionMatcher.noteMatch(name, one.sign, one.address, "street")
        return toRecord(one, now)
    }

    private suspend fun list(): List<Row>? {
        cached?.let { (at, rows) -> if (System.currentTimeMillis() - at < 600_000) return rows }
        val html = http.get(URL) ?: return null
        val rows = parse(html)
        if (rows.isEmpty()) throw InspectionFetchException("no rows")
        cached = System.currentTimeMillis() to rows
        return rows
    }

    internal fun parse(html: String): List<Row> =
        Regex("<tr\\s*>(.*?)</tr>", RegexOption.DOT_MATCHES_ALL).findAll(html).mapNotNull { m ->
            val cells = Regex("<td\\s*>(.*?)</td>", RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[1]).map { htmlText(it.groupValues[1]) }.toList()
            if (cells.size < 5) return@mapNotNull null
            val days = Regex("(\\d{2}-\\d{2}-\\d{4})").findAll(cells[4]).map { LocalDate.parse(it.value, DAY) }.toList()
            if (days.size < 2) return@mapNotNull null
            Row(cells[1], cells[2], cells[3], days[0], days[1])
        }.toList()

    internal fun toRecord(r: Row, now: LocalDate): InspectionRecord {
        val running = !now.isAfter(r.to)
        val status = if (running) InspectionStatus.CLOSED else InspectionStatus.FAIL
        val text = "License suspended on ${r.from} until ${r.to}" + if (running) "" else ", reopened"
        return InspectionRecord(
            "Food and Environmental Hygiene Department (FEHD), Demerit Points System", status, text, text, null, r.from.toString(),
            listOf(InspectionEntry(r.from.toString(), text, status, null)), PAGE, null, "CLOSED_BY_ORDER",
        )
    }

    companion object {
        const val URL = "https://www.fehd.gov.hk/english/licensing/list_premises_suspended.html"
        const val PAGE = "https://www.fehd.gov.hk/english/licensing/list_premises_dps.html"
        private val DAY = DateTimeFormatter.ofPattern("dd-MM-yyyy")
        private val NUMBERED = Regex("^(?:No\\.?\\s*)?\\d+[A-Za-z]?(?:-\\d+[A-Za-z]?)?\\s+[A-Za-z]", RegexOption.IGNORE_CASE)

        private val HAO_FIRST = Regex("^(\\d+[A-Za-z]?(?:-\\d+[A-Za-z]?)?)號\\s*([A-Za-z].*)$")
        private val HAO_ONLY = Regex("^(\\d+[A-Za-z]?(?:-\\d+[A-Za-z]?)?)號$")
        private val STREETY = Regex("(?i)\\b(St|Street|Rd|Road|Ave|Avenue|Ln|Lane|Path|Dr|Drive|Terrace|Sq|Square|Blvd|Place|Pl)\\.?$")

        private val ABBREV = mapOf("st" to "street", "rd" to "road", "ave" to "avenue", "ln" to "lane", "dr" to "drive", "pl" to "place", "sq" to "square", "tce" to "terrace")

        /** The street name of an address without its house number ("Reclamation Street" from "Reclamation Street, Yau Ma Tei, Hong Kong"), words folded, "St" spelled out. */
        fun streetName(address: String): String? {
            val part = address.split(',').map { it.trim() }.firstOrNull { STREETY.containsMatchIn(it) } ?: return null
            val words = foldWords(part.replace(Regex("^\\d+[A-Za-z]?(?:-\\d+[A-Za-z]?)?\\s*"), "").replace(Regex("號"), " ")).split(' ').filter { it.isNotEmpty() }.map { ABBREV[it] ?: it }
            return words.joinToString(" ").takeIf { words.size >= 2 }
        }

        /** [listed] (the list's upper-case address) holds the street [name] as whole words. */
        fun sameStreet(name: String, listed: String): Boolean = " " + name + " " in " " + foldWords(listed.replace(',', ' ')).split(' ').filter { it.isNotEmpty() }.joinToString(" ") { ABBREV[it] ?: it } + " "

        /** Some district word or phrase of the map's address (not the city or territory) is in the list's address ("Yau Ma Tei", "Tai Wai", "Mong Kok"). */
        fun inSameArea(address: String, listed: String): Boolean {
            val l = foldWords(listed).let { w -> w + SUB_AREAS.filter { (d, _) -> " $d " in " ${w.replace(',', ' ')} " }.values.flatten().joinToString("") { " , $it" } }
            return address.split(',').map { it.trim() }.filter { p -> p.isNotEmpty() && !STREETY.containsMatchIn(p) && p.none { it.code > 0x2E7F } && foldWords(p) !in SKIP && !p.any { it.isDigit() } }
                .any { foldWords(it).let { a -> a.length >= 4 && " $a " in " ${l.replace(',', ' ')} " } }
        }
        /** Areas a district council covers under their own names: the map says "Tai Wai" where the list says "Sha Tin" (districtcouncils.gov.hk, Sha Tin District: "Boundary: Tai Wai, Sha Tin and Ma On Shan areas"). */
        private val SUB_AREAS = mapOf("sha tin" to listOf("tai wai", "ma on shan"))
        private val SKIP = setOf("hong kong", "kowloon", "new territories", "hong kong island", "hong kong sar china", "china")

        /**
         * The street and house number of a Hong Kong address: "348 Kwun Tong Road" from "Shop 1902A, 19/F, Manulife Place, 348 Kwun Tong Road, Kwun Tong", and from
         * the map's own shapes "143-145號 Tung Choi St" and "On Ping St, 6號" (the map writes the house number with the Chinese counter). Null without one.
         */
        fun streetPart(address: String): String? {
            val parts = address.split(',').map { it.trim().replace(Regex("(?i)^No\\.?\\s*"), "") }
            for ((i, p) in parts.withIndex()) {
                HAO_FIRST.matchEntire(p)?.let { return it.groupValues[1] + " " + it.groupValues[2] }
                if (NUMBERED.containsMatchIn(p)) return p
                if (STREETY.containsMatchIn(p)) parts.getOrNull(i + 1)?.let { n -> HAO_ONLY.matchEntire(n)?.let { return it.groupValues[1] + " " + p } }
            }
            return null
        }
    }
}
