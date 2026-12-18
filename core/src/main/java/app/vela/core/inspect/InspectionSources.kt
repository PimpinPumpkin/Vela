package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.safety.SafetyFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.net.URLEncoder

internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

internal fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

internal fun JsonObject.num(k: String): Double = str(k)?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: Double.NaN

internal val RETRY_STATUS = setOf(502, 503, 504)
internal const val RETRY_DELAY_MS = 700L
internal const val RETRY_TRIES = 3

internal fun day(s: String?): String? = s?.take(10)?.takeIf { it.length == 10 && it[4] == '-' }

/** A busy open-data host answers 502, 503 or 504 now and then (New York City's Socrata did on 2026-12-01): two more tries after 700 ms and 1.4 s, which never count toward the host backoff. */
internal suspend fun SafetyFetcher.json(url: String, headers: Map<String, String> = emptyMap()): JsonElement {
    var reply = getWithStatus(url, headers, null, countThrottle = false)
    var tries = 1
    while (reply != null && reply.status in RETRY_STATUS && tries < RETRY_TRIES) {
        delay(RETRY_DELAY_MS * tries)
        reply = getWithStatus(url, headers, null, countThrottle = false)
        tries++
    }
    if (reply != null && reply.status !in 200..299) throw InspectionFetchException("http ${reply.status}")
    val body = reply?.body ?: throw InspectionFetchException("no reply")
    return try { Json.parseToJsonElement(body) } catch (e: Exception) { throw InspectionFetchException("bad json") }
}

internal fun records(root: JsonElement): List<JsonObject> =
    (root as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

internal fun bbox(lat: Double, lng: Double, s: Double, w: Double, n: Double, e: Double) = lat in s..n && lng in w..e

/** True when the country outlines put the position in [iso]: a source whose box crosses a border leaves the neighbor out with it, so no request is spent that can only come back empty. */
internal fun inCountry(lat: Double, lng: Double, iso: String) = app.vela.core.safety.SafetyCountryOutlines.isoAt(lat, lng) == iso

internal fun record(authority: String, entries: List<InspectionEntry>, statusText: String, grade: String?, url: String?): InspectionRecord? {
    val e = entries.sortedByDescending { it.date }
    val last = e.firstOrNull() ?: return null
    return InspectionRecord(authority, last.status, statusText, last.result, grade, last.date, e, url)
}

private fun band(score: Int, passMin: Int, okMin: Int) = when { score >= passMin -> InspectionStatus.PASS; score >= okMin -> InspectionStatus.CONDITIONAL; else -> InspectionStatus.FAIL }

/** Socrata "within_circle" geo filter, URL encoded. */
internal fun circle(col: String, lat: Double, lng: Double, m: Int) = enc("within_circle($col,$lat,$lng,$m)")

private fun pickRecord(name: String, address: String?, lat: Double, lng: Double, list: List<Pair<Premises, InspectionRecord>>): InspectionRecord? {
    val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list.map { it.first }) ?: return null
    return list.first { it.first === p }.second
}

