package app.vela.core.safety

import app.vela.core.area.AreaKind
import app.vela.core.model.LatLng

/**
 * What the Safety row of an AREA sheet describes. A business or an address (and a neighborhood) keeps the finest tier under
 * its pin; a city sheet describes the city as a whole, a country sheet the country, a region only when a table of that
 * region exists, a continent nothing. Without this a city's pin that lands in one district reads as that district
 * ("Jung" under "Seoul").
 */
object SafetyArea {
    enum class Scope { PLACE, CITY, REGION, COUNTRY, NONE }

    fun scopeOf(kind: AreaKind): Scope = when (kind) {
        AreaKind.CITY -> Scope.CITY
        AreaKind.REGION -> Scope.REGION
        AreaKind.COUNTRY -> Scope.COUNTRY
        AreaKind.CONTINENT -> Scope.NONE
        AreaKind.NEIGHBORHOOD, AreaKind.OTHER -> Scope.PLACE
    }

    /** True when a sheet should ask the city's neighborhood table first: a neighborhood, or a park (the table's figures cover the area and carry per-category levels). */
    fun prefersHood(kind: AreaKind, category: String?): Boolean =
        kind == AreaKind.NEIGHBORHOOD || category?.contains("park", ignoreCase = true) == true

    /** Boroughs of one city sit within this distance of a neighbor (Sydney's councils are the widest spread, about 20 km apart). */
    private const val LINK_KM = 25.0
    /** A city row counts as the named city when its center is this close to the pin. */
    private const val NAME_RADIUS_KM = 60.0

    /**
     * [a] with the classification of the whole area [kind] names, or null when the sheet gets no row. A place or neighborhood
     * sheet returns [a] unchanged. [name] is the sheet's title ("Seoul"), [placeIso] the country its address names.
     */
    fun apply(a: SafetyAssessment, kind: AreaKind, p: LatLng, name: String, placeIso: String?): SafetyAssessment? {
        val cls = when (scopeOf(kind)) {
            Scope.PLACE -> return a
            Scope.NONE -> null
            Scope.CITY -> try { cityLevel(p, name, placeIso) } catch (e: Exception) { null }
            Scope.REGION -> try { regionLevel(p, name) } catch (e: Exception) { null }
            Scope.COUNTRY -> try { countryLevel(p, name, placeIso) } catch (e: Exception) { null }
        } ?: return null
        return a.withClassification(cls, scopeOf(kind))
    }

    /**
     * The city's own value, first that exists: its bundled neighborhood table summed (when the table is the city), the unit
     * of that name inside a larger table, the city row, its boroughs summed, else the country row.
     */
    fun cityLevel(
        p: LatLng, name: String, placeIso: String?,
        cities: List<WorldCity> = SafetyWorld.cities, peers: Map<String, CityPeer> = SafetyWorld.peers,
    ): CrimeClassification? {
        val iso = SafetyWorld.countryIsoAt(p, placeIso)
        hoodAggregate(p, name, wholeTableOnly = false)?.let { return it }
        if (iso != null) {
            val rows = cities.filter { it.iso2 == iso && !it.borough }
            val named = rows.filter { AdminNames.sameName(it.name, name) && km(p, it) <= NAME_RADIUS_KM }.minByOrNull { km(p, it) }
            (named ?: SafetyCities.match(rows, p))?.let { row -> SafetyClassifier.city(row, peers[iso])?.let { return it } }
            boroughCity(p, name, iso, cities)?.let { row -> SafetyClassifier.city(row, peers[iso])?.let { return it } }
        }
        return countryLevel(p, "", placeIso)
    }

    /** A region has a value only when a bundled table is that region ("York Region"); no table, no row. */
    fun regionLevel(p: LatLng, name: String): CrimeClassification? = hoodAggregate(p, name, wholeTableOnly = true)

    /** The country row for a COUNTRY sheet: the sheet's own title names it, else the address, else the position. */
    fun countryLevel(p: LatLng, name: String, placeIso: String?): CrimeClassification? {
        val iso = (if (name.isBlank()) null else SafetyPlaceCountry.isoOf(name)) ?: SafetyWorld.countryIsoAt(p, placeIso) ?: return null
        val c = SafetyWorld.countries()[iso]
        return SafetyClassifier.country(iso, c?.name ?: iso, c?.year)
    }

