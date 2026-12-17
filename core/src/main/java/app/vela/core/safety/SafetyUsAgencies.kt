package app.vela.core.safety

import app.vela.core.model.LatLng

/** The scale a US fallback figure was taken at: the city police agency, the county sheriff, or the state's city agencies. */
enum class UsScope(val word: String) { CITY("city"), COUNTY("county"), STATE("state") }

/**
 * One row of the bundled US table (`us_agencies.tsv`, built by `tools/build_us_crime.py` from the FBI's "Offenses Known to
 * Law Enforcement" tables). [kind] C = city police agency, K = county sheriff ([population] is the estimated unincorporated
 * population), S = the state's city agencies summed, N = a county with no agency row (it only claims its area, so a point there
 * reads the state and never a neighbor county). [counts] are violent crime, murder, robbery, aggravated assault, property
 * crime, burglary, larceny-theft and motor vehicle theft for [year].
 */
class UsAgency(
    val kind: Char, val state: String, val name: String, val lat: Double, val lng: Double, val radiusKm: Double,
    val population: Long, val year: Int, val counts: IntArray,
) {
    val violent get() = counts[0]
    val murder get() = counts[1]
    val robbery get() = counts[2]
    val larceny get() = counts[6]
    val vehicleTheft get() = counts[7]
}

class UsTable(val year: Int, val larcenyPeer: Double, val agencies: List<UsAgency>)

/** A resolved place: the classifier's row for it and the scale it was taken at. */
class UsPlace(val scope: UsScope, val name: String, val row: WorldCity)

/**
 * The general US fallback: any point in the United States resolves to its city agency, else its county sheriff, else its state's
 * figures, all from the bundle (no request). Each row is a [WorldCity] on the same categories the bundled city rows use (violence
 * is violent crime without robbery, robbery, vehicle is motor vehicle theft), plus larceny-theft in the theft group, read as the general "Theft" kind ([WorldCity.generalTheft]), never "Theft from the person".
 * FBI larceny-theft covers pocket-picking and purse-snatching, shoplifting and theft from vehicles; the table has no
 * theft-from-vehicle count, so nothing here claims to be break-ins.
 */
object UsAgencies {
    private const val RESOURCE = "/app/vela/core/safety/us_agencies.tsv"
    const val SOURCE_NAME = "FBI Crime Data Explorer"
    const val SOURCE_URL = "https://cde.ucr.cjis.gov/"

    /** A view center this many agency radii from a city center still reads as that city (the equal-area circle is only a stand-in for the shape). */
    const val CITY_REACH = 1.25
    const val COUNTY_REACH = 2.5