/** England, Wales, Northern Ireland (FHRS 0 to 5) and Scotland (FHIS Pass / Improvement Required): the Food Standards Agency API. */
class UkFsaSource(private val fetcher: SafetyFetcher) : FoodInspectionSource {
    override val id = "uk-fsa"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 49.8, -8.7, 60.9, 1.9) && !inCountry(lat, lng, "IE")

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val url = "https://api.ratings.food.gov.uk/Establishments?latitude=$lat&longitude=$lng&maxDistanceLimit=1&sortOptionKey=distance&pageSize=60"
        val root = fetcher.json(url, mapOf("x-api-version" to "2", "Accept" to "application/json"))
        return pickRecord(name, address, lat, lng, parse(root))
    }

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> =
        (root as? JsonObject)?.get("establishments")?.jsonArray?.mapNotNull { it as? JsonObject }?.mapNotNull { o ->
            val name = o.str("BusinessName") ?: return@mapNotNull null
            val date = day(o.str("RatingDate")) ?: return@mapNotNull null
            val raw = o.str("RatingValue") ?: return@mapNotNull null
            val n = raw.toIntOrNull()
            val (status, text, grade) = when {
                n != null -> Triple(if (n >= 4) InspectionStatus.PASS else if (n >= 2) InspectionStatus.CONDITIONAL else InspectionStatus.FAIL, "Food hygiene rating $n", n.toString())
                raw.equals("Pass", true) || raw.equals("Pass and Eat Safe", true) -> Triple(InspectionStatus.PASS, "Passed inspection", null)
                raw.equals("Improvement Required", true) -> Triple(InspectionStatus.CONDITIONAL, "Improvement required", null)
                else -> return@mapNotNull null
            }
            val geo = o["geocode"] as? JsonObject
            val addr = listOfNotNull(o.str("AddressLine1"), o.str("AddressLine2"), o.str("PostCode")).joinToString(", ")
            val key = o.str("FHRSID") ?: name
            val rec = InspectionRecord(
                o.str("LocalAuthorityName")?.let { "Food Standards Agency, $it" } ?: "Food Standards Agency", status, raw, text, grade, date,
                listOf(InspectionEntry(date, text, status, null)), "https://ratings.food.gov.uk/business/$key",
            )
            Premises(name, addr, geo?.num("latitude") ?: Double.NaN, geo?.num("longitude") ?: Double.NaN, key) to rec
        } ?: emptyList()
}

/** New York City DOHMH: premises by position, then that premises' inspections by CAMIS. */
class NycSource(private val fetcher: SafetyFetcher) : FoodInspectionSource {
    override val id = "nyc-dohmh"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 40.49, -74.27, 40.92, -73.68)
    private val base = "https://data.cityofnewyork.us/resource/43nn-pn8j.json"

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val q1 = "$base?\$select=" + enc("distinct camis,dba,building,street,latitude,longitude") + "&\$where=" + circle("location", lat, lng, 80) + "&\$limit=60"
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), premises(fetcher.json(q1))) ?: return null
        val q2 = "$base?\$select=" + enc("inspection_date,grade,score,action,violation_code") + "&\$where=" + enc("camis='${p.key.filter(Char::isDigit)}'") +
            "&\$order=" + enc("inspection_date DESC") + "&\$limit=400"
        return history(fetcher.json(q2), p.key)
    }

    internal fun premises(root: JsonElement) = records(root).mapNotNull { o ->
        val camis = o.str("camis") ?: return@mapNotNull null
        Premises(o.str("dba") ?: return@mapNotNull null, listOfNotNull(o.str("building"), o.str("street")).joinToString(" ").replace(Regex("\\s+"), " "), o.num("latitude"), o.num("longitude"), camis)
    }

    internal fun history(root: JsonElement, camis: String): InspectionRecord? {
        val entries = records(root).filter { day(it.str("inspection_date"))?.startsWith("19") != true }.groupBy { day(it.str("inspection_date")) }.mapNotNull { (d, rows) ->
            d ?: return@mapNotNull null
            val violations = rows.count { it.str("violation_code") != null }
            val closed = rows.any { r -> r.str("action")?.lowercase()?.let { "closed by dohmh" in it && "re-" !in it } == true }
            val grade = rows.firstNotNullOfOrNull { it.str("grade") }
            val score = rows.firstNotNullOfOrNull { it.str("score")?.toIntOrNull() }
            when {
                closed -> InspectionEntry(d, "Closed by inspector", InspectionStatus.CLOSED, violations)
                grade == "A" -> InspectionEntry(d, "Grade A", InspectionStatus.PASS, violations)
                grade == "B" -> InspectionEntry(d, "Grade B", InspectionStatus.CONDITIONAL, violations)
                grade == "C" -> InspectionEntry(d, "Grade C", InspectionStatus.FAIL, violations)
                score != null -> InspectionEntry(d, "Score $score", band(100 - score, 87, 73), violations)
                else -> null
            }
        }
        val last = entries.maxByOrNull { it.date } ?: return null
        val grade = last.result.removePrefix("Grade ").removePrefix("Score ").takeIf { it != last.result || last.result.startsWith("Score") }
        return record("NYC Health Department", entries, last.result, grade, "https://data.cityofnewyork.us/d/43nn-pn8j")
    }
}

