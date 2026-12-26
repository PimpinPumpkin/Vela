package app.vela.core.inspect

import java.io.IOException
import java.io.InputStream
import java.time.LocalDate
import java.util.zip.GZIPInputStream

/**
 * The province of Quebec's list of convicted food establishments (MAPAQ and Ville de Montreal, the last 24 months, `bulk_qc.tsv.gz`, 43 KB, 2,013 convictions at 1,367
 * addresses, open data under CC BY 4.0, built by tools/inspect/build_bulk_qc.py). A premises that is not on it shows no row. A French address keys badly in the shared matcher
 * ("40 rue Saint-Germain" and "40 rue Principale" are both "40 rue"), so the place must have the listed house number and postal code, or, without a postal code on the map, the
 * house number, every word of its street and its town.
 */
internal class QuebecConvictionsSource(
    private val open: () -> InputStream? = { QuebecConvictionsSource::class.java.getResourceAsStream("/app/vela/core/inspect/bulk_qc.tsv.gz") },
    private val today: () -> LocalDate = { LocalDate.now() },
) : FoodInspectionSource {
    override val id = "ca-qc-mapaq"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 44.9, -79.8, 62.7, -57.0) && inPolygon(lat, lng, PROVINCE) && inCountry(lat, lng, "CA")

    internal class Row(val names: List<String>, val number: String, val street: String, val post: String, val date: String, val fine: String, val code: String)

    private val byNumber: Map<String, List<Row>> by lazy {
        val rows = ArrayList<Row>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { l ->
                    val f = l.split('\t')
                    if (f.size >= 7) rows.add(Row(f[0].split('|'), f[1], f[2], f[3], f[4], f[5], f[6]))
                }
            }
        } catch (e: IOException) {
            rows.clear()
        }
        rows.groupBy { it.number }
    }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val number = InspectionMatcher.addressKey(address)?.first?.takeWhile { it.isDigit() }?.takeIf { it.isNotEmpty() } ?: return null
        val post = POST.find(address.orEmpty().uppercase())?.let { it.groupValues[1] + it.groupValues[2] }
        val here = words(address!!)
        val road = words(InspectionMatcher.stripUnit(address).substringBefore(',')) - number
        val city = InspectionMatcher.cityWords(address)
        val since = today().minusYears(2).toString()
        val hits = byNumber[number].orEmpty().filter { r ->
            r.date >= since && (if (post != null) r.post == post else road.isNotEmpty() && words(r.street).let { w -> w.containsAll(road) && (w - road).any { it in here } }) &&
                r.names.any { InspectionMatcher.sameBusiness(InspectionMatcher.withoutWords(name, city), InspectionMatcher.withoutWords(it, city)) }
        }.sortedByDescending { it.date }
        val first = hits.firstOrNull() ?: return null
        InspectionMatcher.noteMatch(name, first.names[0], first.number + " " + first.street, "address")
        // one judgment day can carry several offenses: one line per day, the fines added
        val entries = hits.groupBy { it.date }.map { (d, g) ->
            val what = g.mapNotNull { OFFENSES[it.code] }.distinct().joinToString(", ")
            val sum = g.sumOf { it.fine.toIntOrNull() ?: 0 }
            InspectionEntry(d, HEAD + (if (what.isEmpty()) "" else ": $what") + (if (sum > 0) " (fine $$sum)" else ""), InspectionStatus.FAIL, null)
        }
        return InspectionRecord(AUTHORITY, InspectionStatus.FAIL, HEAD, HEAD, null, first.date, entries, PAGE, kind = "PENALTY")
    }

    /** The words of a French address without its street types and articles. */
    private fun words(text: String): Set<String> = InspectionMatcher.fold(text.replace('\'', ' ').replace('\u2019', ' ')).split(SPLIT).filter { it.isNotEmpty() && it !in TYPES }.map { SHORT[it] ?: it }.toSet()

    private companion object {
        const val AUTHORITY = "Quebec Ministry of Agriculture, Fisheries and Food (convictions)"
        const val PAGE = "https://www.donneesquebec.ca/recherche/dataset/condamnations-des-etablissements-alimentaires-et-condamnations-concernant-le-bien-etre-animal"
        const val HEAD = "Convicted of a food hygiene offense"
        /** The province: its border with Ontario to about 1 km (OpenStreetMap relation 61549), with New Brunswick and Labrador coarser; the country check takes the American side. */
        val PROVINCE = listOf(
            47.583 to -79.518, 47.25 to -79.426, 47.087 to -79.436, 46.935 to -79.317, 46.82 to -79.165, 46.688 to -79.093, 46.632 to -79.016, 46.459 to -78.888, 46.385 to -78.73, 46.325 to -78.711, 46.292 to -78.39,
            46.253 to -78.313, 46.276 to -78.255, 46.276 to -78.144, 46.197 to -77.795, 46.195 to -77.665, 46.016 to -77.28, 45.949 to -77.277, 45.866 to -77.193, 45.787 to -76.988, 45.805 to -76.912,
            45.848 to -76.929, 45.851 to -76.901, 45.894 to -76.927, 45.874 to -76.783, 45.85 to -76.764, 45.784 to -76.781, 45.734 to -76.769, 45.71 to -76.692, 45.681 to -76.689, 45.664 to -76.713,
            45.625 to -76.67, 45.56 to -76.659, 45.532 to -76.607, 45.517 to -76.499, 45.46 to -76.373, 45.469 to -76.243, 45.508 to -76.233, 45.517 to -76.21, 45.517 to -76.092, 45.476 to -75.974,
            45.407 to -75.903, 45.372 to -75.817, 45.424 to -75.709, 45.459 to -75.682, 45.537 to -75.344, 45.587 to -75.238, 45.577 to -75.13, 45.595 to -75.03, 45.645 to -74.936, 45.637 to -74.632,
            45.592 to -74.529, 45.567 to -74.383, 45.303 to -74.472, 45.188 to -74.32, 45.13 to -74.442, 45.052 to -74.531, 45.019 to -74.654, 44.98 to -74.663, 44.98 to -70.2, 46.0 to -69.5,
            47.46 to -69.224, 47.3 to -69.051, 47.349 to -68.8, 47.427 to -68.569, 47.553 to -68.383, 47.916 to -68.382, 47.916 to -68.123, 48.0 to -68.123, 48.0 to -67.598, 47.92 to -67.6,
            47.85 to -67.36, 47.935 to -67.06, 47.9 to -66.95, 47.984 to -66.921, 48.005 to -66.699, 48.07 to -66.45, 48.04 to -66.2, 48.02 to -65.3, 48.1 to -64.4, 48.1 to -62.5,
            47.1 to -62.2, 47.1 to -61.0, 50.0 to -59.2, 51.3 to -57.05, 52.0 to -57.1, 52.0 to -63.9, 52.0 to -67.0, 55.0 to -67.0, 62.7 to -70.0, 62.7 to -79.0,
            51.5 to -79.52,
        )
        val POST = Regex("""\b([A-Z]\d[A-Z])\s?(\d[A-Z]\d)\b""")
        val SPLIT = Regex("[^\\p{L}\\p{N}]+")
        val TYPES = setOf(
            "rue", "r", "avenue", "av", "ave", "boulevard", "boul", "bd", "blvd", "chemin", "ch", "chem", "route", "rte", "place", "pl", "montee", "rang", "cote", "autoroute", "aut",
            "de", "du", "des", "la", "le", "les", "l", "d", "qc", "quebec", "canada", "street", "st", "road", "rd",
        )
        val SHORT = mapOf("saint" to "st", "sainte" to "ste", "e" to "est", "o" to "ouest", "w" to "ouest", "west" to "ouest", "east" to "est", "n" to "nord", "s" to "sud")
        val OFFENSES = mapOf(
            "I" to "unsanitary premises or equipment", "T" to "food kept at an unsafe temperature", "P" to "insects, rodents or their droppings", "H" to "staff hygiene", "L" to "permit",
            "E" to "premises or equipment not fit", "F" to "food safety training", "U" to "food unfit to eat", "W" to "no hot water",
        )
    }
}
