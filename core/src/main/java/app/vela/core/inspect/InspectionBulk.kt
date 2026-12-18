package app.vela.core.inspect

import app.vela.core.model.LatLng
import java.io.InputStream
import java.util.zip.GZIPInputStream

/*
 * Official national feeds that publish no per-premises query, only a whole-country file (Norway Smilefjes, Denmark Smiley).
 * Each is shipped as a compact gzip index in core resources (name, address, postcode, results, id), built by the refresh script
 * (jobs/sp-inspect3-1130/refresh_bulk.py, monthly), loaded once on the first lookup inside its coverage box and read as a stream.
 * The feeds carry no coordinates, so a place matches by business name plus street and house number inside its postcode.
 */
internal class BulkDef(
    val id: String,
    val authority: String,
    val resource: String,
    val box: List<Double>,
    /** Result code to status and the title (the authority's own word with the English one beside it). */
    val scale: Map<String, Pair<InspectionStatus, String>>,
    /** The premises page for a row id, or a fixed page. */
    /** The postcode inside a place's address (the last match): 4 digits in Norway and Denmark, 5 in the United States. */
    val post: Regex = Regex("(?<!\\d)\\d{4}(?!\\d)"),
    /** The feed publishes no inspection date (Latvia): a result code with no ":yyyy-MM-dd" is one entry with an empty date. */
    val dateless: Boolean = false,
    val page: (String?) -> String,
)

private val NO_SCALE = mapOf(
    "0" to (InspectionStatus.PASS to "Smiley: happy face"),
    "1" to (InspectionStatus.PASS to "Smiley: happy face"),
    "2" to (InspectionStatus.CONDITIONAL to "Smiley: straight face"),
    "3" to (InspectionStatus.FAIL to "Smiley: sad face"),
)

private val DK_SCALE = mapOf(
    "1" to (InspectionStatus.PASS to "Smiley 1: no remarks"),
    "2" to (InspectionStatus.CONDITIONAL to "Smiley 2: warning"),
    "3" to (InspectionStatus.FAIL to "Smiley 3: order to fix"),
    "4" to (InspectionStatus.FAIL to "Smiley 4: fine or police report"),
)

private val LA_SCALE = mapOf(
    "A" to (InspectionStatus.PASS to "Grade A"),
    "B" to (InspectionStatus.CONDITIONAL to "Grade B"),
    "C" to (InspectionStatus.FAIL to "Grade C"),
)

private val FL_SCALE = mapOf(
    "P" to (InspectionStatus.PASS to "Met inspection standards"),
    "W" to (InspectionStatus.CONDITIONAL to "Warning issued"),
    "F" to (InspectionStatus.FAIL to "Penalty case opened"),
    "C" to (InspectionStatus.CLOSED to "Closed by emergency order"),
)

private val NV_SCALE = mapOf(
    "A" to (InspectionStatus.PASS to "Grade A"),
    "B" to (InspectionStatus.CONDITIONAL to "Grade B"),
    "C" to (InspectionStatus.FAIL to "Grade C"),
    "X" to (InspectionStatus.CLOSED to "Closed by the health district"),
)

/**
 * Latvia, Food and Veterinary Service (PVD), grade of the last planned inspection: A fully compliant, B compliant with deviations that do not affect
 * food safety, C not compliant (the PVD annual report tiers; the official gazette portal's explainer gives the letters). B is green: the tier says "compliant".
 */
private val LV_SCALE = mapOf(
    "A" to (InspectionStatus.PASS to "Hygiene grade: A (fully compliant)"),
    "B" to (InspectionStatus.PASS to "Hygiene grade: B (compliant, minor deviations)"),
    "C" to (InspectionStatus.FAIL to "Hygiene grade: C (not compliant)"),
)