/** Chicago Department of Public Health: premises by position, then its inspections by license. */
class ChicagoSource(private val fetcher: SafetyFetcher) : FoodInspectionSource {
    override val id = "chicago-cdph"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 41.64, -87.94, 42.03, -87.52)
    private val base = "https://data.cityofchicago.org/resource/4ijn-s7e5.json"

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val q1 = "$base?\$select=" + enc("distinct license_,dba_name,aka_name,address,latitude,longitude") + "&\$where=" + circle("location", lat, lng, 80) + "&\$limit=60"
        val all = premises(fetcher.json(q1))
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), all) ?: return null
        val q2 = historyUrl(licenses(p, all))
        return history(fetcher.json(q2))
    }

    /** Every license the city has issued to this business at this spot: a restaurant that renewed under a new license number has old rows (2014) under the old one and the newest under the new. */
    internal fun licenses(p: Premises, all: List<Premises>): List<String> =
        all.filter { c -> c.key == p.key || (InspectionMatcher.sameBusiness(p.name, c.name) && (InspectionMatcher.sameAddress(p.address, c.address) || near(p, c))) }
            .map { it.key.filter(Char::isDigit) }.filter { it.isNotEmpty() }.distinct().take(6)

    private fun near(a: Premises, b: Premises) = !a.lat.isNaN() && !b.lat.isNaN() && LatLng(a.lat, a.lng).distanceTo(LatLng(b.lat, b.lng)) <= 40.0

    /** The newest 15 inspections of those licenses, newest first on the server (the sort is the whole point: no cap may cut the newest off). */
    internal fun historyUrl(licenses: List<String>): String =
        "$base?\$select=" + enc("inspection_date,results,violations") + "&\$where=" + enc("license_ in (" + licenses.joinToString(",") { "'$it'" } + ")") +
            "&\$order=" + enc("inspection_date DESC") + "&\$limit=15"

    internal fun premises(root: JsonElement) = records(root).flatMap { o ->
        val lic = o.str("license_") ?: return@flatMap emptyList()
        listOfNotNull(o.str("dba_name"), o.str("aka_name")).distinct().map { Premises(it, o.str("address"), o.num("latitude"), o.num("longitude"), lic) }
    }

    internal fun history(root: JsonElement): InspectionRecord? {
        val entries = records(root).mapNotNull { o ->
            val d = day(o.str("inspection_date")) ?: return@mapNotNull null
            val n = o.str("violations")?.split(" | ")?.count { it.isNotBlank() } ?: 0
            when (o.str("results")) {
                "Pass" -> InspectionEntry(d, "Passed inspection", InspectionStatus.PASS, n)
                "Pass w/ Conditions" -> InspectionEntry(d, "Passed with conditions", InspectionStatus.CONDITIONAL, n)
                "Fail" -> InspectionEntry(d, "Failed inspection", InspectionStatus.FAIL, n)
                else -> null
            }
        }
        val raw = records(root).firstOrNull { day(it.str("inspection_date")) == entries.maxByOrNull { e -> e.date }?.date }?.str("results") ?: return null
        return record("Chicago Department of Public Health", entries, raw, null, "https://data.cityofchicago.org/d/4ijn-s7e5")
    }
}

