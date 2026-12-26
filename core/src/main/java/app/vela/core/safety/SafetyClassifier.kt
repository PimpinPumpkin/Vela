package app.vela.core.safety

import app.vela.core.model.LatLng
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/** The one label a place shows. [NONE] means no figures at all for the place; every place with figures is LOW, MODERATE or HIGH. */
enum class CrimeLabel { NONE, LOW, MODERATE, HIGH }

/**
 * How much a kind of crime weighs in the index: violence against a person 3 (assault, homicide, robbery), property crime
 * with a confrontation risk 2 (break and enter, theft from the person), vehicle crime 1. [EXCLUDED] kinds (weapon
 * possession, which follows police activity; bike theft) are shown when published but never move the label.
 */
enum class SeverityClass(val weight: Double) { VIOLENT(3.0), CONFRONTATION_PROPERTY(2.0), VEHICLE(1.0), EXCLUDED(0.0) }

/**
 * What a neighborhood's rates are divided by: residents; residents plus a third of a person per job where jobs are at least
 * twice the residents (city centers, business districts: [DAYTIME]); or square km for a unit with almost no residents or
 * jobs (parks, airports).
 */
enum class Denominator { RESIDENTS, AREA, DAYTIME }

/** One kind of crime the classifier knows; [category] links it to the older per-category notices where one exists. */
class CrimeKind(val key: String, val name: String, val plural: String, val severity: SeverityClass, val category: SafetyCategory?)

/** One kind of crime in one area: its count, rate, own label and its share of the area's severity-weighted crime. */
class CrimeCategoryFigure(
    val key: String,
    val name: String,
    val plural: String,
    val severity: SeverityClass,
    val count: Int?,
    val ratePer100k: Double?,
    val label: CrimeLabel,
    val included: Boolean,
    val contribution: Double,
    /** Internal: this kind's index on the common scale (1.0 = the world median country's level). */
    val index: Double,
    /** The area's rate (city row) or smoothed count (neighborhood) over its reference's, when a reference exists; null = none, never invented. */
    val ratio: Double? = null,
    /** The reference's own rate per 100,000 (the national rate for a city row); null when the reference has no rate. */
    val refValue: Double? = null,
)

/**
 * The label for a place on one common, absolute scale, whichever tier supplied the figures. [index] is 1.0 at the level of
 * the world's median country; [ratioToNational] and [ratioToWorld] are internal (proof tables), never display text.
 */
class CrimeClassification(
    val areaName: String,
    val cityName: String?,
    val tier: SafetyTier,
    val monthsLabel: String,
    val label: CrimeLabel,
    val categories: List<CrimeCategoryFigure>,
    val mainKinds: List<CrimeCategoryFigure>,
    val kindsLine: String,
    val standout: CrimeCategoryFigure?,
    val denominator: Denominator,
    val index: Double,
    val ratioToNational: Double?,
    val ratioToWorld: Double,
    /** The source the tier's figures come from ("UNODC homicide statistics", a city agency); blank when unknown. */
    val sourceName: String = "",
    /** What [CrimeCategoryFigure.ratio] compares with: "the US average" for a city row, "the Davis average" for a neighborhood; blank = no comparison. */
    val refName: String = "",
)

/**
 * The common scale (see the safety chapter of SPEC):
 *
 * index = A x B x W, where
 *  - A, the country factor, is (country homicide rate / median country homicide rate)^0.5 from the bundled UNODC table.
 *    Homicide is the one category defined alike everywhere; it spreads far more between countries than other violence
 *    does, so it is square-rooted. Assault, robbery, burglary and vehicle-theft counts are never compared across
 *    countries: each is only compared within its own source.
 *  - B, the city factor: neighborhood tables use the city's own 12-month homicide count against the national rate
 *    (smoothed by [K] events, square-rooted); bundled city rows use the severity-weighted geometric mean of the city's
 *    rates over the same source's national rates, square-rooted the same way. 1.0 when neither exists.
 *  - W, the neighborhood factor: the severity-weighted geometric mean over the included kinds of (n + K) / (E + K), where
 *    E is the count the unit would have at the city's own rate (per resident, or per km2 for a unit under [MIN_RESIDENTS]).
 *    A kind with fewer than [MIN_CITY_EVENTS] city-wide events does not enter.
 * Labels: LOW below [LOW_MAX], HIGH from [HIGH_MIN], MODERATE between. One rule for every tier.
 */
