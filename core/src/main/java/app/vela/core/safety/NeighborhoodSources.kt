package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.time.YearMonth

/**
 * The Netherlands by neighborhood group (wijk, about 3,400 of them), live and keyless: PDOK names the wijk that holds the place, then the Dutch police's own table at Statistics
 * Netherlands (47022NED, registered crimes per wijk and month, https://dataderden.cbs.nl) gives the last 12 published months of the wijk and of the whole country in one request, and
 * the wijk's residents come from 86165NED (key figures 2025). It counts pickpocketing on its own, which the municipal table does not. A place without a wijk, a wijk under
 * [MIN_RESIDENTS] (Schiphol has 75) or a failed request is answered by [base], the municipality.
 * Violence = homicide with attempts, public violence and assault; robbery = street robbery and hold-ups; vehicle = theft of and from motor vehicles; bike = bicycles and mopeds.
 */
class DutchNeighborhoodSource(private val fetcher: SafetyFetcher, private val base: SafetySource) : SafetySource {
    override val id get() = base.id
    override val attribution get() = base.attribution

    override suspend fun load(req: SafetyRequest): SafetyData? = neighborhood(req) ?: base.load(req)

    private suspend fun neighborhood(req: SafetyRequest): AreaData? {
        val f = { d: Double -> "%.5f".format(java.util.Locale.ROOT, d) }
        val geo = fetcher.get("https://api.pdok.nl/bzk/locatieserver/search/v3_1/reverse?lat=${f(req.center.lat)}&lon=${f(req.center.lng)}&type=wijk&rows=1&distance=1&fl=wijkcode,wijknaam,gemeentenaam") ?: return null
        val doc = ((parseObject(geo)?.get("response") as? JsonObject)?.get("docs") as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val code = doc.s("wijkcode")?.takeIf { CODE.matches(it) } ?: return null
        val name = doc.s("wijknaam")?.replace(NUMBERED, "")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Keys are padded to ten characters in both tables.
        val where = "(WijkenEnBuurten eq '${code.padEnd(10)}' or WijkenEnBuurten eq '${COUNTRY.padEnd(10)}')"
        val people = rows("https://opendata.cbs.nl/ODataApi/odata/86165NED/TypedDataSet?\$filter=${enc(where)}&\$select=WijkenEnBuurten,AantalInwoners_5") ?: return null
        val residents = people.associate { it.s("WijkenEnBuurten")?.trim() to it["AantalInwoners_5"].dbl()?.toInt() }
        val here = residents[code]?.takeIf { it >= MIN_RESIDENTS } ?: return null
        val all = residents[COUNTRY]?.takeIf { it > 0 } ?: return null
        // The newest month is published in the middle of the next one: ask two months more and keep the last twelve that are out.
        val from = YearMonth.from(req.window.end).minusMonths(14)
        val kinds = KINDS.keys.joinToString(" or ") { "SoortMisdrijf eq '${it.padEnd(6)}'" }
        val filter = "$where and Perioden ge '${from.year}MM${"%02d".format(java.util.Locale.ROOT, from.monthValue)}' and ($kinds)"
        val counted = rows("https://dataderden.cbs.nl/ODataApi/odata/47022NED/TypedDataSet?\$filter=${enc(filter)}&\$select=WijkenEnBuurten,SoortMisdrijf,Perioden,GeregistreerdeMisdrijven_1") ?: return null
        return fromRows(counted, code, listOfNotNull(name, doc.s("gemeentenaam")).let { if (it.size == 2) AdminNames.withCity(it[0], CITY_NAMES[it[1]] ?: it[1]) else it[0] }, here, all)
    }

    private suspend fun rows(url: String): List<JsonObject>? =
        (fetcher.get(url)?.let { parseObject(it) }?.get("value") as? JsonArray)?.mapNotNull { it as? JsonObject }?.takeIf { it.isNotEmpty() }

    internal fun fromRows(rows: List<JsonObject>, code: String, name: String, residents: Int, country: Int): AreaData? {
        val months = rows.filter { it.s("WijkenEnBuurten")?.trim() == COUNTRY }.mapNotNull { it.s("Perioden") }.distinct().sorted().takeLast(12)
        if (months.size < 12) return null
        val own = HashMap<SafetyCategory, Int>()
        val nation = HashMap<SafetyCategory, Int>()
        for (o in rows) {
            val month = o.s("Perioden") ?: continue
            if (month !in months) continue
            val cat = KINDS[(o.s("SoortMisdrijf") ?: continue).trim()] ?: continue
            val n = o["GeregistreerdeMisdrijven_1"].dbl()?.toInt() ?: 0
            when (o.s("WijkenEnBuurten")?.trim()) {
                code -> own.merge(cat, n, Int::plus)
                COUNTRY -> nation.merge(cat, n, Int::plus)
            }
        }
        if (own.isEmpty()) return null
        // The table leaves a month without a case out, so a kind the wijk never had is zero, not unknown.
        val counts = nation.filterValues { it > 0 }.keys.associateWith { own[it] ?: 0 }
        if (counts.isEmpty()) return null
        fun label(m: String) = SafetyScorer.monthLabel(LocalDate.of(m.substring(0, 4).toInt(), m.substring(6, 8).toInt(), 1))
        return AreaData(
            id, name, AreaUnit.NEIGHBOURHOOD, counts, residents, counts.mapValues { (c, _) -> nation.getValue(c) * 1000.0 / country },
            "the Dutch national rate", "${label(months.first())} to ${label(months.last())}", compare = true, levelLabel = "neighborhood level",
        )
    }

    companion object {
        const val MIN_RESIDENTS = 1_000
        private const val COUNTRY = "NL00"
        private val CODE = Regex("WK[0-9A-Z]{6}")
        private val NUMBERED = Regex("^Wijk \\d+ ")
        private val CITY_NAMES = mapOf("'s-Gravenhage" to "The Hague", "'s-Hertogenbosch" to "Den Bosch")
        val KINDS: Map<String, SafetyCategory> = mapOf(
            "1.4.2" to SafetyCategory.VIOLENCE, "1.4.3" to SafetyCategory.VIOLENCE, "1.4.5" to SafetyCategory.VIOLENCE,
            "1.4.6" to SafetyCategory.ROBBERY, "1.4.7" to SafetyCategory.ROBBERY,
            "1.2.1" to SafetyCategory.VEHICLE, "1.2.2" to SafetyCategory.VEHICLE,
            "1.2.3" to SafetyCategory.BIKE_THEFT, "1.2.4" to SafetyCategory.THEFT_PERSON, "3.1.3" to SafetyCategory.WEAPONS,
        )
    }
}