/** Toronto DineSafe: one row per deficiency, found by a name word and matched by position. */
class TorontoSource(private val fetcher: SafetyFetcher) : FoodInspectionSource {
    override val id = "toronto-dinesafe"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 43.58, -79.64, 43.86, -79.11)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val words = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.take(2).joinToString(" ")
        // The feed can list a venue under its legal name ("PAI RESTAURANT" for "PAI Northern Thai Kitchen"): a miss by name asks again by street number and street.
        val street = InspectionMatcher.addressKey(address)?.let { it.first + " " + it.second }
        for (q in listOfNotNull(words.ifEmpty { null }, street)) {
            val url = "https://ckan0.cf.opendata.inter.prod-toronto.ca/api/3/action/datastore_search?resource_id=75dbb3ff-8281-4f03-9de2-bd1214761302&limit=400&sort=" +
                enc("inspectionDate desc") + "&q=" + enc(q)
            pickRecord(name, address, lat, lng, parse(fetcher.json(url)))?.let { return it }
        }
        return null
    }

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> {
        val rows = ((root as? JsonObject)?.get("result") as? JsonObject)?.get("records")?.jsonArray?.mapNotNull { it as? JsonObject } ?: return emptyList()
        return rows.groupBy { it.str("estId") ?: it.str("estName") ?: "" }.mapNotNull { (key, rs) ->
            val first = rs.first()
            val entries = rs.groupBy { day(it.str("inspectionDate")) }.mapNotNull { (d, g) ->
                d ?: return@mapNotNull null
                val n = g.count { it.str("deficiencyDesc") != null || it.str("typeDesc") != null }
                when (g.first().str("inspectionStatus")) {
                    "Pass" -> InspectionEntry(d, "Passed inspection", InspectionStatus.PASS, n)
                    "Conditional Pass" -> InspectionEntry(d, "Conditional pass", InspectionStatus.CONDITIONAL, n)
                    "Closed" -> InspectionEntry(d, "Closed by inspector", InspectionStatus.CLOSED, n)
                    else -> null
                }
            }
            val last = entries.maxByOrNull { it.date } ?: return@mapNotNull null
            val raw = rs.first { day(it.str("inspectionDate")) == last.date }.str("inspectionStatus")
            val rec = record("Toronto Public Health (DineSafe)", entries, raw ?: last.result, null, "https://www.toronto.ca/community-people/health-wellness-care/health-programs-advice/food-safety/dinesafe/") ?: return@mapNotNull null
            Premises(first.str("estName") ?: return@mapNotNull null, first.str("address"), first.num("latitude"), first.num("longitude"), key) to rec
        }
    }
}

/** San Francisco Public Health, current dataset: one row per inspection with a Pass / Conditional Pass / Closure rating. */
class SanFranciscoSource(private val fetcher: SafetyFetcher) : FoodInspectionSource {
    override val id = "sf-dph"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 37.70, -123.02, 37.83, -122.35)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val url = "https://data.sfgov.org/resource/tvy3-wexg.json?\$select=" + enc("permit_number,dba,street_address,latitude,longitude,inspection_date,facility_rating_status,violation_count") +
            "&\$where=" + circle("point", lat, lng, 80) + "&\$order=" + enc("inspection_date DESC") + "&\$limit=150"
        return pickRecord(name, address, lat, lng, parse(fetcher.json(url)))
    }

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> =
        records(root).groupBy { it.str("permit_number") ?: "" }.mapNotNull { (key, rs) ->
            val entries = rs.mapNotNull { o ->
                val d = day(o.str("inspection_date")) ?: return@mapNotNull null
                val n = o.str("violation_count")?.toIntOrNull() ?: 0
                when (o.str("facility_rating_status")) {
                    "Pass" -> InspectionEntry(d, "Passed inspection", InspectionStatus.PASS, n)
                    "Conditional Pass" -> InspectionEntry(d, "Conditional pass", InspectionStatus.CONDITIONAL, n)
                    "Closure" -> InspectionEntry(d, "Closed by inspector", InspectionStatus.CLOSED, n)
                    else -> null
                }
            }
            val first = rs.first()
            val rec = record("San Francisco Department of Public Health", entries, entries.maxByOrNull { it.date }?.result ?: "", null, "https://data.sfgov.org/d/tvy3-wexg") ?: return@mapNotNull null
            Premises(first.str("dba") ?: return@mapNotNull null, first.str("street_address"), first.num("latitude"), first.num("longitude"), key) to rec
        }
}

