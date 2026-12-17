package app.vela.core.safety

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * The Netherlands, municipality level: the municipality holding the place from PDOK's keyless location server
 * (reverse lookup within one meter, so a point in Belgium, Germany or the sea has none, code and name), then Statistics Netherlands table 83648NED (police-registered offences by
 * municipality and year, OData, keyless) for that municipality and the whole country in one request: assault
 * (mishandeling, CRI3100) = violence, theft and burglary with violence (CRI1110) = robbery, firearms offences
 * (CRI7000) = weapons. Counts are published rounded to 5 and rates to one decimal, so the residents come from the
 * total over its rate and the national reference is the national count over the national residents. Annual (latest
 * year 2025). The unit is the whole municipality; a place outside the Netherlands has no municipality (no data).
 */
class NetherlandsSource(private val fetcher: SafetyFetcher) : SafetySource {
    override val id = "nl-cbs"
    override val attribution = "Statistics Netherlands; PDOK"

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val f = { d: Double -> "%.5f".format(java.util.Locale.ROOT, d) }
        val geo = fetcher.get("https://api.pdok.nl/bzk/locatieserver/search/v3_1/reverse?lat=${f(req.center.lat)}&lon=${f(req.center.lng)}&type=gemeente&rows=1&distance=1&fl=gemeentecode,gemeentenaam") ?: return null
        val doc = ((parseObject(geo)?.get("response") as? JsonObject)?.get("docs") as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val code = doc.s("gemeentecode")?.takeIf { it.length == 4 } ?: return null
        val name = doc.s("gemeentenaam") ?: return null
        val year = req.window.end.year - 1
        for (y in listOf(year, year - 1)) {
            val filter = "(RegioS eq 'GM$code' or RegioS eq 'NL01  ') and Perioden eq '${y}JJ00' and (" +
                (listOf("T001161") + KINDS.keys).joinToString(" or ") { "SoortMisdrijf eq '$it'" } + ")"
            val url = "https://opendata.cbs.nl/ODataApi/odata/83648NED/TypedDataSet?\$filter=${enc(filter)}" +
                "&\$select=RegioS,SoortMisdrijf,TotaalGeregistreerdeMisdrijven_1,GeregistreerdeMisdrijvenPer1000Inw_3"
            val rows = (fetcher.get(url)?.let { parseObject(it) }?.get("value") as? JsonArray) ?: continue
            fromRows(rows, code, name, y)?.let { return it }
        }
        return null
    }

    internal fun fromRows(rows: JsonArray, code: String, name: String, year: Int): AreaData? {
        class Cell(val n: Double, val per1000: Double)
        val local = HashMap<String, Cell>()
        val national = HashMap<String, Cell>()
        for (e in rows) {
            val o = e as? JsonObject ?: continue
            val kind = o.s("SoortMisdrijf") ?: continue
            val cell = Cell(o["TotaalGeregistreerdeMisdrijven_1"].dbl() ?: continue, o["GeregistreerdeMisdrijvenPer1000Inw_3"].dbl() ?: continue)
            when (o.s("RegioS")?.trim()) {
                "GM$code" -> local[kind] = cell
                "NL01" -> national[kind] = cell
            }
        }
        val own = local["T001161"]?.takeIf { it.per1000 > 0 } ?: return null
        val nat = national["T001161"]?.takeIf { it.per1000 > 0 && it.n > 0 } ?: return null
        val residents = (own.n / own.per1000 * 1000).toInt()
        val natResidents = nat.n / nat.per1000 * 1000
        val counts = HashMap<SafetyCategory, Int>()
        val reference = HashMap<SafetyCategory, Double>()
        for ((kind, cat) in KINDS) {
            val l = local[kind] ?: continue
            val n = national[kind] ?: continue
            counts[cat] = l.n.toInt()
            reference[cat] = n.n / natResidents * 1000
        }
        if (counts.isEmpty() || residents <= 0) return null
        return AreaData(id, name, AreaUnit.MUNICIPALITY, counts, residents, reference, "the Dutch national rate", year.toString(), counts.keys.toSet())
    }

    companion object {
        val KINDS: Map<String, SafetyCategory> = mapOf(
            "CRI3100" to SafetyCategory.VIOLENCE,
            "CRI1110" to SafetyCategory.ROBBERY,
            "CRI7000" to SafetyCategory.WEAPONS,
        )
    }
}
