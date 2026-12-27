package app.vela.core.guide

/** What a source records for a restaurant: a star count (0 when it says starred and gives no count), a Bib Gourmand or a Selected entry. */
data class MichelinEntry(
    val lat: Double,
    val lng: Double,
    val stars: Int,
    val bib: Boolean = false,
    val selected: Boolean = false,
    /** The year the source gives: the first year held when [since], else the guide's year; null when it gives none. */
    val year: Int? = null,
    val since: Boolean = false,
    /** The Wikidata item (`Q...`) or the OpenStreetMap element (`node/1`) the row comes from. */
    val ref: String,
    val names: List<String>,
)

/** The shipped table and the month it was built, as `2026-12`. */
data class MichelinTable(val asOf: String, val entries: List<MichelinEntry>)

/**
 * MICHELIN distinctions from a table on the phone, built from Wikidata and OpenStreetMap by `tools/guide/build_michelin.py`
 * (SPEC, Restaurant guide awards). The guide's own site is not asked and nothing is sent: the restaurant is looked for on the phone.
 */
object Michelin {
    /** A row whose name is the place's own counts this far off, one that contains it or nearly spells it less far. */
    private val MAX_M = mapOf(GaultMillau.Tier.EXACT to 200.0, GaultMillau.Tier.CONTAINS to 100.0, GaultMillau.Tier.CLOSE to 60.0)
    private const val RESOURCE = "/app/vela/core/guide/michelin.tsv"
    private val WIKIDATA = Regex("Q[0-9]{1,12}")
    private val OSM = Regex("(node|way|relation)/[0-9]{1,15}")

    /** `lat lng kind year since ref names` per line, tab separated; `#` lines and malformed lines are skipped. */
    fun parse(text: String): MichelinTable {
        var asOf = ""
        val entries = ArrayList<MichelinEntry>()
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val f = line.split('\t')
            if (f[0] == "asof") {
                asOf = f.getOrNull(1)?.trim().orEmpty()
                continue
            }
            if (f.size < 7) continue
            val lat = f[0].toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: continue
            val lng = f[1].toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: continue
            val kind = f[2]
            val stars = kind.toIntOrNull()?.takeIf { it in 1..3 }
            if (stars == null && kind != "star" && kind != "bib" && kind != "selected") continue
            val names = f[6].split('|').map { it.trim() }.filter { it.isNotEmpty() }
            val ref = f[5].takeIf { WIKIDATA.matches(it) || OSM.matches(it) } ?: continue
            if (names.isEmpty()) continue
            entries += MichelinEntry(
                lat, lng, stars ?: 0, bib = kind == "bib", selected = kind == "selected",
                year = f[3].toIntOrNull()?.takeIf { it in 1926..2100 }, since = f[4] == "1", ref = ref, names = names,
            )
        }
        return MichelinTable(asOf, entries)
    }

    /** The shipped table, read once. */
    val table: MichelinTable by lazy {
        parse(runCatching { Michelin::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty())
    }

    /**
     * The row that is this place, or null: a name of the place ([names]) and a name of the row must be the same name (the guides'
     * tiers, [GaultMillau.tier]) within that tier's distance. Position alone never decides. Two rows in the best tier give a row only
     * when they say the same thing (one restaurant both sources list twice), the nearest of them.
     */
    fun pick(names: List<String>, lat: Double, lng: Double, entries: List<MichelinEntry> = table.entries): MichelinEntry? {
        val place = names.map { GaultMillau.tokens(it) }.filter { it.isNotEmpty() }
        if (place.isEmpty() || !lat.isFinite() || !lng.isFinite()) return null
        val ranked = entries.mapNotNull { e ->
            if (kotlin.math.abs(e.lat - lat) > 0.01) return@mapNotNull null
            val d = GaultMillau.meters(lat, lng, e.lat, e.lng)
            if (d > MAX_M.getValue(GaultMillau.Tier.EXACT)) return@mapNotNull null
            val best = place.flatMap { p -> e.names.mapNotNull { GaultMillau.tier(p, GaultMillau.tokens(it)) } }.minByOrNull { it.ordinal }
                ?: return@mapNotNull null
            if (d > MAX_M.getValue(best)) null else Triple(e, best, d)
        }
        val top = ranked.minOfOrNull { it.second.ordinal } ?: return null
        val inTop = ranked.filter { it.second.ordinal == top }
        if (inTop.map { Triple(it.first.stars, it.first.bib, it.first.selected) }.distinct().size > 1) return null
        return inTop.minByOrNull { it.third }?.first
    }

    /** The page of the entry a row comes from, which is also its credit. */
    fun sourceUrl(ref: String): String? = when {
        WIKIDATA.matches(ref) -> "https://www.wikidata.org/wiki/$ref"
        OSM.matches(ref) -> "https://www.openstreetmap.org/$ref"
        else -> null
    }

    fun fromOpenStreetMap(ref: String): Boolean = OSM.matches(ref)
}
