package app.vela.core.inspect

import app.vela.core.model.LatLng
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * City of Sydney local government area, Australia: the council's "Scores on Doors" star ratings (5 Excellent, 4 Very Good, 3 Good), a CERTIFIED list shipped as a
 * bundled index (bulk_au_sydney.tsv.gz, built by tools/inspect/build_bulk_au_sydney.py from the council's monthly XLSX). The list is POSITIVE ONLY: below three stars no
 * certificate is issued, so a premises that is not on it has no star and says nothing about its hygiene; no row is shown for it. The first line of the asset is a header
 * with the source URL and the file month (the row names the month, because the list is a monthly snapshot and carries no inspection date). A premises matches on
 * business name plus house number and street inside its postcode (a suburb when the address has no postcode); a street range ("128-146 Burren Street") reads as its first
 * number. The list covers the council area only: a place outside the box, in the neighboring councils, is not asked.
 * The New South Wales penalty list (NswPenaltySource) covers the same area and is asked first by the catalog order, so a place with a penalty notice shows that row.
 */
internal class SydneyScoresSource(
    private val open: () -> InputStream? = { SydneyScoresSource::class.java.getResourceAsStream(RESOURCE) },
) : FoodInspectionSource {
    override val id = "au-nsw-sydney-scores"

    /** The City of Sydney area (Barangaroo and Millers Point in the north to Rosebery in the south, Glebe in the west to Moore Park and Rushcutters Bay in the east). */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, -33.92, 151.17, -33.85, 151.23)

    internal class Row(val name: String, val street: String, val suburb: String, val post: String, val stars: Int)

    /** The file month, yyyy-MM, from the asset header ("" when there is none). */
    @Volatile internal var month: String = ""
        private set

    private val byPostcode: Map<String, List<Row>> by lazy {
        val rows = ArrayList<Row>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    if (line.startsWith("#")) {
                        MONTH.find(line)?.let { month = it.groupValues[1] }
                        return@forEachLine
                    }
                    val f = line.split('\t')
                    val stars = f.getOrNull(4)?.trim()?.toIntOrNull()
                    if (f.size >= 5 && stars in 3..5) rows.add(Row(f[0], f[1], f[2], f[3], stars!!))
                }
            }
        } catch (e: java.io.IOException) {
            rows.clear()
        }
        rows.groupBy { it.post }
    }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val addr = address?.let { firstNumber(it) } ?: return null
        if (InspectionMatcher.addressKey(addr) == null) return null
        val post = POST.findAll(addr).lastOrNull()?.value
        val all = byPostcode // loads the asset and the month
        val pool = if (post != null) all[post].orEmpty() else suburbRows(all.values.flatten(), addr)
        if (pool.isEmpty()) return null
        val cands = pool.map { Premises(it.name, "${firstNumber(it.street)} ${it.post}", Double.NaN, Double.NaN, "") }
        val p = InspectionMatcher.match(name, addr, LatLng(lat, lng), cands) ?: return null
        val row = pool[cands.indexOf(p)]
        InspectionMatcher.noteMatch(name, row.name, row.street)
        return toRecord(row)
    }

    /** With no postcode in the address: the rows of the suburb the address names (the part before "NSW"), or none. */
    private fun suburbRows(rows: List<Row>, addr: String): List<Row> {
        val part = addr.split(',').map { it.trim() }.firstOrNull { Regex("\\bNSW\\b").containsMatchIn(it) } ?: return emptyList()
        val suburb = foldWords(part.substringBefore("NSW")).replace(Regex("[^a-z0-9 ]"), "").trim()
        if (suburb.isEmpty()) return emptyList()
        return rows.filter { foldWords(it.suburb).replace(Regex("[^a-z0-9 ]"), "").trim() == suburb }
    }

    internal fun toRecord(r: Row): InspectionRecord {
        val label = LABELS.getValue(r.stars)
        val text = "Scores on Doors: ${r.stars} stars ($label), City of Sydney" + monthText(month).let { if (it.isEmpty()) "" else ", $it" }
        return InspectionRecord(AUTHORITY, InspectionStatus.PASS, label, text, r.stars.toString(), "", listOf(InspectionEntry("", text, InspectionStatus.PASS, null)), PAGE, null, "CERTIFIED")
    }

    internal fun size() = byPostcode.values.sumOf { it.size }

    companion object {
        const val RESOURCE = "/app/vela/core/inspect/bulk_au_sydney.tsv.gz"
        const val PAGE = "https://www.cityofsydney.nsw.gov.au/public-health-safety-programs/scores-on-doors"
        const val AUTHORITY = "City of Sydney, Scores on Doors"

        /** The scale of the NSW Food Authority's consumer guide and the council's page: below 3 stars no certificate is issued. */
        val LABELS = mapOf(5 to "Excellent", 4 to "Very Good", 3 to "Good")
        private val MONTH = Regex("month=(\\d{4}-\\d{2})")
        private val POST = Regex("(?<!\\d)\\d{4}(?!\\d)")
        private val RANGE = Regex("^(\\D*?)(\\d+[A-Za-z]?)\\s*[-–]\\s*\\d+[A-Za-z]?(?=\\s)")
        private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

        /** "Oct 2026" from "2026-10"; empty for anything else. */
        internal fun monthText(m: String): String {
            val n = m.substringAfter('-', "").toIntOrNull() ?: return ""
            val y = m.substringBefore('-')
            return if (n in 1..12 && y.length == 4) "${MONTHS[n - 1]} $y" else ""
        }

        /** "128-146 Burren Street" is "128 Burren Street": a street range reads as its first number (the address keeps its other parts). */
        internal fun firstNumber(s: String): String = RANGE.replaceFirst(InspectionMatcher.stripUnit(s.trim()), "$1$2")
    }
}

/** The sources of this file for the catalog. */
internal fun sydneyScoresSources(): List<FoodInspectionSource> = listOf(SydneyScoresSource())