/** Austin Public Health: one row per inspection with a 0 to 100 score. */
class AustinSource(private val fetcher: SafetyFetcher) : FoodInspectionSource {
    override val id = "austin-aph"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 30.07, -97.94, 30.52, -97.56)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val url = "https://data.austintexas.gov/resource/ecmv-9xxi.json?\$select=" + enc("restaurant_name,address,facility_id,inspection_date,score,lat,lng") +
            "&\$where=" + circle("georeferenct", lat, lng, 80) + "&\$order=" + enc("inspection_date DESC") + "&\$limit=150"
        pickRecord(name, address, lat, lng, parse(fetcher.json(url)))?.let { return it }
        // A feed that geocodes a venue at an old or wrong address ("1001 E 3rd St" for a restaurant on another street) has nothing within 80 m: ask by name across the city and take the one premises of that name.
        val words = InspectionMatcher.queryWords(name).filter { it.length >= 3 && it.all { c -> c.isLetterOrDigit() } }.take(3)
        if (words.isEmpty()) return null
        val like = words.joinToString(" AND ") { "upper(restaurant_name) like '%" + it.uppercase() + "%'" }
        val byName = parse(fetcher.json("https://data.austintexas.gov/resource/ecmv-9xxi.json?\$select=" + enc("restaurant_name,address,facility_id,inspection_date,score,lat,lng") +
            "&\$where=" + enc(like) + "&\$order=" + enc("inspection_date DESC") + "&\$limit=150"))
        val same = byName.filter { InspectionMatcher.sameBusiness(name, it.first.name) && InspectionMatcher.nameSimilarity(name, it.first.name) >= 0.9 }
        return same.singleOrNull()?.also { InspectionMatcher.noteMatch(name, it.first.name, it.first.address, "lone name") }?.second
    }

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> =
        records(root).groupBy { it.str("facility_id") ?: "" }.mapNotNull { (key, rs) ->
            val entries = rs.mapNotNull { o ->
                val d = day(o.str("inspection_date")) ?: return@mapNotNull null
                val s = o.str("score")?.toDoubleOrNull()?.toInt() ?: return@mapNotNull null
                InspectionEntry(d, "Score $s", band(s, 90, 70), null)
            }
            val last = entries.maxByOrNull { it.date } ?: return@mapNotNull null
            val first = rs.first()
            val rec = record("Austin Public Health", entries, last.result, last.result.removePrefix("Score "), "https://data.austintexas.gov/d/ecmv-9xxi") ?: return@mapNotNull null
            Premises(first.str("restaurant_name") ?: return@mapNotNull null, first.str("address"), first.num("lat"), first.num("lng"), key) to rec
        }
}

/**
 * The catalog, the cache and the one entry point the place sheet calls. Sources are tried in catalog order: an official open-data
 * feed first, an aggregator after it (where no official feed exists, or when the official one fails or has no match).
 * A transport failure is not cached; a clean miss from every source is, for a day, and only while the name, address, sources asked and [build] are unchanged.
 * [build] names the app build (version name and code): a miss made by an older matcher or bundled list is never reused by a newer one, which would
 * hide a match the update was made to find until the day runs out.
 */
