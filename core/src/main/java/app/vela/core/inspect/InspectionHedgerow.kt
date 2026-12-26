package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.util.scan

/*
 * Hedgerow disclosure portals: the Angular inspection sites of Ontario public health units (Ottawa, Haliburton Kawartha Pine Ridge and Middlesex-London give a rating; Peterborough lists "Unassessed",
 * South East, Wellington-Dufferin-Guelph and Algoma redact it, Simcoe Muskoka and Bruce County answer 500 to this request, and none of those six is asked). The page needs no token for its public
 * list: its own script POSTs the facility list of a program anonymously and filters it in the browser, so there is no search call to make. The same
 * request is made here: one POST of the program id (found in the portal's own startup document, the menu entry of the food program) returns every
 * facility of the unit with the authority's own hazard rating (Green, Yellow, Red; Low, Moderate, High) and the last inspection date. The list is
 * about 5 MB of JSON and 0.8 MB on the wire for Ottawa, so it is read once per unit and kept in memory for [TTL_MS]; a place is then matched by name
 * and address inside it. The authority's rating is shown as its own words; a facility with no rating is no result.
 */
internal class HedgerowDef(
    val id: String,
    val authority: String,
    /** Scheme, host and any path prefix of the portal ("https://host", "https://host/HedgehogPortal"). */
    val root: String,
    /** The id of the food disclosure program (the menu entry of type 5 in the portal's startup document). */
    val program: String,
    val box: List<Double>,
    /** The country the box may not leave (a province whose box takes in a neighbor's corner); null for none. */
    val country: String? = null,
    /** True for a portal read one place at a time (a name word as the portal's own search text, one page of 200) instead of the whole unit list. */
    val search: Boolean = false,
    /** The portal's own rating words (lowercase) and the levels its legend gives them; null reads the common Green, Yellow, Red scale. */
    val ratings: Map<String, Pair<InspectionStatus, String>>? = null,
)

internal object HedgerowSites {
    val all = listOf(
        HedgerowDef("ca-on-ottawa", "Ottawa Public Health", "https://inspections.ottawapublichealth.ca", "9b912a04-02a9-4059-8c5b-e1bc37410989", listOf(44.96, -76.36, 45.54, -75.22)),
        HedgerowDef("ca-on-hkpr", "Haliburton, Kawartha, Pine Ridge District Health Unit", "https://hkpr-portal-prod.hedgerowsoftware.com", "bb467d4d-96ec-49ef-97b0-994467a2452a", listOf(43.90, -79.30, 45.60, -77.60)),
        HedgerowDef("ca-on-middlesex", "Middlesex-London Health Unit", "https://inspections.healthunit.com/HedgehogPortal", "18fbee00-f0a3-49e3-b323-9153b6c4924c", listOf(42.55, -82.00, 43.30, -80.80)),
        // New Brunswick Food Premises Inspections. Legend: https://www.gnb.ca/en/topic/laws-safety/health-environment-advisories/food-premises-inspections.html
        HedgerowDef("ca-nb-gnb", "Government of New Brunswick, Food Premises Inspections", "https://hps-spsinspections.gnb.ca", "550facea-9ddd-4b93-804a-09c6eaaad4cb",
            listOf(44.55, -69.10, 48.10, -63.70), country = "CA", search = true, ratings = mapOf(
                "green" to (InspectionStatus.PASS to "Green rating"),
                "light yellow" to (InspectionStatus.CONDITIONAL to "Light yellow rating"),
                "dark yellow" to (InspectionStatus.CONDITIONAL to "Dark yellow rating"),
                "striped red" to (InspectionStatus.FAIL to "Striped red rating"),
                "red" to (InspectionStatus.CLOSED to "Red rating, license revoked"),
            )),
    )
}

/**
 * The facility lists of the units asked this session: at most [max] units (least recently used out first), each reduced to the rows that carry a
 * rating. :core has no memory-pressure hook (the app's releaser registry lives in :app), so the cap is the bound; the raw reply is never kept.
 */
internal class UnitListCache(private val max: Int = 3) {
    private val lists = object : LinkedHashMap<String, Pair<Long, List<HedgerowSource.Facility>>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<HedgerowSource.Facility>>>) = size > max
    }

    @Synchronized fun get(id: String, now: Long, ttl: Long): List<HedgerowSource.Facility>? = lists[id]?.takeIf { now - it.first < ttl }?.second

    @Synchronized fun put(id: String, now: Long, list: List<HedgerowSource.Facility>) { lists[id] = now to list }

    @Synchronized fun size() = lists.size
}