object SafetyClassifier {
    const val K = 5.0
    const val DAMP = 0.5
    const val MIN_CITY_EVENTS = 30
    const val MIN_RESIDENTS = 500

    /** A unit with at least this many jobs per resident is measured per daytime person. */
    const val JOBS_RATIO = 2.0

    /** A job holder counts as a third of a person: present about 8 of 24 hours. */
    const val JOBS_WEIGHT = 1.0 / 3.0
    const val LOW_MAX = 1.0
    const val HIGH_MIN = 2.0

    /** A kind becomes the area's "standout" only from this many events: two robberies never stand out. */
    const val STANDOUT_MIN_COUNT = 5

    /** A kind is named in the kinds line from this share of the weighted crime. */
    const val MAIN_KIND_SHARE = 0.2

    val KINDS: List<CrimeKind> = listOf(
        CrimeKind("violence", "Violent crime", "violent crime", SeverityClass.VIOLENT, SafetyCategory.VIOLENCE),
        CrimeKind("robbery", "Robbery", "robberies", SeverityClass.VIOLENT, SafetyCategory.ROBBERY),
        CrimeKind("break_enter", "Break-ins", "break-ins", SeverityClass.CONFRONTATION_PROPERTY, null),
        CrimeKind("theft_person", "Theft from the person", "pickpocketing", SeverityClass.CONFRONTATION_PROPERTY, SafetyCategory.THEFT_PERSON),
        CrimeKind("vehicle", "Vehicle crime", "car crime", SeverityClass.VEHICLE, SafetyCategory.VEHICLE),
        // Bike theft follows where bikes are parked (campuses, downtown racks), not personal risk: shown, never in the label.
        CrimeKind("bike", "Bike theft", "bike theft", SeverityClass.EXCLUDED, SafetyCategory.BIKE_THEFT),
        CrimeKind("weapons", "Weapons crime", "weapons crime", SeverityClass.EXCLUDED, SafetyCategory.WEAPONS),
    )
    /**
     * General theft, for a row whose theft figure is not person-only (the US agency table's larceny-theft): the Theft chip's
     * group like [theft_person], but named "Theft" and weighed like vehicle crime, since it carries no confrontation risk.
     */
    val GENERAL_THEFT = CrimeKind("theft", "Theft", "theft", SeverityClass.VEHICLE, SafetyCategory.THEFT_PERSON)
    /**
     * The one kind of a table that publishes only an all-offenses total: a row whose rates carry [SafetyCategory.ALL_OFFENSES] is read with it alone, against the country's own total rate.
     * Weighed like vehicle crime (one weight; with a single kind the index does not depend on it). Not in [KINDS]: the neighborhood tiers walk that list.
     */
    val ALL_OFFENSES = CrimeKind("all_offenses", "All crime", "all crime", SeverityClass.VEHICLE, SafetyCategory.ALL_OFFENSES)
    private val byKey = (KINDS + GENERAL_THEFT + ALL_OFFENSES).associateBy { it.key }

    fun kind(key: String): CrimeKind? = byKey[key]

    fun labelFor(index: Double): CrimeLabel = when {
        index >= HIGH_MIN -> CrimeLabel.HIGH
        index >= LOW_MAX -> CrimeLabel.MODERATE
        else -> CrimeLabel.LOW
    }

    // ---------------------------------------------------------------- country factor

    /** Country homicide rates per 100,000 from the bundled UNODC table (`cw_world.json`). */
    internal var homicide: Map<String, Double> = emptyMap()
        get() {
            if (!homicideLoaded) {
                field = loadHomicide()
                homicideLoaded = true
            }
            return field
        }
    @Volatile private var homicideLoaded = false

