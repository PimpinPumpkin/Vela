package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.util.scan

/*
 * sp-foodworld2-1201: sources that need their own page readers (the generic readers cover the open-data feeds). Same light-client rules as the
 * other sources: one search per sheet open, a detail page only for a name match (at most three), capped bodies (InspectionHttp), 6 s timeout,
 * 6 h backoff on 403 or 429. Nothing runs under Low data or offline (the repository gates that).
 */

/**
 * Netherlands, NVWA "Inspectieresultaten" for horeca, craft and retail (food safety, allergens, hygiene, pest control). The platform's own search
 * box finds a business by name and address words; the result list carries the name and the overall verdict, the detail page the address,
 * the dates and the verdict color the authority itself shows (green, yellow, red). "Geen recente gegevens" (no recent data) is no result.
 */
internal class NvwaSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "nl-nvwa"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 50.70, 3.30, 53.60, 7.25) && !inCountry(lat, lng, "BE")

    internal class Hit(val href: String, val name: String, val verdict: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val term = searchTerm(name, address) ?: return null
        val hits = hits(http.get(SEARCH + enc(term)) ?: return null).filter { it.verdict != NO_DATA && InspectionMatcher.sameBusiness(name, it.name) }.take(3)
        val found = ArrayList<Pair<Premises, InspectionRecord>>()
        for (h in hits) {
            val page = http.get(BASE + h.href) ?: continue
            val d = detail(page, h) ?: continue
            found.add(d)
        }
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), found.map { it.first }) ?: return null
        return found.first { it.first === p }.second
    }

    /** The longest name word beside the postcode of the place (the platform searches addresses too), else its city. */
    internal fun searchTerm(name: String, address: String?): String? {
        val word = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.maxByOrNull { it.length } ?: return null
        val post = address?.let { POSTCODE.find(it) }?.let { it.groupValues[1] + it.groupValues[2] }
        val city = address?.substringAfterLast(',', "")?.replace(Regex("[0-9]"), "")?.replace(Regex("\\b[A-Z]{2}\\b"), "")?.trim()?.takeIf { it.length >= 3 }
        return listOfNotNull(word, post ?: city).joinToString(" ")
    }

    internal fun hits(html: String): List<Hit> =
        Regex("<li><h2 class=\"index-title\"><a href=\"([^\"]+)\"[^>]*>([^<]+)</a></h2><p class=\"field-content inspection-result\">([^<]*)</p></li>").scan(html)
            .map { Hit(it.groupValues[1], htmlText(it.groupValues[2]), htmlText(it.groupValues[3])) }.toList()

    internal fun detail(html: String, h: Hit): Pair<Premises, InspectionRecord>? {
        fun field(n: String) = Regex("field--name-field-$n content-item\">([^<]*)<").find(html)?.groupValues?.get(1)?.let { htmlText(it) }
        val street = field("straat-huisnummer") ?: return null
        val addr = street + ", " + listOfNotNull(field("postcode"), field("plaats")).joinToString(" ")
        val concl = Regex("class=\"conclusion testresults ([^\"]*)\"[^>]*>\\s*<div>\\s*<h2>([^<]+)</h2>").find(html) ?: return null
        val colors = concl.groupValues[1].split(' ')
        val status = when {
            "green" in colors -> InspectionStatus.PASS
            "yellow" in colors || "orange" in colors -> InspectionStatus.CONDITIONAL
            "red" in colors -> InspectionStatus.FAIL
            else -> return null
        }
        val date = Regex("<time datetime=\"(\\d{4}-\\d{2}-\\d{2})").scan(html).map { it.groupValues[1] }.maxOrNull() ?: return null
        val word = htmlText(concl.groupValues[2])
        val text = GLOSS[word.lowercase()] ?: word
        val rec = InspectionRecord(
            "Netherlands Food and Consumer Product Safety Authority", status, text, text, null, date,
            listOf(InspectionEntry(date, text, status, null)), BASE + h.href,
        )
        return Premises(h.name, addr, Double.NaN, Double.NaN, h.href) to rec
    }

    companion object {
        const val BASE = "https://openbare-inspectieresultaten.nvwa.nl"
        const val SEARCH = "$BASE/zoekresultaten?keys="
        const val NO_DATA = "Geen recente gegevens"
        private val POSTCODE = Regex("(?<!\\d)(\\d{4})\\s?([A-Za-z]{2})(?![A-Za-z])")
        private val GLOSS = mapOf(
            "voldoet" to "Meets the requirements",
            "verbeterpunten vastgesteld" to "Points for improvement found",
            "voldoet niet" to "Does not meet the requirements",
        )
    }
}

/** The sources of this file for the catalog. */
internal fun world2InspectionSources(http: InspectionHttp): List<FoodInspectionSource> = listOf(NvwaSource(http)) + MhdSites.all.map { MhdSource(it, http) } + HedgehogSites.all.map { HedgehogSource(it, http) } + NovaScotiaSource(http) + HedgerowSites.all.let { defs -> val lists = UnitListCache(); defs.map { HedgerowSource(it, http, lists) } } + AhsSource(http) // sp-cafood-1203