    val table: UsTable by lazy {
        val body = try {
            UsAgencies::class.java.getResourceAsStream(RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        parse(body)
    }

    fun parse(body: String): UsTable {
        var year = 0
        var peer = 0.0
        val out = ArrayList<UsAgency>(12_000)
        for (line in body.lineSequence()) {
            if (line.isEmpty()) continue
            if (line[0] == '#') {
                Regex("year=(\\d+)").find(line)?.let { year = it.groupValues[1].toInt() }
                Regex("larceny_peer=([0-9.]+)").find(line)?.let { peer = it.groupValues[1].toDouble() }
                continue
            }
            val f = line.split('\t')
            if (f.size < 6) continue
            val lat = f[3].toDoubleOrNull() ?: continue
            val lng = f[4].toDoubleOrNull() ?: continue
            val rad = f[5].toDoubleOrNull() ?: continue
            if (f[0] == "N") { out += UsAgency('N', f[1], f[2], lat, lng, rad, 0, 0, IntArray(8)); continue }
            if (f.size < 16) continue
            val n = IntArray(8) { f[8 + it].toIntOrNull() ?: 0 }
            out += UsAgency(f[0][0], f[1], f[2], lat, lng, rad, f[6].toLongOrNull() ?: continue, f[7].toIntOrNull() ?: year, n)
        }
        return UsTable(year, peer, out)
    }

    /** The agency's figures as the classifier's city row. */
    fun rowOf(a: UsAgency, name: String = if (a.kind == 'S') displayName(a) else "${a.name}, ${a.state}", center: LatLng? = null): WorldCity {
        val counts = mapOf(
            SafetyCategory.VIOLENCE to (a.violent - a.robbery).coerceAtLeast(0), SafetyCategory.ROBBERY to a.robbery,
            SafetyCategory.THEFT_PERSON to a.larceny, SafetyCategory.VEHICLE to a.vehicleTheft,
        )
        val rates = counts.mapValues { SafetyCities.ratePer100k(it.value, a.population) }
        return WorldCity(
            name, "US", center?.lat ?: a.lat, center?.lng ?: a.lng, a.radiusKm, a.year, rates, counts, a.population,
            sourceName = SOURCE_NAME, sourceUrl = SOURCE_URL, homicides = a.murder, generalTheft = true,
        )
    }

    fun displayName(a: UsAgency): String = if (a.kind == 'S') STATE_NAMES[a.state] ?: a.state else a.name

    /** The US peer line with the larceny-theft rate added, so the classifier can read a theft figure against the same national source. */
    fun withLarceny(peers: Map<String, CityPeer>, t: UsTable = table): Map<String, CityPeer> {
        val us = peers["US"] ?: return peers
        if (t.larcenyPeer <= 0 || SafetyCategory.THEFT_PERSON in us.ratesPer100k) return peers
        return peers + ("US" to CityPeer(us.iso2, us.name, us.ratesPer100k + (SafetyCategory.THEFT_PERSON to t.larcenyPeer)))
    }

    /**
     * The Census gazetteer's internal point of a city is the middle of all its land, which for a place with outlying islands or
     * water can sit far from the city (San Francisco's was the Farallon Islands, 56 km out to sea, so a view over the Mission
     * resolved to Contra Costa County). A city agency whose name matches a bundled city row within [CENTER_FIX_KM] of its
     * point takes that row's hand-checked center; a name two bundled cities share (Aurora) keeps the nearer.
     */
    private val bundledCenters: Map<String, List<LatLng>> by lazy {
        try {
            SafetyWorld.cities.filter { it.iso2 == "US" && !it.borough }.groupBy({ it.name.lowercase() }, { LatLng(it.lat, it.lng) })
        } catch (e: Exception) { emptyMap() }
    }

    private val centerCache = java.util.WeakHashMap<UsTable, Map<UsAgency, LatLng>>()

    private fun centers(t: UsTable): Map<UsAgency, LatLng> = synchronized(centerCache) {
        centerCache.getOrPut(t) {
            val out = java.util.IdentityHashMap<UsAgency, LatLng>()
            for (a in t.agencies) {
                if (a.kind != 'C') continue
                val b = bundledCenters[a.name.lowercase()]?.minByOrNull { SafetyScorer.distanceM(a.lat, a.lng, it.lat, it.lng) } ?: continue
                if (SafetyScorer.distanceM(a.lat, a.lng, b.lat, b.lng) / 1000.0 <= CENTER_FIX_KM) out[a] = b
            }
            out
        }
    }

    const val CENTER_FIX_KM = 100.0

    /** The place holding [p] (callers have checked the point is in the United States): city, county, else state. Null when no agency is near. */
    fun at(p: LatLng, t: UsTable = table): UsPlace? {
        var city: UsAgency? = null; var cityScore = Double.MAX_VALUE; var cityCenter: LatLng? = null
        var county: UsAgency? = null; var countyScore = Double.MAX_VALUE
        val fixed = centers(t)
        for (a in t.agencies) {
            if (a.kind == 'S') continue
            val c = if (a.kind == 'C') fixed[a] else null
            val lat = c?.lat ?: a.lat
            val reachKm = a.radiusKm * COUNTY_REACH
            if (kotlin.math.abs(lat - p.lat) * 111.32 > reachKm) continue
            val d = SafetyScorer.distanceM(p.lat, p.lng, lat, c?.lng ?: a.lng) / 1000.0
            val score = d / a.radiusKm
            if (a.kind == 'C') { if (score <= CITY_REACH && score < cityScore) { city = a; cityScore = score; cityCenter = c } }
            else if (score <= COUNTY_REACH && score < countyScore) { county = a; countyScore = score }
        }
        city?.let { return UsPlace(UsScope.CITY, it.name, rowOf(it, center = cityCenter)) }
        val c = county ?: return null
        if (c.kind == 'K') return UsPlace(UsScope.COUNTY, c.name, rowOf(c))
        val s = t.agencies.firstOrNull { it.kind == 'S' && it.state == c.state } ?: return null
        return UsPlace(UsScope.STATE, displayName(s), rowOf(s))
    }

    private val STATE_NAMES = mapOf(
        "AL" to "Alabama", "AK" to "Alaska", "AZ" to "Arizona", "AR" to "Arkansas", "CA" to "California", "CO" to "Colorado",
        "CT" to "Connecticut", "DE" to "Delaware", "DC" to "District of Columbia", "FL" to "Florida", "GA" to "Georgia",
        "HI" to "Hawaii", "ID" to "Idaho", "IL" to "Illinois", "IN" to "Indiana", "IA" to "Iowa", "KS" to "Kansas",
        "KY" to "Kentucky", "LA" to "Louisiana", "ME" to "Maine", "MD" to "Maryland", "MA" to "Massachusetts",
        "MI" to "Michigan", "MN" to "Minnesota", "MS" to "Mississippi", "MO" to "Missouri", "MT" to "Montana",
        "NE" to "Nebraska", "NV" to "Nevada", "NH" to "New Hampshire", "NJ" to "New Jersey", "NM" to "New Mexico",
        "NY" to "New York", "NC" to "North Carolina", "ND" to "North Dakota", "OH" to "Ohio", "OK" to "Oklahoma",
        "OR" to "Oregon", "PA" to "Pennsylvania", "RI" to "Rhode Island", "SC" to "South Carolina", "SD" to "South Dakota",
        "TN" to "Tennessee", "TX" to "Texas", "UT" to "Utah", "VT" to "Vermont", "VA" to "Virginia", "WA" to "Washington",
        "WV" to "West Virginia", "WI" to "Wisconsin", "WY" to "Wyoming",
    )
}

/**
 * What the map draws for a close view with no incident feed: the place's [item] (its tint and chip labels, from the same
 * [SafetyClassifier.city] tier the place sheet uses) and the words of the pill.
 */
class UsLocal(val scope: UsScope, val name: String, val label: CrimeLabel, val year: String, val item: OverviewItem, val chipCategories: Set<SafetyCategory>)

object SafetyUsLocal {
    /** The local figure for the view center [p], or null outside the United States or with no agency near. */
    fun at(p: LatLng): UsLocal? {
        if (SafetyWorld.countryIsoAt(p) != "US") return null
        val place = UsAgencies.at(p) ?: return null
        val row = place.row
        val cls = SafetyClassifier.city(row, SafetyWorld.peers["US"]) ?: return null
        val by = HashMap<SafetyCategory, CrimeLabel>()
        for (f in cls.categories) {
            val cat = SafetyClassifier.kind(f.key)?.category ?: continue
            if (f.included) by[cat] = f.label
        }
        // A state figure has no outline: a soft disc around the view center stands in for it.
        val (lat, lng, radius) = if (place.scope == UsScope.STATE) Triple(p.lat, p.lng, STATE_DISC_KM) else Triple(row.lat, row.lng, row.radiusKm)
        val item = OverviewItem(place.name, lat, lng, radius, emptyList(), cls.label, by, row.year?.toString() ?: "", local = true)
        // Motor vehicle theft is not break-ins: the Car break-ins chip stays disabled even though the figure counts toward the level.
        return UsLocal(place.scope, place.name, cls.label, row.year?.toString() ?: "", item, by.keys - SafetyCategory.VEHICLE)
    }

    const val STATE_DISC_KM = 20.0
}
