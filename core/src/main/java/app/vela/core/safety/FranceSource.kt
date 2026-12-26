package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * France, commune level: the commune holding the place from `geo.api.gouv.fr/communes?lat&lon` (name, INSEE code,
 * residents), then the Interior Ministry's statistical service (SSMSI) commune table on data.gouv.fr through the
 * keyless tabular API (one request for the commune and the year: about 18 indicator rows). Annual, latest year
 * 2025. The reference is the national rate per 1,000 residents ([NATIONAL_PER_1000], the 18 regions of the regional
 * table summed for 2025). The unit is the whole commune, so a notice says "in the commune of X": a big city is one
 * commune and its counts say how many offences, not where. No data for a place outside France: null, never "quiet".
 */
class FranceSource(
    private val fetcher: SafetyFetcher,
    private val resourceId: String = COMMUNE_RESOURCE,
) : SafetySource {
    override val id = "fr-ssmsi"
    override val attribution = "French Ministry of the Interior (Etalab open license)"

    private class Commune(val code: String, val name: String)

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val f = { d: Double -> "%.5f".format(java.util.Locale.ROOT, d) }
        val geo = fetcher.get("https://geo.api.gouv.fr/communes?lat=${f(req.center.lat)}&lon=${f(req.center.lng)}&fields=nom,code,population") ?: return null
        val commune = parseCommune(geo) ?: return null
        val year = req.window.end.year - 1
        // The commune column is named after the edition (CODGEO_2026, out in January or February): this year's, else last year's.
        for (edition in listOf(req.window.end.year, req.window.end.year - 1)) {
            var answered = false
            for (y in listOf(year, year - 1)) {
                val url = "https://tabular-api.data.gouv.fr/api/resources/$resourceId/data/?CODGEO_${edition}__exact=${commune.code}&annee__exact=$y&page_size=50"
                val rows = (fetcher.get(url)?.let { parseObject(it) }?.get("data") as? JsonArray) ?: break
                answered = true
                fromRows(rows, commune, y)?.let { return it }
            }
            if (answered) return null
        }
        return null
    }

    private fun parseCommune(body: String): Commune? {
        val o = parseArray(body)?.firstOrNull() as? JsonObject ?: return null
        return Commune(o.s("code") ?: return null, o.s("nom") ?: return null)
    }

    private fun fromRows(rows: JsonArray, commune: Commune, year: Int): AreaData? {
        val counts = HashMap<SafetyCategory, Int>()
        val seen = HashMap<SafetyCategory, MutableSet<String>>()
        var residents: Int? = null
        for (e in rows) {
            val o = e as? JsonObject ?: continue
            residents = o["insee_pop"].dbl()?.toInt() ?: residents
            val name = o.s("indicateur") ?: continue
            val cat = INDICATORS[name] ?: continue
            val n = o["nombre"].dbl()?.toInt() ?: continue // "ndiff": the figure is withheld for a small commune
            counts.merge(cat, n, Int::plus)
            seen.getOrPut(cat) { HashSet() } += name
        }
        // A category is reported only when every indicator behind it came back as a number: a part-sum against the full national rate would read as "safe".
        val complete = SafetyCategory.entries.filter { c -> seen[c]?.size == INDICATORS.count { it.value == c } }
        counts.keys.retainAll(complete.toSet())
        if (counts.isEmpty() || (residents ?: 0) <= 0) return null
        return AreaData(
            id, commune.name, AreaUnit.COMMUNE, counts, residents, NATIONAL_PER_1000, "the French national rate", year.toString(),
        )
    }

    companion object {
        /** "COM - Base statistique communale de la delinquance enregistree par la police et la gendarmerie nationales" (csv, annual). */
        const val COMMUNE_RESOURCE = "604d71b8-337d-4869-9226-49e01bae87df"

        val INDICATORS: Map<String, SafetyCategory> = mapOf(
            "Violences physiques hors cadre familial" to SafetyCategory.VIOLENCE,
            "Vols avec armes" to SafetyCategory.ROBBERY,
            "Vols violents sans arme" to SafetyCategory.ROBBERY,
            "Vols sans violence contre des personnes" to SafetyCategory.THEFT_PERSON,
            "Vols de véhicule" to SafetyCategory.VEHICLE,
            "Vols dans les véhicules" to SafetyCategory.VEHICLE,
            "Vols d'accessoires sur véhicules" to SafetyCategory.VEHICLE,
        )

        /** 2025 national totals over residents, per 1,000 (regional table, 68.35 M residents): the sums of the indicators above. */
        val NATIONAL_PER_1000: Map<SafetyCategory, Double> = mapOf(
            SafetyCategory.VIOLENCE to 3.156,
            SafetyCategory.ROBBERY to 0.836,
            SafetyCategory.THEFT_PERSON to 9.101,
            SafetyCategory.VEHICLE to 6.635,
        )
    }
}