    private fun loadHomicide(): Map<String, Double> {
        val body = try {
            SafetyClassifier::class.java.getResourceAsStream("/app/vela/core/safety/cw_world.json")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        } catch (e: Exception) { "" }
        return parseHomicide(body)
    }

    fun parseHomicide(body: String): Map<String, Double> {
        val root = try { SAFETY_JSON.parseToJsonElement(body) as? JsonObject } catch (e: Exception) { null } ?: return emptyMap()
        val out = HashMap<String, Double>()
        for (e in (root["countries"] as? JsonArray) ?: return emptyMap()) {
            val o = e as? JsonObject ?: continue
            val iso = o.s("country_code")?.trim()?.uppercase() ?: continue
            val h = o["homicide_rate_per_100k"].dbl() ?: continue
            if (h > 0) out[iso] = h
        }
        return out
    }

    /** The median country's homicide rate: the 1.0 of the scale. */
    fun worldHomicide(table: Map<String, Double> = homicide): Double {
        val v = table.values.sorted()
        return if (v.isEmpty()) 1.0 else v[v.size / 2]
    }

    /** A, the country factor; null when the country has no homicide figure. */
    fun countryFactor(iso: String, table: Map<String, Double> = homicide): Double? {
        val h = table[iso.uppercase()] ?: return null
        return (h / worldHomicide(table)).pow(DAMP)
    }

    // ---------------------------------------------------------------- tiers

    /** COUNTRY tier: the country factor alone (other categories are not comparable across countries). */
    fun country(iso: String, name: String, year: Int?, table: Map<String, Double> = homicide): CrimeClassification? {
        val a = countryFactor(iso, table) ?: return null
        return CrimeClassification(
            areaName = name, cityName = null, tier = SafetyTier.COUNTRY, monthsLabel = year?.toString() ?: "", label = labelFor(a),
            categories = emptyList(), mainKinds = emptyList(), kindsLine = "", standout = null, denominator = Denominator.RESIDENTS,
            index = a, ratioToNational = 1.0, ratioToWorld = a, sourceName = SafetyWorld.sourceNameFor(iso),
        )
    }

    /** CITY tier: a bundled city row against its country's same-source rates. */
    fun city(city: WorldCity, peer: CityPeer?, table: Map<String, Double> = homicide): CrimeClassification? {
        val a = countryFactor(city.iso2, table) ?: return null
        val kinds = kindsOf(city)
        val ratios = HashMap<String, Double>()
        for (k in kinds) {
            val cat = k.category ?: continue
            val r = city.ratesPer100k[cat] ?: continue
            val p = peer?.ratesPer100k?.get(cat) ?: continue
            if (r > 0 && p > 0) ratios[k.key] = r / p
        }
        val b = rowFactor(city, peer, table) ?: 1.0
        val figures = kinds.mapNotNull { k ->
            val cat = k.category ?: return@mapNotNull null
            val rate = city.ratesPer100k[cat] ?: return@mapNotNull null
            Triple(k, city.counts[cat], rate)
        }
        val weightSum = figures.sumOf { (k, _, rate) -> k.severity.weight * rate }
        val cats = figures.map { (k, n, rate) ->
            // A kind's own ratio to the national rate, scaled so the kinds average to the row's anchor.
            val idx = a * b * ((ratios[k.key] ?: 1.0) / (weightedGeoMean(ratios) ?: 1.0)).pow(DAMP)
            CrimeCategoryFigure(
                k.key, SafetyLabels.kindTitle(k.key, k.name), k.plural, k.severity, n, rate, if (rate > 0) labelFor(idx) else CrimeLabel.NONE, k.severity != SeverityClass.EXCLUDED && k.key in ratios,
                if (weightSum > 0) k.severity.weight * rate / weightSum else 0.0, idx, ratios[k.key], k.category?.let { peer?.ratesPer100k?.get(it) },
            )
        }
        val shown = if (city.borough) AdminNames.label(city.name, city.iso2) else city.name
        return build(shown, shown, SafetyTier.CITY, city.year?.toString() ?: "", a * b, b, cats, Denominator.RESIDENTS, city.sourceName.ifBlank { SafetyWorld.sourceNameFor(city.iso2) }, peer?.let { nationalAverage(it.name) } ?: "")
    }