internal object InspectionBulkFeeds {
    val all = listOf(
        BulkDef(
            "no-smilefjes", "Norwegian Food Safety Authority", "/app/vela/core/inspect/bulk_no.tsv.gz",
            listOf(57.9, 4.4, 71.3, 31.3), NO_SCALE,
        ) { "https://smilefjes.mattilsynet.no/" },
        BulkDef(
            "dk-smiley", "Danish Veterinary and Food Administration", "/app/vela/core/inspect/bulk_dk.tsv.gz",
            listOf(54.5, 8.0, 57.8, 15.3), DK_SCALE,
        ) { id -> if (id.isNullOrEmpty()) "https://findsmiley.dk/" else "https://findsmiley.dk/$id" },
        BulkDef(
            "us-ca-lacounty", "County of Los Angeles Public Health, Environmental Health", "/app/vela/core/inspect/bulk_la.tsv.gz",
            listOf(33.70, -118.95, 34.83, -117.65), LA_SCALE, Regex("(?<!\\d)\\d{5}(?!\\d)"),
        ) { "https://www.arcgis.com/home/item.html?id=19b6607ac82c4512b10811870975dbdc" },
        BulkDef(
            "us-fl-dbpr", "Florida Department of Business and Professional Regulation, Division of Hotels and Restaurants", "/app/vela/core/inspect/bulk_fl.tsv.gz",
            listOf(24.4, -87.7, 31.05, -79.9), FL_SCALE, Regex("(?<!\\d)\\d{5}(?!\\d)"),
        ) { "https://www2.myfloridalicense.com/hotels-restaurants/public-records/" },
        BulkDef(
            "us-nv-snhd", "Southern Nevada Health District (Clark County), restaurant grades", "/app/vela/core/inspect/bulk_nv.tsv.gz",
            listOf(35.00, -115.90, 36.85, -114.00), NV_SCALE, Regex("(?<!\\d)\\d{5}(?!\\d)"),
        ) { "https://www.southernnevadahealthdistrict.org/permits-and-regulations/restaurant-inspections/" },
        BulkDef(
            "lv-pvd", "Food and Veterinary Service of Latvia (PVD), grade of the last planned inspection", "/app/vela/core/inspect/bulk_lv.tsv.gz",
            listOf(55.6, 20.9, 58.1, 28.3), LV_SCALE, dateless = true,
        ) { "https://data.gov.lv/dati/lv/dataset/pvd-ur" },
    )
}

/** "Karl Johans gate 37, 0162 Oslo" to "37 Karl Johans gate": the matcher reads a house number before the street. */
internal fun streetFirst(address: String?): String? {
    val head = address?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (head.first().isDigit()) return head
    val m = Regex("^(.*\\D)\\s+(\\d{1,4})\\s?[A-Za-z]?(?:\\s.*)?$").find(head) ?: return head
    return "${m.groupValues[2]} ${m.groupValues[1].trim()}"
}

internal class BulkInspectionSource(private val def: BulkDef, private val open: () -> InputStream? = { BulkInspectionSource::class.java.getResourceAsStream(def.resource) }) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3])

    internal class Row(val name: String, val address: String, val post: String, val results: String, val id: String?)

    private val byPostcode: Map<String, List<Row>> by lazy {
        val rows = ArrayList<Row>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    val f = line.split('\t')
                    if (f.size >= 4) rows.add(Row(f[0], f[1], f[2], f[3], f.getOrNull(4)?.takeIf { it.isNotEmpty() }))
                }
            }
        } catch (e: java.io.IOException) {
            rows.clear()
        }
        rows.groupBy { it.post }
    }

    /** Every row by house number and street word, whatever its postcode: the fallback when the place's postcode is missing or is not the feed's. */
    private val byStreet: Map<Pair<String, String>, List<Row>> by lazy {
        byPostcode.values.flatten().groupBy { InspectionMatcher.addressKey(streetFirst(it.address)) ?: ("" to it.name) }.filterKeys { it.first.isNotEmpty() }
    }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = address?.let { def.post.findAll(it).lastOrNull()?.value }
        val street = streetFirst(address)
        val at = LatLng(lat, lng)
        val rows = post?.let { byPostcode[it] }
        if (rows != null) {
            val cands = rows.map { Premises(it.name, streetFirst(it.address)?.let { s -> "$s $post" }, Double.NaN, Double.NaN, "") }
            InspectionMatcher.match(name, street, at, cands)?.let { return toRecord(rows[cands.indexOf(it)]) }
        }
        // House number and street, any postcode of the same area: only when the name is the same business and exactly one such premises is listed.
        val key = InspectionMatcher.addressKey(street) ?: return null
        val same = (byStreet[key] ?: return null).filter { r ->
            InspectionMatcher.sameBusiness(name, r.name) && (post == null || sameArea(post, r.post))
        }
        val one = same.singleOrNull() ?: return null
        InspectionMatcher.noteMatch(name, one.name, one.address)
        return toRecord(one)
    }

    /** Postcodes of one area share all but their last two digits (90012 and 90013, 0155 and 0184 in Oslo share their first digits). */
    private fun sameArea(a: String, b: String): Boolean = a.length == b.length && a.length > 2 && a.take(a.length - 2) == b.take(b.length - 2)

    internal fun toRecord(r: Row): InspectionRecord? {
        val entries = r.results.split(',').mapNotNull { part ->
            val code = part.substringBefore(':')
            val day = part.substringAfter(':', "")
            val (st, title) = def.scale[code] ?: def.scale[code.take(1)] ?: return@mapNotNull null
            val shown = if (code.length > 1 && code !in def.scale) "$title (${code.drop(1)})" else title
            if (def.dateless && day.isEmpty()) InspectionEntry("", shown, st, null) else day.takeIf { it.length == 10 }?.let { InspectionEntry(it, shown, st, null) }
        }
        val last = entries.maxByOrNull { it.date } ?: return null
        return record(def.authority, entries, last.result, null, def.page(r.id))
    }

    internal fun size(): Int = byPostcode.values.sumOf { it.size }
}