class FoodInspections(private val sources: List<FoodInspectionSource>, private val cache: InspectionCache, private val build: String = "") {
    /**
     * [nativeName] is the name in the place's own script when the map shows another (Google's place reply, field 101): a feed in Hangul,
     * Cyrillic or Devanagari is asked with it when the map name finds nothing.
     */
    suspend fun lookup(name: String, address: String?, lat: Double, lng: Double, nativeName: String? = null): InspectionRecord? {
        val covering = sources.filter { it.covers(lat, lng, null) }
        if (covering.isEmpty()) {
            log("none", "nocover", System.currentTimeMillis())
            return null
        }
        val key = "${"%.5f".format(java.util.Locale.ROOT, lat)}|${"%.5f".format(java.util.Locale.ROOT, lng)}|${name.lowercase()}"
        // what the matchers see: names, the whole address text, which sources are asked and the build that asked; a miss is reused only while these are equal
        val fp = listOf(name, nativeName.orEmpty(), address.orEmpty(), covering.joinToString(",") { it.id }, build)
            .joinToString("|") { it.trim().lowercase().replace(Regex("\\s+"), " ") }
        cache.get(key, fp)?.let { return it.record }
        var failed = false
        val names = listOfNotNull(name, nativeName?.trim()?.takeIf { it.isNotEmpty() && !it.equals(name, ignoreCase = true) })
        for (n in names) {
            for (src in covering) {
                val t0 = System.currentTimeMillis()
                try {
                    InspectionMatcher.lastMatch = null
                    InspectionMatcher.lastCandidates = -1
                    val found = src.lookup(n, address, lat, lng)
                    val rec = found?.let { r -> InspectionMatcher.lastMatch.let { m -> r.copy(sourceId = src.id, matchedName = m?.name, matchScore = m?.score) } }
                    log(src.id, if (rec != null) "hit rule=${InspectionMatcher.lastMatch?.rule ?: "-"}" else "miss", t0, InspectionMatcher.lastCandidates)
                    if (rec != null) {
                        cache.put(key, rec)
                        return rec
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log(src.id, "fail ${e.javaClass.simpleName} ${e.message?.take(40)}", t0)
                    failed = true
                }
            }
        }
        if (!failed) cache.put(key, null, fp)
        return null
    }

    fun covers(lat: Double, lng: Double) = sources.any { it.covers(lat, lng, null) }

    /** One line per source asked: its id, hit, miss or the failure, and the milliseconds. Never a name, an address or a position. */
    private fun log(id: String, what: String, t0: Long, cands: Int = -1) {
        runCatching { android.util.Log.i("VelaInspect", "src=$id $what cands=$cands ms=${System.currentTimeMillis() - t0}") }
    }

    companion object {
        fun catalog(fetcher: SafetyFetcher, http: InspectionHttp = OkInspectionHttp()): List<FoodInspectionSource> = all(fetcher, http).filter { it.id !in InspectionOff.reasons }

        /** Every source in the code, switched off or not (the harness and the tests read this). */
        internal fun all(fetcher: SafetyFetcher, http: InspectionHttp): List<FoodInspectionSource> =
            listOf(
                UkFsaSource(fetcher), NycSource(fetcher), ChicagoSource(fetcher), TorontoSource(fetcher), SanFranciscoSource(fetcher), AustinSource(fetcher),
            ) +
                genericInspectionSources(http) + // sp-inspect3: official feeds read by the generic readers (InspectionAuthorities.kt)
                hyg2Sources(http) + // sp-hyg-b2-1206: Durham, Grand Erie, Vancouver Coastal, Windsor-Essex, Interior Health and Eastern Ontario (InspectionOntarioBc.kt); the authorities' own portals come before the Pass or Fail aggregator that lists some of the same cities
                listOf(PassOrFailSource(http), OpenWarningSource(http), OivakarttaSource(http), TaiwanHygieneSource(), TaiwanNationalHygieneSource(), NswPenaltySource(), SfaSafeSource(http), FehdSuspensionSource(http)) +
                europeInspectionSources(http) + // sp-foodeurope-1202: Stockholm, Linkoping and the bundled enforcement lists (InspectionEurope.kt)
                channelIslandSources(http) + // sp-cifood-1203: Jersey Eat Safe and Guernsey FHIS (InspectionIslands.kt)
                bermudaPunjabSources(http) + // sp-bmpk-1203: Bermuda Scores on the Doors and the Punjab Food Authority star rating (InspectionBmPk.kt)
                estoniaOrdersSources(http) + // sp-eepta-1203: the Estonian Agriculture and Food Board's precepts (InspectionEstonia.kt)
                sanDiegoSources(http) + // sp-usau-1203: San Diego County SD Food Info (InspectionSanDiego.kt)
                harrisCountySources(http) + // sp-usau-1203: Harris County Public Health, outside the City of Houston (InspectionHarris.kt)
                sydneyScoresSources() + // sp-usau-1203: City of Sydney Scores on Doors, bundled; after the NSW penalty list in the order (InspectionSydney.kt)
                australiaExtraSources(http) + // Logan and Gold Coast Eat Safe, plus WA, VIC and SA conviction registers (InspectionAustralia.kt)
                usCitySources(http) + // sp-us2-1203: Maricopa County, Philadelphia and Washington DC (InspectionUsCities.kt)
                cdpEhsSources(http) + // sp-hyg-b1-1206: North Carolina counties and Salt Lake County on the CDP EHS portals (InspectionCdpEhs.kt)
                hiScoreSources(http) // sp-hyg-b1-1206: San Antonio on the scored healthinspections.us site (InspectionHiScores.kt)
    }
}

/**
 * Sources kept in the code but not asked (sp-inspect5 shipping rule: a source stays on only when at least 0.7 of the premises its feed holds are found
 * and none of 30 real restaurants gets another business's record). Each entry is the source id and why; a source returns when it passes again.
 */
internal object InspectionOff {
    val reasons: Map<String, String> = mapOf(
        "us-tn-doh" to "not measurable: the health department's site answers 403 to the build box, so no hit rate or wrong-match count exists; an earlier 4 of 8 sample is below proof",
    )
}
