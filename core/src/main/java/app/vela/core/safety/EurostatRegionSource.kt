package app.vela.core.safety

import app.vela.core.model.LatLng
import app.vela.core.model.LatLngBounds
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One NUTS region with its newest bundled figures: [violence] = homicide + assault, [robbery], [vehicle] = theft of a motorized land vehicle (null = not published). */
class EuRegion(
    val code: String, val name: String, val year: Int, val residents: Int,
    val violence: Int?, val robbery: Int?, val vehicle: Int?, val level: Int, val rings: List<DoubleArray>,
) {
    val south: Double; val west: Double; val north: Double; val east: Double

    init {
        var s = 90.0; var w = 180.0; var n = -90.0; var e = -180.0
        for (r in rings) for (i in r.indices step 2) {
            s = minOf(s, r[i]); n = maxOf(n, r[i]); w = minOf(w, r[i + 1]); e = maxOf(e, r[i + 1])
        }
        south = s; west = w; north = n; east = e
    }

    val country: String get() = code.substring(0, 2)

    fun holds(lat: Double, lng: Double): Boolean =
        lat in south..north && lng in west..east && rings.any { SafetyCities.inRing(it, lat, lng) }
}

/** The country's own totals for one year, the reference every region of that country is read against. */
class EuCountryRef(val residents: Long, val violence: Int?, val robbery: Int?, val vehicle: Int?)

/**
 * The bundled snapshot of Eurostat's police-recorded offences by NUTS region (`eu_regions.json`, built from the keyless
 * `crim_gen_reg` JSON-stat table and the GISCO 2021 NUTS 1:60M outlines rounded to about 100 m): 1,090 regions in 31
 * countries (NUTS 3 where the country reports it, NUTS 2 otherwise), newest year 2021 to 2024 per region. France and the
 * Netherlands are left to their own sources; Turkey is left out because its counts are not comparable.
 */
object EuRegionData {
    private const val RESOURCE = "/app/vela/core/safety/eu_regions.json"

    class Table(val regions: List<EuRegion>, val refs: Map<String, Map<Int, EuCountryRef>>)

