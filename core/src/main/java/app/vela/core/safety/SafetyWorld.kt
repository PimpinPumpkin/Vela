package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One country's published rates (per 100,000 people) from the bundled crimewatches world table (UNODC + Eurostat). */
class WorldCountry(
    val iso2: String, val name: String, val year: Int?, val population: Long,
    val ratesPer100k: Map<SafetyCategory, Double>, val counts: Map<SafetyCategory, Int>,
    /** The UNODC homicide rate per 100,000, when the table has one. */
    val homicidePer100k: Double? = null,
    /** True when the [SafetyCategory.VIOLENCE] rate is the homicide rate itself (the row has no assault count). */
    val violenceIsHomicide: Boolean = false,
    /** The row's own `source_name` when the table carries one (Taiwan: the National Police Agency); blank for a UNODC row. */
    val sourceName: String = "",
)

/** One city's published rates; filled only from a verified city table. */
class WorldCity(
    val name: String, val iso2: String, val lat: Double, val lng: Double, val radiusKm: Double,
    val year: Int?, val ratesPer100k: Map<SafetyCategory, Double>, val counts: Map<SafetyCategory, Int>,
    val population: Long = 0L, val borough: Boolean = false, val sourceName: String = "", val sourceUrl: String = "",
    val ring: DoubleArray? = null,
    /** Homicides over the row's year from the same agency source, when published: the classifier's city anchor. */
    val homicides: Int? = null,
    /** The row's [SafetyCategory.THEFT_PERSON] figure is general theft (the FBI's larceny-theft), shown and weighed as "Theft", never "Theft from the person". */
    val generalTheft: Boolean = false,
)

/**
 * The worldwide baseline: a bundled country table (refreshed at most monthly) plus a coarse country-from-point
 * lookup, so every point on land can fall back to COUNTRY figures. Boxes are coarse by design (border towns can
 * read as the neighbor); they never answer at sea because no box covers open water away from a coast.
 */
object SafetyWorld {
    const val WORLD_URL = "https://www.crimewatches.com/api/v2/world"
    const val ATTRIBUTION = "UNODC and Eurostat figures via crimewatches.com"

    private val bundled: Map<String, WorldCountry> by lazy { parse(loadBundled()) }
    internal var cities: List<WorldCity> = SafetyCities.bundled.cities

    /** Same-source national reference rates for the bundled cities, by country code. */
    internal var peers: Map<String, CityPeer> = UsAgencies.withLarceny(SafetyCities.bundled.peers)

    private fun loadBundled(): String = try {
        SafetyWorld::class.java.getResourceAsStream("/app/vela/core/safety/cw_world.json")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
    } catch (e: Exception) { "" }

    /** crime_type strings that map cleanly onto a traveller category; general theft/burglary/fraud stay unmapped. */
    private fun categoryOf(crimeType: String, hasAssault: Boolean): SafetyCategory? = when (crimeType) {
        "robbery" -> SafetyCategory.ROBBERY
        "assault" -> SafetyCategory.VIOLENCE
        "auto_theft" -> SafetyCategory.VEHICLE
        "homicide" -> if (hasAssault) null else SafetyCategory.VIOLENCE
        else -> null
    }

    /** Cleans World Bank administrative suffixes ("Venezuela, RB" -> "Venezuela", "Egypt, Arab Rep." -> "Egypt", etc.). */
    internal fun cleanCountryName(raw: String): String {
        val t = raw.trim()
        return when (t) {
            "Korea, Rep." -> "South Korea"
            "Korea, Dem. People's Rep." -> "North Korea"
            "Congo, Dem. Rep." -> "DR Congo"
            "Congo, Rep." -> "Republic of the Congo"
            "Turkiye" -> "Turkey"
            "Slovak Republic" -> "Slovakia"
            "Kyrgyz Republic" -> "Kyrgyzstan"
            "Lao PDR" -> "Laos"
            "Russian Federation" -> "Russia"
            "Syrian Arab Republic" -> "Syria"
            "Micronesia, Fed. Sts." -> "Micronesia"
            else -> t
                .removeSuffix(", RB")
                .removeSuffix(", Arab Rep.")
                .removeSuffix(", Islamic Rep.")
                .removeSuffix(", Rep.")
                .removeSuffix(", The")
                .removeSuffix(" SAR, China")
                .trim()
        }
    }