    /** The kinds a city row is read with: [KINDS], with the person-theft kind swapped for [GENERAL_THEFT] on a row whose theft is general. */
    private fun kindsOf(city: WorldCity): List<CrimeKind> =
        (if (city.generalTheft) KINDS.map { if (it.key == "theft_person") GENERAL_THEFT else it } else KINDS) +
            (if (SafetyCategory.ALL_OFFENSES in city.ratesPer100k) listOf(ALL_OFFENSES) else emptyList())

    /**
     * B for a city row: from its homicides against the national rate when the source publishes them (the same anchor as a
     * neighborhood table, so the two tiers agree), else the damped severity-weighted geometric mean of its rates over the
     * same source's national rates.
     */
    fun rowFactor(city: WorldCity, peer: CityPeer?, table: Map<String, Double> = homicide): Double? {
        val nat = table[city.iso2.uppercase()]
        if (city.homicides != null && city.population > 0 && nat != null) {
            val e = nat * city.population / 100_000.0
            return ((city.homicides + K) / (e + K)).pow(DAMP)
        }
        val ratios = HashMap<String, Double>()
        for (k in KINDS + ALL_OFFENSES) {
            val cat = k.category ?: continue
            val r = city.ratesPer100k[cat] ?: continue
            val p = peer?.ratesPer100k?.get(cat) ?: continue
            if (r > 0 && p > 0) ratios[k.key] = r / p
        }
        return weightedGeoMean(ratios)?.pow(DAMP)
    }

    /**
     * B for a neighborhood table, so a place reads the same whichever tier answers: the same city's bundled row when it
     * carries the agency's official homicide total; else the table's own homicide count (with residents); else the row's
     * rates; else 1.0. A portal's homicide sub-count depends on how its offense labels map, the agency total does not.
     */
    fun hoodCityFactor(hc: HoodCity, table: Map<String, Double> = homicide): Double {
        val row = try {
            SafetyWorld.cities.firstOrNull { !it.borough && it.iso2 == hc.iso2 && it.name.equals(hc.name, ignoreCase = true) }
        } catch (e: Exception) { null }
        if (row?.homicides != null) rowFactor(row, SafetyWorld.peers[row.iso2], table)?.let { return it }
        if (hc.hasHomicide && hc.residentsKnown) return hc.cityFactor(table[hc.iso2.uppercase()])
        return row?.let { rowFactor(it, SafetyWorld.peers[it.iso2], table) } ?: 1.0
    }

    /** NEIGHBORHOOD tier: one unit of a bundled city table. */
    fun unit(hc: HoodCity, u: HoodUnit, table: Map<String, Double> = homicide): CrimeClassification? {
        val a = countryFactor(hc.iso2, table) ?: return null
        val b = hoodCityFactor(hc, table)
        val denom = hc.denominatorOf(u)
        val useRes = denom == Denominator.RESIDENTS
        val ratios = HashMap<String, Double>()
        val figures = ArrayList<Pair<CrimeKind, Int>>()
        for (k in KINDS) {
            if (k.key !in hc.tracked) continue
            val n = u.counts[k.key] ?: 0
            figures += k to n
            if (k.severity == SeverityClass.EXCLUDED || (hc.totals[k.key] ?: 0) < MIN_CITY_EVENTS) continue
            ratios[k.key] = (n + K) / (hc.expected(u, k.key) + K)
        }
        val w = weightedGeoMean(ratios) ?: 1.0
        val weightSum = figures.sumOf { (k, n) -> if (k.key in ratios) k.severity.weight * n else 0.0 }
        val cats = figures.map { (k, n) ->
            val idx = a * b * (ratios[k.key] ?: 1.0)
            CrimeCategoryFigure(
                k.key, SafetyLabels.kindTitle(k.key, k.name), k.plural, k.severity, n,
                if (useRes) n * 100_000.0 / u.residents else null,
                // A kind that is compared with nothing has no level: "Moderate" beside 0 bike thefts was only the city's own factor.
                if (k.key in ratios) labelFor(idx) else CrimeLabel.NONE, k.key in ratios,
                if (weightSum > 0 && k.key in ratios) k.severity.weight * n / weightSum else 0.0, idx, ratios[k.key],
            )
        }
        return build(u.name, hc.name, SafetyTier.NEIGHBOURHOOD, hc.monthsLabel, a * b * w, b * w, cats, denom, hc.attribution, cityAverage(hc.name))
    }