    val table: Table by lazy {
        val body = try {
            EuRegionData::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        parse(body)
    }

    fun parse(body: String): Table {
        val root = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return Table(emptyList(), emptyMap())
        fun n(o: JsonObject, k: String): Int? = o[k].dbl()?.toInt()
        val regions = ((root["regions"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val rings = ((o["g"] as? JsonArray) ?: return@mapNotNull null).mapNotNull { ring ->
                (ring as? JsonArray)?.mapNotNull { it.dbl() }?.takeIf { it.size >= 6 && it.size % 2 == 0 }?.toDoubleArray()
            }
            if (rings.isEmpty()) return@mapNotNull null
            EuRegion(
                o.s("c") ?: return@mapNotNull null, o.s("n") ?: "", n(o, "y") ?: return@mapNotNull null, n(o, "p") ?: return@mapNotNull null,
                n(o, "v"), n(o, "r"), n(o, "k"), n(o, "l") ?: 3, rings,
            )
        }.sortedByDescending { it.level }
        val refs = HashMap<String, Map<Int, EuCountryRef>>()
        (root["ref"] as? JsonObject)?.forEach { (cc, years) ->
            val m = HashMap<Int, EuCountryRef>()
            (years as? JsonObject)?.forEach { (y, v) ->
                val o = v as? JsonObject ?: return@forEach
                val year = y.toIntOrNull() ?: return@forEach
                m[year] = EuCountryRef(o["p"].dbl()?.toLong() ?: return@forEach, n(o, "v"), n(o, "r"), n(o, "k"))
            }
            refs[cc] = m
        }
        return Table(regions, refs)
    }

    /** The region whose outline holds the point (NUTS 3 before NUTS 2); null in the sea or in a country the table does not hold. */
    fun regionAt(lat: Double, lng: Double): EuRegion? = table.regions.firstOrNull { it.holds(lat, lng) }
}

/** Residents and the three counts of one region or country in one year (null = not published). */
internal class EuCells(val residents: Double, val violence: Double?, val robbery: Double?, val vehicle: Double?)

/**
 * Europe by NUTS region (Germany by Landkreis and kreisfreie Stadt, Spain and Italy by province, Poland by powiat group,
 * and 29 more countries): Eurostat's `crim_gen_reg` table of police-recorded offences, a keyless JSON-stat API. The
 * region comes from the bundled GISCO outlines ([EuRegionData], no request), the figures from the bundle, refreshed
 * with one small request (the region and its country, years since the snapshot) when a place is opened. Violence =
 * intentional homicide + assault (ICCS 0101 + 02011), robbery = ICCS 0401, vehicle = theft of a motorized land vehicle
 * (ICCS 050211); general theft and burglary are not traveller categories here. Each country is read against its own
 * national figure of the same year, because countries define and record offences differently: a ratio is meaningful
 * inside a country, a count across countries is not. A point outside every outline has no data.
 */
class EurostatRegionSource(
    private val fetcher: SafetyFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
    /** A finer source asked first for a place in Spain (the municipal table); its answer wins, anything else falls to the region rows below. */
    private val spainFirst: SafetySource? = null,
) : SafetySource {
    override val id = "eurostat-region"
    override val attribution = spainFirst?.let { "$ATTRIBUTION; ${it.attribution}" } ?: ATTRIBUTION

    private val cache = HashMap<String, Pair<Long, AreaData>>()

    override suspend fun load(req: SafetyRequest): SafetyData? {
        val found = EuRegionData.regionAt(req.center.lat, req.center.lng)
        // The municipal table also holds Ceuta and Melilla, which the NUTS outlines leave out.
        if (found == null || found.country == "ES") spainFirst?.load(req)?.let { return it }
        val region = found ?: return null
        synchronized(cache) { cache[region.code] }?.takeIf { clock() - it.first in 0 until CACHE_MS }?.let { return it.second }
        val live = fetcher.get(liveUrl(region.code, region.country, region.year))?.let { liveYears(it, region.code, region.country) }
            ?.filterKeys { it > region.year }?.maxByOrNull { it.key }
        val snapRef = EuRegionData.table.refs[region.country]?.get(region.year)
        val data = when {
            live != null -> build(region, live.key, live.value.first, live.value.second)
            snapRef != null -> build(
                region, region.year,
                EuCells(region.residents.toDouble(), region.violence?.toDouble(), region.robbery?.toDouble(), region.vehicle?.toDouble()),
                EuCells(snapRef.residents.toDouble(), snapRef.violence?.toDouble(), snapRef.robbery?.toDouble(), snapRef.vehicle?.toDouble()),
            )
            else -> null
        } ?: return null
        synchronized(cache) { cache[region.code] = clock() to data }
        return data
    }

    private fun build(region: EuRegion, year: Int, own: EuCells, nat: EuCells): AreaData? {
        if (own.residents <= 0 || nat.residents <= 0) return null
        val counts = HashMap<SafetyCategory, Int>()
        val reference = HashMap<SafetyCategory, Double>()
        fun put(c: SafetyCategory, mine: Double?, national: Double?) {
            if (mine == null || national == null) return
            counts[c] = mine.toInt()
            reference[c] = national / nat.residents * 1000.0
        }
        put(SafetyCategory.VIOLENCE, own.violence, nat.violence)
        put(SafetyCategory.ROBBERY, own.robbery, nat.robbery)
        put(SafetyCategory.VEHICLE, own.vehicle, nat.vehicle)
        if (counts.isEmpty()) return null
        return AreaData(
            id, region.name, AreaUnit.REGION, counts, own.residents.toInt(), reference, "the ${adjective(region.country)} national rate",
            year.toString(), counts.keys.toSet(),
        )
    }

    /**
     * The JSON-stat reply as year -> (region cells, country cells), keeping only years where both have residents and a
     * figure. Residents are the largest count over its rate per 100,000 (the table has no population column).
     */
    internal fun liveYears(body: String, code: String, cc: String): Map<Int, Pair<EuCells, EuCells>>? {
        val root = parseObject(body) ?: return null
        val dims = (root["id"] as? JsonArray)?.mapNotNull { it.str() } ?: return null
        val size = (root["size"] as? JsonArray)?.mapNotNull { it.dbl()?.toInt() } ?: return null
        if (dims.size != size.size || dims.isEmpty()) return null
        val dimObj = root["dimension"] as? JsonObject ?: return null
        fun order(d: String): List<String>? =
            (((dimObj[d] as? JsonObject)?.get("category") as? JsonObject)?.get("index") as? JsonObject)?.entries
                ?.sortedBy { it.value.dbl() ?: 0.0 }?.map { it.key }
        val order = dims.map { order(it) ?: return null }
        val values = HashMap<Int, Double>()
        when (val v = root["value"]) {
            is JsonObject -> v.forEach { (k, x) -> val i = k.toIntOrNull(); val d = x.dbl(); if (i != null && d != null) values[i] = d }
            is JsonArray -> v.forEachIndexed { i, x -> x.dbl()?.let { values[i] = it } }
            else -> return null
        }
        val strides = IntArray(size.size)
        var s = 1
        for (i in size.indices.reversed()) { strides[i] = s; s *= size[i] }
        val dUnit = dims.indexOf("unit"); val dIccs = dims.indexOf("iccs"); val dGeo = dims.indexOf("geo"); val dTime = dims.indexOf("time")
        if (listOf(dUnit, dIccs, dGeo, dTime).any { it < 0 }) return null
        class Acc { val nr = HashMap<String, Double>(); val rate = HashMap<String, Double>() }
        val acc = HashMap<Pair<String, String>, Acc>()
        for ((flat, v) in values) {
            fun at(d: Int) = order[d][(flat / strides[d]) % size[d]]
            val geo = at(dGeo)
            if (geo != code && geo != cc) continue
            val a = acc.getOrPut(geo to at(dTime)) { Acc() }
            when (at(dUnit)) { "NR" -> a.nr[at(dIccs)] = v; "P_HTHAB" -> a.rate[at(dIccs)] = v }
        }
        fun cells(a: Acc?): EuCells? {
            a ?: return null
            var pop = 0.0
            for ((k, n) in a.nr) { val r = a.rate[k]; if (r != null && r > 0 && n > 0) pop = maxOf(pop, n / r * 100_000) }
            if (pop <= 0) return null
            val assault = a.nr["ICCS02011"]
            return EuCells(pop, assault?.let { it + (a.nr["ICCS0101"] ?: 0.0) }, a.nr["ICCS0401"], a.nr["ICCS050211"])
        }
        val out = HashMap<Int, Pair<EuCells, EuCells>>()
        for (y in order[dTime]) {
            val own = cells(acc[code to y]) ?: continue
            val nat = cells(acc[cc to y]) ?: continue
            out[y.toIntOrNull() ?: continue] = own to nat
        }
        return out
    }

    companion object {
        const val CACHE_MS = 12L * 3_600_000
        const val ATTRIBUTION = "Eurostat regional crime statistics"
        const val API = "https://ec.europa.eu/eurostat/api/dissemination/statistics/1.0/data/crim_gen_reg"

        fun liveUrl(code: String, cc: String, sinceYear: Int) =
            "$API?format=JSON&lang=en&geo=$code&geo=$cc&sinceTimePeriod=$sinceYear" +
                "&iccs=ICCS0101&iccs=ICCS02011&iccs=ICCS0401&iccs=ICCS050211"

        private val ADJECTIVES = mapOf(
            "AL" to "Albanian", "AT" to "Austrian", "BE" to "Belgian", "BG" to "Bulgarian", "CH" to "Swiss", "CY" to "Cypriot",
            "CZ" to "Czech", "DE" to "German", "DK" to "Danish", "EL" to "Greek", "ES" to "Spanish",
            "FI" to "Finnish", "HR" to "Croatian", "HU" to "Hungarian", "IE" to "Irish", "IS" to "Icelandic", "IT" to "Italian",
            "LI" to "Liechtenstein", "LT" to "Lithuanian", "LU" to "Luxembourg", "LV" to "Latvian", "ME" to "Montenegrin",
            "MT" to "Maltese", "NO" to "Norwegian", "PL" to "Polish", "PT" to "Portuguese", "RO" to "Romanian", "RS" to "Serbian",
            "SE" to "Swedish", "SI" to "Slovenian", "SK" to "Slovak",
        )

        fun adjective(cc: String): String = ADJECTIVES[cc] ?: "national"

        /** Country boxes (the profile gate), one per Eurostat country this source answers; the outlines decide the exact place. */
        val BOXES: Map<String, LatLngBounds> = mapOf(
            "DE" to LatLngBounds(47.2, 5.8, 55.1, 15.1), "ES" to LatLngBounds(35.9, -9.4, 43.9, 4.4), "IT" to LatLngBounds(36.6, 6.6, 47.1, 18.6),
            "PL" to LatLngBounds(49.0, 14.1, 54.9, 24.2), "RO" to LatLngBounds(43.6, 20.2, 48.3, 29.8), "BE" to LatLngBounds(49.5, 2.5, 51.5, 6.4),
            "AT" to LatLngBounds(46.3, 9.5, 49.1, 17.2), "CH" to LatLngBounds(45.8, 5.95, 47.85, 10.5), "SE" to LatLngBounds(55.3, 10.9, 69.1, 24.2),
            "PT" to LatLngBounds(36.9, -9.6, 42.2, -6.1), "EL" to LatLngBounds(34.8, 19.3, 41.8, 28.3), "HU" to LatLngBounds(45.7, 16.1, 48.6, 22.9),
            "CZ" to LatLngBounds(48.5, 12.1, 51.1, 18.9), "BG" to LatLngBounds(41.2, 22.3, 44.3, 28.7), "RS" to LatLngBounds(42.2, 18.8, 46.2, 23.0),
            "HR" to LatLngBounds(42.3, 13.4, 46.6, 19.5), "SK" to LatLngBounds(47.7, 16.8, 49.65, 22.6), "FI" to LatLngBounds(59.7, 19.0, 70.2, 31.7),
            "NO" to LatLngBounds(57.9, 4.4, 71.3, 31.2), "DK" to LatLngBounds(54.5, 8.0, 57.8, 15.3), "IE" to LatLngBounds(51.4, -10.6, 55.4, -5.9),
            "LT" to LatLngBounds(53.9, 20.9, 56.5, 26.9), "LV" to LatLngBounds(55.6, 20.9, 58.1, 28.3),
            "SI" to LatLngBounds(45.4, 13.3, 46.9, 16.6), "AL" to LatLngBounds(39.6, 19.2, 42.7, 21.1), "ME" to LatLngBounds(41.8, 18.4, 43.6, 20.4),
            "LU" to LatLngBounds(49.4, 5.7, 50.2, 6.55), "MT" to LatLngBounds(35.75, 14.15, 36.1, 14.6), "CY" to LatLngBounds(34.5, 32.2, 35.75, 34.65),
            "IS" to LatLngBounds(63.2, -24.6, 66.6, -13.4),
        )

        fun covers(p: LatLng): Boolean = BOXES.values.any { p.lat in it.south..it.north && p.lng in it.west..it.east }
    }
}