    fun parse(body: String): Map<String, WorldCountry> {
        val root = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return emptyMap()
        val arr = root["countries"] as? JsonArray ?: return emptyMap()
        val out = LinkedHashMap<String, WorldCountry>()
        for (e in arr) {
            val o = e as? JsonObject ?: continue
            val iso = o.s("country_code")?.trim()?.uppercase() ?: continue
            val name = cleanCountryName(o.s("country_name") ?: continue)
            val pop = o["population"].dbl()?.toLong() ?: 0L
            val byType = (o["by_type"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
            val hasAssault = byType.any { it.s("crime_type") == "assault" }
            val counts = LinkedHashMap<SafetyCategory, Int>()
            for (t in byType) {
                val cat = categoryOf(t.s("crime_type") ?: continue, hasAssault) ?: continue
                val n = t["count"].dbl()?.toInt() ?: continue
                if (n > 0) counts.merge(cat, n, Int::plus)
            }
            val homicide = o["homicide_rate_per_100k"].dbl()
            if (homicide != null && homicide > 0 && SafetyCategory.VIOLENCE !in counts && pop > 0) {
                counts[SafetyCategory.VIOLENCE] = (homicide * pop / 100_000.0).toInt()
            }
            val rates = LinkedHashMap<SafetyCategory, Double>()
            if (pop > 0) for ((cat, n) in counts) rates[cat] = n * 100_000.0 / pop
            if (homicide != null && homicide > 0 && SafetyCategory.VIOLENCE !in rates) rates[SafetyCategory.VIOLENCE] = homicide
            if (rates.isEmpty()) continue
            out[iso] = WorldCountry(
                iso, name, o["latest_year"].dbl()?.toInt(), pop, rates, counts,
                homicidePer100k = homicide?.takeIf { it > 0 }, violenceIsHomicide = !hasAssault && rates.containsKey(SafetyCategory.VIOLENCE),
                sourceName = o.s("source_name")?.trim().orEmpty(),
            )
        }
        return out
    }

    fun countries(table: Map<String, WorldCountry> = bundled): Map<String, WorldCountry> = table

    /** Countries Eurostat publishes offence counts for ("EL" is Eurostat's Greece). */
    private val EUROSTAT: Set<String> by lazy { EurostatRegionSource.BOXES.keys.map { if (it == "EL") "GR" else it }.toSet() + "GR" }

    /**
     * The source a country's bundled figures come from: the UNODC homicide rate everywhere; Eurostat only where it covers the
     * country and the row carries offence counts; the country's own police statistics for the other rows with offence counts.
     * A row that names its own source (`source_name`) is credited to its publisher, the text before the first colon: the rest of that
     * string is the method and the population source, too long for a credit line.
     */
    fun sourceNameFor(iso: String, table: Map<String, WorldCountry> = bundled): String {
        val c = table[iso.uppercase()]
        c?.sourceName?.substringBefore(':')?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val hasOffences = c != null && c.counts.keys.any { !(it == SafetyCategory.VIOLENCE && c.violenceIsHomicide) }
        return when {
            !hasOffences -> "UNODC homicide statistics"
            iso.uppercase() in EUROSTAT -> "UNODC and Eurostat"
            else -> "UNODC and national police statistics"
        }
    }

    /** The world median rate per category across every country that publishes it: the COUNTRY tier's peer group. */
    fun worldMedians(table: Map<String, WorldCountry> = bundled): Map<SafetyCategory, Double> {
        val out = HashMap<SafetyCategory, Double>()
        for (cat in SafetyCategory.entries) {
            val values = table.values.mapNotNull { it.ratesPer100k[cat] }.sorted()
            if (values.isNotEmpty()) out[cat] = values[values.size / 2]
        }
        return out
    }

    fun countryAt(p: LatLng, table: Map<String, WorldCountry> = bundled): WorldCountry? =
        countryIsoAt(p)?.let { table[it] }

    fun cityAt(p: LatLng): WorldCity? = cityHitAt(p)?.row

    /** The row holding [p] and, for a United States fallback row, the scale it was taken at (city agency, county sheriff or state); null for a bundled city row. */
    internal class CityHit(val row: WorldCity, val usScope: UsScope?)

    internal fun cityHitAt(p: LatLng): CityHit? =
        SafetyCities.match(cities, p)?.let { CityHit(it, null) }
            ?: if (countryIsoAt(p) == "US") UsAgencies.at(p)?.let { CityHit(it.row, it.scope) } else null

    // Coarse land boxes (south, west, north, east), most specific first; open sea is in no box.
    private val BOXES: List<Triple<String, DoubleArray, Unit>> = listOf(
        box("SG", 1.1, 103.6, 1.5, 104.1), box("GB", 49.9, -5.8, 58.9, 1.9), box("IE", 51.4, -10.6, 55.4, -6.0),
        box("NL", 50.7, 3.3, 53.6, 7.3), box("BE", 49.5, 2.5, 51.6, 6.4), box("DK", 54.5, 8.0, 57.8, 12.7),
        box("PT", 36.9, -9.6, 42.2, -6.2), box("ES", 35.9, -9.4, 43.9, 3.4), box("FR", 41.3, -5.2, 51.1, 9.6),
        box("DE", 47.2, 5.8, 55.1, 15.1), box("CH", 45.8, 5.9, 47.9, 10.5), box("AT", 46.4, 9.5, 49.1, 17.2),
        box("IT", 35.5, 6.6, 47.1, 18.6), box("PL", 49.0, 14.1, 55.0, 24.2), box("CZ", 48.5, 12.1, 51.1, 18.9),
        box("SK", 47.7, 16.8, 49.7, 22.6), box("HU", 45.7, 16.1, 48.6, 23.0), box("GR", 34.8, 19.4, 41.8, 28.3),
        box("SE", 55.3, 11.0, 69.1, 24.2), box("NO", 57.9, 4.5, 71.2, 18.0), box("FI", 59.8, 19.1, 70.1, 31.6),
        box("RO", 43.6, 20.3, 48.3, 30.0), box("BG", 41.2, 22.4, 44.2, 28.7), box("UA", 44.4, 22.1, 52.4, 40.2),
        box("TR", 35.8, 25.7, 42.3, 45.0), box("JP", 30.0, 129.0, 46.0, 146.0), box("KR", 33.0, 124.5, 39.0, 130.0),
        box("TH", 5.5, 97.5, 20.5, 105.7), box("VN", 8.2, 102.1, 23.5, 109.5), box("MY", 0.9, 99.6, 7.5, 119.3),
        box("ID", -11.0, 95.0, 6.0, 141.0), box("PH", 5.0, 117.0, 18.7, 126.6), box("IN", 6.7, 68.1, 35.7, 97.4),
        box("PK", 23.5, 60.9, 37.1, 77.8), box("BD", 20.7, 88.0, 26.7, 92.7), box("MM", 9.5, 92.2, 29.5, 101.2),
        box("CN", 18.0, 73.5, 53.6, 135.1), box("EG", 21.9, 24.9, 31.7, 36.9), box("MA", 27.6, -11.0, 36.0, -1.0),
        box("DZ", 18.9, -8.7, 37.1, 12.0), box("NG", 4.2, 2.7, 13.9, 14.7), box("KE", -4.7, 33.9, 5.1, 41.9),
        box("ET", 3.4, 33.0, 14.8, 43.0), box("ZA", -34.9, 16.4, -22.1, 33.0), box("SA", 12.0, 34.5, 32.2, 55.7),
        box("IR", 25.0, 44.0, 39.8, 63.3), box("MX", 14.5, -118.4, 32.7, -86.7), box("BR", -33.8, -73.9, 5.3, -34.8),
        box("AR", -55.1, -73.6, -21.8, -53.6), box("CL", -55.7, -75.7, -17.5, -66.4), box("CO", -4.3, -79.1, 12.6, -66.8),
        box("PE", -18.4, -81.4, -0.0, -68.7), box("AU", -39.2, 112.9, -10.4, 153.7), box("NZ", -47.3, 166.4, -34.4, 178.6),
        box("RU", 41.0, 19.0, 77.0, 180.0), box("CA", 49.0, -141.0, 72.0, -52.0), box("US", 24.5, -125.0, 49.0, -66.5),
    )

    private fun box(iso: String, s: Double, w: Double, n: Double, e: Double) = Triple(iso, doubleArrayOf(s, w, n, e), Unit)

    /**
     * The country of a place: the one the place itself reports ([placeIso], from its address, see [SafetyPlaceCountry]), else the outlines at the position (borders, enclaves, coasts), else the coarse boxes.
     * When the address and the position name different countries the address wins, and one VelaSafety line records the pair of codes.
     */
    fun countryIsoAt(p: LatLng, placeIso: String? = null): String? {
        // The address names the country even when the table has no row for it (an island territory, a code the outlines know): the caller then finds no
        // figures and shows no row, instead of borrowing a neighbor's.
        if (placeIso != null && (placeIso in countries() || SafetyCountryOutlines.knows(placeIso))) {
            val byPosition = positionIsoAt(p)
            if (byPosition != null && byPosition != placeIso) logDisagreement(placeIso, byPosition)
            return placeIso
        }
        return positionIsoAt(p)
    }

    @Volatile private var lastDisagreement = ""

    private fun logDisagreement(address: String, position: String) {
        val pair = "$address/$position"
        if (pair == lastDisagreement) return
        lastDisagreement = pair
        runCatching { android.util.Log.i("VelaSafety", "the address and the outlines name two countries, used=address") }
    }

    /**
     * The country at a point alone. A point in an outline answers with it; one in none (a beach, pier, harbor, island or open water) takes the
     * nearest outline within 30 km, then a territory rectangle; the coarse boxes come last and never name a different country than an outline
     * within 200 km, so the Gulf's water is not Saudi Arabia's because its box is listed.
     */
    private fun positionIsoAt(p: LatLng): String? {
        SafetyCountryOutlines.isoAt(p.lat, p.lng)?.let { return it }
        // Last resort, outside every outline: Canada's boxes sit inside the coarse US box's latitude band, so Canada is checked first there.
        if (p.lat >= 49.0 && p.lng in -141.0..-52.0) return "CA"
        var near: String? = null
        var nearKnown = false
        for ((iso, b, _) in BOXES) {
            if (p.lat !in b[0]..b[2] || p.lng !in b[1]..b[3]) continue
            if (!nearKnown) { near = SafetyCountryOutlines.nearestIso(p.lat, p.lng, BOX_VETO_KM); nearKnown = true }
            if (near != null && near != iso) continue
            return iso
        }
        return null
    }

    /** A coarse box yields to the country of an outline edge this near. */
    private const val BOX_VETO_KM = 200.0
}

/** Bundled-first country/city lookup with a monthly network refresh; synchronous scoring, no request per place. */
open class SafetyWorldSource(
    private val fetcher: SafetyFetcher? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var table: Map<String, WorldCountry> = SafetyWorld.countries()
    @Volatile private var fetchedAt: Long = 0L

    open fun assess(p: LatLng, nowMs: Long, placeIso: String? = null): SafetyAssessment? {
        // A city row applies only inside its own country: a metro circle spilling over a border never answers for the neighbor.
        val hit = SafetyWorld.cityHitAt(p)?.takeIf { h -> SafetyWorld.countryIsoAt(p, placeIso).let { it == null || it == h.row.iso2 } }
        val city = hit?.row
        if (city != null) {
            val peer = SafetyWorld.peers[city.iso2]
            val country = table[city.iso2]
            val peerRates = peer?.ratesPer100k ?: country?.ratesPer100k
            val peerName = peer?.name ?: country?.name
            if (peerRates != null && peerName != null) return SafetyScorer.scoreRates(
                p, "world-city", city.sourceName.ifEmpty { SafetyWorld.ATTRIBUTION }, SafetyTier.CITY, city.name, city.year,
                city.ratesPer100k, city.counts, peerRates, "the national rate in $peerName", nowMs,
                when {
                    city.borough -> "borough level"
                    hit.usScope == UsScope.COUNTY -> "county level"
                    hit.usScope == UsScope.STATE -> "state level"
                    else -> SafetyTier.CITY.label
                },
            )
        }
        val country = SafetyWorld.countryIsoAt(p, placeIso)?.let { table[it] } ?: return null
        return SafetyScorer.scoreRates(
            p, "world-country", SafetyWorld.ATTRIBUTION, SafetyTier.COUNTRY, country.name, country.year,
            country.ratesPer100k, country.counts, SafetyWorld.worldMedians(table), "the world median", nowMs,
        )
    }

    /** One refresh per month at most; failure keeps the bundled table. */
    suspend fun refreshIfStale() {
        val f = fetcher ?: return
        if (clock() - fetchedAt in 0 until MONTH_MS) return
        fetchedAt = clock()
        val body = try { f.get(SafetyWorld.WORLD_URL) } catch (e: Exception) { null } ?: return
        val parsed = SafetyWorld.parse(body)
        // The feed omits Taiwan (the bundled row is hand-added): keep every bundled country the refreshed table lacks.
        if (parsed.size >= 50) table = SafetyWorld.countries().filterKeys { it !in parsed } + parsed
    }

    companion object { const val MONTH_MS = 30L * 24 * 3_600_000 }
}