    private fun km(p: LatLng, c: WorldCity) = SafetyScorer.distanceM(p.lat, p.lng, c.lat, c.lng) / 1000.0

    /** The bundled table that is the city (all its units as one unit), or the unit of that name inside the table under [p]. */
    private fun hoodAggregate(p: LatLng, name: String, wholeTableOnly: Boolean): CrimeClassification? {
        for (e in SafetyHoods.index()) {
            val b = e.box
            if (p.lat < b[0] || p.lat > b[2] || p.lng < b[1] || p.lng > b[3]) continue
            val hc = SafetyHoods.city(e.id) ?: continue
            if (AdminNames.sameName(hc.name, name)) return SafetyClassifier.unit(hc, whole(hc))?.let { asCity(it) }
            if (wholeTableOnly) continue
            hc.units.firstOrNull { AdminNames.sameName(it.name, name) }?.let { u -> SafetyClassifier.unit(hc, u)?.let { return it } }
        }
        return null
    }

    /** A table summed into one unit is a city value, not a neighborhood's. */
    private fun asCity(c: CrimeClassification) = CrimeClassification(
        c.areaName, c.cityName, SafetyTier.CITY, c.monthsLabel, c.label, c.categories, c.mainKinds, c.kindsLine, c.standout,
        c.denominator, c.index, c.ratioToNational, c.ratioToWorld, c.sourceName,
    )

    /** Every unit of the table as one: counts, residents, land and jobs summed, so its rates are the city's own. */
    private fun whole(hc: HoodCity): HoodUnit {
        val counts = hc.tracked.associateWith { k -> hc.units.sumOf { it.counts[k] ?: 0 } }
        val anyJobs = hc.units.any { it.jobs != null }
        return HoodUnit(
            hc.name, hc.units.sumOf { it.residents }, hc.units.sumOf { it.areaKm2 }, counts,
            hc.units.take(1).map { it.rings.first() }, if (anyJobs) hc.units.sumOf { it.jobs ?: 0 } else null,
        )
    }

    /**
     * A city made of its boroughs: the borough under [p] and every borough chained to it within [LINK_KM], summed into one row
     * (counts add, residents add, so each rate is the population-weighted mean of the boroughs'). A kind counts only over
     * the boroughs that publish it. Null when no borough of [iso] is near the pin.
     */
    internal fun boroughCity(p: LatLng, name: String, iso: String, cities: List<WorldCity>): WorldCity? {
        val b = cities.filter { it.iso2 == iso && it.borough }
        val first = b.minByOrNull { km(p, it) }?.takeIf { km(p, it) <= LINK_KM } ?: return null
        val group = LinkedHashSet<WorldCity>().apply { add(first) }
        var grew = true
        while (grew) {
            grew = false
            for (c in b) if (c !in group && group.any { g -> SafetyScorer.distanceM(g.lat, g.lng, c.lat, c.lng) / 1000.0 <= LINK_KM }) { group += c; grew = true }
        }
        val counts = LinkedHashMap<SafetyCategory, Int>()
        val rates = LinkedHashMap<SafetyCategory, Double>()
        for (cat in SafetyCategory.entries) {
            val have = group.filter { it.counts[cat] != null }
            val pop = have.sumOf { it.population }
            if (have.isEmpty() || pop <= 0) continue
            val n = have.sumOf { it.counts[cat] ?: 0 }
            counts[cat] = n
            rates[cat] = SafetyCities.ratePer100k(n, pop)
        }
        if (counts.isEmpty()) return null
        val hom = if (group.all { it.homicides != null }) group.sumOf { it.homicides ?: 0 } else null
        return WorldCity(
            name.ifBlank { first.name }, iso, group.sumOf { it.lat } / group.size, group.sumOf { it.lng } / group.size, first.radiusKm,
            group.mapNotNull { it.year }.maxOrNull(), rates, counts, group.sumOf { it.population }, borough = false, homicides = hom,
        )
    }
}
