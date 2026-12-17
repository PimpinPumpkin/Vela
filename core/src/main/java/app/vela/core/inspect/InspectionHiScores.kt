package app.vela.core.inspect

import app.vela.core.model.LatLng

/*
 * sp-hyg-b1-1206: the scored sites of the healthinspections.us family (ColdFusion, the vendor of the Philadelphia and Washington DC readers in InspectionUsCities.kt), first San
 * Antonio, Texas. Philadelphia's pages carry violations and no score and key their facilities by `facilityID`; these sites key permits by `licenseID` and print a 0 to 100 score
 * per visit, so they have their own small reader beside the existing one. A search is a plain GET (house number and one street word); the permit page lists each visit with
 * its date and score. No coordinates anywhere, so a place matches on name plus street address through the matcher, and many San Antonio permits stand under the owner's or the
 * hotel's name, which the matcher rightly refuses. Two requests per place.
 */
internal class HsDef(val id: String, val authority: String, val base: String, val box: List<Double>)

internal object HsSites {
    val all = listOf(
        // San Antonio Metropolitan Health District: the city's OpenStreetMap extent; every score is shown neutral (the site's own pass or fail line was never read off it, sp-hyg-b2-1206)
        HsDef("us-tx-sanantonio", "San Antonio Metropolitan Health District (Texas)", "https://sanantonio-tx.healthinspections.us/san%20antonio/", listOf(29.20, -98.80, 29.75, -98.27)),
    )
}

internal class HealthScoresSource(private val def: HsDef, private val http: InspectionHttp, private val today: () -> java.time.LocalDate = { java.time.LocalDate.now() }) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3])

    internal class Entry(val key: String, val name: String, val address: String)

    internal class Visit(val date: String, val score: Int)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val (number, word) = query(address) ?: return null
        val entries = entries(http.get(searchUrl(number, word)) ?: return null)
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), entries.map { Premises(it.name, it.address, Double.NaN, Double.NaN, it.key) }) ?: return null
        return record(p.key, visits(http.get(def.base + "estab.cfm?licenseID=" + enc(p.key)) ?: return null))
    }

    /** House number and the first street word that is no direction or street type ("203 S St Mary's St" asks "203" and "Marys"); null when the address has no number. */
    internal fun query(address: String?): Pair<String, String>? {
        val head = address?.let { InspectionMatcher.stripUnit(it) }?.substringBefore(',')?.replace(UNIT_TAIL, "")?.trim() ?: return null
        val words = head.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val at = words.indexOfFirst { it.first().isDigit() }
        if (at < 0) return null
        val number = words[at].filter { it.isDigit() }.trimStart('0').ifEmpty { return null }
        val rest = (words.drop(at + 1) + words.take(at)).map { it.replace("'", "").replace("’", "").trim('.', ',') }
        val word = rest.firstOrNull { w -> w.length > 1 && w.lowercase() !in DIRECTIONS && w.lowercase() !in TYPES } ?: return null
        return number to word
    }

    internal fun searchUrl(number: String, word: String): String {
        val fmt = java.time.format.DateTimeFormatter.ofPattern("MM/dd/yyyy", java.util.Locale.ROOT)
        val d = today()
        return def.base + "search.cfm?1=1&sd=" + d.minusYears(5).format(fmt) + "&ed=" + d.format(fmt) + "&kw1=" + enc(number) + "&kw2=" + enc(word) +
            "&kw3=&rel1=A.address_full_core&rel2=A.address_full_core&rel3=L.licenseName&zc=&dtRng=NO&pre=similar&smoking=all"
    }

    /** The permits of a search reply: licence id, name, and the two address lines. */
    internal fun entries(html: String): List<Entry> = ENTRY.findAll(html).map { m ->
        Entry(m.groupValues[1], htmlText(m.groupValues[2]), htmlText(m.groupValues[3]) + ", " + htmlText(m.groupValues[4]).replace(" ,", ","))
    }.toList()

    /** The visits of a permit page, newest first. */
    internal fun visits(html: String): List<Visit> = VISIT.findAll(html).mapNotNull { m ->
        val d = SLASH.find(m.groupValues[1]) ?: return@mapNotNull null
        Visit("%s-%02d-%02d".format(java.util.Locale.ROOT, d.groupValues[3], d.groupValues[1].toInt(), d.groupValues[2].toInt()), m.groupValues[2].toIntOrNull() ?: return@mapNotNull null)
    }.sortedByDescending { it.date }.toList()

    /** No score is a verdict: the site prints the number and the pass line was never verified on it, so every row is neutral. */
    internal fun status(@Suppress("UNUSED_PARAMETER") score: Int): InspectionStatus? = null

    internal fun text(score: Int) = "Inspection score $score of 100"

    internal fun record(key: String, visits: List<Visit>): InspectionRecord? {
        val top = visits.firstOrNull() ?: return null
        val headline = text(top.score)
        return InspectionRecord(
            def.authority, null, headline, headline, null, top.date, visits.map { InspectionEntry(it.date, text(it.score), null, null) },
            def.base + "estab.cfm?licenseID=" + enc(key), null, "COUNT",
        )
    }

    companion object {
        private val DIRECTIONS = setOf("n", "s", "e", "w", "ne", "nw", "se", "sw", "north", "south", "east", "west")
        private val TYPES = setOf("st", "street", "ave", "avenue", "rd", "road", "blvd", "boulevard", "dr", "drive", "ln", "lane", "ct", "court", "pl", "place", "cir", "circle", "pkwy", "parkway", "hwy", "highway", "way", "trl", "trail")
        private val UNIT_TAIL = Regex("""\s+(?:#|ste\b|suite\b|unit\b|apt\b|bldg\b|building\b|fl\b|floor\b).*$""", RegexOption.IGNORE_CASE)
        private val SLASH = Regex("""(\d{1,2})/(\d{1,2})/(\d{4})""")
        private val ENTRY = Regex(
            """<a href="estab\.cfm\?licenseID=(\d+)"><b>(.*?)</b></a>(?:(?!<a href="estab).)*?<div style="margin-bottom:10px;">(.*?)<br\s*/>(.*?)</div>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val VISIT = Regex("""<b>Date:</b>\s*(\d{1,2}/\d{1,2}/\d{4})\s*<br\s*/>\s*<b>Score</b>\s*(\d{1,3})""", RegexOption.DOT_MATCHES_ALL)
    }
}

/** The sources of this file for the catalog. */
internal fun hiScoreSources(http: InspectionHttp): List<FoodInspectionSource> = HsSites.all.map { HealthScoresSource(it, http) }