    /** The classification for a place from the finest bundled tier that holds it: neighborhood, then city, then country. */
    fun at(p: LatLng, placeIso: String? = null): CrimeClassification? {
        SafetyHoods.unitAt(p)?.let { (hc, u) -> unit(hc, u)?.let { return it } }
        val city = SafetyWorld.cityAt(p)
        val here = SafetyWorld.countryIsoAt(p, placeIso)
        val iso = city?.iso2?.takeIf { here == null || it == here } ?: here ?: return null
        if (city != null && here.let { it == null || it == city.iso2 }) {
            city(city, SafetyWorld.peers[city.iso2])?.let { return it }
        }
        val country = SafetyWorld.countries()[iso]
        return country(iso, country?.name ?: iso, country?.year)
    }

    // ---------------------------------------------------------------- shared

    /** Severity-weighted geometric mean of per-kind ratios; null when no weighted kind is present. */
    fun weightedGeoMean(ratios: Map<String, Double>): Double? {
        var num = 0.0
        var den = 0.0
        for ((key, r) in ratios) {
            // The general-theft relabel takes person theft's weight here, so a row read with the relabel moves no other kind's index.
            val w = (if (key == GENERAL_THEFT.key) byKey["theft_person"] else byKey[key])?.severity?.weight ?: continue
            if (w <= 0.0 || r <= 0.0) continue
            num += w * ln(r)
            den += w
        }
        return if (den > 0) exp(num / den) else null
    }

    private fun build(
        area: String, city: String?, tier: SafetyTier, months: String, index: Double, national: Double?,
        cats: List<CrimeCategoryFigure>, denom: Denominator, sourceName: String = "", refName: String = "",
    ): CrimeClassification {
        val label = labelFor(index)
        val sorted = cats.filter { it.included }.sortedByDescending { it.contribution } + cats.filter { !it.included }
        val main = sorted.filter { it.included && it.contribution >= MAIN_KIND_SHARE }.take(2)
            .ifEmpty { sorted.filter { it.included && it.contribution > 0 }.take(1) }
        val standout = if (label != CrimeLabel.LOW) null else cats
            .filter { it.included && it.label != CrimeLabel.LOW && (it.count ?: STANDOUT_MIN_COUNT) >= STANDOUT_MIN_COUNT }
            .maxByOrNull { it.index }
        return CrimeClassification(area, city, tier, months, label, sorted, main, kindsLine(main), standout, denom, index, national, index, sourceName, refName)
    }

    private val SHORT_COUNTRY = mapOf("United States" to "US", "United Kingdom" to "UK", "Canada" to "Canadian", "Australia" to "Australian")

    /** "the US average", "the UK average"; "the national average" when the country has no short name. */
    fun nationalAverage(country: String): String = SHORT_COUNTRY[country.trim()]?.let { "the $it average" } ?: "the national average"

    /** "the Davis average" for a short plain city name, else "the city average". */
    fun cityAverage(city: String): String = city.trim().takeIf { it.isNotEmpty() && ',' !in it && it.length <= 16 }?.let { "the $it average" } ?: "the city average"

    /** "Mostly assaults and robberies"; "" when nothing counted. */
    fun kindsLine(main: List<CrimeCategoryFigure>): String = when (main.size) {
        0 -> ""
        1 -> "Mostly ${main[0].plural}"
        else -> "Mostly ${main[0].plural} and ${main[1].plural}"
    }
}