internal class HedgerowSource(
    private val def: HedgerowDef,
    private val http: InspectionHttp,
    private val cache: UnitListCache = UnitListCache(),
    private val clock: () -> Long = System::currentTimeMillis,
) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) =
        bbox(lat, lng, def.box[0], def.box[1], def.box[2], def.box[3]) && (def.country == null || inCountry(lat, lng, def.country))

    internal class Facility(val name: String, val address: String, val rating: String, val date: String, val lat: Double, val lng: Double)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val term = if (def.search) searchWord(name) ?: return null else null
        val rows = facilities(term) ?: return null
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), rows.map { Premises(it.name, it.address, it.lat, it.lng, it.name + "|" + it.address) }) ?: return null
        return record(rows.first { it.name + "|" + it.address == p.key })
    }

    override suspend fun preload() { if (!def.search) facilities(null) }

    /** The unit's whole facility list, one anonymous POST, kept [TTL_MS]; null when the portal does not answer. */
    private suspend fun facilities(term: String?): List<Facility>? {
        val now = clock()
        val key = if (term == null) def.id else def.id + "|" + term
        cache.get(key, now, TTL_MS)?.let { return it }
        val form = http as? InspectionForm ?: return null
        val url = def.root + "/api/v0/portal/disclosure/program/facilities"
        val body = (if (term == null) form.postLarge(url, requestBody(), "application/json", MAX_BYTES) else form.post(url, searchBody(term), "application/json")) ?: return null
        // only the rows the sheet can show, only the fields it needs: the reply text is dropped when this function returns
        val parsed = parse(body).filter { ratings.containsKey(it.rating.lowercase()) }
        if (parsed.isEmpty() && term == null) throw InspectionFetchException("no facilities")
        cache.put(key, now, parsed)
        return parsed
    }

    private val ratings get() = def.ratings ?: RATINGS

    /** The longest word of the name (the portal's search takes one word): a place's own request is one page of 200 rows, never the unit's whole list. */
    internal fun searchWord(name: String): String? = partWords(name).filter { it.length >= 3 && it.all(Char::isLetterOrDigit) }.maxByOrNull { it.length }

    internal fun searchBody(term: String): String =
        """{"pageNumber":0,"pageSize":200,"criteria":"$term","sort":[{"field":"facilityName","order":"asc"}],"disclosureProgramId":"${def.program}","fields":["facilityName","siteAddress","lastInspectionDate","hazardRatingModelElementId"]}"""

    internal fun requestBody(): String =
        """{"sort":[{"field":"facilityName","order":"asc"}],"disclosureProgramId":"${def.program}","fields":["facilityName","siteAddress","lastInspectionDate","hazardRatingModelElementId"]}"""

    /** Facilities read straight off the reply text, one pass (the list is megabytes: no JSON tree is built). */
    internal fun parse(body: String): List<Facility> =
        FACILITY.scan(body).map { m ->
            val g = m.groupValues
            Facility(unescape(g[3]), unescape(g[4]), g[1].trim('"').takeIf { it != "null" }.orEmpty(), g[2].trim('"').take(10).takeIf { it != "null" }.orEmpty(),
                g[5].toDoubleOrNull() ?: Double.NaN, g[6].toDoubleOrNull() ?: Double.NaN)
        }.toList()

    internal fun record(f: Facility): InspectionRecord? {
        val (status, title) = ratings[f.rating.lowercase()] ?: return null
        val date = f.date.takeIf { it.length == 10 } ?: return null
        return InspectionRecord(
            def.authority, status, f.rating, title, f.rating, date, listOf(InspectionEntry(date, title, status, null)), def.root, null, "RESULT",
        )
    }

    private fun unescape(s: String) = s.replace("\\\"", "\"").replace("\\/", "/").replace("\\u0026", "&").replace("\\u0027", "'").replace("\\\\", "\\").trim()

    companion object {
        const val TTL_MS = 6L * 3600 * 1000
        const val MAX_BYTES = 12_000_000L

        /** The authority's own rating word and the shape it gets: green, yellow and red are the colors its page draws. */
        private val RATINGS = mapOf(
            "green" to (InspectionStatus.PASS to "Green rating"), "yellow" to (InspectionStatus.CONDITIONAL to "Yellow rating"), "red" to (InspectionStatus.FAIL to "Red rating"),
            "low" to (InspectionStatus.PASS to "Low hazard rating"), "moderate" to (InspectionStatus.CONDITIONAL to "Moderate hazard rating"), "high" to (InspectionStatus.FAIL to "High hazard rating"),
            "pass" to (InspectionStatus.PASS to "Pass"), "closed" to (InspectionStatus.CLOSED to "Closed"),
        )

        private val FACILITY = Regex(
            """"hazardRating":(null|"[^"]*"),.*?"lastInspectionDate":(null|"[^"]*"),"facilityName":"((?:[^"\\]|\\.)*)".*?"siteAddress":(?:null|"((?:[^"\\]|\\.)*)").*?"latitude":([^,]*),"longitude":([^,}]*)""",
            RegexOption.DOT_MATCHES_ALL,
        )
    }
}
