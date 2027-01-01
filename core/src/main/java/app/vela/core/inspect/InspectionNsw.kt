package app.vela.core.inspect

import app.vela.core.model.LatLng
import java.io.InputStream
import java.time.LocalDate
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * New South Wales, Australia: the NSW Food Authority's register of penalty notices ("Name and shame", about 800 notices), a PENALTY list shipped as a bundled index
 * (bulk_nsw.tsv.gz: one row per premises with its newest notice: trade name, suburb, council, date, notice number, and from the notice's own page the street,
 * postcode and the offence in the authority's words when the build has read it). The register has no per-premises query. A premises is on the list only while it
 * has a notice from the last three years; a premises not on the list shows no row, because its absence says nothing. The row is neutral (no grade): it states
 * that a penalty notice was issued, with the date and the offence.
 *
 * Only premises whose notice page was read (so the list has the street and postcode) are in the index: the trade name and the street address (house number
 * and street inside the suburb and postcode) must both agree through [InspectionMatcher]. A suburb alone never matches, and neither does a name that the register
 * lists with no street: two outlets of one business in a suburb (an airport has two of one restaurant) cannot be told apart by a register that gives no street.
 */
internal class NswPenaltySource(
    private val open: () -> InputStream? = { NswPenaltySource::class.java.getResourceAsStream(RESOURCE) },
    private val today: () -> LocalDate = { LocalDate.now() },
) : FoodInspectionSource {
    override val id = "au-nsw-penalty"

    /** New South Wales and the sea off it; Queensland, Victoria and the ACT lie partly inside the box, and the address must name NSW. */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, -37.6, 140.9, -28.1, 153.8)

    internal class Row(val name: String, val suburb: String, val council: String, val date: String, val notice: String, val street: String, val post: String, val offence: String)

    private val bySuburb: Map<String, List<Row>> by lazy {
        val rows = ArrayList<Row>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    val f = line.split('\t')
                    if (f.size >= 8) rows.add(Row(f[0], f[1], f[2], f[3], f[4], f[5], f[6], f[7]))
                }
            }
        } catch (e: java.io.IOException) {
            rows.clear()
        }
        rows.groupBy { fold(it.suburb) }
    }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val addr = address ?: return null
        val post = Regex("(?<!\\d)\\d{4}(?!\\d)").findAll(addr).lastOrNull()?.value
        val suburb = suburbOf(addr) ?: return null
        val cutoff = today().minusYears(3).toString()
        val rows = bySuburb[fold(suburb)].orEmpty().filter { it.date >= cutoff && (it.post.isEmpty() || post == null || it.post == post) }
        if (rows.isEmpty()) return null
        // premises with a street: name and street address
        val withStreet = rows.filter { it.street.isNotEmpty() }
        val street = streetFirst(addr)
        if (street != null && withStreet.isNotEmpty()) {
            val cands = withStreet.map { Premises(it.name, "${streetFirst(it.street) ?: it.street} ${it.post}", Double.NaN, Double.NaN, "") }
            InspectionMatcher.match(name, street, LatLng(lat, lng), cands)?.let { p ->
                val r = withStreet[cands.indexOf(p)]
                InspectionMatcher.noteMatch(name, r.name, r.street)
                return toRecord(r)
            }
        }
        return null
    }

    /** The suburb of a map address: the words before "NSW" ("Blacktown NSW 2148" is Blacktown). Null when the address does not name New South Wales. */
    internal fun suburbOf(address: String): String? {
        val part = address.split(',').map { it.trim() }.firstOrNull { Regex("\\bNSW\\b").containsMatchIn(it) } ?: return null
        return part.substringBefore("NSW").trim().takeIf { it.isNotEmpty() }
    }

    private fun fold(s: String) = foldWords(s).replace(Regex("[^a-z0-9 ]"), "").trim()

    internal fun toRecord(r: Row): InspectionRecord? {
        val what = if (r.offence.isEmpty()) "a food safety breach" else plain(r.offence)
        val text = "Fined: $what"
        return InspectionRecord(
            "NSW Food Authority penalty notices", null, text, text, null, r.date,
            listOf(InspectionEntry(r.date, text, null, null)), "https://www.foodauthority.nsw.gov.au/offences/penalty-notices/${r.notice}", null, "PENALTY",
        )
    }

    /** The authority's offence words without its trailing note ("... contamination - Previous warnings given"), first letter lower case after "for". */
    internal fun plain(s: String): String = s.substringBefore(" - ").trim().replaceFirstChar { it.lowercase(Locale.ROOT) }

    internal fun size() = bySuburb.values.sumOf { it.size }

    companion object {
        const val RESOURCE = "/app/vela/core/inspect/bulk_nsw.tsv.gz"
    }
}
